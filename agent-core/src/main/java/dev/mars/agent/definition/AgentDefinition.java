package dev.mars.agent.definition;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

/**
 * A declarative agent definition, following the file convention Anthropic
 * uses for Claude Code subagents, the Agent SDK's {@code AgentDefinition} and
 * Managed Agents ({@code ant apply}): Markdown with YAML frontmatter, where
 * the body is the system prompt.
 *
 * <pre>
 * ---
 * name: trade-failure-triage
 * description: Investigates trade failures that no deterministic handler recognises.
 * tools: [data.lookup, case.classify]
 * model: gpt-4o
 * maxTurns: 10
 * skills: [failure-classification]
 * ---
 * You are ...
 * </pre>
 *
 * <p>Supported fields keep Anthropic's names and value formats:
 * <ul>
 *   <li>{@code name}, {@code description} — required.</li>
 *   <li>{@code tools} — allow-list; a YAML list or a comma-separated string.
 *       Omitted means every configured tool.</li>
 *   <li>{@code disallowedTools} — removed from the allowed set.</li>
 *   <li>{@code model} — model identifier; omitted means the LLM client's
 *       configured default.</li>
 *   <li>{@code maxTurns} — maximum model turns per case.</li>
 *   <li>{@code skills} — Agent Skills preloaded into the system prompt.</li>
 * </ul>
 * Other Claude Code fields ({@code color}, {@code permissionMode}, ...) are
 * accepted and ignored, so the same file stays valid in Anthropic tooling.
 *
 * @param name            unique identifier (no {@code ':'}, at most 256 chars)
 * @param description     what the agent does and when to use it
 * @param tools           allowed tool names, or {@code null} for all
 * @param disallowedTools tool names to remove from the allowed set
 * @param model           model identifier, or {@code null}
 * @param maxTurns        maximum model turns per case, or {@code null}
 * @param skills          names of skills to preload
 * @param systemPrompt    the Markdown body
 * @param source          where the definition was loaded from (diagnostics)
 */
public record AgentDefinition(
    String name,
    String description,
    List<String> tools,
    List<String> disallowedTools,
    String model,
    Integer maxTurns,
    List<String> skills,
    String systemPrompt,
    String source
) {

  private static final Logger LOG = Logger.getLogger(AgentDefinition.class.getName());

  /** Fields this runtime uses. */
  static final Set<String> SUPPORTED_FIELDS = Set.of(
      "name", "description", "tools", "disallowedTools", "model", "maxTurns", "skills");

  public AgentDefinition {
    if (name == null || name.isBlank()) throw new IllegalArgumentException("name is required");
    if (name.length() > 256) throw new IllegalArgumentException("name must be at most 256 characters");
    if (name.contains(":")) throw new IllegalArgumentException("name must not contain ':'");
    if (description == null || description.isBlank()) {
      throw new IllegalArgumentException("description is required");
    }
    if (systemPrompt == null || systemPrompt.isBlank()) {
      throw new IllegalArgumentException("the Markdown body (system prompt) must not be empty");
    }
    if (maxTurns != null && maxTurns <= 0) throw new IllegalArgumentException("maxTurns must be > 0");
    tools = tools == null ? null : List.copyOf(tools);
    disallowedTools = disallowedTools == null ? List.of() : List.copyOf(disallowedTools);
    skills = skills == null ? List.of() : List.copyOf(skills);
  }

  /** Parses a definition from Markdown text. */
  public static AgentDefinition parse(String text, String source) {
    MarkdownDocument doc;
    try {
      doc = MarkdownDocument.parse(text);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("Agent definition " + source + ": " + e.getMessage(), e);
    }
    doc.frontmatter().keySet().stream()
        .filter(key -> !SUPPORTED_FIELDS.contains(key))
        .forEach(key -> LOG.fine("Agent definition " + source + ": ignoring field '" + key + "'"));
    try {
      return new AgentDefinition(
          doc.string("name"),
          doc.string("description"),
          nameList(doc.frontmatter().get("tools"), "tools"),
          nameList(doc.frontmatter().get("disallowedTools"), "disallowedTools"),
          doc.string("model"),
          integer(doc.frontmatter().get("maxTurns")),
          nameList(doc.frontmatter().get("skills"), "skills"),
          doc.body(),
          source);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("Agent definition " + source + ": " + e.getMessage(), e);
    }
  }

  /**
   * Loads a definition from a filesystem path if it exists, otherwise from
   * the classpath.
   *
   * @throws IllegalStateException if it cannot be found or read
   */
  public static AgentDefinition load(String location) {
    Path path = Path.of(location);
    try {
      if (Files.isRegularFile(path)) {
        return parse(Files.readString(path, StandardCharsets.UTF_8), path.toAbsolutePath().toString());
      }
      try (InputStream in = Thread.currentThread().getContextClassLoader()
          .getResourceAsStream(location)) {
        if (in == null) {
          throw new IllegalStateException("Agent definition not found on filesystem or classpath: "
              + location);
        }
        return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8), "classpath:" + location);
      }
    } catch (IOException e) {
      throw new IllegalStateException("Failed to read agent definition " + location, e);
    }
  }

  /**
   * Returns the tool names this agent may call, given every configured tool:
   * {@code tools} (or all, when omitted) minus {@code disallowedTools}.
   *
   * @throws IllegalArgumentException if {@code tools} names a tool that is
   *         not configured
   */
  public List<String> allowedTools(Set<String> configured) {
    if (tools != null) {
      List<String> unknown = tools.stream().filter(t -> !configured.contains(t)).toList();
      if (!unknown.isEmpty()) {
        throw new IllegalArgumentException("Agent '" + name + "' lists tools that are not configured: "
            + unknown + " (configured: " + configured + ")");
      }
    }
    List<String> base = tools != null ? tools : configured.stream().sorted().toList();
    return base.stream().filter(t -> !disallowedTools.contains(t)).toList();
  }

  private static List<String> nameList(Object value, String field) {
    if (value == null) return null;
    List<String> names = new ArrayList<>();
    if (value instanceof List<?> list) {
      for (Object item : list) names.add(String.valueOf(item).strip());
    } else if (value instanceof String s) {
      Arrays.stream(s.split(",")).map(String::strip).forEach(names::add);
    } else {
      throw new IllegalArgumentException(field + " must be a list or a comma-separated string");
    }
    return names.stream().filter(n -> !n.isEmpty()).distinct().toList();
  }

  private static Integer integer(Object value) {
    if (value == null) return null;
    if (value instanceof Number n) return n.intValue();
    try {
      return Integer.parseInt(String.valueOf(value).strip());
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("maxTurns must be an integer");
    }
  }
}
