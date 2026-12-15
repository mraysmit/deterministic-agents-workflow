package dev.mars.mcp.client;

import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Wire behaviour mcp-vertx does not exercise: event-stream responses,
 * pagination, and falling back to a 2025-11-25 server that issues a session.
 * A scripted server records each request.
 */
@ExtendWith(VertxExtension.class)
class McpClientWireTest {

  record Seen(JsonObject body, io.vertx.core.MultiMap headers) {}

  private static Future<String> server(Vertx vertx, List<Seen> seen, Consumer<RoutingContext> h) {
    Router router = Router.router(vertx);
    router.route().handler(BodyHandler.create());
    router.post("/mcp").handler(rc -> {
      seen.add(new Seen(rc.body().asJsonObject(), rc.request().headers()));
      h.accept(rc);
    });
    return vertx.createHttpServer().requestHandler(router).listen(0)
        .map(s -> "http://127.0.0.1:" + s.actualPort() + "/mcp");
  }

  private static void json(RoutingContext rc, int status, JsonObject body) {
    rc.response().setStatusCode(status).putHeader("Content-Type", "application/json")
        .end(body.encode());
  }

  private static JsonObject result(RoutingContext rc, JsonObject result) {
    return new JsonObject().put("jsonrpc", "2.0").put("id", rc.body().asJsonObject().getValue("id"))
        .put("result", result);
  }

  private static JsonObject tool(String name) {
    return new JsonObject().put("name", name).put("inputSchema", new JsonObject().put("type", "object"));
  }

  @Test
  void event_stream_responses_and_pagination(Vertx vertx, VertxTestContext ctx) {
    List<Seen> seen = new ArrayList<>();
    server(vertx, seen, rc -> {
      JsonObject req = rc.body().asJsonObject();
      String method = req.getString("method");
      if (method.equals("server/discover")) {
        json(rc, 200, result(rc, new JsonObject().put("supportedVersions",
            new JsonArray().add("2026-07-28"))));
        return;
      }
      String cursor = req.getJsonObject("params").getString("cursor");
      JsonObject page = cursor == null
          ? new JsonObject().put("tools", new JsonArray().add(tool("a"))).put("nextCursor", "p2")
          : new JsonObject().put("tools", new JsonArray().add(tool("b")));
      // A progress notification first, then the response, as an SSE stream.
      String sse = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\n"
          + "event: message\ndata: " + result(rc, page).encode() + "\n\n";
      rc.response().putHeader("Content-Type", "text/event-stream").end(sse);
    }).compose(url -> McpClient.create(vertx, McpClientOptions.of(url)).listTools())
      .onComplete(ctx.succeeding(tools -> ctx.verify(() -> {
        assertEquals(List.of("a", "b"), tools.stream().map(McpToolDefinition::name).toList());
        Seen first = seen.get(1);
        assertEquals("tools/list", first.headers().get("Mcp-Method"));
        assertEquals("2026-07-28", first.headers().get("MCP-Protocol-Version"));
        assertTrue(first.headers().get("Accept").contains("text/event-stream"));
        JsonObject meta = first.body().getJsonObject("params").getJsonObject("_meta");
        assertEquals("2026-07-28", meta.getString(McpClient.META_PROTOCOL_VERSION));
        assertEquals(new JsonObject(), meta.getJsonObject(McpClient.META_CLIENT_CAPABILITIES));
        assertEquals("p2", seen.get(2).body().getJsonObject("params").getString("cursor"));
        ctx.completeNow();
      })));
  }

