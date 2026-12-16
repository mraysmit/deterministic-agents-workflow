package dev.mars.agent.runner;

import dev.mars.agent.llm.LlmClient;
import dev.mars.agent.memory.InMemoryMemoryStore;
import dev.mars.agent.tool.AgentTool;
import io.vertx.core.DeploymentOptions;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.eventbus.DeliveryOptions;
import io.vertx.core.json.JsonObject;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(VertxExtension.class)
class AgentRunnerVerticleTest {

  private AgentTool stubTool(String name) {
    return new AgentTool() {
      @Override
      public String name() { return name; }
      @Override
      public Future<JsonObject> invoke(JsonObject args, AgentContext ctx) {
        return Future.succeededFuture(new JsonObject()
            .put("status", "done")
            .put("toolName", name));
      }
    };
  }

  private Map<String, AgentTool> registry(AgentTool... tools) {
    return Stream.of(tools).collect(
        Collectors.toUnmodifiableMap(AgentTool::name, tool -> tool));
  }

  @Test
  void successful_single_step_invocation(Vertx vertx, VertxTestContext ctx) {
    LlmClient llm = (event, state) -> Future.succeededFuture(new JsonObject()
        .put("intent", "CALL_TOOL")
        .put("tool", "test.tool")
        .put("args", new JsonObject())
        .put("stop", true));

    Map<String, AgentTool> tools = registry(stubTool("test.tool"));
    var verticle = new AgentRunnerVerticle(
        "test.agent.run", llm, tools, new InMemoryMemoryStore(), "tradeId");

    vertx.deployVerticle(verticle).compose(id ->
      vertx.eventBus().request("test.agent.run",
          new JsonObject().put("tradeId", "T-1").put("reason", "test"))
    ).onSuccess(reply -> {
      JsonObject body = (JsonObject) reply.body();
      assertEquals("ok", body.getString("status"));
      assertEquals("agent", body.getString("path"));
      assertEquals("T-1", body.getString("tradeId"));
      assertNotNull(body.getJsonObject("result"));
      ctx.completeNow();
    }).onFailure(ctx::failNow);
  }

  @Test
  void step_limit_is_enforced(Vertx vertx, VertxTestContext ctx) {
    // LLM always says "don't stop" → will hit the turn limit
    LlmClient llm = (event, state) -> Future.succeededFuture(new JsonObject()
        .put("intent", "CALL_TOOL")
        .put("tool", "test.tool")
        .put("args", new JsonObject())
        .put("stop", false));

    Map<String, AgentTool> tools = registry(stubTool("test.tool"));
    var verticle = new AgentRunnerVerticle(
        "test.agent.limit", llm, tools, new InMemoryMemoryStore(), "tradeId");

    var opts = new DeploymentOptions().setConfig(
        new JsonObject().put("agent.max.turns", 2));

    vertx.deployVerticle(verticle, opts).compose(id ->
      vertx.eventBus().request("test.agent.limit",
          new JsonObject().put("tradeId", "T-2").put("reason", "test"))
    ).onSuccess(reply -> {
      JsonObject body = (JsonObject) reply.body();
      assertEquals("error", body.getString("status"));
      assertTrue(body.getString("reason").contains("Turn limit"));
      ctx.completeNow();
    }).onFailure(ctx::failNow);
  }

  @Test
  void unsupported_intent_fails(Vertx vertx, VertxTestContext ctx) {
    LlmClient llm = (event, state) -> Future.succeededFuture(new JsonObject()
        .put("intent", "UNKNOWN_INTENT")
        .put("tool", "test.tool")
        .put("args", new JsonObject()));

    Map<String, AgentTool> tools = registry(stubTool("test.tool"));
    var verticle = new AgentRunnerVerticle(
        "test.agent.intent", llm, tools, new InMemoryMemoryStore(), "tradeId");

    vertx.deployVerticle(verticle).compose(id ->
      vertx.eventBus().request("test.agent.intent",
          new JsonObject().put("tradeId", "T-3").put("reason", "test"))
    ).onSuccess(reply -> ctx.failNow("Expected failure"))
    .onFailure(err -> {
      assertTrue(err.getMessage().contains("Unsupported intent"));
      ctx.completeNow();
    });
  }

  @Test
  void unknown_tool_fails(Vertx vertx, VertxTestContext ctx) {
    LlmClient llm = (event, state) -> Future.succeededFuture(new JsonObject()
        .put("intent", "CALL_TOOL")
        .put("tool", "nonexistent.tool")
        .put("args", new JsonObject()));

    Map<String, AgentTool> tools = registry(stubTool("test.tool"));
    var verticle = new AgentRunnerVerticle(
        "test.agent.unknown", llm, tools, new InMemoryMemoryStore(), "tradeId");

    vertx.deployVerticle(verticle).compose(id ->
      vertx.eventBus().request("test.agent.unknown",
          new JsonObject().put("tradeId", "T-4").put("reason", "test"))
    ).onSuccess(reply -> ctx.failNow("Expected failure"))
    .onFailure(err -> {
      assertTrue(err.getMessage().contains("not allowlisted"));
      ctx.completeNow();
    });
  }

