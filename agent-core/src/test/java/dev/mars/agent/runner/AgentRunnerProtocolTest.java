package dev.mars.agent.runner;

import dev.mars.agent.llm.AgentPrompt;
import dev.mars.agent.llm.LlmClient;
import dev.mars.agent.memory.InMemoryMemoryStore;
import dev.mars.agent.skills.AgentSkills;
import dev.mars.agent.skills.SkillCatalog;
import dev.mars.agent.tool.AgentTool;
import io.vertx.core.DeploymentOptions;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The runner's command protocol beyond plain tool calls: FINISH, skill
 * activation, and schema violations returned to the model. Driven by inline
 * {@link LlmClient} lambdas that replay a fixed sequence of commands.
 */
@ExtendWith(VertxExtension.class)
class AgentRunnerProtocolTest {

  private static final AgentTool TICKET = new AgentTool() {
    @Override public String name() { return "case.raiseTicket"; }
    @Override public JsonObject schema() {
      return new JsonObject().put("type", "object")
          .put("properties", new JsonObject()
              .put("summary", new JsonObject().put("type", "string").put("maxLength", 10)))
          .put("required", new JsonArray().add("summary"));
    }
    @Override public Future<JsonObject> invoke(JsonObject args, AgentContext ctx) {
      return Future.succeededFuture(new JsonObject().put("ticketId", "TICKET-1"));
    }
  };

  private static AgentSkills skills() {
    SkillCatalog catalog = SkillCatalog.of(List.of(
        SkillCatalog.parse("---\nname: routing\ndescription: Routing rules\n---\nRoute it.",
            "routing", "test").orElseThrow(),
        SkillCatalog.parse("---\nname: sanctions\ndescription: Sanctions checks\n---\nCheck it.",
            "sanctions", "test").orElseThrow()
            .withFiles(Map.of("references/ofac.md", "OFAC list v3"))));
    return AgentSkills.of(catalog, List.of("routing"));
  }

  /** Replays commands in order and records the state seen on each turn. */
  private static LlmClient script(List<JsonObject> seen, JsonObject... commands) {
    AtomicInteger turn = new AtomicInteger();
    return (event, state) -> {
      seen.add(state.copy());
      return Future.succeededFuture(commands[Math.min(turn.getAndIncrement(), commands.length - 1)]);
    };
  }

  private static JsonObject finish(String message) {
    return new JsonObject().put("intent", "FINISH").put("message", message).put("stop", true);
  }

  private static JsonObject callTicket(String summary) {
    return new JsonObject().put("intent", "CALL_TOOL").put("tool", "case.raiseTicket")
        .put("args", new JsonObject().put("summary", summary)).put("stop", false);
  }

  private Future<JsonObject> run(Vertx vertx, LlmClient llm, String address) {
    var runner = new AgentRunnerVerticle(address, llm, Map.of("case.raiseTicket", TICKET),
        new InMemoryMemoryStore(), "tradeId", skills());
    return vertx.deployVerticle(runner, new DeploymentOptions().setConfig(
            new JsonObject().put("agent.max.turns", 6)))
        .compose(id -> vertx.eventBus().<JsonObject>request(address,
            new JsonObject().put("tradeId", "T-1")))
        .map(reply -> reply.body());
  }

  @Test
  void finish_after_a_tool_call_reports_the_result_and_summary(Vertx vertx,
                                                               VertxTestContext ctx) {
    run(vertx, script(new ArrayList<>(), callTicket("short"), finish("Ticket raised.")), "p.finish")
        .onComplete(ctx.succeeding(body -> ctx.verify(() -> {
          assertEquals("ok", body.getString("status"));
          assertEquals("Ticket raised.", body.getString("summary"));
          assertEquals("TICKET-1", body.getJsonObject("result").getString("ticketId"));
          assertEquals(2, body.getJsonArray("trail").size());
          ctx.completeNow();
        })));
  }

  @Test
  void finish_without_any_tool_call_is_reported_as_no_action(Vertx vertx,
                                                             VertxTestContext ctx) {
    run(vertx, script(new ArrayList<>(), finish("Nothing to do.")), "p.noaction")
        .onComplete(ctx.succeeding(body -> ctx.verify(() -> {
          assertEquals("no_action", body.getString("status"));
          assertNull(body.getJsonObject("result"));
          assertEquals("Nothing to do.", body.getString("summary"));
          ctx.completeNow();
        })));
  }

