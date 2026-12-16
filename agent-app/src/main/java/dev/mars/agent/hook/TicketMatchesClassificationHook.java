package dev.mars.agent.hook;

import dev.mars.agent.runner.PreToolHook;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.Optional;

/**
 * Pre-tool hook {@code ticket-matches-classification}: a {@code case.raiseTicket}
 * call must carry the category and severity of the case's latest successful
 * {@code case.classify}, so a ticket never contradicts the classification
 * that routed it. A ticket raised before any classification is refused too.
 *
 * <p>The ticket schema leaves {@code severity} optional, for callers outside
 * the agent such as MCP clients; for the agent this hook makes it required.
 * Other tools pass unchecked.
 */
public final class TicketMatchesClassificationHook implements PreToolHook {

  public static final String CLASSIFY_TOOL = TicketRequiredStopHook.CLASSIFY_TOOL;
  public static final String TICKET_TOOL = TicketRequiredStopHook.TICKET_TOOL;

  @Override
  public Optional<String> check(String tool, JsonObject args, JsonArray trail) {
    if (!TICKET_TOOL.equals(tool)) return Optional.empty();

    JsonObject classified = null;
    for (int i = 0; i < trail.size(); i++) {
      JsonObject entry = trail.getJsonObject(i);
      JsonObject command = entry.getJsonObject("command", new JsonObject());
      JsonObject result = entry.getJsonObject("toolResult");
      if ("CALL_TOOL".equals(command.getString("intent"))
          && CLASSIFY_TOOL.equals(command.getString("tool"))
          && result != null && !result.getBoolean("isError", false)) {
        classified = command.getJsonObject("args", new JsonObject());
      }
    }
    if (classified == null) {
      return Optional.of("the case has not been classified. Call " + CLASSIFY_TOOL
          + " first, then raise the ticket with its category and severity.");
    }

    String category = classified.getString("category");
    String severity = classified.getString("severity");
    if (!equalsIgnoreCase(category, args.getString("category"))
        || !equalsIgnoreCase(severity, args.getString("severity"))) {
      return Optional.of("the ticket must match the classification: category " + category
          + ", severity " + severity + " (the call had category " + args.getString("category")
          + ", severity " + args.getString("severity") + "). Raise it with those values, or "
          + "call " + CLASSIFY_TOOL + " again if the classification is wrong.");
    }
    return Optional.empty();
  }

  private static boolean equalsIgnoreCase(String a, String b) {
    return a != null && a.equalsIgnoreCase(b);
  }
}
