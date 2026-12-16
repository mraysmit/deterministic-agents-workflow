package dev.mars.agent.hook;

import dev.mars.agent.runner.PreToolHook;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Pre-tool hook {@code classification-follows-data}: refuses a
 * {@code case.classify} call that breaks one of the failure-classification
 * skill's rules that are arithmetic on the trade data rather than judgement.
 * Live runs showed the model getting these wrong in a few runs in ten even
 * when it had stated the figures itself.
 *
 * <ul>
 *   <li><b>Exposure threshold.</b> Exposure is the {@code discrepancy} for an
 *       amount mismatch, nothing for a {@code MATCHED} trade, and otherwise
 *       the settlement {@code amount}. At $500k or more the severity must be
 *       HIGH or CRITICAL. Amounts in another currency are taken at face value,
 *       as the skill says.</li>
 *   <li><b>Deadline not passed.</b> While {@code settlement.hoursRemaining}
 *       is above zero the deadline is at risk, not missed, so the category
 *       may not be {@code Regulatory}.</li>
 * </ul>
 *
 * <p>The data is the latest successful {@code data.lookup} in the trail. A
 * call made before any lookup, or after one that returned no
 * {@code settlement} section, is not checked.
 */
public final class ClassificationFollowsDataHook implements PreToolHook {

  public static final String CLASSIFY_TOOL = TicketRequiredStopHook.CLASSIFY_TOOL;
  public static final String LOOKUP_TOOL = "data.lookup";
  static final long HIGH_EXPOSURE = 500_000;
  private static final Set<String> BELOW_HIGH = Set.of("LOW", "MEDIUM");

  @Override
  public Optional<String> check(String tool, JsonObject args, JsonArray trail) {
    if (!CLASSIFY_TOOL.equals(tool)) return Optional.empty();
    JsonObject settlement = latestSettlement(trail);
    if (settlement == null) return Optional.empty();

    String severity = args.getString("severity", "").toUpperCase(Locale.ROOT);
    String status = settlement.getString("status", "");
    double exposure = switch (status) {
      case "MATCHED" -> 0;
      case "AMOUNT_MISMATCH" -> number(settlement, "discrepancy");
      default -> number(settlement, "amount");
    };
    if (exposure >= HIGH_EXPOSURE && BELOW_HIGH.contains(severity)) {
      return Optional.of(String.format(Locale.ROOT, "the exposure is %,.0f %s (%s, settlement "
              + "status %s), which is $500k or more, so the severity must be HIGH or CRITICAL, "
              + "not %s. Classify again.", exposure, settlement.getString("currency", "USD"),
          status.equals("AMOUNT_MISMATCH") ? "the discrepancy" : "the settlement amount",
          status, severity));
    }

    Object hours = settlement.getValue("hoursRemaining");
    if ("Regulatory".equalsIgnoreCase(args.getString("category"))
        && hours instanceof Number remaining && remaining.doubleValue() > 0) {
      return Optional.of("settlement.hoursRemaining is " + remaining + ", so the regulatory "
          + "deadline is at risk, not missed: classify it as Settlement, not Regulatory.");
    }
    return Optional.empty();
  }

  private static JsonObject latestSettlement(JsonArray trail) {
    JsonObject settlement = null;
    for (int i = 0; i < trail.size(); i++) {
      JsonObject entry = trail.getJsonObject(i);
      JsonObject command = entry.getJsonObject("command", new JsonObject());
      JsonObject result = entry.getJsonObject("toolResult");
      if ("CALL_TOOL".equals(command.getString("intent"))
          && LOOKUP_TOOL.equals(command.getString("tool"))
          && result != null && "found".equals(result.getString("status"))) {
        JsonObject found = result.getJsonObject("data", new JsonObject())
            .getJsonObject("settlement");
        if (found != null) settlement = found;
      }
    }
    return settlement;
  }

  private static double number(JsonObject json, String field) {
    return json.getValue(field) instanceof Number n ? n.doubleValue() : 0;
  }
}
