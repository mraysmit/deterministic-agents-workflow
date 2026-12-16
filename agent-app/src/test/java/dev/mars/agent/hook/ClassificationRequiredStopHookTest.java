package dev.mars.agent.hook;

import dev.mars.agent.config.StopHookFactory;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ClassificationRequiredStopHookTest {

  private final ClassificationRequiredStopHook hook = new ClassificationRequiredStopHook();

  private static JsonObject call(String tool, JsonObject result) {
    return new JsonObject()
        .put("command", new JsonObject().put("intent", "CALL_TOOL").put("tool", tool)
            .put("args", new JsonObject()))
        .put("toolResult", result);
  }

  private static final JsonObject OK = new JsonObject().put("status", "ok");
  private static final JsonObject ERROR = new JsonObject().put("isError", true);
  private static final JsonObject FINISH = new JsonObject()
      .put("command", new JsonObject().put("intent", "FINISH").put("message", "done"));

  private Optional<String> check(JsonObject... entries) {
    JsonArray trail = new JsonArray();
    for (JsonObject entry : entries) trail.add(entry);
    return hook.check(new JsonObject(), trail);
  }

  @Test
  void blocks_a_case_that_was_never_classified() {
    Optional<String> reason = check(call("data.lookup", OK),
        call("events.publish", OK), FINISH);
    assertEquals(Optional.of("the case has not been classified. Call case.classify with its "
        + "category and severity, then escalate as the severity requires."), reason);
  }

  @Test
  void a_failed_classification_does_not_count() {
    assertTrue(check(call("case.classify", ERROR), FINISH).isPresent());
  }

  @Test
  void allows_the_stop_once_the_case_is_classified() {
    assertEquals(Optional.empty(), check(call("data.lookup", OK),
        call("case.classify", OK), FINISH));
  }

  @Test
  void factory_creates_it_and_needs_case_classify() {
    var hooks = StopHookFactory.create(List.of("classification-required", "ticket-required"),
        Set.of("case.classify", "case.raiseTicket"));
    assertTrue(hooks.get(0) instanceof ClassificationRequiredStopHook);
    assertTrue(hooks.get(1) instanceof TicketRequiredStopHook);
    var missing = assertThrows(IllegalArgumentException.class,
        () -> StopHookFactory.create(List.of("classification-required"), Set.of("data.lookup")));
    assertTrue(missing.getMessage().startsWith("Stop hook classification-required needs the "
        + "agent to be allowed tool case.classify"));
  }
}