  @Test
  void schema_violation_is_returned_to_the_model_which_can_correct_it(Vertx vertx,
                                                                     VertxTestContext ctx) {
    List<JsonObject> seen = new ArrayList<>();
    run(vertx, script(seen, callTicket("far too long a summary"), callTicket("short"),
            finish("done")), "p.schema")
        .onComplete(ctx.succeeding(body -> ctx.verify(() -> {
          JsonArray trail = body.getJsonArray("trail");
          JsonObject rejected = trail.getJsonObject(0).getJsonObject("toolResult");
          assertTrue(rejected.getBoolean("isError"));
          assertTrue(rejected.getString("error").startsWith("Invalid arguments"));
          assertEquals("TICKET-1", trail.getJsonObject(1).getJsonObject("toolResult")
              .getString("ticketId"));
          assertEquals("ok", body.getString("status"));
          // The model saw the error before its second attempt.
          assertEquals(1, seen.get(1).getJsonArray("trail").size());
          ctx.completeNow();
        })));
  }

  @Test
  void skill_activation_is_recorded_once_and_visible_to_later_turns(Vertx vertx,
                                                                   VertxTestContext ctx) {
    JsonObject activate = new JsonObject().put("intent", "ACTIVATE_SKILL").put("skill", "sanctions");
    List<JsonObject> seen = new ArrayList<>();
    run(vertx, script(seen, activate, activate, finish("done")), "p.activate")
        .onComplete(ctx.succeeding(body -> ctx.verify(() -> {
          JsonArray trail = body.getJsonArray("trail");
          assertEquals("activated", trail.getJsonObject(0).getJsonObject("toolResult")
              .getString("status"));
          assertEquals("already_active", trail.getJsonObject(1).getJsonObject("toolResult")
              .getString("status"));
          assertEquals(new JsonArray().add("sanctions"),
              seen.get(1).getJsonArray(AgentPrompt.ACTIVE_SKILLS));
          assertEquals(6, seen.get(0).getInteger("maxTurns"));
          ctx.completeNow();
        })));
  }

  @Test
  void preloaded_and_unknown_skills_are_not_activated(Vertx vertx, VertxTestContext ctx) {
    run(vertx, script(new ArrayList<>(),
            new JsonObject().put("intent", "ACTIVATE_SKILL").put("skill", "routing"),
            new JsonObject().put("intent", "ACTIVATE_SKILL").put("skill", "nope"),
            finish("done")), "p.badskill")
        .onComplete(ctx.succeeding(body -> ctx.verify(() -> {
          JsonArray trail = body.getJsonArray("trail");
          assertEquals("already_active", trail.getJsonObject(0).getJsonObject("toolResult")
              .getString("status"));
          assertTrue(trail.getJsonObject(1).getJsonObject("toolResult").getBoolean("isError"));
          ctx.completeNow();
        })));
  }

  @Test
  void skill_files_are_readable_only_once_their_skill_is_loaded(Vertx vertx,
                                                               VertxTestContext ctx) {
    JsonObject read = new JsonObject().put("intent", "READ_SKILL_FILE")
        .put("skill", "sanctions").put("path", "references/ofac.md");
    JsonObject activate = new JsonObject().put("intent", "ACTIVATE_SKILL").put("skill", "sanctions");
    JsonObject escape = new JsonObject().put("intent", "READ_SKILL_FILE")
        .put("skill", "sanctions").put("path", "../../pom.xml");
    run(vertx, script(new ArrayList<>(), read, activate, read, escape, finish("done")), "p.read")
        .onComplete(ctx.succeeding(body -> ctx.verify(() -> {
          JsonArray trail = body.getJsonArray("trail");
          JsonObject before = trail.getJsonObject(0).getJsonObject("toolResult");
          assertTrue(before.getBoolean("isError"));
          assertTrue(before.getString("error").contains("activate it first"));
          assertEquals("OFAC list v3", trail.getJsonObject(2).getJsonObject("toolResult")
              .getString("content"));
          JsonObject outside = trail.getJsonObject(3).getJsonObject("toolResult");
          assertTrue(outside.getBoolean("isError"));
          assertEquals(new JsonArray().add("references/ofac.md"), outside.getJsonArray("files"));
          assertEquals("no_action", body.getString("status"), "reading is not acting");
          ctx.completeNow();
        })));
  }
}
