package dev.mars.agent.tool;

import dev.mars.agent.config.McpServerConfig;
import dev.mars.agent.runner.AgentContext;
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
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RemoteMcpTools} and {@link RemoteMcpTool} against a real
 * {@link McpServerVerticle} from mcp-vertx.
 */
@ExtendWith(VertxExtension.class)
class RemoteMcpToolsTest {

  private static final String TOKEN = "test-token";
  private static final AgentContext CTX = new AgentContext("corr-1", "T-1", new JsonObject());

  static final Tool LEI = new Tool() {
    @Override public String name() { return "refdata.lei"; }
    @Override public String description() { return "Looks up a counterparty LEI"; }
    @Override public JsonObject schema() {
      return new JsonObject().put("type", "object")
          .put("properties", new JsonObject()
              .put("tradeId", new JsonObject().put("type", "string")))
          .put("required", new JsonArray().add("tradeId"));
    }
    @Override public Future<JsonObject> invoke(JsonObject args, ToolContext context) {
      return Future.succeededFuture(new JsonObject()
          .put("tradeId", args.getString("tradeId")).put("lei", "529900HNOAA1KXQJUH35"));
    }
  };

  static final Tool BROKEN = new Tool() {
    @Override public String name() { return "refdata.broken"; }
    @Override public Future<JsonObject> invoke(JsonObject args, ToolContext context) {
      return Future.failedFuture(new ToolExecutionException("unavailable",
          "Upstream system is down", true, null));
    }
  };

  private String endpoint;
  private String otherEndpoint;

  @BeforeEach
  void startServers(Vertx vertx, VertxTestContext ctx) throws IOException {
    endpoint = "http://127.0.0.1:" + freePort() + "/mcp";
    otherEndpoint = "http://127.0.0.1:" + freePort() + "/mcp";
    deployServer(vertx, endpoint, Map.of(LEI.name(), LEI, BROKEN.name(), BROKEN))
        .compose(id -> deployServer(vertx, otherEndpoint, Map.of(LEI.name(), LEI)))
        .onComplete(ctx.succeedingThenComplete());
  }

  static Future<String> deployServer(Vertx vertx, String endpoint, Map<String, Tool> tools) {
    int port = java.net.URI.create(endpoint).getPort();
    return vertx.deployVerticle(new McpServerVerticle(tools), new DeploymentOptions()
        .setConfig(new JsonObject()
            .put("mcp.host", "127.0.0.1")
            .put("mcp.port", port)
            .put("mcp.authToken", TOKEN)));
  }

