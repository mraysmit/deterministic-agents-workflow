package dev.mars.mcp.client;

import io.vertx.core.json.JsonObject;

import java.util.Objects;

/**
 * One tool as advertised by {@code tools/list}.
 *
 * @param name         the tool name used in {@code tools/call}
 * @param title        human-readable title, if any
 * @param description  what the tool does
 * @param inputSchema  JSON Schema of the arguments
 * @param outputSchema JSON Schema of {@code structuredContent}, if any
 * @param annotations  behaviour hints (read-only, destructive, ...), if any
 * @param json         the definition exactly as the server sent it
 */
public record McpToolDefinition(
    String name,
    String title,
    String description,
    JsonObject inputSchema,
    JsonObject outputSchema,
    JsonObject annotations,
    JsonObject json
) {
  public McpToolDefinition {
    Objects.requireNonNull(name, "name");
    description = description == null ? "" : description;
    inputSchema = inputSchema == null ? new JsonObject().put("type", "object") : inputSchema;
  }

  static McpToolDefinition fromJson(JsonObject json) {
    Object name = json.getValue("name");
    if (!(name instanceof String value) || value.isBlank()) {
      throw new McpClientException(McpClientException.NO_RPC_CODE,
          "tools/list returned a tool without a name: " + json.encode(), null, 200);
    }
    return new McpToolDefinition(value, json.getString("title"), json.getString("description"),
        json.getJsonObject("inputSchema"), json.getJsonObject("outputSchema"),
        json.getJsonObject("annotations"), json.copy());
  }
}
