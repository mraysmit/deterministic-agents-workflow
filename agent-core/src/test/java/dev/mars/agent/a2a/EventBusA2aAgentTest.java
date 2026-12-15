package dev.mars.agent.a2a;

import dev.mars.agent.api.EventPayloadValidator;
import dev.mars.agent.config.A2aConfig;
import dev.mars.agent.config.A2aSkillConfig;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.MessageSendParams;
import org.a2aproject.sdk.spec.Part;
import org.a2aproject.sdk.spec.Task;
import org.a2aproject.sdk.spec.TaskState;
import org.a2aproject.sdk.spec.TextPart;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(VertxExtension.class)
class EventBusA2aAgentTest {

  private static final String ADDRESS = "test.inbound";
  private static final EventPayloadValidator VALIDATOR = new EventPayloadValidator(
      Set.of("tradeId", "reason", "book"), Set.of("tradeId", "reason"));

  private static final A2aConfig CONFIG = new A2aConfig(true, "127.0.0.1", 3002, "/a2a", "", "2.0.0",
      List.of(new A2aSkillConfig("triage", "Triage", "Triages failures",
          List.of("trade"), List.of("{\"tradeId\":\"T-1\"}"))));

  private static EventBusA2aAgent agent(Vertx vertx, long timeoutMs) {
    return new EventBusA2aAgent(vertx, ADDRESS, VALIDATOR, timeoutMs,
        EventBusA2aAgent.agentCard(CONFIG, "Test agent", "Test description"));
  }

  private static MessageSendParams send(String contextId, Part<?>... parts) {
    Message message = Message.builder()
        .role(Message.Role.ROLE_USER)
        .messageId("m-1")
        .contextId(contextId)
        .parts(List.of(parts))
        .build();
    return new MessageSendParams(message, null, null);
  }

  private static String statusText(Task task) {
    return ((TextPart) task.status().message().parts().getFirst()).text();
  }

  @Test
  void agent_card_reflects_configuration() {
    AgentCard card = EventBusA2aAgent.agentCard(CONFIG, "Test agent", "Test description");
    assertEquals("Test agent", card.name());
    assertEquals("2.0.0", card.version());
    assertFalse(card.capabilities().streaming());
    assertEquals("http://127.0.0.1:3002/a2a", card.supportedInterfaces().getFirst().url());
    assertEquals("HTTP+JSON", card.supportedInterfaces().getFirst().protocolBinding());
    assertEquals("triage", card.skills().getFirst().id());
    assertEquals(List.of("trade"), card.skills().getFirst().tags());
  }

  @Test
  void forwards_sanitised_payload_and_completes_with_the_reply(Vertx vertx,
                                                               VertxTestContext ctx) {
    AtomicReference<JsonObject> received = new AtomicReference<>();
    vertx.eventBus().<JsonObject>consumer(ADDRESS, msg -> {
      received.set(msg.body());
      msg.reply(new JsonObject().put("status", "ok").put("path", "deterministic")
          .put("resultEvent", new JsonObject().put("type", "Enriched")));
    });

    agent(vertx, 5_000).sendMessage(send("ctx-1",
            new TextPart("please look at this"),
            new DataPart(Map.of("tradeId", "T-1", "reason", "Missing ISIN", "extra", "dropped"))))
        .onComplete(ctx.succeeding(event -> ctx.verify(() -> {
          Task task = assertInstanceOf(Task.class, event);
          assertEquals(TaskState.TASK_STATE_COMPLETED, task.status().state());
          assertEquals("ctx-1", task.contextId());
          assertEquals(1, task.history().size());

          assertEquals(new JsonObject().put("tradeId", "T-1").put("reason", "Missing ISIN"),
              received.get(), "unknown fields must be stripped before dispatch");

          var artifact = task.artifacts().getFirst();
          assertEquals(EventBusA2aAgent.RESULT_ARTIFACT_NAME, artifact.name());
          @SuppressWarnings("unchecked")
          var data = (Map<String, Object>) ((DataPart) artifact.parts().getFirst()).data();
          assertEquals("deterministic", data.get("path"));
          assertInstanceOf(Map.class, data.get("resultEvent"),
              "nested reply values must be plain maps");
          ctx.completeNow();
        })));
  }

