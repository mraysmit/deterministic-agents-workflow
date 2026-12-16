package dev.mars.agent.tool;

import dev.mars.agent.runner.AgentContext;
import dev.mars.mcp.client.McpClient;
import dev.mars.mcp.client.McpToolDefinition;
import dev.mars.mcp.client.McpToolResult;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;

import java.util.Objects;
import java.util.logging.Logger;

/**
 * An agent tool that runs on a remote MCP server.
 *
 * <p>Its name, description and input schema are the server's, unchanged.
 * Each invocation is a {@code tools/call} through the server's
 * {@link McpClient}.
 *
 * <p>Every failure comes back as an error result the model can read and
 * recover from, as with the runner's own refusals: a tool that reports
 * {@code isError}, a call that asks for input this agent cannot give
 * ({@code input_required}), and a server that cannot be reached or refuses
 * the request. The future fails only on a bug.
 */
public final class RemoteMcpTool implements AgentTool {

  private static final Logger LOG = Logger.getLogger(RemoteMcpTool.class.getName());

  private final String serverName;
  private final McpClient client;
  private final McpToolDefinition definition;

  public RemoteMcpTool(String serverName, McpClient client, McpToolDefinition definition) {
    this.serverName = Objects.requireNonNull(serverName, "serverName");
    this.client = Objects.requireNonNull(client, "client");
    this.definition = Objects.requireNonNull(definition, "definition");
  }

  /** The configured name of the server this tool runs on. */
  public String serverName() {
    return serverName;
  }

  @Override
  public String name() {
    return definition.name();
  }

  @Override
  public String description() {
    return definition.description();
  }

  @Override
  public JsonObject schema() {
    return definition.inputSchema().copy();
  }

  @Override
  public Future<JsonObject> invoke(JsonObject arguments, AgentContext context) {
    LOG.fine("Remote MCP call: tool=" + name() + " server=" + serverName
        + " case=" + context.caseId());
    return client.callTool(name(), arguments)
        .map(this::toAgentResult)
        .recover(err -> {
          LOG.warning("Remote MCP call failed: tool=" + name() + " server=" + serverName
              + " case=" + context.caseId() + ": " + err.getMessage());
          return Future.succeededFuture(error("MCP server '" + serverName + "' call failed: "
              + err.getMessage()));
        });
  }

  private JsonObject toAgentResult(McpToolResult result) {
    if (!result.isComplete()) {
      return error("Tool " + name() + " on MCP server '" + serverName + "' asked for input ("
          + result.resultType() + "), which this agent cannot provide");
    }
    JsonObject out = result.asJsonObject();
    if (result.isError() && !out.containsKey("error")) {
      String text = result.text();
      out.put("error", text.isBlank() ? "Tool " + name() + " reported an error" : text);
    }
    return out;
  }

  private static JsonObject error(String message) {
    return new JsonObject().put("isError", true).put("error", message);
  }
}
