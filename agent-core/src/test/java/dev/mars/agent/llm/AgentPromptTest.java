package dev.mars.agent.llm;

import dev.mars.agent.definition.AgentDefinition;
import dev.mars.agent.skills.AgentSkills;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AgentPromptTest {

  private static final AgentPrompt PROMPT = new AgentPrompt(
      new AgentDefinition("a", "d", null, null, null, null, null, "You are A.", "t"),
      AgentSkills.none());

  @Test
  void system_prompt_is_the_definition_body_plus_the_loop_contract() {
    String system = PROMPT.systemPrompt(new JsonObject());
    assertTrue(system.startsWith("You are A.\n"));
    assertTrue(system.contains("reply with a short summary"));
    assertFalse(system.contains("<available_skills>"), "no catalog when there are no skills");
  }

  @Test
  void user_message_renders_the_event_and_every_kind_of_turn() {
    JsonObject state = new JsonObject().put("step", 2).put("maxTurns", 10)
        .put("trail", new JsonArray()
            .add(new JsonObject()
                .put("command", new JsonObject().put("intent", "CALL_TOOL")
                    .put("tool", "x.tool").put("args", new JsonObject().put("k", "v")))
                .put("toolResult", new JsonObject().put("ok", true)))
            .add(new JsonObject()
                .put("command", new JsonObject().put("intent", "ACTIVATE_SKILL").put("skill", "s"))
                .put("toolResult", new JsonObject().put("status", "activated"))));

    String message = PROMPT.userMessage(new JsonObject().put("id", "E-1"), state);
    assertTrue(message.contains("\"id\" : \"E-1\""));
    assertTrue(message.contains("- Tool: `x.tool`"));
    assertTrue(message.contains("- Args: {\"k\":\"v\"}"));
    assertTrue(message.contains("- Activated skill: `s`"));
    assertTrue(message.endsWith("This is turn 3 of at most 10."));
  }

  @Test
  void a_blocked_finish_shows_the_reply_and_why_the_case_is_not_done() {
    JsonObject state = new JsonObject().put("trail", new JsonArray().add(new JsonObject()
        .put("command", new JsonObject().put("intent", "FINISH").put("message", "All handled."))
        .put(AgentPrompt.STOP_BLOCKED, "step two is still missing.")));
    String message = PROMPT.userMessage(new JsonObject(), state);
    assertTrue(message.contains("- Replied to finish the case:\nAll handled.\n"));
    assertTrue(message.contains("- Not finished. The case is not done yet: step two is still missing."));
    assertFalse(message.contains("- Tool: `?`"), "a reply is not shown as a tool call");
  }

  @Test
  void a_read_file_turn_shows_the_content_not_escaped_json() {
    JsonObject state = new JsonObject().put("trail", new JsonArray().add(new JsonObject()
        .put("command", new JsonObject().put("intent", "READ_SKILL_FILE")
            .put("skill", "s").put("path", "references/a.md"))
        .put("toolResult", new JsonObject().put("content", "line 1\nline 2"))));
    String message = PROMPT.userMessage(new JsonObject(), state);
    assertTrue(message.contains("<file path=\"references/a.md\">\nline 1\nline 2\n</file>"));
    assertFalse(message.contains("\"content\""), "content is not repeated as JSON");
  }

  @Test
  void runtime_prompt_text_contains_no_domain_wording() {
    String all = PROMPT.systemPrompt(new JsonObject())
        + PROMPT.userMessage(new JsonObject(), new JsonObject());
    for (String word : new String[] {"trade", "Trade", "tradeId", "settlement", "ticket"}) {
      assertFalse(all.contains(word), "agent-core prompt text must not mention '" + word + "'");
    }
  }
}
