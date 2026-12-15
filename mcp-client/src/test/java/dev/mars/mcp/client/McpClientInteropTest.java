package dev.mars.mcp.client;

import dev.mars.mcp.McpServerVerticle;
import dev.mars.mcp.tool.Tool;
import dev.mars.mcp.tool.ToolContext;
import dev.mars.mcp.tool.ToolExecutionException;
import io.vertx.core.DeploymentOptions;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The client against the real mcp-vertx server, in both protocols.
 */
@ExtendWith(VertxExtension.class)
class McpClientInteropTest {

  private static final String TOKEN = "test-token";

  /** Echoes its arguments; its {@code region} argument is mirrored into a header. */
  private static final Tool ECHO = new Tool() {
    @Override public String name() { return "data.echo"; }
    @Override public String description() { return "Echoes its arguments"; }
    @Override public JsonObject schema() {
      return new JsonObject().put("type", "object")
          .put("properties", new JsonObject()
              .put("region", new JsonObject().put("type", "string").put("x-mcp-header", "Region"))
              .put("count", new JsonObject().put("type", "integer")))
          .put("required", new JsonArray().add("region"));
    }
    @Override public Future<JsonObject> invoke(JsonObject args, ToolContext context) {
      return Future.succeededFuture(new JsonObject().put("echo", args));
    }
  };

  private static final Tool BROKEN = new Tool() {
    @Override public String name() { return "data.broken"; }
    @Override public Future<JsonObject> invoke(JsonObject args, ToolContext context) {
      return Future.failedFuture(new ToolExecutionException("unavailable",
          "Upstream system is down", true, null));
    }
  };

  private String endpoint;

  @BeforeEach
  void startServer(Vertx vertx, VertxTestContext ctx) throws IOException {
    int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    endpoint = "http://127.0.0.1:" + port + "/mcp";
    JsonObject config = new JsonObject()
        .put("mcp.host", "127.0.0.1")
        .put("mcp.port", port)
        .put("mcp.authToken", TOKEN);
    vertx.deployVerticle(new McpServerVerticle(Map.of(ECHO.name(), ECHO, BROKEN.name(), BROKEN)),
            new DeploymentOptions().setConfig(config))
        .onComplete(ctx.succeedingThenComplete());
  }

  private McpClient client(Vertx vertx, McpProtocol protocol) {
    return McpClient.create(vertx, McpClientOptions.of(endpoint)
        .withBearerToken(TOKEN).withProtocol(protocol).withClientInfo("interop-test", "1.0"));
  }

  @Test
  void auto_negotiates_the_stateless_protocol_and_lists_tools(Vertx vertx, VertxTestContext ctx) {
    McpClient client = client(vertx, McpProtocol.AUTO);
    client.listTools().onComplete(ctx.succeeding(tools -> ctx.verify(() -> {
      assertEquals(McpProtocol.STATELESS, client.protocol());
      assertEquals("2026-07-28", client.protocolVersion());
      assertEquals(java.util.List.of("data.broken", "data.echo"),
          tools.stream().map(McpToolDefinition::name).sorted().toList());
      McpToolDefinition echo = tools.stream()
          .filter(t -> t.name().equals("data.echo")).findFirst().orElseThrow();
      assertEquals("Echoes its arguments", echo.description());
      assertEquals("Region", echo.inputSchema().getJsonObject("properties")
          .getJsonObject("region").getString("x-mcp-header"));
      ctx.completeNow();
    })));
  }

  @Test
  void stateless_call_mirrors_name_and_argument_headers(Vertx vertx, VertxTestContext ctx) {
    McpClient client = client(vertx, McpProtocol.STATELESS);
    // Non-ASCII forces the Base64 header form; the server checks it matches.
    JsonObject args = new JsonObject().put("region", "Zürich").put("count", 3);
    client.callTool("data.echo", args).onComplete(ctx.succeeding(result -> ctx.verify(() -> {
      assertTrue(result.isComplete());
      assertFalse(result.isError());
      assertEquals(args, ((JsonObject) result.structuredContent()).getJsonObject("echo"));
      assertEquals(args, result.asJsonObject().getJsonObject("echo"));
      ctx.completeNow();
    })));
  }

  @Test
  void session_protocol_initializes_and_calls(Vertx vertx, VertxTestContext ctx) {
    McpClient client = client(vertx, McpProtocol.SESSION);
    client.callTool("data.echo", new JsonObject().put("region", "EU"))
        .onComplete(ctx.succeeding(result -> ctx.verify(() -> {
          assertEquals(McpProtocol.SESSION, client.protocol());
          assertEquals("2025-11-25", client.protocolVersion());
          assertEquals("EU", result.asJsonObject().getJsonObject("echo").getString("region"));
          ctx.completeNow();
        })));
  }

  @Test
  void a_failing_tool_is_an_error_result_not_an_exception(Vertx vertx, VertxTestContext ctx) {
    client(vertx, McpProtocol.AUTO).callTool("data.broken", new JsonObject())
        .onComplete(ctx.succeeding(result -> ctx.verify(() -> {
          assertTrue(result.isError());
          assertEquals("Upstream system is down", result.text());
          assertTrue(result.asJsonObject().getBoolean("isError"));
          ctx.completeNow();
        })));
  }

  @Test
  void invalid_arguments_come_back_as_an_error_result_the_caller_can_correct(
      Vertx vertx, VertxTestContext ctx) {
    client(vertx, McpProtocol.STATELESS).callTool("data.echo", new JsonObject().put("count", 1))
        .onComplete(ctx.succeeding(result -> ctx.verify(() -> {
          assertTrue(result.isError());
          assertFalse(result.text().isBlank());
          ctx.completeNow();
        })));
  }

  @Test
  void server_refusals_are_exceptions_with_the_rpc_code(Vertx vertx, VertxTestContext ctx) {
    client(vertx, McpProtocol.STATELESS).callTool("data.unknown", new JsonObject())
        .onComplete(ctx.failing(err -> ctx.verify(() -> {
          McpClientException e = assertInstanceOf(McpClientException.class, err);
          assertEquals(McpClientException.INVALID_PARAMS, e.code());
          ctx.completeNow();
        })));
  }

  @Test
  void a_wrong_token_fails_without_falling_back(Vertx vertx, VertxTestContext ctx) {
    McpClient client = McpClient.create(vertx,
        McpClientOptions.of(endpoint).withBearerToken("wrong"));
    client.listTools().onComplete(ctx.failing(err -> ctx.verify(() -> {
      McpClientException e = assertInstanceOf(McpClientException.class, err);
      assertTrue(e.isAuthFailure());
      assertNull(client.protocol(), "no protocol was negotiated");
      ctx.completeNow();
    })));
  }

  @Test
  void the_token_is_never_printed(Vertx vertx) {
    assertFalse(client(vertx, McpProtocol.AUTO).options().toString().contains(TOKEN));
  }
}