  static int freePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }

  static McpServerConfig server(String name, String endpoint, List<String> tools) {
    return new McpServerConfig(name, endpoint, TOKEN, null, 0, tools);
  }

  private static RemoteMcpTools tools(Vertx vertx, McpServerConfig... servers) {
    return RemoteMcpTools.create(vertx, List.of(servers), "remote-tools-test", "1.0");
  }

  @Test
  void lists_every_tool_with_the_servers_contract(Vertx vertx, VertxTestContext ctx) {
    RemoteMcpTools remote = tools(vertx, server("refdata", endpoint, null));
    remote.load().onComplete(ctx.succeeding(tools -> ctx.verify(() -> {
      assertEquals(List.of("refdata.broken", "refdata.lei"),
          tools.stream().map(AgentTool::name).sorted().toList());
      AgentTool lei = tools.stream().filter(t -> t.name().equals("refdata.lei"))
          .findFirst().orElseThrow();
      assertEquals("Looks up a counterparty LEI", lei.description());
      assertEquals(LEI.schema(), lei.schema());
      assertEquals("refdata", ((RemoteMcpTool) lei).serverName());
      remote.close();
      ctx.completeNow();
    })));
  }

  @Test
  void invokes_a_remote_tool_and_returns_its_structured_result(Vertx vertx,
                                                               VertxTestContext ctx) {
    RemoteMcpTools remote = tools(vertx, server("refdata", endpoint, List.of("refdata.lei")));
    remote.load()
        .compose(tools -> {
          ctx.verify(() -> assertEquals(List.of("refdata.lei"),
              tools.stream().map(AgentTool::name).toList()));
          return tools.get(0).invoke(new JsonObject().put("tradeId", "T-300"), CTX);
        })
        .onComplete(ctx.succeeding(result -> ctx.verify(() -> {
          assertEquals("T-300", result.getString("tradeId"));
          assertEquals("529900HNOAA1KXQJUH35", result.getString("lei"));
          assertFalse(result.containsKey("isError"));
          remote.close();
          ctx.completeNow();
        })));
  }

  @Test
  void a_failing_tool_is_an_error_result_not_a_failed_future(Vertx vertx,
                                                             VertxTestContext ctx) {
    RemoteMcpTools remote = tools(vertx, server("refdata", endpoint, List.of("refdata.broken")));
    remote.load()
        .compose(tools -> tools.get(0).invoke(new JsonObject(), CTX))
        .onComplete(ctx.succeeding(result -> ctx.verify(() -> {
          assertTrue(result.getBoolean("isError"));
          assertEquals("Upstream system is down", result.getString("error"));
          remote.close();
          ctx.completeNow();
        })));
  }

  @Test
  void a_server_lost_after_startup_is_an_error_result(Vertx vertx, VertxTestContext ctx) {
    RemoteMcpTools remote = tools(vertx, server("refdata", endpoint, List.of("refdata.lei")));
    remote.load()
        .compose(tools -> Future.all(vertx.deploymentIDs().stream()
                .map(vertx::undeploy).toList())
            .map(ignored -> tools.get(0)))
        .compose(tool -> tool.invoke(new JsonObject().put("tradeId", "T-1"), CTX))
        .onComplete(ctx.succeeding(result -> ctx.verify(() -> {
          assertTrue(result.getBoolean("isError"));
          assertTrue(result.getString("error").startsWith("MCP server 'refdata' call failed"),
              result.getString("error"));
          remote.close();
          ctx.completeNow();
        })));
  }

  @Test
  void an_unreachable_server_fails_the_load(Vertx vertx, VertxTestContext ctx)
      throws IOException {
    String nowhere = "http://127.0.0.1:" + freePort() + "/mcp";
    RemoteMcpTools remote = tools(vertx, server("refdata", endpoint, null),
        server("gone", nowhere, null));
    remote.load().onComplete(ctx.failing(err -> ctx.verify(() -> {
      assertTrue(err.getMessage().startsWith("MCP server 'gone' at " + nowhere), err.getMessage());
      remote.close();
      ctx.completeNow();
    })));
  }

  @Test
  void a_wrong_token_fails_the_load(Vertx vertx, VertxTestContext ctx) {
    RemoteMcpTools remote = tools(vertx,
        new McpServerConfig("refdata", endpoint, "wrong", null, 0, null));
    remote.load().onComplete(ctx.failing(err -> ctx.verify(() -> {
      assertTrue(err.getMessage().contains("'refdata'"), err.getMessage());
      remote.close();
      ctx.completeNow();
    })));
  }

  @Test
  void a_filter_naming_a_missing_tool_fails_the_load(Vertx vertx, VertxTestContext ctx) {
    RemoteMcpTools remote = tools(vertx,
        server("refdata", endpoint, List.of("refdata.lei", "refdata.isin")));
    remote.load().onComplete(ctx.failing(err -> ctx.verify(() -> {
      assertTrue(err.getMessage().contains("has no tool [refdata.isin]"), err.getMessage());
      remote.close();
      ctx.completeNow();
    })));
  }

  @Test
  void two_servers_offering_one_tool_name_fail_the_load(Vertx vertx, VertxTestContext ctx) {
    RemoteMcpTools remote = tools(vertx, server("a", endpoint, null),
        server("b", otherEndpoint, null));
    remote.load().onComplete(ctx.failing(err -> ctx.verify(() -> {
      assertTrue(err.getMessage().contains("refdata.lei is offered by MCP servers 'a' and 'b'"),
          err.getMessage());
      remote.close();
      ctx.completeNow();
    })));
  }

  @Test
  void a_filter_resolves_a_name_clash_between_servers(Vertx vertx, VertxTestContext ctx) {
    RemoteMcpTools remote = tools(vertx, server("a", endpoint, List.of("refdata.broken")),
        server("b", otherEndpoint, null));
    remote.load().onComplete(ctx.succeeding(tools -> ctx.verify(() -> {
      assertEquals(List.of("refdata.broken", "refdata.lei"),
          tools.stream().map(AgentTool::name).toList());
      assertEquals("b", ((RemoteMcpTool) tools.get(1)).serverName());
      remote.close();
      ctx.completeNow();
    })));
  }

  @Test
  void no_servers_means_no_tools(Vertx vertx, VertxTestContext ctx) {
    RemoteMcpTools remote = tools(vertx);
    remote.load().onComplete(ctx.succeeding(tools -> ctx.verify(() -> {
      assertTrue(tools.isEmpty());
      ctx.completeNow();
    })));
  }

  @Test
  void duplicate_server_names_are_rejected(Vertx vertx) {
    var err = assertThrows(IllegalArgumentException.class, () -> tools(vertx,
        server("refdata", endpoint, null), server("refdata", otherEndpoint, null)));
    assertEquals("mcpServers: duplicate name: refdata", err.getMessage());
  }
}
