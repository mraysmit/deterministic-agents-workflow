package dev.mars.agent.hook;

import dev.mars.agent.config.StopHookFactory;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TicketRequiredStopHookTest {

  private final TicketRequiredStopHook hook = new TicketRequiredStopHook();

  private static JsonObject call(String tool, JsonObject args, JsonObject result) {
    return new JsonObject()
        .put("command", new JsonObject().put("intent", "CALL_TOOL").put("tool", tool)
            .put("args", args))
        .put("toolResult", result);
  }

  private static JsonObject classify(String severity) {
    return call("case.classify", new JsonObject().put("severity", severity),
        new JsonObject().put("status", "classified"));
  }

  private static JsonObject ticket(boolean ok) {
    return call("case.raiseTicket", new JsonObject(), ok
        ? new JsonObject().put("status", "created")
        : new JsonObject().put("isError", true).put("error", "Invalid arguments"));
  }

  private static final JsonObject FINISH = new JsonObject()
      .put("command", new JsonObject().put("intent", "FINISH").put("message", "done"));

  private Optional<String> check(JsonObject... entries) {
    JsonArray trail = new JsonArray();
    for (JsonObject entry : entries) trail.add(entry);
    return hook.check(new JsonObject(), trail);
  }

  @Test
  void blocks_a_high_case_without_a_ticket() {
    Optional<String> reason = check(classify("HIGH"), FINISH);
    assertTrue(reason.isPresent());
    assertEquals("the case is classified HIGH, and a ticket is required for MEDIUM severity "
        + "and above. Call case.raiseTicket for it, then finish.", reason.get());
  }

  @Test
  void allows_the_stop_once_a_ticket_is_raised() {
    assertEquals(Optional.empty(), check(classify("CRITICAL"), ticket(true), FINISH));
    assertEquals(Optional.empty(), check(classify("medium"), ticket(true), FINISH));
  }

  @Test
  void a_failed_ticket_does_not_count() {
    assertTrue(check(classify("MEDIUM"), ticket(false), FINISH).isPresent());
  }

  @Test
  void low_and_unclassified_cases_may_finish_without_a_ticket() {
    assertEquals(Optional.empty(), check(classify("LOW"), FINISH));
    assertEquals(Optional.empty(), check(FINISH));
  }

  @Test
  void the_latest_successful_classification_decides() {
    assertEquals(Optional.empty(), check(classify("HIGH"), classify("LOW"), FINISH));
    JsonObject failedReclassify = call("case.classify", new JsonObject().put("severity", "LOW"),
        new JsonObject().put("isError", true));
    assertTrue(check(classify("HIGH"), failedReclassify, FINISH).isPresent());
  }

  @Test
  void factory_creates_the_hook_when_the_agent_has_its_tools() {
    var hooks = StopHookFactory.create(List.of("ticket-required"),
        Set.of("case.classify", "case.raiseTicket", "data.lookup"));
    assertEquals(1, hooks.size());
    assertTrue(hooks.get(0) instanceof TicketRequiredStopHook);
    assertEquals(List.of(), StopHookFactory.create(List.of(), Set.of()));
  }

  @Test
  void factory_rejects_unknown_aliases_and_missing_tools() {
    var unknown = assertThrows(IllegalArgumentException.class,
        () -> StopHookFactory.create(List.of("nope"), Set.of()));
    assertEquals("Unknown stop hook: nope", unknown.getMessage());
    var missing = assertThrows(IllegalArgumentException.class,
        () -> StopHookFactory.create(List.of("ticket-required"), Set.of("case.classify")));
    assertTrue(missing.getMessage().startsWith(
        "Stop hook ticket-required needs the agent to be allowed tool case.raiseTicket"));
  }
}
