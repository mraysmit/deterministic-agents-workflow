package dev.mars.agent.demo;

import dev.mars.agent.config.McpServerConfig;
import dev.mars.agent.runner.AgentContext;
import dev.mars.agent.tool.AgentTool;
import dev.mars.agent.tool.RemoteMcpTools;
import dev.mars.mcp.McpServerVerticle;
import dev.mars.mcp.tool.Tool;
import io.vertx.core.DeploymentOptions;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.net.ServerSocket;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The demo registry's tool, called the way the agent calls it. */
@ExtendWith(VertxExtension.class)
class LeiRegistryMcpServerTest {

  private static final AgentContext CTX = new AgentContext("corr-1", "T-200", new JsonObject());

  private static Future<AgentTool> registryTool(Vertx vertx) throws Exception {
    int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    Tool tool = new LeiRegistryMcpServer.LeiRegistryTool();
    String endpoint = "http://127.0.0.1:" + port + "/mcp";
    return vertx.deployVerticle(new McpServerVerticle(Map.of(tool.name(), tool)),
            new DeploymentOptions().setConfig(new JsonObject()
                .put("mcp.host", "127.0.0.1").put("mcp.port", port)))
        .compose(id -> RemoteMcpTools.create(vertx, List.of(new McpServerConfig(
                "lei-registry", endpoint, null, null, 0, List.of("registry.lei"))),
            "test", "1.0").load())
        .map(tools -> tools.get(0));
  }

  @Test
  void finds_a_lapsed_registration_by_legal_name(Vertx vertx, VertxTestContext ctx)
      throws Exception {
    registryTool(vertx)
        .compose(tool -> tool.invoke(new JsonObject().put("legalName", "acme"), CTX))
        .onComplete(ctx.succeeding(result -> ctx.verify(() -> {
          assertTrue(result.getBoolean("found"));
          JsonObject record = result.getJsonArray("records").getJsonObject(0);
          assertEquals("529900HNOAA1KXQJUH35", record.getString("lei"));
          assertEquals("LAPSED", record.getString("registrationStatus"));
          ctx.completeNow();
        })));
  }

  @Test
  void finds_by_lei_and_reports_unknown_ones(Vertx vertx, VertxTestContext ctx)
      throws Exception {
    registryTool(vertx)
        .compose(tool -> tool.invoke(new JsonObject().put("lei", "549300example99999"), CTX)
            .compose(found -> {
              ctx.verify(() -> assertEquals("Meridian Trading FZE", found.getJsonArray("records")
                  .getJsonObject(0).getString("legalName")));
              return tool.invoke(new JsonObject().put("lei", "00000000000000000000"), CTX);
            }))
        .onComplete(ctx.succeeding(missing -> ctx.verify(() -> {
          assertFalse(missing.getBoolean("found"));
          assertTrue(missing.getJsonArray("records").isEmpty());
          ctx.completeNow();
        })));
  }

  @Test
  void no_query_is_an_error_result(Vertx vertx, VertxTestContext ctx) throws Exception {
    registryTool(vertx)
        .compose(tool -> tool.invoke(new JsonObject(), CTX))
        .onComplete(ctx.succeeding(result -> ctx.verify(() -> {
          assertTrue(result.getBoolean("isError"));
          assertEquals("Give an lei or a legalName", result.getString("error"));
          ctx.completeNow();
        })));
  }
}
