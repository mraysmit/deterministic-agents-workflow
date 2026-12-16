package dev.mars.agent.hook;

import dev.mars.agent.config.PreToolHookFactory;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TicketMatchesClassificationHookTest {

  private final TicketMatchesClassificationHook hook = new TicketMatchesClassificationHook();

  private static JsonObject classify(String category, String severity, boolean ok) {
    return new JsonObject()
        .put("command", new JsonObject().put("intent", "CALL_TOOL").put("tool", "case.classify")
            .put("args", new JsonObject().put("category", category).put("severity", severity)))
        .put("toolResult", ok ? new JsonObject().put("status", "classified")
            : new JsonObject().put("isError", true));
  }

  private static JsonObject ticket(String category, String severity) {
    JsonObject args = new JsonObject().put("tradeId", "T-1").put("category", category)
        .put("summary", "s");
    if (severity != null) args.put("severity", severity);
    return args;
  }

  private Optional<String> check(JsonObject args, JsonObject... trail) {
    return hook.check("case.raiseTicket", args, new JsonArray(List.of((Object[]) trail)));
  }

  @Test
  void allows_a_ticket_that_matches_the_classification() {
    assertEquals(Optional.empty(),
        check(ticket("ReferenceData", "HIGH"), classify("ReferenceData", "HIGH", true)));
    assertEquals(Optional.empty(),
        check(ticket("ReferenceData", "high"), classify("ReferenceData", "HIGH", true)));
  }

  @Test
  void refuses_a_ticket_whose_category_or_severity_differs() {
    Optional<String> reason = check(ticket("Settlement", "HIGH"),
        classify("ReferenceData", "HIGH", true));
    assertEquals(Optional.of("the ticket must match the classification: category "
        + "ReferenceData, severity HIGH (the call had category Settlement, severity HIGH). "
        + "Raise it with those values, or call case.classify again if the classification is "
        + "wrong."), reason);
    assertTrue(check(ticket("ReferenceData", "MEDIUM"),
        classify("ReferenceData", "HIGH", true)).isPresent());
  }

  @Test
  void refuses_a_ticket_without_a_severity() {
    assertTrue(check(ticket("ReferenceData", null),
        classify("ReferenceData", "HIGH", true)).isPresent());
  }

  @Test
  void refuses_a_ticket_before_any_successful_classification() {
    assertEquals(Optional.of("the case has not been classified. Call case.classify first, "
        + "then raise the ticket with its category and severity."),
        check(ticket("ReferenceData", "HIGH"), classify("ReferenceData", "HIGH", false)));
  }

  @Test
  void the_latest_successful_classification_counts() {
    assertEquals(Optional.empty(), check(ticket("Settlement", "MEDIUM"),
        classify("ReferenceData", "HIGH", true), classify("Settlement", "MEDIUM", true),
        classify("Duplicate", "LOW", false)));
  }

  @Test
  void other_tools_pass_unchecked() {
    assertEquals(Optional.empty(), hook.check("comms.notify", new JsonObject(), new JsonArray()));
  }

  @Test
  void factory_creates_it_and_needs_both_tools() {
    var hooks = PreToolHookFactory.create(List.of("ticket-matches-classification"),
        Set.of("case.classify", "case.raiseTicket"));
    assertTrue(hooks.get(0) instanceof TicketMatchesClassificationHook);
    var missing = assertThrows(IllegalArgumentException.class,
        () -> PreToolHookFactory.create(List.of("ticket-matches-classification"),
            Set.of("case.classify")));
    assertTrue(missing.getMessage().startsWith("Pre-tool hook ticket-matches-classification needs the agent to be allowed "
        + "tool case.raiseTicket"));
    var unknown = assertThrows(IllegalArgumentException.class,
        () -> PreToolHookFactory.create(List.of("nope"), Set.of()));
    assertEquals("Unknown pre-tool hook: nope", unknown.getMessage());
  }
}
