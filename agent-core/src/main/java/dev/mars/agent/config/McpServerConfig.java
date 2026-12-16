package dev.mars.agent.config;

import java.net.URI;
import java.util.List;
import java.util.Set;

/**
 * A remote MCP server whose tools the agent may call.
 *
 * <p>This is the client side of MCP: at startup the pipeline lists the
 * server's tools and adds them to the agent's tools beside the local ones.
 * It is unrelated to {@link McpConfig}, which serves the agent's own tools
 * to outside MCP clients.
 *
 * <h2>Example YAML</h2>
 * <pre>
 * mcpServers:
 *   - name: "reference-data"
 *     endpoint: "http://127.0.0.1:3101/mcp"
 *     authToken: "${REFDATA_MCP_TOKEN}"
 *     protocol: "auto"
 *     timeoutMs: 30000
 *     tools: [refdata.lei, refdata.isin]
 * </pre>
 *
 * <p>A remote tool is offered to the model only if the agent definition
 * allows it (its {@code tools} list, when it has one, must name it).
 *
 * @param name      label for logs and error messages; unique across servers
 * @param endpoint  the server's Streamable HTTP endpoint ({@code http} or
 *                  {@code https})
 * @param authToken bearer token; empty means none. {@code ${ENV_VAR}} is
 *                  resolved by {@link #resolvedAuthToken()}
 * @param protocol  {@code auto} (default: try 2026-07-28, fall back to
 *                  2025-11-25), {@code stateless} (2026-07-28 only) or
 *                  {@code session} (2025-11-25 only)
 * @param timeoutMs how long to wait for each response; 0 or absent means
 *                  the client's default
 * @param tools     tools to take from this server; empty means all. Each
 *                  must exist on the server, or startup fails
 */
public record McpServerConfig(
    String name,
    String endpoint,
    String authToken,
    String protocol,
    long timeoutMs,
    List<String> tools
) {
  /** The accepted {@code protocol} values. */
  public static final Set<String> PROTOCOLS = Set.of("auto", "stateless", "session");

  public McpServerConfig {
    if (name == null || name.isBlank()) {
      throw new IllegalArgumentException("mcpServers: name is required");
    }
    if (endpoint == null || endpoint.isBlank()) {
      throw new IllegalArgumentException("mcpServers[" + name + "]: endpoint is required");
    }
    String scheme;
    try {
      scheme = URI.create(endpoint).getScheme();
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "mcpServers[" + name + "]: endpoint is not a URL: " + endpoint, e);
    }
    if (!"http".equals(scheme) && !"https".equals(scheme)) {
      throw new IllegalArgumentException(
          "mcpServers[" + name + "]: endpoint must be an http or https URL: " + endpoint);
    }
    if (authToken == null) authToken = "";
    protocol = protocol == null || protocol.isBlank() ? "auto" : protocol.trim().toLowerCase();
    if (!PROTOCOLS.contains(protocol)) {
      throw new IllegalArgumentException("mcpServers[" + name + "]: protocol must be one of "
          + PROTOCOLS + ", was: " + protocol);
    }
    if (timeoutMs < 0) {
      throw new IllegalArgumentException("mcpServers[" + name + "]: timeoutMs must be >= 0");
    }
    tools = tools == null ? List.of() : List.copyOf(tools);
  }

  /**
   * Returns the auth token with a whole-value {@code ${ENV_VAR}} reference
   * resolved from the environment. An unset or blank variable resolves to
   * the empty string, which means no token is sent.
   */
  public String resolvedAuthToken() {
    if (authToken.startsWith("${") && authToken.endsWith("}")) {
      String value = System.getenv(authToken.substring(2, authToken.length() - 1));
      return value == null ? "" : value.trim();
    }
    return authToken;
  }

  @Override
  public String toString() {
    // Never print the token.
    return "McpServerConfig[name=" + name + ", endpoint=" + endpoint
        + ", authToken=" + (authToken.isEmpty() ? "none" : "***")
        + ", protocol=" + protocol + ", timeoutMs=" + timeoutMs + ", tools=" + tools + "]";
  }
}
