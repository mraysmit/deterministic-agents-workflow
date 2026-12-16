package dev.mars.agent.llm;

import dev.mars.agent.definition.AgentDefinition;
import dev.mars.agent.skills.AgentSkills;
import dev.mars.agent.skills.Skill;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Builds the model's context from an {@link AgentDefinition} and its
 * {@link AgentSkills}. Contains no domain wording: everything
 * domain-specific comes from the definition's body and the skills.
 *
 * <p>System prompt, in order:
 * <ol>
 *   <li>the definition body;</li>
 *   <li>preloaded skills, then skills activated in this case, each as a
 *       {@code <skill_content>} block (never trimmed);</li>
 *   <li>the {@code <available_skills>} catalog of skills that can still be
 *       activated, with the activation instruction from the Agent Skills
 *       client guide (omitted entirely when there are none);</li>
 *   <li>the loop contract: reply with text, not a tool call, to finish.</li>
 * </ol>
 */
public final class AgentPrompt {

  /** State key holding the names of skills activated in the current case. */
  public static final String ACTIVE_SKILLS = "activeSkills";

  /**
   * Trail-entry key holding a stop hook's reason when it kept the agent from
   * stopping on that turn (see {@link dev.mars.agent.runner.StopHook}).
   */
  public static final String STOP_BLOCKED = "stopBlocked";

  private final AgentDefinition definition;
  private final AgentSkills skills;

  public AgentPrompt(AgentDefinition definition, AgentSkills skills) {
    this.definition = Objects.requireNonNull(definition, "definition");
    this.skills = Objects.requireNonNull(skills, "skills");
  }

  public AgentDefinition definition() {
    return definition;
  }

  public AgentSkills skills() {
    return skills;
  }

  /** Skills the model can still activate in this case. */
  public List<Skill> activatable(JsonObject state) {
    List<String> active = activeSkillNames(state);
    return skills.activatable().stream().filter(s -> !active.contains(s.name())).toList();
  }

  /** Skills whose instructions are in context in this case. */
  public List<Skill> loadedSkills(JsonObject state) {
    return skills.loaded(activeSkillNames(state));
  }

  /** Loaded skills that bundle files the model can read. */
  public List<Skill> readableSkills(JsonObject state) {
    return loadedSkills(state).stream().filter(s -> !s.files().isEmpty()).toList();
  }

  public String systemPrompt(JsonObject state) {
    StringBuilder sb = new StringBuilder(definition.systemPrompt().strip()).append("\n");

    for (Skill skill : loadedSkills(state)) {
      sb.append("\n").append(skill.contentBlock()).append("\n");
    }

    List<Skill> available = activatable(state);
    if (!available.isEmpty()) {
      sb.append("""

          The following skills provide specialized instructions for specific tasks.
          When a task matches a skill's description, call the %s tool
          with the skill's name to load its full instructions.

          <available_skills>
          """.formatted(AgentSkills.ACTIVATE_TOOL));
      for (Skill skill : available) {
        sb.append("  <skill>\n")
            .append("    <name>").append(skill.name()).append("</name>\n")
            .append("    <description>").append(skill.description()).append("</description>\n")
            .append("  </skill>\n");
      }
      sb.append("</available_skills>\n");
    }

    sb.append("""

        Call one tool at a time. When the event has been fully handled, reply with a \
        short summary of what was done instead of calling a tool; that ends the case.
        """);
    return sb.toString();
  }

  public String userMessage(JsonObject event, JsonObject state) {
    StringBuilder sb = new StringBuilder();
    sb.append("An event has been received. Decide the next action.\n\n");
    sb.append("## Event\n```json\n").append(event.encodePrettily()).append("\n```\n");

    JsonArray trail = state.getJsonArray("trail", new JsonArray());
    if (!trail.isEmpty()) {
      sb.append("\n## Actions so far\n");
      for (int i = 0; i < trail.size(); i++) {
        JsonObject entry = trail.getJsonObject(i);
        JsonObject command = entry.getJsonObject("command", new JsonObject());
        sb.append("\n### Turn ").append(i + 1).append("\n");
        if ("ACTIVATE_SKILL".equals(command.getString("intent"))) {
          sb.append("- Activated skill: `").append(command.getString("skill", "?")).append("`\n");
        } else if ("READ_SKILL_FILE".equals(command.getString("intent"))) {
          sb.append("- Read file `").append(command.getString("path", "?"))
              .append("` of skill `").append(command.getString("skill", "?")).append("`\n");
          JsonObject read = entry.getJsonObject("toolResult", new JsonObject());
          if (read.containsKey("content")) {
            sb.append("- Content:\n<file path=\"").append(command.getString("path", "?"))
                .append("\">\n").append(read.getString("content")).append("\n</file>\n");
            continue;
          }
        } else if ("FINISH".equals(command.getString("intent"))) {
          sb.append("- Replied to finish the case:\n")
              .append(command.getString("message", "")).append("\n");
        } else {
          sb.append("- Tool: `").append(command.getString("tool", "?")).append("`\n");
          sb.append("- Args: ").append(command.getJsonObject("args", new JsonObject()).encode())
              .append("\n");
        }
        JsonObject result = entry.getJsonObject("toolResult");
        if (result != null) {
          sb.append("- Result:\n```json\n").append(result.encodePrettily()).append("\n```\n");
        }
        String blocked = entry.getString(STOP_BLOCKED);
        if (blocked != null) {
          sb.append("- Not finished. The case is not done yet: ").append(blocked).append("\n");
        }
      }
    }

    int turn = state.getInteger("step", 0) + 1;
    sb.append("\nThis is turn ").append(turn);
    Integer maxTurns = state.getInteger("maxTurns");
    if (maxTurns != null) sb.append(" of at most ").append(maxTurns);
    sb.append(".");
    return sb.toString();
  }

  static List<String> activeSkillNames(JsonObject state) {
    JsonArray active = state.getJsonArray(ACTIVE_SKILLS);
    if (active == null) return List.of();
    List<String> names = new ArrayList<>();
    active.forEach(v -> names.add(String.valueOf(v)));
    return names;
  }
}
