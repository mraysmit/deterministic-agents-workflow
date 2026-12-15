package dev.mars.agent.skills;

import dev.mars.agent.definition.MarkdownDocument;

import java.util.Collections;
import java.util.Objects;
import java.util.TreeMap;

/**
 * One Agent Skill (<a href="https://agentskills.io/specification">agentskills.io</a>):
 * a folder whose {@code SKILL.md} carries {@code name} and {@code description}
 * frontmatter and Markdown instructions, optionally with bundled files
 * ({@code references/}, {@code assets/}, {@code scripts/}).
 *
 * @param name        the skill name (lowercase letters, digits and hyphens)
 * @param description what the skill does and when to use it
 * @param body        the instructions, frontmatter stripped
 * @param location    where {@code SKILL.md} was loaded from
 * @param directory   the name of the folder that contains {@code SKILL.md}
 * @param document    the parsed file, for validation
 * @param files       the skill's other text files, keyed by their path
 *                    relative to the skill folder ({@code /}-separated),
 *                    read when the skill was loaded
 */
public record Skill(
    String name,
    String description,
    String body,
    String location,
    String directory,
    MarkdownDocument document,
    java.util.Map<String, String> files
) {
  public Skill {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(description, "description");
    body = body == null ? "" : body;
    files = files == null ? java.util.Map.of()
        : Collections.unmodifiableMap(new TreeMap<>(files));
  }

  /** A skill without bundled files. */
  public Skill(String name, String description, String body, String location,
               String directory, MarkdownDocument document) {
    this(name, description, body, location, directory, document, java.util.Map.of());
  }

  /** This skill with the given bundled files. */
  public Skill withFiles(java.util.Map<String, String> files) {
    return new Skill(name, description, body, location, directory, document, files);
  }

  /**
   * The skill wrapped for the model's context, in the format the Agent
   * Skills client guide recommends, listing its bundled files so the model
   * knows what it can read with {@value AgentSkills#READ_FILE_TOOL}.
   */
  public String contentBlock() {
    StringBuilder sb = new StringBuilder("<skill_content name=\"").append(name).append("\">\n")
        .append(body).append("\n");
    if (!files.isEmpty()) {
      sb.append("\nRelative paths in this skill are relative to the skill directory. ")
          .append("Read these files with the ").append(AgentSkills.READ_FILE_TOOL)
          .append(" tool when the instructions call for them:\n<skill_resources>\n");
      files.keySet().forEach(path -> sb.append("  <file>").append(path).append("</file>\n"));
      sb.append("</skill_resources>\n");
    }
    return sb.append("</skill_content>").toString();
  }
}
