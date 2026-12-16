package dev.mars.agent.llm;

import dev.mars.agent.definition.AgentDefinition;
import dev.mars.agent.runner.AgentContext;
import dev.mars.agent.skills.AgentSkills;
import dev.mars.agent.skills.Skill;
import dev.mars.agent.skills.SkillCatalog;
import dev.mars.agent.tool.AgentTool;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.handler.BodyHandler;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Protocol tests against a local fixture that speaks the Chat Completions
 * shape. No network, no API key.
 */
@ExtendWith(VertxExtension.class)
class OpenAiLlmClientTest {

  private static final AgentTool NOTIFY = new AgentTool() {
    @Override public String name() { return "comms.notify"; }
    @Override public Future<JsonObject> invoke(JsonObject args, AgentContext context) {
      return Future.succeededFuture(new JsonObject());
    }
  };

  private static Skill skill(String name, String body) {
    return SkillCatalog.parse("---\nname: " + name + "\ndescription: " + name
        + " instructions\n---\n" + body, name, "test/" + name + "/SKILL.md").orElseThrow();
  }

  private static AgentPrompt prompt(List<String> preloaded, Skill... skills) {
    AgentDefinition definition = new AgentDefinition("test-agent", "Test agent", null, null,
        "gpt-4o", 5, preloaded, "You are the test agent.", "test");
    return new AgentPrompt(definition,
        AgentSkills.of(SkillCatalog.of(List.of(skills)), preloaded));
  }

  private static JsonObject toolCall(String name, String arguments) {
    return new JsonObject().put("choices", new JsonArray()
        .add(new JsonObject().put("message", new JsonObject()
            .put("tool_calls", new JsonArray().add(new JsonObject()
                .put("function", new JsonObject()
                    .put("name", name)
                    .put("arguments", arguments)))))));
  }

  private static JsonObject textReply(String text) {
    return new JsonObject().put("choices", new JsonArray()
        .add(new JsonObject().put("message", new JsonObject().put("content", text))));
  }

  /** Serves one canned response and captures the request body. */
  private static Future<Integer> fixture(Vertx vertx, JsonObject response,
                                         AtomicReference<JsonObject> request) {
    Router router = Router.router(vertx);
    router.route().handler(BodyHandler.create());
    router.post("/chat/completions").handler(rc -> {
      request.set(rc.body().asJsonObject());
      rc.response().putHeader("content-type", "application/json").end(response.encode());
    });
    return vertx.createHttpServer().requestHandler(router).listen(0)
        .map(server -> server.actualPort());
  }

  private static String systemPrompt(JsonObject request) {
    return request.getJsonArray("messages").getJsonObject(0).getString("content");
  }

  @Test
  void decide_next_fails_on_unreachable_endpoint(Vertx vertx, VertxTestContext ctx) {
    var client = new OpenAiLlmClient(vertx,
        "http://localhost:19999", "sk-test", "gpt-4o", List.of(), prompt(List.of()));

    client.decideNext(new JsonObject().put("id", "1"), new JsonObject().put("step", 0))
      .onSuccess(r -> ctx.failNow("Expected failure — endpoint is unreachable"))
      .onFailure(err -> {
        assertNotNull(err.getMessage());
        ctx.completeNow();
      });
  }

  @Test
  void tool_call_maps_to_call_tool_and_keeps_the_case_open(Vertx vertx, VertxTestContext ctx) {
    AtomicReference<JsonObject> request = new AtomicReference<>();
    fixture(vertx, toolCall("comms_notify", "{\"tradeId\":\"T-1\"}"), request)
      .compose(port -> new OpenAiLlmClient(vertx, "http://localhost:" + port,
              "sk-test", "gpt-4o", List.of(NOTIFY), prompt(List.of()))
          .decideNext(new JsonObject().put("tradeId", "T-1"), new JsonObject().put("step", 0)))
      .onComplete(ctx.succeeding(command -> ctx.verify(() -> {
        assertEquals("CALL_TOOL", command.getString("intent"));
        assertEquals("comms.notify", command.getString("tool"));
        assertEquals("T-1", command.getJsonObject("args").getString("tradeId"));
        assertFalse(command.getBoolean("stop"));
        assertFalse(command.containsKey("reasoning"), "no text, no reasoning");
        assertEquals("gpt-4o", request.get().getString("model"));
        ctx.completeNow();
      })));
  }

