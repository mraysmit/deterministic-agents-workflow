package dev.mars.agent.config;

import java.util.List;

/**
 * Agent runtime configuration. What the agent <em>is</em> — its prompt,
 * model, tool allow-list, turn limit and preloaded skills — lives in the
 * agent definition file; this record holds where to find it and the
 * deployment settings around it.
 *
 * <h2>Example YAML</h2>
 * <pre>
 * agent:
 *   definition: "agents/trade-failure-triage.md"
 *   timeoutMs: 60000
 *   skillPaths: ["/etc/trade-agent/skills"]
 *   stopHooks: [ticket-required]
 *   preToolHooks: [ticket-matches-classification]
 * </pre>
 *
 * @param definition path to the agent definition (Markdown with YAML
 *                   frontmatter); a filesystem path if it exists, otherwise
 *                   a classpath resource
 * @param timeoutMs  total agent execution budget per case, in milliseconds
 * @param skillPaths extra directories of Agent Skills; they override bundled
 *                   skills (classpath {@code skills/}) with the same name
 * @param stopHooks  aliases of stop hooks, checked in order whenever the agent
 *                   asks to stop; resolved by the application (see
 *                   {@link dev.mars.agent.runner.StopHook})
 * @param preToolHooks aliases of pre-tool hooks, checked in order before each
 *                   tool call; resolved by the application (see
 *                   {@link dev.mars.agent.runner.PreToolHook})
 */
public record AgentConfig(
    String definition,
    long timeoutMs,
    List<String> skillPaths,
    List<String> stopHooks,
    List<String> preToolHooks
) {
  public AgentConfig {
    if (definition == null || definition.isBlank()) {
      throw new IllegalArgumentException("definition is required");
    }
    if (timeoutMs <= 0) throw new IllegalArgumentException("timeoutMs must be > 0");
    skillPaths = skillPaths == null ? List.of() : List.copyOf(skillPaths);
    stopHooks = stopHooks == null ? List.of() : List.copyOf(stopHooks);
    preToolHooks = preToolHooks == null ? List.of() : List.copyOf(preToolHooks);
  }
}