  @Test
  void multi_step_loop_until_stop(Vertx vertx, VertxTestContext ctx) {
    // LLM returns stop=false on step 0, stop=true on step 1+
    var stepCounter = new int[]{0};
    LlmClient llm = (event, state) -> {
      boolean stop = stepCounter[0]++ > 0;
      return Future.succeededFuture(new JsonObject()
          .put("intent", "CALL_TOOL")
          .put("tool", "test.tool")
          .put("args", new JsonObject())
          .put("stop", stop));
    };

    Map<String, AgentTool> tools = registry(stubTool("test.tool"));
    var verticle = new AgentRunnerVerticle(
        "test.agent.multi", llm, tools, new InMemoryMemoryStore(), "tradeId");

    vertx.deployVerticle(verticle).compose(id ->
      vertx.eventBus().request("test.agent.multi",
          new JsonObject().put("tradeId", "T-5").put("reason", "test"))
    ).onSuccess(reply -> {
      JsonObject body = (JsonObject) reply.body();
      assertEquals("ok", body.getString("status"));
      assertEquals(2, stepCounter[0]); // 2 LLM calls made
      ctx.completeNow();
    }).onFailure(ctx::failNow);
  }

  @Test
  void custom_case_id_field_is_used(Vertx vertx, VertxTestContext ctx) {
    LlmClient llm = (event, state) -> Future.succeededFuture(new JsonObject()
        .put("intent", "CALL_TOOL")
        .put("tool", "test.tool")
        .put("args", new JsonObject())
        .put("stop", true));

    Map<String, AgentTool> tools = registry(stubTool("test.tool"));
    var verticle = new AgentRunnerVerticle(
        "test.agent.custom", llm, tools, new InMemoryMemoryStore(), "orderId");

    vertx.deployVerticle(verticle).compose(id ->
      vertx.eventBus().request("test.agent.custom",
          new JsonObject().put("orderId", "O-1").put("reason", "test"))
    ).onSuccess(reply -> {
      JsonObject body = (JsonObject) reply.body();
      assertEquals("O-1", body.getString("orderId"));
      ctx.completeNow();
    }).onFailure(ctx::failNow);
  }

  @Test
  void deadline_prevents_late_tool_side_effects(Vertx vertx, VertxTestContext ctx) {
    AtomicInteger invocations = new AtomicInteger();
    AgentTool tool = new AgentTool() {
      @Override
      public String name() { return "test.tool"; }

      @Override
      public Future<JsonObject> invoke(JsonObject args, AgentContext context) {
        invocations.incrementAndGet();
        return Future.succeededFuture(new JsonObject().put("status", "done"));
      }
    };

    LlmClient delayedLlm = (event, state) -> {
      Promise<JsonObject> decision = Promise.promise();
      vertx.setTimer(50, ignored -> decision.complete(new JsonObject()
          .put("intent", "CALL_TOOL")
          .put("tool", "test.tool")
          .put("args", new JsonObject())
          .put("stop", true)));
      return decision.future();
    };

    var verticle = new AgentRunnerVerticle(
        "test.agent.deadline", delayedLlm, registry(tool),
        new InMemoryMemoryStore(), "tradeId");
    var deployOptions = new DeploymentOptions().setConfig(new JsonObject()
        .put("agent.timeout.ms", 10));
    var requestOptions = new DeliveryOptions().setSendTimeout(500);

    vertx.deployVerticle(verticle, deployOptions).compose(id ->
      vertx.eventBus().request("test.agent.deadline",
          new JsonObject().put("tradeId", "T-timeout").put("reason", "test"),
          requestOptions)
    ).onSuccess(reply -> ctx.failNow("Expected deadline failure"))
    .onFailure(err -> {
      assertTrue(err.getMessage().contains("deadline exceeded"));
      assertEquals(0, invocations.get(), "tool must not run after the deadline");
      ctx.completeNow();
    });
  }

