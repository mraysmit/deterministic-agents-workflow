package dev.mars.agent.hook;

import dev.mars.agent.runner.StopHook;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Stop hook {@code ticket-required}: once a case has been classified
 * MEDIUM, HIGH or CRITICAL, the agent may not finish until it has raised a
 * ticket. This is the escalation-routing skill's "always raise a ticket for
 * MEDIUM, HIGH, or CRITICAL severity", made a rule the runner enforces
 * rather than an instruction the model may skip.
 *
 * <p>Only successful calls count: a classification or ticket whose result
 * is an error does not. The latest successful classification decides the
 * severity.
 */
public final class TicketRequiredStopHook implements StopHook {

  public static final String CLASSIFY_TOOL = "case.classify";
  public static final String TICKET_TOOL = "case.raiseTicket";
  static final Set<String> TICKET_SEVERITIES = Set.of("MEDIUM", "HIGH", "CRITICAL");

  @Override
  public Optional<String> check(JsonObject event, JsonArray trail) {
    String severity = null;
    boolean ticketRaised = false;
    for (int i = 0; i < trail.size(); i++) {
      JsonObject entry = trail.getJsonObject(i);
      JsonObject command = entry.getJsonObject("command", new JsonObject());
      if (!"CALL_TOOL".equals(command.getString("intent"))) continue;
      JsonObject result = entry.getJsonObject("toolResult");
      if (result == null || result.getBoolean("isError", false)) continue;
      String tool = command.getString("tool", "");
      if (CLASSIFY_TOOL.equals(tool)) {
        severity = command.getJsonObject("args", new JsonObject())
            .getString("severity", "").toUpperCase(Locale.ROOT);
      } else if (TICKET_TOOL.equals(tool)) {
        ticketRaised = true;
      }
    }
    if (severity != null && TICKET_SEVERITIES.contains(severity) && !ticketRaised) {
      return Optional.of("the case is classified " + severity + ", and a ticket is required "
          + "for MEDIUM severity and above. Call " + TICKET_TOOL + " for it, then finish.");
    }
    return Optional.empty();
  }
}
