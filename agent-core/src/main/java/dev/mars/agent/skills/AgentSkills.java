package dev.mars.agent.skills;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The skills available to one agent: those preloaded into its system prompt
 * (the definition's {@code skills} field, as in Claude Code) and the rest of
 * the catalog, which the model may load on demand with the
 * {@value #ACTIVATE_TOOL} tool.
 */
public final class AgentSkills {

  /** Name of the built-in activation tool offered to the model. */
  public static final String ACTIVATE_TOOL = "activate_skill";

  /** Name of the built-in tool that reads a file bundled with a loaded skill. */
  public static final String READ_FILE_TOOL = "read_skill_file";

  private final SkillCatalog catalog;
  private final List<String> preloaded;

  private AgentSkills(SkillCatalog catalog, List<String> preloaded) {
    this.catalog = Objects.requireNonNull(catalog, "catalog");
    this.preloaded = List.copyOf(preloaded);
  }

  /** No skills at all. */
  public static AgentSkills none() {
    return new AgentSkills(SkillCatalog.empty(), List.of());
  }

  /**
   * @throws IllegalArgumentException if a preloaded name is not in the catalog
   */
  public static AgentSkills of(SkillCatalog catalog, List<String> preloaded) {
    List<String> missing = preloaded.stream().filter(n -> catalog.get(n).isEmpty()).toList();
    if (!missing.isEmpty()) {
      throw new IllegalArgumentException("Preloaded skills not found: " + missing
          + " (available: " + catalog.names() + ")");
    }
    return new AgentSkills(catalog, preloaded);
  }

  /** Skills whose instructions are always in the system prompt. */
  public List<Skill> preloaded() {
    return preloaded.stream().map(n -> catalog.get(n).orElseThrow()).toList();
  }

  /** Skills the model may activate: the catalog minus preloaded ones. */
  public List<Skill> activatable() {
    return catalog.all().stream().filter(s -> !preloaded.contains(s.name())).toList();
  }

  /**
   * Skills whose instructions are in context: the preloaded ones, then the
   * given activated ones, in activation order, without duplicates.
   */
  public List<Skill> loaded(java.util.Collection<String> activated) {
    java.util.LinkedHashMap<String, Skill> loaded = new java.util.LinkedHashMap<>();
    preloaded().forEach(s -> loaded.put(s.name(), s));
    for (String name : activated) {
      catalog.get(name).ifPresent(s -> loaded.putIfAbsent(s.name(), s));
    }
    return List.copyOf(loaded.values());
  }

  public boolean isPreloaded(String name) {
    return preloaded.contains(name);
  }

  public Optional<Skill> get(String name) {
    return catalog.get(name);
  }
}
