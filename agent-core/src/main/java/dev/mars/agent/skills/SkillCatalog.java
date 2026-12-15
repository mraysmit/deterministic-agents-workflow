package dev.mars.agent.skills;

import dev.mars.agent.definition.MarkdownDocument;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Discovers Agent Skills: every immediate subfolder of a skills root that
 * contains a file named exactly {@code SKILL.md}.
 *
 * <p>Loading follows the lenient rules of the Agent Skills client guide:
 * a name that does not match its folder or is too long loads with a warning;
 * a skill with a missing description or unparseable YAML is skipped with a
 * warning. Use {@link SkillValidator} for strict checks.
 *
 * <p>A skill's other text files ({@code references/}, {@code assets/},
 * {@code scripts/}) are read into memory with it, so the model can read
 * them through {@value AgentSkills#READ_FILE_TOOL} the same way whether the
 * skill came from a directory or from inside a jar, and so a requested path
 * is looked up rather than resolved: it cannot escape the skill folder.
 * Scripts are readable but never executed.
 *
 * <p>Sources are read in order and later sources override earlier ones on a
 * name collision (logged). Pass bundled (classpath) skills first and
 * operator-supplied directories after them.
 */
public final class SkillCatalog {

  private static final Logger LOG = Logger.getLogger(SkillCatalog.class.getName());
  /** The file name the specification requires. */
  public static final String SKILL_FILE = "SKILL.md";

  private final Map<String, Skill> skills;

  private SkillCatalog(Map<String, Skill> skills) {
    this.skills = Collections.unmodifiableMap(new LinkedHashMap<>(skills));
  }

  /** A catalog with no skills. */
  public static SkillCatalog empty() {
    return new SkillCatalog(Map.of());
  }

  /** Builds a catalog from already-loaded skills (later entries win). */
  public static SkillCatalog of(Collection<Skill> skills) {
    Map<String, Skill> byName = new LinkedHashMap<>();
    skills.forEach(skill -> put(byName, skill));
    return new SkillCatalog(byName);
  }

  /**
   * Loads bundled skills from a classpath root (e.g. {@code "skills"}),
   * then skills from each directory, which override bundled ones.
   */
  public static SkillCatalog load(String classpathRoot, List<Path> directories) {
    List<Skill> found = new ArrayList<>();
    if (classpathRoot != null && !classpathRoot.isBlank()) {
      found.addAll(fromClasspath(classpathRoot));
    }
    for (Path dir : directories) {
      found.addAll(fromDirectory(dir));
    }
    SkillCatalog catalog = of(found);
    LOG.info("Skill catalog loaded: " + catalog.names());
    return catalog;
  }

  /** Loads skills from a filesystem directory of skill folders. */
  public static List<Skill> fromDirectory(Path root) {
    if (!Files.isDirectory(root)) {
      LOG.warning("Skills directory does not exist: " + root.toAbsolutePath());
      return List.of();
    }
    return scan(root, root.toAbsolutePath().toString());
  }

  /** Loads skills from every classpath entry that contains {@code root}. */
  public static List<Skill> fromClasspath(String root) {
    List<Skill> found = new ArrayList<>();
    try {
      Enumeration<URL> urls = Thread.currentThread().getContextClassLoader().getResources(root);
      while (urls.hasMoreElements()) {
        found.addAll(fromUrl(urls.nextElement(), root));
      }
    } catch (IOException e) {
      throw new IllegalStateException("Failed to scan classpath for skills under " + root, e);
    }
    return found;
  }

  private static List<Skill> fromUrl(URL url, String root) {
    try {
      URI uri = url.toURI();
      if ("file".equals(uri.getScheme())) {
        return scan(Path.of(uri), "classpath:" + root);
      }
      if ("jar".equals(uri.getScheme())) {
        FileSystem fs;
        boolean opened = false;
        try {
          fs = FileSystems.newFileSystem(uri, Map.of());
          opened = true;
        } catch (FileSystemAlreadyExistsException e) {
          fs = FileSystems.getFileSystem(uri);
        }
        try {
          return scan(fs.provider().getPath(uri), "classpath:" + root);
        } finally {
          if (opened) fs.close();
        }
      }
      LOG.warning("Unsupported classpath location for skills: " + url);
      return List.of();
    } catch (URISyntaxException | IOException e) {
      throw new IllegalStateException("Failed to read skills from " + url, e);
    }
  }

  private static List<Skill> scan(Path root, String label) {
    List<Skill> found = new ArrayList<>();
    try (Stream<Path> children = Files.list(root)) {
      for (Path dir : children.filter(Files::isDirectory).sorted().toList()) {
        Path file = dir.resolve(SKILL_FILE);
        if (!Files.isRegularFile(file)) continue;
        String dirName = stripSlash(dir.getFileName().toString());
        String location = label + "/" + dirName + "/" + SKILL_FILE;
        parse(Files.readString(file, StandardCharsets.UTF_8), dirName, location)
            .map(skill -> skill.withFiles(readFiles(dir, location)))
            .ifPresent(found::add);
      }
    } catch (IOException e) {
      throw new IllegalStateException("Failed to scan skills under " + label, e);
    }
    return found;
  }

  /** Largest bundled file loaded, in bytes; larger files are skipped. */
  public static final int MAX_FILE_BYTES = 64 * 1024;
  /** Most bundled bytes loaded per skill; files past it are skipped. */
  public static final int MAX_SKILL_BYTES = 1024 * 1024;
  /** How deep below the skill folder files are loaded. */
  private static final int MAX_DEPTH = 4;

  /**
   * Reads the skill's bundled text files (everything but {@code SKILL.md})
   * into memory. Hidden files, binary files and files over the size limits
   * are skipped with a warning: the model can only be given text.
   */
  private static Map<String, String> readFiles(Path skillDir, String location) {
    Map<String, String> files = new LinkedHashMap<>();
    long total = 0;
    List<Path> candidates;
    try (Stream<Path> walk = Files.walk(skillDir, MAX_DEPTH)) {
      candidates = walk.filter(Files::isRegularFile).sorted().toList();
    } catch (IOException e) {
      throw new IllegalStateException("Failed to list files of skill " + location, e);
    }
    for (Path path : candidates) {
      String relative = relativePath(skillDir, path);
      if (relative.equals(SKILL_FILE) || isHidden(relative)) continue;
      try {
        long size = Files.size(path);
        if (size > MAX_FILE_BYTES || total + size > MAX_SKILL_BYTES) {
          LOG.warning("Skill " + location + ": skipping " + relative + " (" + size
              + " bytes exceeds the size limit)");
          continue;
        }
        Optional<String> text = decodeText(Files.readAllBytes(path));
        if (text.isEmpty()) {
          LOG.warning("Skill " + location + ": skipping " + relative + " (not UTF-8 text)");
          continue;
        }
        files.put(relative, text.get());
        total += size;
      } catch (IOException e) {
        LOG.warning("Skill " + location + ": cannot read " + relative + ": " + e.getMessage());
      }
    }
    return files;
  }

  private static String relativePath(Path base, Path path) {
    List<String> parts = new ArrayList<>();
    base.relativize(path).forEach(part -> parts.add(stripSlash(part.toString())));
    return String.join("/", parts);
  }

  private static boolean isHidden(String relative) {
    for (String part : relative.split("/")) {
      if (part.startsWith(".")) return true;
    }
    return false;
  }

  private static Optional<String> decodeText(byte[] bytes) {
    for (byte b : bytes) {
      if (b == 0) return Optional.empty();
    }
    try {
      return Optional.of(StandardCharsets.UTF_8.newDecoder()
          .decode(java.nio.ByteBuffer.wrap(bytes)).toString());
    } catch (java.nio.charset.CharacterCodingException e) {
      return Optional.empty();
    }
  }

  /**
   * Parses one {@code SKILL.md} leniently.
   *
   * @return the skill, or empty when the spec says to skip it
   */
  public static Optional<Skill> parse(String text, String directory, String location) {
    MarkdownDocument doc;
    try {
      doc = MarkdownDocument.parse(text);
    } catch (IllegalArgumentException e) {
      LOG.warning("Skipping skill " + location + ": " + e.getMessage());
      return Optional.empty();
    }
    String description = doc.string("description");
    if (description == null) {
      LOG.warning("Skipping skill " + location + ": description is missing or empty");
      return Optional.empty();
    }
    String name = doc.string("name");
    if (name == null) {
      LOG.warning("Skill " + location + " has no name; using its folder name '" + directory + "'");
      name = directory;
    } else if (!name.equals(directory)) {
      LOG.warning("Skill " + location + ": name '" + name + "' does not match folder '"
          + directory + "'; loading anyway");
    }
    if (name.length() > SkillValidator.MAX_NAME_LENGTH) {
      LOG.warning("Skill " + location + ": name exceeds " + SkillValidator.MAX_NAME_LENGTH
          + " characters; loading anyway");
    }
    return Optional.of(new Skill(name, description, doc.body(), location, directory, doc));
  }

  private static void put(Map<String, Skill> byName, Skill skill) {
    Skill previous = byName.put(skill.name(), skill);
    if (previous != null) {
      LOG.warning("Skill '" + skill.name() + "' from " + skill.location()
          + " overrides " + previous.location());
    }
  }

  private static String stripSlash(String s) {
    return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
  }

  public Optional<Skill> get(String name) {
    return Optional.ofNullable(skills.get(name));
  }

  public List<String> names() {
    return List.copyOf(skills.keySet());
  }

  public Collection<Skill> all() {
    return skills.values();
  }

  public boolean isEmpty() {
    return skills.isEmpty();
  }
}
