package dev.mars.agent.skills;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Strict checks against the Agent Skills specification
 * (<a href="https://agentskills.io/specification">agentskills.io</a>), the
 * same rules {@code skills-ref validate} enforces. Loading stays lenient
 * ({@link SkillCatalog}); this is for build-time conformance tests.
 */
public final class SkillValidator {

  public static final int MAX_NAME_LENGTH = 64;
  public static final int MAX_DESCRIPTION_LENGTH = 1024;
  public static final int MAX_COMPATIBILITY_LENGTH = 500;
  /** A relative path into one of the spec's optional skill folders. */
  private static final Pattern FILE_REFERENCE =
      Pattern.compile("(?<![\\w/.-])((?:references|assets|scripts)/[\\w./-]+)");

  /** Recommended maximum length of the {@code SKILL.md} body. */
  public static final int MAX_BODY_LINES = 500;

  private static final Pattern NAME = Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");
  private static final Set<String> FIELDS = Set.of(
      "name", "description", "license", "compatibility", "metadata", "allowed-tools");

  private SkillValidator() {}

  /** Returns every violation; an empty list means the skill conforms. */
  public static List<String> validate(Skill skill) {
    List<String> problems = new ArrayList<>();
    Map<String, Object> fm = skill.document().frontmatter();
    String where = skill.location() + ": ";

    Object rawName = fm.get("name");
    String name = rawName == null ? null : String.valueOf(rawName);
    if (name == null || name.isEmpty()) {
      problems.add(where + "name is required");
    } else {
      if (name.length() > MAX_NAME_LENGTH) {
        problems.add(where + "name must be at most " + MAX_NAME_LENGTH + " characters");
      }
      if (!NAME.matcher(name).matches()) {
        problems.add(where + "name may contain only a-z, 0-9 and single hyphens, "
            + "and must not start or end with a hyphen");
      }
      if (!name.equals(skill.directory())) {
        problems.add(where + "name '" + name + "' must match its folder '" + skill.directory() + "'");
      }
    }

    Object description = fm.get("description");
    if (description == null || String.valueOf(description).isBlank()) {
      problems.add(where + "description is required");
    } else if (String.valueOf(description).length() > MAX_DESCRIPTION_LENGTH) {
      problems.add(where + "description must be at most " + MAX_DESCRIPTION_LENGTH + " characters");
    }

    Object compatibility = fm.get("compatibility");
    if (compatibility != null) {
      int length = String.valueOf(compatibility).length();
      if (length == 0 || length > MAX_COMPATIBILITY_LENGTH) {
        problems.add(where + "compatibility must be 1-" + MAX_COMPATIBILITY_LENGTH + " characters");
      }
    }

    Object metadata = fm.get("metadata");
    if (metadata != null) {
      if (!(metadata instanceof Map<?, ?> map)) {
        problems.add(where + "metadata must be a map of strings to strings");
      } else if (map.values().stream().anyMatch(v -> !(v instanceof String))) {
        problems.add(where + "metadata values must be strings");
      }
    }

    Object allowedTools = fm.get("allowed-tools");
    if (allowedTools != null && !(allowedTools instanceof String)) {
      problems.add(where + "allowed-tools must be a space-separated string");
    }

    fm.keySet().stream().filter(key -> !FIELDS.contains(key))
        .forEach(key -> problems.add(where + "unknown frontmatter field '" + key + "'"));

    long lines = skill.body().lines().count();
    if (lines > MAX_BODY_LINES) {
      problems.add(where + "body has " + lines + " lines; keep SKILL.md under " + MAX_BODY_LINES);
    }
    if (skill.body().isBlank()) {
      problems.add(where + "body must contain instructions");
    }
    // Every bundled file the instructions refer to must have been loaded.
    var refs = FILE_REFERENCE.matcher(skill.body());
    while (refs.find()) {
      String path = refs.group(1).replaceAll("[.]+$", "");
      if (!skill.files().containsKey(path)) {
        problems.add(where + "body refers to " + path
            + ", which is not a loaded file of this skill (missing, binary or too large)");
      }
    }
    return problems;
  }
}
