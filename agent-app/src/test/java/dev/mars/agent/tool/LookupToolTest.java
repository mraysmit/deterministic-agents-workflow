package dev.mars.agent.tool;

import dev.mars.agent.runner.AgentContext;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LookupToolTest {

  private final LookupTool tool = new LookupTool();

  private static AgentContext ctx() {
    return new AgentContext("corr-1", "case-1", new JsonObject());
  }

  private JsonObject lookup(String tradeId, String... fields) {
    JsonObject args = new JsonObject().put("tradeId", tradeId);
    if (fields.length > 0) args.put("fields", new JsonArray(List.of(fields)));
    return tool.invoke(args, ctx()).result();
  }

  private JsonObject data(String tradeId) {
    JsonObject result = lookup(tradeId);
    assertEquals("found", result.getString("status"));
    return result.getJsonObject("data");
  }

  @Test
  void name_is_data_lookup() {
    assertEquals("data.lookup", tool.name());
  }

  @Test
  void schema_requires_the_trade_id_and_says_to_omit_fields() {
    JsonObject schema = tool.schema();
    assertEquals("object", schema.getString("type"));
    assertTrue(schema.getJsonArray("required").contains("tradeId"));
    assertTrue(schema.getJsonObject("properties").getJsonObject("fields")
        .getString("description").contains("Omit it to get every section"));
  }

  @Test
  void every_record_has_the_four_common_sections() {
    for (String id : List.of("T-100", "T-200", "T-300", "T-400", "T-500", "T-600", "T-700",
        "T-800", "T-900", "T-1000", "T-1100")) {
      JsonObject data = data(id);
      for (String section : List.of("trade", "counterparty", "security", "settlement")) {
        assertTrue(data.containsKey(section), id + " has no " + section);
      }
    }
  }

  @Test
  void an_unknown_trade_is_not_found_rather_than_given_another_trades_data() {
    for (String id : List.of("T-99", "T-599", "T-901", "T-1001", "nonsense")) {
      JsonObject result = lookup(id);
      assertEquals("not_found", result.getString("status"), id);
      assertEquals(id, result.getString("tradeId"));
      assertNull(result.getJsonObject("data"));
    }
  }

  @Test
  void a_fields_filter_returns_the_subset_and_names_every_section() {
    JsonObject result = lookup("T-800", "counterparty");
    JsonObject data = result.getJsonObject("data");
    assertEquals(List.of("counterparty"), List.copyOf(data.fieldNames()));
    assertEquals(new JsonArray().add("trade").add("counterparty").add("security")
        .add("settlement").add("screening"), result.getJsonArray("sections"));
  }

  @Test
  void results_are_copies_that_callers_cannot_corrupt() {
    data("T-300").getJsonObject("counterparty").put("lei", "CHANGED");
    assertEquals("MISSING", data("T-300").getJsonObject("counterparty").getString("lei"));
  }

  @Test
  void t300_has_no_lei_for_the_counterparty() {
    JsonObject data = data("T-300");
    assertEquals("Acme Corp", data.getJsonObject("counterparty").getString("name"));
    assertEquals("MISSING", data.getJsonObject("counterparty").getString("lei"));
    assertEquals(1_982_500, data.getJsonObject("settlement").getInteger("amount"));
  }

  @Test
  void t400_carries_the_surveillance_alerts() {
    JsonObject data = data("T-400");
    JsonObject surveillance = data.getJsonObject("surveillance");
    assertEquals("ALERT_OPEN", surveillance.getString("status"));
    assertEquals(List.of("UNUSUAL_VOLUME", "RAPID_REVERSAL_WITHIN_24H"),
        surveillance.getJsonArray("alerts").stream()
            .map(alert -> ((JsonObject) alert).getString("type")).toList());
    assertEquals("SURVEILLANCE_HOLD", data.getJsonObject("settlement").getString("status"));
  }

  @Test
  void t500_discrepancy_is_exactly_the_fx_rate_difference() {
    JsonObject data = data("T-500");
    JsonObject settlement = data.getJsonObject("settlement");
    JsonObject fx = data.getJsonObject("fx");
    double notional = data.getJsonObject("trade").getDouble("notional");
    assertEquals("AMOUNT_MISMATCH", settlement.getString("status"));
    assertEquals(notional * fx.getDouble("ourRate"), settlement.getDouble("amount"), 0.005);
    assertEquals(notional * fx.getDouble("counterpartyRate"),
        settlement.getDouble("counterpartyAmount"), 0.005);
    assertEquals(settlement.getDouble("counterpartyAmount") - settlement.getDouble("amount"),
        settlement.getDouble("discrepancy"), 0.005);
  }

  @Test
  void t600_has_a_near_identical_trade_booked_seconds_earlier() {
    JsonObject data = data("T-600");
    assertEquals("PENDING_REVIEW", data.getJsonObject("settlement").getString("status"));
    JsonObject related = data.getJsonArray("relatedTrades").getJsonObject(0);
    assertEquals("T-599", related.getString("tradeId"));
    assertEquals(0.99, related.getDouble("matchScore"));
    assertEquals(data.getJsonObject("counterparty").getString("name"),
        related.getString("counterparty"));
  }

  @Test
  void t700_deadline_is_at_risk_not_missed() {
    JsonObject settlement = data("T-700").getJsonObject("settlement");
    assertEquals("UNMATCHED", settlement.getString("status"));
    assertEquals("SEC Rule 15c6-1 (T+1)", settlement.getString("regulatoryRule"));
    assertTrue(settlement.getDouble("hoursRemaining") > 0);
  }

  @Test
  void t800_is_a_weak_fuzzy_match_on_the_sanctions_list() {
    JsonObject data = data("T-800");
    JsonObject screening = data.getJsonObject("screening");
    assertEquals("FLAGGED", screening.getString("status"));
    assertEquals("FUZZY_NAME", screening.getString("matchType"));
    assertEquals(0.78, screening.getDouble("matchScore"));
    JsonObject context = screening.getJsonObject("additionalContext");
    assertFalse(context.getBoolean("jurisdictionMatch"));
    assertFalse(context.getBoolean("sectorMatch"));
    assertEquals("SCREENING_HOLD", data.getJsonObject("settlement").getString("status"));
  }

  @Test
  void t900_failed_leg_blocks_the_structure_and_shows_the_instructions_used() {
    JsonObject data = data("T-900");
    JsonObject settlement = data.getJsonObject("settlement");
    assertEquals("FAILED", settlement.getString("status"));
    assertEquals("GBAGDEFF", settlement.getJsonObject("instructions").getString("beneficiaryBic"));
    assertEquals("2026-02-27", data.getJsonObject("trade").getString("tradeDate"));
    JsonObject structure = data.getJsonObject("tradeStructure");
    assertEquals("FAILED", structure.getJsonObject("payLeg").getString("status"));
    assertEquals("PENDING", structure.getJsonObject("receiveLeg").getString("status"));
    assertEquals(2, structure.getJsonArray("hedgeTrades").size());
  }

  @Test
  void t1100_is_a_static_data_gap_on_a_trade_that_still_settles() {
    JsonObject data = data("T-1100");
    assertEquals("MISSING", data.getJsonObject("counterparty").getString("bic"));
    assertEquals("MATCHED", data.getJsonObject("settlement").getString("status"));
    assertEquals(List.of("counterparty.bic"),
        data.getJsonObject("staticData").getJsonArray("missingFields").getList());
  }

  @Test
  void t1000_netting_figures_follow_from_the_positions() {
    JsonObject data = data("T-1000");
    JsonObject counterparty = data.getJsonObject("counterparty");
    assertEquals("CCC+", counterparty.getString("rating"));
    assertEquals("BBB-", counterparty.getString("previousRating"));

    List<Long> marks = data.getJsonArray("positions").stream()
        .map(p -> ((JsonObject) p).getLong("markToMarket")).toList();
    long gross = marks.stream().filter(m -> m > 0).mapToLong(Long::longValue).sum();
    long net = marks.stream().mapToLong(Long::longValue).sum();
    JsonObject netting = data.getJsonObject("netting");
    assertEquals(gross, netting.getLong("grossExposure"));
    assertEquals(net, netting.getLong("netExposure"));
    assertEquals(net - netting.getLong("collateralHeld"), netting.getLong("netAfterCollateral"));
  }
}
