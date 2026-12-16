package dev.mars.agent.hook;

import dev.mars.agent.runner.StopHook;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.Optional;

/**
 * Stop hook {@code classification-required}: the agent may not finish a case
 * until {@code case.classify} has succeeded for it. Every route through the
 * skills classifies, and the severity it records decides the rest; without
 * it, {@code ticket-required} has nothing to enforce, so a case that skipped
 * classification could finish with no ticket at any severity.
 */
public final class ClassificationRequiredStopHook implements StopHook {

  public static final String CLASSIFY_TOOL = TicketRequiredStopHook.CLASSIFY_TOOL;

  @Override
  public Optional<String> check(JsonObject event, JsonArray trail) {
    for (int i = 0; i < trail.size(); i++) {
      JsonObject entry = trail.getJsonObject(i);
      JsonObject command = entry.getJsonObject("command", new JsonObject());
      JsonObject result = entry.getJsonObject("toolResult");
      if ("CALL_TOOL".equals(command.getString("intent"))
          && CLASSIFY_TOOL.equals(command.getString("tool"))
          && result != null && !result.getBoolean("isError", false)) {
        return Optional.empty();
      }
    }
    return Optional.of("the case has not been classified. Call " + CLASSIFY_TOOL
        + " with its category and severity, then escalate as the severity requires.");
  }
}