  @Test
  void pre_tool_hook_refuses_a_call_without_invoking_the_tool(Vertx vertx,
                                                             VertxTestContext ctx) {
    // The model's first call is refused; it sees why and corrects the call.
    var invoked = new java.util.concurrent.atomic.AtomicInteger();
    AgentTool counting = new AgentTool() {
      @Override public String name() { return "test.tool"; }
      @Override public Future<JsonObject> invoke(JsonObject args, AgentContext c) {
        invoked.incrementAndGet();
        return Future.succeededFuture(new JsonObject().put("status", "done"));
      }
    };
    var states = new java.util.ArrayList<JsonObject>();
    LlmClient llm = (event, state) -> {
      states.add(state.copy());
      return Future.succeededFuture(new JsonObject().put("intent", "CALL_TOOL")
          .put("tool", "test.tool").put("args", new JsonObject().put("ok", states.size() > 1))
          .put("stop", states.size() > 1));
    };
    var seenTrails = new java.util.ArrayList<Integer>();
    PreToolHook needsOk = (tool, args, trail) -> {
      seenTrails.add(trail.size());
      return args.getBoolean("ok") ? java.util.Optional.empty()
          : java.util.Optional.of(tool + " needs ok=true.");
    };

    var verticle = new AgentRunnerVerticle("test.agent.pretool", llm,
        registry(counting), new InMemoryMemoryStore(), "tradeId",
        dev.mars.agent.skills.AgentSkills.none(), java.util.List.of(),
        java.util.List.of(needsOk));

    vertx.deployVerticle(verticle).compose(id ->
      vertx.eventBus().request("test.agent.pretool",
          new JsonObject().put("tradeId", "T-9").put("reason", "test"))
    ).onSuccess(reply -> ctx.verify(() -> {
      JsonObject body = (JsonObject) reply.body();
      assertEquals("ok", body.getString("status"));
      var trail = body.getJsonArray("trail");
      assertEquals(2, trail.size(), "refused call, corrected call");
      JsonObject refused = trail.getJsonObject(0).getJsonObject("toolResult");
      assertTrue(refused.getBoolean("isError"));
      assertEquals("Refused: test.tool needs ok=true.", refused.getString("error"));
      assertEquals(1, invoked.get(), "the refused call never reached the tool");
      assertEquals(java.util.List.of(0, 1), seenTrails, "the hook sees the earlier turns");
      assertEquals("Refused: test.tool needs ok=true.", states.get(1).getJsonArray("trail")
          .getJsonObject(0).getJsonObject("toolResult").getString("error"));
      ctx.completeNow();
    })).onFailure(ctx::failNow);
  }

  @Test
  void stop_hook_keeps_the_agent_going_until_it_allows_the_stop(Vertx vertx,
                                                                 VertxTestContext ctx) {
    // The model tries to finish first; the hook wants test.tool called.
    var states = new java.util.ArrayList<JsonObject>();
    LlmClient llm = (event, state) -> {
      states.add(state.copy());
      boolean called = state.getJsonArray("trail", new io.vertx.core.json.JsonArray()).stream()
          .anyMatch(e -> "test.tool".equals(((JsonObject) e).getJsonObject("command")
              .getString("tool")));
      return Future.succeededFuture(called || states.size() == 1
          ? new JsonObject().put("intent", "FINISH").put("message", "done")
          : new JsonObject().put("intent", "CALL_TOOL").put("tool", "test.tool")
              .put("args", new JsonObject()).put("stop", false));
    };
    StopHook needsTool = (event, trail) -> trail.stream()
        .anyMatch(e -> "test.tool".equals(((JsonObject) e).getJsonObject("command")
            .getString("tool")))
        ? java.util.Optional.empty() : java.util.Optional.of("call test.tool first.");

    var verticle = new AgentRunnerVerticle("test.agent.hook", llm,
        registry(stubTool("test.tool")), new InMemoryMemoryStore(), "tradeId",
        dev.mars.agent.skills.AgentSkills.none(), java.util.List.of(needsTool));

    vertx.deployVerticle(verticle).compose(id ->
      vertx.eventBus().request("test.agent.hook",
          new JsonObject().put("tradeId", "T-9").put("reason", "test"))
    ).onSuccess(reply -> ctx.verify(() -> {
      JsonObject body = (JsonObject) reply.body();
      assertEquals("ok", body.getString("status"));
      assertEquals("done", body.getString("summary"));
      var trail = body.getJsonArray("trail");
      assertEquals(3, trail.size(), "blocked finish, tool call, allowed finish");
      assertEquals("call test.tool first.", trail.getJsonObject(0).getString("stopBlocked"));
      assertNull(trail.getJsonObject(2).getString("stopBlocked"));
      // The model saw why it could not finish.
      assertEquals("call test.tool first.", states.get(1).getJsonArray("trail")
          .getJsonObject(0).getString("stopBlocked"));
      ctx.completeNow();
    })).onFailure(ctx::failNow);
  }

  @Test
  void a_stop_hook_that_never_allows_the_stop_ends_at_the_turn_limit(Vertx vertx,
                                                                      VertxTestContext ctx) {
    LlmClient llm = (event, state) -> Future.succeededFuture(
        new JsonObject().put("intent", "FINISH").put("message", "done"));
    StopHook never = (event, trail) -> java.util.Optional.of("not yet.");
    var verticle = new AgentRunnerVerticle("test.agent.never", llm,
        registry(stubTool("test.tool")), new InMemoryMemoryStore(), "tradeId",
        dev.mars.agent.skills.AgentSkills.none(), java.util.List.of(never));

    vertx.deployVerticle(verticle, new DeploymentOptions().setConfig(
            new JsonObject().put("agent.max.turns", 3)))
        .compose(id -> vertx.eventBus().request("test.agent.never",
            new JsonObject().put("tradeId", "T-10").put("reason", "test")))
        .onSuccess(reply -> ctx.verify(() -> {
          JsonObject body = (JsonObject) reply.body();
          assertEquals("error", body.getString("status"));
          assertTrue(body.getString("reason").contains("Turn limit"));
          assertEquals(3, body.getJsonArray("trail").size());
          ctx.completeNow();
        })).onFailure(ctx::failNow);
  }
}
