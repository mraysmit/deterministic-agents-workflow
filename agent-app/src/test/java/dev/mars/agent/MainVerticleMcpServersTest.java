package dev.mars.agent;

import dev.mars.agent.config.McpServerConfig;
import dev.mars.agent.config.PipelineConfig;
import dev.mars.agent.config.PipelineConfigLoader;
import dev.mars.agent.memory.InMemoryMemoryStore;
import dev.mars.agent.tool.LookupTool;
import dev.mars.mcp.McpServerVerticle;
import dev.mars.mcp.tool.Tool;
import dev.mars.mcp.tool.ToolContext;
import io.vertx.core.DeploymentOptions;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.WebClient;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Startup of the full pipeline with {@code mcpServers} configured: remote
 * tools are listed before the agent starts, and any problem fails startup.
 */
@ExtendWith(VertxExtension.class)
class MainVerticleMcpServersTest {

  private static final String TOKEN = "ui-test-token";

  private static final Tool REMOTE = new Tool() {
    @Override public String name() { return "refdata.lei"; }
    @Override public Future<JsonObject> invoke(JsonObject args, ToolContext context) {
      return Future.succeededFuture(new JsonObject().put("lei", "X"));
    }
  };

  /** A remote tool with the name of the local {@link LookupTool}. */
  private static final Tool CLASHING = new Tool() {
    @Override public String name() { return "data.lookup"; }
  };

  private static DeploymentOptions ports() {
    return new DeploymentOptions().setConfig(new JsonObject()
        .put("http.port", 0).put("mcp.port", 0).put("ui.port", 0).put("workflow.port", 0)
        .put("a2a.port", 0));
  }

  private static PipelineConfig withServers(McpServerConfig... servers) {
    PipelineConfig c = PipelineConfigLoader.load("smoke-test-pipeline.yaml");
    return new PipelineConfig(c.addresses(), c.http(), c.schema(), c.agent(), c.handlers(),
        c.tools(), c.llm(), c.mcp(), c.a2a(), List.of(servers));
  }

  private static int freePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }

  private static String startServer(Vertx vertx, Map<String, Tool> tools)
      throws Exception {
    int port = freePort();
    vertx.deployVerticle(new McpServerVerticle(tools), new DeploymentOptions()
            .setConfig(new JsonObject().put("mcp.host", "127.0.0.1").put("mcp.port", port)
                .put("mcp.authToken", TOKEN)))
        .toCompletionStage().toCompletableFuture().get();
    return "http://127.0.0.1:" + port + "/mcp";
  }

  @Test
  void starts_with_a_reachable_server_and_shows_it_in_the_ui(Vertx vertx, VertxTestContext ctx)
      throws Exception {
    String endpoint = startServer(vertx, Map.of(REMOTE.name(), REMOTE));
    int uiPort = freePort();
    var verticle = new MainVerticle(
        withServers(new McpServerConfig("refdata", endpoint, TOKEN, null, 0, null)),
        new InMemoryMemoryStore());
    DeploymentOptions options = ports();
    options.getConfig().put("ui.port", uiPort);
    WebClient web = WebClient.create(vertx);
    vertx.deployVerticle(verticle, options)
        .compose(id -> vertx.eventBus().request("trade.failures",
            new JsonObject().put("tradeId", "T-1").put("reason", "Missing ISIN")))
        .compose(reply -> web.get(uiPort, "127.0.0.1", "/api/pipeline").send())
        .compose(pipeline -> {
          ctx.verify(() -> {
            assertFalse(pipeline.bodyAsString().contains(TOKEN), "token must not be shown");
            JsonArray servers = pipeline.bodyAsJsonObject().getJsonArray("mcpServers");
            assertEquals(1, servers.size());
            JsonObject server = servers.getJsonObject(0);
            assertEquals("refdata", server.getString("name"));
            assertEquals(endpoint, server.getString("endpoint"));
            assertEquals("auto", server.getString("protocol"));
            assertTrue(server.getBoolean("authenticated"));
            assertEquals(new JsonArray().add("refdata.lei"), server.getJsonArray("tools"));
          });
          return web.get(uiPort, "127.0.0.1", "/api/tools").send();
        })
        .onComplete(ctx.succeeding(toolsResponse -> ctx.verify(() -> {
          assertTrue(toolsResponse.bodyAsJsonArray().stream()
              .anyMatch(t -> "refdata.lei".equals(((JsonObject) t).getString("name"))));
          ctx.completeNow();
        })));
  }

  @Test
  void fails_to_start_when_a_server_is_unreachable(Vertx vertx, VertxTestContext ctx)
      throws IOException {
    int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    var verticle = new MainVerticle(withServers(new McpServerConfig("gone",
        "http://127.0.0.1:" + port + "/mcp", null, null, 2_000, null)), new InMemoryMemoryStore());
    vertx.deployVerticle(verticle, ports()).onComplete(ctx.failing(err -> ctx.verify(() -> {
      assertTrue(err.getMessage().startsWith("MCP server 'gone'"), err.getMessage());
      assertTrue(vertx.deploymentIDs().isEmpty(), "nothing else was deployed");
      ctx.completeNow();
    })));
  }

  @Test
  void fails_to_start_when_a_remote_tool_takes_a_local_name(Vertx vertx, VertxTestContext ctx)
      throws Exception {
    String endpoint = startServer(vertx, Map.of(CLASHING.name(), CLASHING));
    var verticle = new MainVerticle(
        withServers(new McpServerConfig("refdata", endpoint, TOKEN, null, 0, null)),
        new InMemoryMemoryStore());
    vertx.deployVerticle(verticle, ports()).onComplete(ctx.failing(err -> ctx.verify(() -> {
      assertTrue(err.getMessage().contains(
          "Tool data.lookup from MCP server 'refdata' has the same name as a local tool"),
          err.getMessage());
      ctx.completeNow();
    })));
  }
}
