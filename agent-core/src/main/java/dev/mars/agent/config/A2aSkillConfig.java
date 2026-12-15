package dev.mars.agent.config;

import java.util.List;

/**
 * One skill advertised on the A2A Agent Card.
 *
 * @param id          stable skill identifier
 * @param name        human-readable name
 * @param description what the skill does and what input it expects
 * @param tags        discovery keywords (may be empty)
 * @param examples    example inputs (may be empty)
 */
public record A2aSkillConfig(
    String id,
    String name,
    String description,
    List<String> tags,
    List<String> examples
) {
  public A2aSkillConfig {
    if (id == null || id.isBlank()) throw new IllegalArgumentException("skill id is required");
    if (name == null || name.isBlank()) throw new IllegalArgumentException("skill name is required");
    if (description == null || description.isBlank()) {
      throw new IllegalArgumentException("skill description is required");
    }
    tags = tags == null ? List.of() : List.copyOf(tags);
    examples = examples == null ? List.of() : List.copyOf(examples);
  }
}