  @Test
  void auto_falls_back_to_an_initialize_handshake_and_keeps_the_session(Vertx vertx,
                                                                        VertxTestContext ctx) {
    List<Seen> seen = new ArrayList<>();
    server(vertx, seen, rc -> {
      String method = rc.body().asJsonObject().getString("method");
      switch (method) {
        case "server/discover" -> json(rc, 404, new JsonObject().put("jsonrpc", "2.0")
            .put("id", rc.body().asJsonObject().getValue("id"))
            .put("error", new JsonObject().put("code", -32601).put("message", "Method not found")));
        case "initialize" -> {
          rc.response().putHeader("Mcp-Session-Id", "sess-42");
          json(rc, 200, result(rc, new JsonObject().put("protocolVersion", "2025-06-18")
              .put("capabilities", new JsonObject()).put("serverInfo",
                  new JsonObject().put("name", "legacy").put("version", "1"))));
        }
        case "notifications/initialized" -> rc.response().setStatusCode(202).end();
        default -> json(rc, 200, result(rc, new JsonObject()
            .put("content", new JsonArray().add(new JsonObject().put("type", "text")
                .put("text", "hello")))));
      }
    }).compose(url -> {
      McpClient client = McpClient.create(vertx, McpClientOptions.of(url));
      return client.callTool("greet", new JsonObject()).map(r -> Map.entry(client, r));
    }).onComplete(ctx.succeeding(entry -> ctx.verify(() -> {
      McpClient client = entry.getKey();
      assertEquals(McpProtocol.SESSION, client.protocol());
      assertEquals("2025-06-18", client.protocolVersion(), "uses the version the server chose");
      assertEquals("hello", entry.getValue().text());
      assertTrue(entry.getValue().isComplete(), "no resultType means complete");

      // The schema is learned once, before the first call, for header mirroring.
      assertEquals(List.of("server/discover", "initialize", "notifications/initialized",
          "tools/list", "tools/call"), seen.stream().map(s -> s.body().getString("method")).toList());
      Seen notification = seen.get(2);
      assertFalse(notification.body().containsKey("id"));
      Seen call = seen.get(4);
      assertEquals("sess-42", call.headers().get("Mcp-Session-Id"));
      assertEquals("2025-06-18", call.headers().get("MCP-Protocol-Version"));
      assertNull(call.headers().get("Mcp-Method"), "no 2026 headers in the 2025 protocol");
      assertFalse(call.body().getJsonObject("params").containsKey("_meta"));
      ctx.completeNow();
    })));
  }

  @Test
  void oversized_responses_are_rejected(Vertx vertx, VertxTestContext ctx) {
    server(vertx, new ArrayList<>(), rc -> json(rc, 200, result(rc,
            new JsonObject().put("padding", "x".repeat(2000)))))
        .compose(url -> McpClient.create(vertx, McpClientOptions.of(url)
            .withProtocol(McpProtocol.STATELESS).withMaxResponseBytes(1000)).connect())
        .onComplete(ctx.failing(err -> ctx.verify(() -> {
          assertTrue(err.getMessage().contains("exceeds"), err.getMessage());
          ctx.completeNow();
        })));
  }

  @Test
  void unreachable_server_is_a_client_exception(Vertx vertx, VertxTestContext ctx) {
    McpClient.create(vertx, McpClientOptions.of("http://127.0.0.1:1/mcp")
            .withRequestTimeoutMs(2000)).connect()
        .onComplete(ctx.failing(err -> ctx.verify(() -> {
          assertInstanceOf(McpClientException.class, err);
          ctx.completeNow();
        })));
  }

  @Test
  void header_values_are_plain_or_base64() {
    assertEquals("EU-West 1", McpClient.headerValue("EU-West 1"));
    String encoded = McpClient.headerValue("Zürich");
    assertTrue(encoded.startsWith("=?base64?") && encoded.endsWith("?="));
    assertEquals("Zürich", new String(Base64.getDecoder().decode(
        encoded.substring(9, encoded.length() - 2)), StandardCharsets.UTF_8));
    assertTrue(McpClient.headerValue(" padded").startsWith("=?base64?"));
    assertTrue(McpClient.headerValue("=?base64?abc?=").startsWith("=?base64?"),
        "a value that looks encoded is encoded");
  }

  @Test
  void mirrored_headers_follow_nested_properties_and_skip_absent_values() {
    JsonObject schema = new JsonObject().put("type", "object").put("properties", new JsonObject()
        .put("enabled", new JsonObject().put("type", "boolean").put("x-mcp-header", "Enabled"))
        .put("count", new JsonObject().put("type", "integer").put("x-mcp-header", "Count"))
        .put("scope", new JsonObject().put("type", "object").put("properties", new JsonObject()
            .put("region", new JsonObject().put("type", "string").put("x-mcp-header", "Region"))))
        .put("missing", new JsonObject().put("type", "string").put("x-mcp-header", "Missing")));
    JsonObject args = new JsonObject().put("enabled", true).put("count", 3.0)
        .put("scope", new JsonObject().put("region", "EU"));
    assertEquals(Map.of("Mcp-Param-Enabled", "true", "Mcp-Param-Count", "3",
        "Mcp-Param-Region", "EU"), McpClient.mirroredHeaders(schema, args));
  }

  @Test
  void options_are_validated() {
    assertThrows(IllegalArgumentException.class, () -> McpClientOptions.of("ftp://x/mcp"));
    assertThrows(IllegalArgumentException.class,
        () -> McpClientOptions.of("http://x/mcp").withRequestTimeoutMs(0));
    assertEquals(McpProtocol.AUTO, McpClientOptions.of("http://x/mcp").protocol());
  }
}
