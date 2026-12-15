package dev.mars.agent;

import dev.mars.agent.config.PipelineConfigLoader;
import dev.mars.agent.memory.InMemoryMemoryStore;
import io.vertx.core.DeploymentOptions;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.IOException;
import java.net.ServerSocket;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end A2A test: deploys the full pipeline from the smoke-test YAML
 * and drives it over the A2A v1.0 HTTP+JSON wire format.
 *
 * <p>Hermetic: only the deterministic path ("Missing ISIN") and rejected
 * input are exercised, so no LLM is called and no API key is needed.
 */
@ExtendWith(VertxExtension.class)
class WorkflowA2aIntegrationTest {

  private static int freePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }

  private static JsonObject sendBody(JsonArray parts) {
    return new JsonObject().put("message", new JsonObject()
        .put("role", "ROLE_USER")
        .put("messageId", "it-1")
        .put("parts", parts));
  }

  private static Future<HttpResponse<Buffer>> send(WebClient client, int port, JsonObject body) {
    return client.post(port, "127.0.0.1", "/a2a/message:send")
        .putHeader("A2A-Version", "1.0")
        .putHeader("Content-Type", "application/a2a+json")
        .sendBuffer(Buffer.buffer(body.encode()));
  }

  @Test
  void discovers_card_and_runs_a_deterministic_failure_over_a2a(Vertx vertx,
                                                               VertxTestContext ctx)
      throws IOException {
    int a2aPort = freePort();
    var verticle = new MainVerticle(
        PipelineConfigLoader.load("smoke-test-pipeline.yaml"), new InMemoryMemoryStore());
    var options = new DeploymentOptions().setConfig(new JsonObject()
        .put("http.port", 0).put("mcp.port", 0).put("ui.port", 0)
        .put("workflow.port", 0).put("a2a.port", a2aPort));
    WebClient client = WebClient.create(vertx);

    JsonObject deterministic = sendBody(new JsonArray().add(new JsonObject().put("data",
        new JsonObject().put("tradeId", "T-100").put("reason", "Missing ISIN"))));
    JsonObject textOnly = sendBody(new JsonArray().add(
        new JsonObject().put("text", "T-100 is missing its ISIN")));

    vertx.deployVerticle(verticle, options)
        .compose(id -> client.get(a2aPort, "127.0.0.1", "/.well-known/agent-card.json").send())
        .compose(card -> {
          ctx.verify(() -> {
            assertEquals(200, card.statusCode());
            JsonObject body = card.bodyAsJsonObject();
            assertEquals("Trade failure triage (test)", body.getString("name"));
            assertEquals("trade-failure-triage",
                body.getJsonArray("skills").getJsonObject(0).getString("id"));
            assertTrue(body.getJsonArray("supportedInterfaces").getJsonObject(0)
                .getString("url").endsWith(":" + a2aPort + "/a2a"));
          });
          return send(client, a2aPort, deterministic);
        })
        .compose(sent -> {
          JsonObject task = sent.bodyAsJsonObject().getJsonObject("task");
          ctx.verify(() -> {
            assertEquals(200, sent.statusCode(), sent.bodyAsString());
            assertEquals("TASK_STATE_COMPLETED", task.getJsonObject("status").getString("state"));
            JsonObject result = task.getJsonArray("artifacts").getJsonObject(0)
                .getJsonArray("parts").getJsonObject(0).getJsonObject("data");
            assertEquals("ok", result.getString("status"));
            assertEquals("deterministic", result.getString("path"));
          });
          return client.get(a2aPort, "127.0.0.1", "/a2a/tasks/" + task.getString("id"))
              .putHeader("A2A-Version", "1.0").send()
              .map(fetched -> {
                ctx.verify(() -> {
                  assertEquals(200, fetched.statusCode());
                  assertEquals(task.getString("id"), fetched.bodyAsJsonObject().getString("id"));
                });
                return fetched;
              });
        })
        .compose(ignored -> send(client, a2aPort, textOnly))
        .onSuccess(rejected -> ctx.verify(() -> {
          assertEquals(200, rejected.statusCode());
          assertEquals("TASK_STATE_REJECTED", rejected.bodyAsJsonObject()
              .getJsonObject("task").getJsonObject("status").getString("state"));
          ctx.completeNow();
        }))
        .onFailure(ctx::failNow);
  }
}
