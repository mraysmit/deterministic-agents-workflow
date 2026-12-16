package dev.mars.agent.hook;

import dev.mars.agent.runner.StopHook;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.Locale;
import java.util.Optional;

/**
 * Stop hook {@code ticket-required}: once a case has been classified, the
 * agent may not finish until it has raised a ticket. The agent has no tool
 * that fixes anything, so a case without a ticket, at any severity, is a case
 * nobody will fix. This is the escalation-routing skill's "always raise a
 * ticket", made a rule the runner enforces rather than an instruction the
 * model may skip.
 *
 * <p>Only successful calls count: a classification or ticket whose result
 * is an error does not. A case that was never classified is left to
 * {@link ClassificationRequiredStopHook}.
 */
public final class TicketRequiredStopHook implements StopHook {

  public static final String CLASSIFY_TOOL = "case.classify";
  public static final String TICKET_TOOL = "case.raiseTicket";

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
    if (severity != null && !ticketRaised) {
      return Optional.of("the case is classified " + severity + ", and every classified "
          + "case needs a ticket. Call " + TICKET_TOOL + " for it, then finish.");
    }
    return Optional.empty();
  }
}
