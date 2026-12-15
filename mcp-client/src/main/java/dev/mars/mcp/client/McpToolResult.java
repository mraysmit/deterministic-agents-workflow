package dev.mars.mcp.client;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The result of {@code tools/call}.
 *
 * @param resultType        {@code complete}, or {@code input_required} when
 *                          the server needs input this client cannot give
 *                          (it advertises no client capabilities)
 * @param content           the content blocks
 * @param structuredContent the structured result, if the tool returned one
 * @param isError           true when the tool ran and reported an error
 * @param json              the result exactly as the server sent it
 */
public record McpToolResult(
    String resultType,
    JsonArray content,
    Object structuredContent,
    boolean isError,
    JsonObject json
) {
  public static final String COMPLETE = "complete";
  public static final String INPUT_REQUIRED = "input_required";

  static McpToolResult fromJson(JsonObject json) {
    // 2025-11-25 results carry no resultType: they are complete.
    String type = json.getString("resultType", COMPLETE);
    JsonArray content = json.getJsonArray("content", new JsonArray());
    return new McpToolResult(type, content, json.getValue("structuredContent"),
        json.getBoolean("isError", false), json.copy());
  }

  public boolean isComplete() {
    return COMPLETE.equals(resultType);
  }

  /** The text of all {@code text} content blocks, separated by newlines. */
  public String text() {
    List<String> parts = new ArrayList<>();
    for (Object block : content) {
      if (block instanceof JsonObject obj && "text".equals(obj.getString("type"))) {
        parts.add(obj.getString("text", ""));
      }
    }
    return String.join("\n", parts);
  }

  /**
   * The result as one JSON object: {@code structuredContent} when it is an
   * object, otherwise {@code {"text": ...}}, plus {@code isError: true} when
   * the tool failed.
   */
  public JsonObject asJsonObject() {
    JsonObject out = structuredContent instanceof JsonObject obj ? obj.copy()
        : new JsonObject().put("text", text());
    if (isError) out.put("isError", true);
    return out;
  }
}
