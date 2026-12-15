package dev.mars.agent.config;

import java.util.List;

/**
 * A2A (Agent2Agent) server configuration.
 *
 * <p>When {@code enabled} is {@code true}, the pipeline deploys an
 * {@code A2aServerVerticle} from the sibling {@code mcp-vertx} project.
 * Messages it receives are forwarded to the pipeline's inbound address, so
 * A2A callers get the same deterministic-first routing and field allow-list
 * as HTTP callers.
 *
 * <h2>Example YAML</h2>
 * <pre>
 * a2a:
 *   enabled: true
 *   host: "127.0.0.1"
 *   port: 3002
 *   basePath: "/a2a"
 *   authToken: "${A2A_AUTH_TOKEN}"
 *   agentName: "Trade failure triage"
 *   agentDescription: "Resolves known trade failures deterministically ..."
 *   agentVersion: "1.0.0"
 *   skills:
 *     - id: "trade-failure-triage"
 *       name: "Trade failure triage"
 *       description: "Accepts a trade failure as a JSON data part ..."
 *       tags: [trade, settlement]
 *       examples: ['{"tradeId":"T-100","reason":"Missing ISIN"}']
 * </pre>
 *
 * @param enabled          whether the A2A server should be started
 * @param host             bind address; defaults to {@code 127.0.0.1}. A
 *                         non-loopback host requires {@code authToken}
 * @param port             TCP port (0 for random in tests)
 * @param basePath         prefix for operational routes; defaults to
 *                         {@code /a2a}. The Agent Card is always served at
 *                         {@code /.well-known/agent-card.json}
 * @param authToken        bearer token for operational routes; empty means
 *                         none. {@code ${ENV_VAR}} is resolved by
 *                         {@link #resolvedAuthToken()}
 * @param agentName        Agent Card name
 * @param agentDescription Agent Card description
 * @param agentVersion     Agent Card version; defaults to {@code 1.0.0}
 * @param skills           skills advertised on the Agent Card (at least one
 *                         when enabled)
 */
public record A2aConfig(
    boolean enabled,
    String host,
    int port,
    String basePath,
    String authToken,
    String agentName,
    String agentDescription,
    String agentVersion,
    List<A2aSkillConfig> skills
) {
  public A2aConfig {
    if (port < 0) throw new IllegalArgumentException("port must be >= 0");
    if (host == null || host.isBlank()) host = "127.0.0.1";
    if (basePath == null) basePath = "/a2a";
    if (authToken == null) authToken = "";
    if (agentVersion == null || agentVersion.isBlank()) agentVersion = "1.0.0";
    skills = skills == null ? List.of() : List.copyOf(skills);
    if (enabled) {
      if (agentName == null || agentName.isBlank()) {
        throw new IllegalArgumentException("agentName is required when A2A is enabled");
      }
      if (agentDescription == null || agentDescription.isBlank()) {
        throw new IllegalArgumentException(
            "agentDescription is required when A2A is enabled");
      }
      if (skills.isEmpty()) {
        throw new IllegalArgumentException(
            "at least one skill is required when A2A is enabled");
      }
    }
  }

  /**
   * Returns the auth token with a whole-value {@code ${ENV_VAR}} reference
   * resolved from the environment. An unset or blank variable resolves to
   * the empty string, which means "no token": the A2A server then refuses
   * to bind to a non-loopback host.
   */
  public String resolvedAuthToken() {
    if (authToken.startsWith("${") && authToken.endsWith("}")) {
      String value = System.getenv(authToken.substring(2, authToken.length() - 1));
      return value == null ? "" : value.trim();
    }
    return authToken;
  }
}