  @Test
  void text_alongside_a_tool_call_is_kept_as_reasoning(Vertx vertx, VertxTestContext ctx) {
    JsonObject response = toolCall("comms_notify", "{\"tradeId\":\"T-1\"}");
    response.getJsonArray("choices").getJsonObject(0).getJsonObject("message")
        .put("content", "  Paging, because the breach is live.\n");
    fixture(vertx, response, new AtomicReference<>())
      .compose(port -> new OpenAiLlmClient(vertx, "http://localhost:" + port,
              "sk-test", "gpt-4o", List.of(NOTIFY), prompt(List.of()))
          .decideNext(new JsonObject(), new JsonObject().put("step", 0)))
      .onComplete(ctx.succeeding(command -> ctx.verify(() -> {
        assertEquals("CALL_TOOL", command.getString("intent"));
        assertEquals("Paging, because the breach is live.", command.getString("reasoning"));
        ctx.completeNow();
      })));
  }

  @Test
  void text_reply_finishes_the_case_without_inventing_an_action(Vertx vertx,
                                                                VertxTestContext ctx) {
    fixture(vertx, textReply("Ticket raised; nothing further to do."), new AtomicReference<>())
      .compose(port -> new OpenAiLlmClient(vertx, "http://localhost:" + port,
              "sk-test", "gpt-4o", List.of(NOTIFY), prompt(List.of()))
          .decideNext(new JsonObject(), new JsonObject().put("step", 3)))
      .onComplete(ctx.succeeding(command -> ctx.verify(() -> {
        assertEquals("FINISH", command.getString("intent"));
        assertEquals("Ticket raised; nothing further to do.", command.getString("message"));
        assertTrue(command.getBoolean("stop"));
        assertNull(command.getString("tool"));
        ctx.completeNow();
      })));
  }

  @Test
  void preloaded_skills_are_in_the_prompt_and_no_activation_tool_is_offered(
      Vertx vertx, VertxTestContext ctx) {
    AtomicReference<JsonObject> request = new AtomicReference<>();
    fixture(vertx, textReply("done"), request)
      .compose(port -> new OpenAiLlmClient(vertx, "http://localhost:" + port, "sk-test",
              "gpt-4o", List.of(NOTIFY),
              prompt(List.of("routing"), skill("routing", "Route CRITICAL to pagerduty.")))
          .decideNext(new JsonObject(), new JsonObject().put("step", 0)))
      .onComplete(ctx.succeeding(command -> ctx.verify(() -> {
        String system = systemPrompt(request.get());
        assertTrue(system.startsWith("You are the test agent."));
        assertTrue(system.contains("<skill_content name=\"routing\">\nRoute CRITICAL to pagerduty."));
        assertFalse(system.contains("<available_skills>"));
        JsonArray tools = request.get().getJsonArray("tools");
        assertEquals(1, tools.size());
        assertEquals("comms_notify", tools.getJsonObject(0).getJsonObject("function")
            .getString("name"));
        ctx.completeNow();
      })));
  }

  @Test
  void activatable_skills_are_listed_and_offered_through_activate_skill(Vertx vertx,
                                                                       VertxTestContext ctx) {
    AtomicReference<JsonObject> request = new AtomicReference<>();
    fixture(vertx, toolCall("activate_skill", "{\"name\":\"sanctions\"}"), request)
      .compose(port -> new OpenAiLlmClient(vertx, "http://localhost:" + port, "sk-test",
              "gpt-4o", List.of(NOTIFY),
              prompt(List.of(), skill("sanctions", "Check the OFAC list.")))
          .decideNext(new JsonObject(), new JsonObject().put("step", 0)))
      .onComplete(ctx.succeeding(command -> ctx.verify(() -> {
        assertEquals("ACTIVATE_SKILL", command.getString("intent"));
        assertEquals("sanctions", command.getString("skill"));
        assertFalse(command.getBoolean("stop"));

        String system = systemPrompt(request.get());
        assertTrue(system.contains("<available_skills>"));
        assertTrue(system.contains("<name>sanctions</name>"));
        assertFalse(system.contains("Check the OFAC list."),
            "an unactivated skill's body must not be in the prompt");

        JsonObject activate = request.get().getJsonArray("tools").getJsonObject(1)
            .getJsonObject("function");
        assertEquals("activate_skill", activate.getString("name"));
        assertEquals(new JsonArray().add("sanctions"), activate.getJsonObject("parameters")
            .getJsonObject("properties").getJsonObject("name").getJsonArray("enum"));
        ctx.completeNow();
      })));
  }

  @Test
  void activated_skill_body_is_added_and_it_is_no_longer_offered(Vertx vertx,
                                                                 VertxTestContext ctx) {
    AtomicReference<JsonObject> request = new AtomicReference<>();
    JsonObject state = new JsonObject().put("step", 1)
        .put(AgentPrompt.ACTIVE_SKILLS, new JsonArray().add("sanctions"));
    fixture(vertx, textReply("done"), request)
      .compose(port -> new OpenAiLlmClient(vertx, "http://localhost:" + port, "sk-test",
              "gpt-4o", List.of(NOTIFY),
              prompt(List.of(), skill("sanctions", "Check the OFAC list.")))
          .decideNext(new JsonObject(), state))
      .onComplete(ctx.succeeding(command -> ctx.verify(() -> {
        String system = systemPrompt(request.get());
        assertTrue(system.contains("<skill_content name=\"sanctions\">\nCheck the OFAC list."));
        assertFalse(system.contains("<available_skills>"));
        assertEquals(1, request.get().getJsonArray("tools").size());
        ctx.completeNow();
      })));
  }

