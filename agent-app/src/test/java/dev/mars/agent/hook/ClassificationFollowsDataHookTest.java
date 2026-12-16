package dev.mars.agent.hook;

import dev.mars.agent.config.PreToolHookFactory;
import dev.mars.agent.runner.AgentContext;
import dev.mars.agent.tool.LookupTool;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Checked against the real reference data, as {@code data.lookup} returns it. */
class ClassificationFollowsDataHookTest {

  private final ClassificationFollowsDataHook hook = new ClassificationFollowsDataHook();

  private static JsonArray lookedUp(String tradeId, String... fields) {
    JsonObject args = new JsonObject().put("tradeId", tradeId);
    if (fields.length > 0) args.put("fields", new JsonArray(List.of((Object[]) fields)));
    JsonObject result = new LookupTool()
        .invoke(args, new AgentContext("c", tradeId, new JsonObject())).result();
    return new JsonArray().add(new JsonObject()
        .put("command", new JsonObject().put("intent", "CALL_TOOL").put("tool", "data.lookup")
            .put("args", args))
        .put("toolResult", result));
  }

  private Optional<String> classify(JsonArray trail, String category, String severity) {
    return hook.check("case.classify",
        new JsonObject().put("category", category).put("severity", severity), trail);
  }

  @Test
  void refuses_a_severity_below_high_for_an_unsettled_trade_of_500k_or_more() {
    Optional<String> reason = classify(lookedUp("T-300"), "ReferenceData", "MEDIUM");
    assertEquals(Optional.of("the exposure is 1,982,500 USD (the settlement amount, settlement "
        + "status UNMATCHED), which is $500k or more, so the severity must be HIGH or "
        + "CRITICAL, not MEDIUM. Classify again."), reason);
    assertTrue(classify(lookedUp("T-600"), "Duplicate", "low").isPresent());
    assertEquals(Optional.empty(), classify(lookedUp("T-300"), "ReferenceData", "HIGH"));
    assertEquals(Optional.empty(), classify(lookedUp("T-600"), "Duplicate", "CRITICAL"));
  }

  @Test
  void an_amount_mismatch_is_measured_by_its_discrepancy() {
    // $1.36M settles, but only the $4,125 discrepancy is wrong: MEDIUM is right.
    assertEquals(Optional.empty(), classify(lookedUp("T-500"), "Settlement", "MEDIUM"));
  }

  @Test
  void a_matched_trade_has_no_exposure() {
    assertEquals(Optional.empty(), classify(lookedUp("T-1100"), "ReferenceData", "LOW"));
  }

  @Test
  void refuses_regulatory_while_the_deadline_is_still_ahead() {
    assertEquals(Optional.of("settlement.hoursRemaining is 3.5, so the regulatory deadline is "
        + "at risk, not missed: classify it as Settlement, not Regulatory."),
        classify(lookedUp("T-700"), "Regulatory", "HIGH"));
    assertEquals(Optional.empty(), classify(lookedUp("T-700"), "Settlement", "HIGH"));
  }

  @Test
  void without_settlement_data_nothing_is_checked() {
    assertEquals(Optional.empty(), classify(new JsonArray(), "ReferenceData", "LOW"));
    assertEquals(Optional.empty(), classify(lookedUp("T-99"), "ReferenceData", "LOW"));
    assertEquals(Optional.empty(),
        classify(lookedUp("T-300", "counterparty"), "ReferenceData", "LOW"));
  }

  @Test
  void other_tools_pass_unchecked() {
    assertEquals(Optional.empty(), hook.check("case.raiseTicket",
        new JsonObject().put("severity", "LOW"), lookedUp("T-300")));
  }

  @Test
  void factory_creates_it_and_needs_lookup_and_classify() {
    assertTrue(PreToolHookFactory.create(List.of("classification-follows-data"),
        Set.of("case.classify", "data.lookup")).get(0) instanceof ClassificationFollowsDataHook);
    assertThrows(IllegalArgumentException.class,
        () -> PreToolHookFactory.create(List.of("classification-follows-data"),
            Set.of("case.classify")));
  }
}