  @Test
  void generates_a_context_id_when_none_is_supplied(Vertx vertx, VertxTestContext ctx) {
    vertx.eventBus().<JsonObject>consumer(ADDRESS, msg -> msg.reply(new JsonObject()));

    agent(vertx, 5_000).sendMessage(send(null,
            new DataPart(Map.of("tradeId", "T-1", "reason", "x"))))
        .onComplete(ctx.succeeding(event -> ctx.verify(() -> {
          Task task = (Task) event;
          assertNotNull(task.contextId());
          assertFalse(task.contextId().isBlank());
          ctx.completeNow();
        })));
  }

  @Test
  void rejects_a_message_without_a_data_part_and_dispatches_nothing(Vertx vertx,
                                                                   VertxTestContext ctx) {
    AtomicInteger dispatched = new AtomicInteger();
    vertx.eventBus().consumer(ADDRESS, msg -> dispatched.incrementAndGet());

    agent(vertx, 5_000).sendMessage(send("ctx", new TextPart("Missing ISIN on T-1")))
        .onComplete(ctx.succeeding(event -> ctx.verify(() -> {
          Task task = (Task) event;
          assertEquals(TaskState.TASK_STATE_REJECTED, task.status().state());
          assertTrue(statusText(task).contains("data part"));
          assertTrue(task.artifacts() == null || task.artifacts().isEmpty());
          assertEquals(0, dispatched.get());
          ctx.completeNow();
        })));
  }

  @Test
  void rejects_more_than_one_data_part(Vertx vertx, VertxTestContext ctx) {
    agent(vertx, 5_000).sendMessage(send("ctx",
            new DataPart(Map.of("tradeId", "T-1", "reason", "a")),
            new DataPart(Map.of("tradeId", "T-2", "reason", "b"))))
        .onComplete(ctx.succeeding(event -> ctx.verify(() -> {
          assertEquals(TaskState.TASK_STATE_REJECTED, ((Task) event).status().state());
          ctx.completeNow();
        })));
  }

  @Test
  void rejects_a_payload_missing_required_fields(Vertx vertx, VertxTestContext ctx) {
    AtomicInteger dispatched = new AtomicInteger();
    vertx.eventBus().consumer(ADDRESS, msg -> dispatched.incrementAndGet());

    agent(vertx, 5_000).sendMessage(send("ctx", new DataPart(Map.of("tradeId", "T-1"))))
        .onComplete(ctx.succeeding(event -> ctx.verify(() -> {
          Task task = (Task) event;
          assertEquals(TaskState.TASK_STATE_REJECTED, task.status().state());
          assertTrue(statusText(task).contains("reason"));
          assertEquals(0, dispatched.get());
          ctx.completeNow();
        })));
  }

  @Test
  void rejects_a_data_part_that_is_not_an_object(Vertx vertx, VertxTestContext ctx) {
    agent(vertx, 5_000).sendMessage(send("ctx", new DataPart(List.of("T-1"))))
        .onComplete(ctx.succeeding(event -> ctx.verify(() -> {
          assertEquals(TaskState.TASK_STATE_REJECTED, ((Task) event).status().state());
          ctx.completeNow();
        })));
  }

  @Test
  void downstream_failure_produces_a_failed_task(Vertx vertx, VertxTestContext ctx) {
    vertx.eventBus().<JsonObject>consumer(ADDRESS, msg -> msg.fail(500, "handler blew up"));

    agent(vertx, 5_000).sendMessage(send("ctx",
            new DataPart(Map.of("tradeId", "T-1", "reason", "x"))))
        .onComplete(ctx.succeeding(event -> ctx.verify(() -> {
          Task task = (Task) event;
          assertEquals(TaskState.TASK_STATE_FAILED, task.status().state());
          assertEquals("handler blew up", statusText(task));
          ctx.completeNow();
        })));
  }

  @Test
  void timeout_produces_a_failed_task(Vertx vertx, VertxTestContext ctx) {
    vertx.eventBus().<JsonObject>consumer(ADDRESS, msg -> { /* never replies */ });

    agent(vertx, 100).sendMessage(send("ctx",
            new DataPart(Map.of("tradeId", "T-1", "reason", "x"))))
        .onComplete(ctx.succeeding(event -> ctx.verify(() -> {
          assertEquals(TaskState.TASK_STATE_FAILED, ((Task) event).status().state());
          ctx.completeNow();
        })));
  }

  @Test
  void constructor_rejects_non_positive_timeout(Vertx vertx) {
    assertThrows(IllegalArgumentException.class, () -> agent(vertx, 0));
  }
}