  @Test
  void a_tool_may_not_use_the_reserved_activation_name(Vertx vertx) {
    AgentTool clash = new AgentTool() {
      @Override public String name() { return "activate_skill"; }
      @Override public Future<JsonObject> invoke(JsonObject args, AgentContext context) {
        return Future.succeededFuture(new JsonObject());
      }
    };
    assertThrows(IllegalArgumentException.class, () -> new OpenAiLlmClient(vertx,
        "http://localhost:1", "sk", "m", List.of(clash), prompt(List.of())));
  }

  private static AgentTool named(String name) {
    return new AgentTool() {
      @Override public String name() { return name; }
      @Override public Future<JsonObject> invoke(JsonObject args, AgentContext context) {
        return Future.succeededFuture(new JsonObject());
      }
    };
  }

  @Test
  void tool_names_that_sanitize_to_one_api_name_are_rejected(Vertx vertx) {
    var err = assertThrows(IllegalArgumentException.class, () -> new OpenAiLlmClient(vertx,
        "http://localhost:1", "sk", "m",
        List.of(named("refdata.lei"), named("refdata_lei")), prompt(List.of())));
    assertEquals("Tool names 'refdata.lei' and 'refdata_lei' are both sent to the OpenAI API "
        + "as 'refdata_lei'", err.getMessage());
  }

  @Test
  void tool_names_the_api_cannot_accept_are_rejected(Vertx vertx) {
    for (String name : List.of("refdata/lei", "x".repeat(65), "")) {
      assertThrows(IllegalArgumentException.class, () -> new OpenAiLlmClient(vertx,
          "http://localhost:1", "sk", "m", List.of(named(name)), prompt(List.of())), name);
    }
    assertDoesNotThrow(() -> new OpenAiLlmClient(vertx, "http://localhost:1", "sk", "m",
        List.of(named("x".repeat(64)), named("data.lookup-v2")), prompt(List.of())));
  }

  @Test
  void read_skill_file_is_offered_only_for_loaded_skills_with_files(Vertx vertx,
                                                                   VertxTestContext ctx) {
    Skill withFiles = skill("sanctions", "See references/ofac.md.")
        .withFiles(java.util.Map.of("references/ofac.md", "OFAC"));
    AtomicReference<JsonObject> before = new AtomicReference<>();
    AtomicReference<JsonObject> after = new AtomicReference<>();
    AgentPrompt prompt = prompt(List.of(), withFiles);
    JsonObject call = toolCall("read_skill_file",
        "{\"skill\":\"sanctions\",\"path\":\"references/ofac.md\"}");
    fixture(vertx, textReply("x"), before)
      .compose(port -> new OpenAiLlmClient(vertx, "http://localhost:" + port, "sk-test",
              "gpt-4o", List.of(NOTIFY), prompt)
          .decideNext(new JsonObject(), new JsonObject().put("step", 0)))
      .compose(ignored -> fixture(vertx, call, after))
      .compose(port -> new OpenAiLlmClient(vertx, "http://localhost:" + port, "sk-test",
              "gpt-4o", List.of(NOTIFY), prompt)
          .decideNext(new JsonObject(), new JsonObject().put("step", 1)
              .put(AgentPrompt.ACTIVE_SKILLS, new JsonArray().add("sanctions"))))
      .onComplete(ctx.succeeding(command -> ctx.verify(() -> {
        assertFalse(before.get().encode().contains("read_skill_file"),
            "not offered before the skill is loaded");
        JsonObject readTool = after.get().getJsonArray("tools").stream()
            .map(JsonObject.class::cast)
            .map(t -> t.getJsonObject("function"))
            .filter(f -> "read_skill_file".equals(f.getString("name")))
            .findFirst().orElseThrow();
        assertEquals(new JsonArray().add("sanctions"), readTool.getJsonObject("parameters")
            .getJsonObject("properties").getJsonObject("skill").getJsonArray("enum"));
        assertTrue(systemPrompt(after.get()).contains("<file>references/ofac.md</file>"));
        assertEquals("READ_SKILL_FILE", command.getString("intent"));
        assertEquals("sanctions", command.getString("skill"));
        assertEquals("references/ofac.md", command.getString("path"));
        ctx.completeNow();
      })));
  }
}
