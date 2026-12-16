package dev.mars.agent.demo;

import dev.mars.agent.config.McpServerConfig;
import dev.mars.agent.runner.AgentContext;
import dev.mars.agent.tool.AgentTool;
import dev.mars.agent.tool.RemoteMcpTools;
import dev.mars.mcp.tool.Tool;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.net.ServerSocket;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The demo servers' tools, called the way the agent calls them. */
@ExtendWith(VertxExtension.class)
class DemoMcpServersTest {

  private static final AgentContext CTX = new AgentContext("corr-1", "T-1", new JsonObject());

  /** Serves {@code tool} with {@link DemoMcpServers#serve} and returns it as an agent tool. */
  private static Future<AgentTool> remote(Vertx vertx, Tool tool) throws Exception {
    int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    String endpoint = "http://127.0.0.1:" + port + "/mcp";
    return DemoMcpServers.serve(vertx, "test", tool, port)
        .compose(id -> RemoteMcpTools.create(vertx, List.of(new McpServerConfig(
                "demo", endpoint, null, null, 0, List.of(tool.name()))), "test", "1.0").load())
        .map(tools -> tools.get(0));
  }

  @Test
  void lei_registry_finds_a_lapsed_registration_by_legal_name(Vertx vertx,
                                                              VertxTestContext ctx)
      throws Exception {
    remote(vertx, new LeiRegistryTool())
        .compose(tool -> tool.invoke(new JsonObject().put("legalName", "acme"), CTX))
        .onComplete(ctx.succeeding(result -> ctx.verify(() -> {
          assertTrue(result.getBoolean("found"));
          JsonObject record = result.getJsonArray("records").getJsonObject(0);
          assertEquals("529900HNOAA1KXQJUH54", record.getString("lei"));
          assertEquals("LAPSED", record.getString("registrationStatus"));
          ctx.completeNow();
        })));
  }

  @Test
  void lei_registry_finds_by_lei_and_reports_unknown_ones(Vertx vertx, VertxTestContext ctx)
      throws Exception {
    remote(vertx, new LeiRegistryTool())
        .compose(tool -> tool.invoke(new JsonObject().put("lei", "549300meridianfze026"), CTX)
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
  void lei_registry_without_a_query_is_an_error_result(Vertx vertx, VertxTestContext ctx)
      throws Exception {
    remote(vertx, new LeiRegistryTool())
        .compose(tool -> tool.invoke(new JsonObject(), CTX))
        .onComplete(ctx.succeeding(result -> ctx.verify(() -> {
          assertTrue(result.getBoolean("isError"));
          assertEquals("Give an lei or a legalName", result.getString("error"));
          ctx.completeNow();
        })));
  }

  @Test
  void ssi_shows_instructions_replaced_after_the_trade_date(Vertx vertx, VertxTestContext ctx)
      throws Exception {
    remote(vertx, new SsiTool())
        .compose(tool -> tool.invoke(new JsonObject()
            .put("counterparty", "Global Bank AG").put("currency", "usd"), CTX))
        .onComplete(ctx.succeeding(result -> ctx.verify(() -> {
          JsonArray instructions = result.getJsonArray("instructions");
          assertEquals(2, instructions.size());
          JsonObject active = instructions.getJsonObject(0);
          JsonObject old = instructions.getJsonObject(1);
          assertEquals("ACTIVE", active.getString("status"));
          assertEquals("2026-03-02", active.getString("effectiveFrom"));
          assertEquals("GBAGDEFFXXX", active.getString("beneficiaryBic"));
          assertEquals("SUPERSEDED", old.getString("status"));
          assertEquals("GBAGDEFF", old.getString("beneficiaryBic"));
          ctx.completeNow();
        })));
  }

  @Test
  void ssi_finds_by_lei_across_currencies(Vertx vertx, VertxTestContext ctx) throws Exception {
    remote(vertx, new SsiTool())
        .compose(tool -> tool.invoke(new JsonObject()
            .put("counterparty", "529900globalbank0008"), CTX))
        .onComplete(ctx.succeeding(result -> ctx.verify(() -> {
          assertEquals(List.of("USD", "USD", "EUR"), result.getJsonArray("instructions").stream()
              .map(i -> ((JsonObject) i).getString("currency")).toList());
          ctx.completeNow();
        })));
  }

  @Test
  void ssi_requires_a_counterparty(Vertx vertx, VertxTestContext ctx) throws Exception {
    // The runner checks arguments against the schema before calling, so an
    // empty counterparty is the only bad input that reaches the server.
    remote(vertx, new SsiTool())
        .compose(tool -> tool.invoke(new JsonObject().put("counterparty", " "), CTX))
        .onComplete(ctx.succeeding(result -> ctx.verify(() -> {
          assertTrue(result.getBoolean("isError"));
          assertEquals("Give a counterparty name or LEI", result.getString("error"));
          ctx.completeNow();
        })));
  }

  @Test
  void every_registry_lei_carries_valid_check_digits() {
    for (LeiRegistryTool.LeiRecord record : LeiRegistryTool.RECORDS) {
      assertTrue(dev.mars.agent.ScenarioDataConsistencyTest.isValidLei(record.lei()),
          record.legalName() + ": " + record.lei());
    }
  }
}
