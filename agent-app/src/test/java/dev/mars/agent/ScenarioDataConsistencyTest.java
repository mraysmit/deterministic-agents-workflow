package dev.mars.agent;

import dev.mars.agent.demo.LeiRegistryTool;
import dev.mars.agent.demo.SsiTool;
import dev.mars.agent.config.HandlerConfig;
import dev.mars.agent.config.PipelineConfigLoader;
import dev.mars.agent.tool.LookupTool;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The same trades are described in three places, and the model sees two of
 * them in every run: the Workflow UI posts a scenario's fields from
 * {@code webroot/scenarios.json} as the failure event, {@code data.lookup}
 * returns {@code trades/reference-data.json}, and the UI shows the upstream
 * trade XML in {@code trades/}. This test keeps them describing the same
 * trade, and keeps the demo MCP servers' registry and SSI data in step with
 * the reference data.
 */
public class ScenarioDataConsistencyTest {

  private static String resource(String path) {
    try (InputStream in = ScenarioDataConsistencyTest.class.getClassLoader()
        .getResourceAsStream(path)) {
      assertNotNull(in, "missing resource " + path);
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new AssertionError("cannot read " + path, e);
    }
  }

  private static final JsonObject SCENARIOS = new JsonObject(resource("webroot/scenarios.json"));
  private static final JsonObject REFERENCE = new JsonObject(resource(LookupTool.DATA_RESOURCE));
  private static final JsonObject EXPECTED =
      new JsonObject(resource("trades/expected-outcomes.json"));

  static List<String> tradeIds() {
    List<String> ids = new ArrayList<>();
    for (String key : SCENARIOS.fieldNames()) {
      ids.add(SCENARIOS.getJsonObject(key).getString("tradeId"));
    }
    return ids;
  }

  private static JsonObject scenario(String tradeId) {
    for (String key : SCENARIOS.fieldNames()) {
      JsonObject scenario = SCENARIOS.getJsonObject(key);
      if (tradeId.equals(scenario.getString("tradeId"))) return scenario;
    }
    throw new AssertionError("no scenario for " + tradeId);
  }

  private static Element xml(String tradeId) throws Exception {
    try (InputStream in = ScenarioDataConsistencyTest.class.getClassLoader()
        .getResourceAsStream("trades/" + tradeId + ".xml")) {
      assertNotNull(in, "no trade XML for " + tradeId);
      Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(in);
      return doc.getDocumentElement();
    }
  }

  /** The text of the first {@code path} element, e.g. "settlement/valueDate". */
  private static String text(Element root, String path) {
    Element at = root;
    for (String name : path.split("/")) {
      at = child(at, name);
      if (at == null) fail("no <" + path + "> in trade XML");
    }
    return at.getTextContent().strip();
  }

  private static Element child(Element parent, String name) {
    for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
      if (n instanceof Element e && e.getTagName().equals(name)) return e;
    }
    return null;
  }

  private static void sameAmount(Object expected, String actual, String what) {
    assertEquals(0, new BigDecimal(String.valueOf(expected)).compareTo(new BigDecimal(actual)),
        what + ": " + expected + " vs " + actual);
  }

  @Test
  void the_three_sources_hold_the_same_trades() throws Exception {
    Set<String> fromScenarios = new TreeSet<>(tradeIds());
    Set<String> fromReference = new TreeSet<>(REFERENCE.fieldNames());
    assertEquals(fromScenarios, fromReference);
    for (String id : fromScenarios) xml(id);
  }

  @ParameterizedTest
  @MethodSource("tradeIds")
  void scenario_xml_and_reference_data_describe_the_same_trade(String id) throws Exception {
    JsonObject scenario = scenario(id);
    Element xml = xml(id);
    JsonObject ref = REFERENCE.getJsonObject(id);
    JsonObject trade = ref.getJsonObject("trade");
    JsonObject counterparty = ref.getJsonObject("counterparty");
    JsonObject security = ref.getJsonObject("security");
    JsonObject settlement = ref.getJsonObject("settlement");

    assertEquals(id, text(xml, "header/tradeId"));
    assertEquals(scenario.getString("reason"), text(xml, "header/failureReason"), id);

    assertEquals(scenario.getString("counterparty"), counterparty.getString("name"), id);
    assertEquals(counterparty.getString("name"), text(xml, "counterparty/name"), id);
    assertEquals(counterparty.getString("lei"), text(xml, "counterparty/lei"), id);
    assertEquals(counterparty.getString("jurisdiction"), text(xml, "counterparty/jurisdiction"),
        id);

    assertEquals(scenario.getString("instrument"), security.getString("name"), id);
    assertEquals(security.getString("name"), text(xml, "tradeDetails/instrument/name"), id);
    String xmlIsin = text(xml, "tradeDetails/instrument/isin");
    assertEquals(security.getString("isin"), xmlIsin.isEmpty() ? "MISSING" : xmlIsin, id);

    assertEquals(scenario.getString("currency"), trade.getString("currency"), id);
    assertEquals(trade.getString("currency"),
        child(child(xml, "tradeDetails"), "notional").getAttribute("currency"), id);
    sameAmount(scenario.getString("notional"), String.valueOf(trade.getValue("notional")),
        id + " scenario notional");
    sameAmount(trade.getValue("notional"), text(xml, "tradeDetails/notional"), id + " notional");
    assertEquals(trade.getString("tradeDate"), text(xml, "tradeDetails/tradeDate"), id);
    assertEquals(scenario.getString("book"), trade.getString("book"), id);
    assertEquals(trade.getString("book"), text(xml, "book"), id);

    assertEquals(scenario.getString("settlementDate"), settlement.getString("valueDate"), id);
    assertEquals(settlement.getString("valueDate"), text(xml, "settlement/valueDate"), id);
    assertEquals(settlement.getString("placeOfSettlement"),
        text(xml, "settlement/placeOfSettlement"), id);
    assertEquals(settlement.getString("status"), text(xml, "settlement/status"), id);
    sameAmount(settlement.getValue("amount"), text(xml, "settlement/settlementAmount"),
        id + " settlement amount");
    assertEquals(settlement.getString("currency"),
        child(child(xml, "settlement"), "settlementAmount").getAttribute("currency"), id);
  }

  @ParameterizedTest
  @MethodSource("tradeIds")
  void dates_fall_on_business_days_in_order(String id) {
    JsonObject ref = REFERENCE.getJsonObject(id);
    LocalDate traded = LocalDate.parse(ref.getJsonObject("trade").getString("tradeDate"));
    LocalDate value = LocalDate.parse(ref.getJsonObject("settlement").getString("valueDate"));
    for (LocalDate date : List.of(traded, value)) {
      assertFalse(date.getDayOfWeek() == DayOfWeek.SATURDAY
          || date.getDayOfWeek() == DayOfWeek.SUNDAY, id + ": " + date + " is a weekend");
    }
    assertTrue(value.isAfter(traded), id + ": value date before trade date");
  }

  @ParameterizedTest
  @MethodSource("tradeIds")
  void counterparty_leis_are_well_formed(String id) {
    String lei = REFERENCE.getJsonObject(id).getJsonObject("counterparty").getString("lei");
    if (lei.equals("MISSING") || lei.startsWith("INVALID")) return; // the scenario's failure
    assertTrue(isValidLei(lei), id + ": " + lei + " fails the ISO 17442 check");
  }

  @Test
  void the_lei_registry_agrees_with_the_reference_data() {
    LeiRegistryTool registry = new LeiRegistryTool();
    for (String id : REFERENCE.fieldNames()) {
      JsonObject counterparty = REFERENCE.getJsonObject(id).getJsonObject("counterparty");
      String lei = counterparty.getString("lei");
      if (lei.equals("MISSING") || lei.startsWith("INVALID")) continue;
      JsonArray records = registry.invoke(new JsonObject().put("lei", lei), null).result()
          .getJsonArray("records");
      assertEquals(1, records.size(), id + ": " + lei + " is not in the LEI registry");
      JsonObject record = records.getJsonObject(0);
      assertEquals(counterparty.getString("name"), record.getString("legalName"), id);
      assertEquals(counterparty.getString("jurisdiction"), record.getString("jurisdiction"), id);
    }
  }

  @Test
  void t900_carried_the_instructions_that_were_replaced_after_its_trade_date() {
    JsonObject ref = REFERENCE.getJsonObject("T-900");
    JsonObject carried = ref.getJsonObject("settlement").getJsonObject("instructions");
    LocalDate traded = LocalDate.parse(ref.getJsonObject("trade").getString("tradeDate"));
    JsonArray ssis = new SsiTool().invoke(new JsonObject()
            .put("counterparty", ref.getJsonObject("counterparty").getString("lei"))
            .put("currency", ref.getJsonObject("settlement").getString("currency")), null)
        .result().getJsonArray("instructions");

    JsonObject active = ssis.getJsonObject(0);
    JsonObject replaced = ssis.getJsonObject(1);
    assertEquals("ACTIVE", active.getString("status"));
    assertEquals("SUPERSEDED", replaced.getString("status"));
    assertEquals(carried.getString("beneficiaryBic"), replaced.getString("beneficiaryBic"));
    assertEquals(carried.getString("agentBic"), replaced.getString("agentBic"));
    assertEquals(carried.getString("account"), replaced.getString("account"));
    assertTrue(LocalDate.parse(active.getString("effectiveFrom")).isAfter(traded));
    assertFalse(carried.getString("beneficiaryBic").equals(active.getString("beneficiaryBic")));
  }

  /**
   * Every scenario that reaches the agent has an intended outcome, and the
   * outcome follows the escalation-routing skill: the category and severity
   * decide the team, the severity decides the channel.
   */
  @Test
  void every_agent_scenario_has_an_expected_outcome_that_follows_the_routing_rules() {
    Set<String> handled = PipelineConfigLoader.load("pipeline.yaml").handlers().stream()
        .map(HandlerConfig::reason).collect(java.util.stream.Collectors.toSet());
    Set<String> agentTrades = new TreeSet<>();
    for (String key : SCENARIOS.fieldNames()) {
      JsonObject scenario = SCENARIOS.getJsonObject(key);
      if (!handled.contains(scenario.getString("reason"))) {
        agentTrades.add(scenario.getString("tradeId"));
      }
    }
    assertEquals(agentTrades, new TreeSet<>(EXPECTED.fieldNames()));
    for (String id : agentTrades) {
      JsonObject expected = EXPECTED.getJsonObject(id);
      String category = expected.getString("category");
      String severity = expected.getString("severity");
      assertEquals(switch (severity) {
        case "LOW", "MEDIUM" -> "email";
        case "HIGH" -> "Symphony";
        default -> "pagerduty";
      }, expected.getString("channel"), id);
      assertEquals(switch (category) {
        case "Settlement" -> severity.equals("HIGH") || severity.equals("CRITICAL")
            ? "SeniorOperations" : "Operations";
        case "Duplicate" -> "TradingDesk";
        case "Compliance", "Regulatory" -> "Compliance";
        case "CreditRisk" -> "RiskManagement";
        default -> category;
      }, expected.getString("team"), id);
    }
  }

  /** ISO 17442: 20 characters, and the number they spell is 1 modulo 97. */
  public static boolean isValidLei(String lei) {
    if (lei == null || !lei.matches("[0-9A-Z]{18}[0-9]{2}")) return false;
    StringBuilder digits = new StringBuilder();
    for (char c : lei.toCharArray()) {
      digits.append(Character.isDigit(c) ? String.valueOf(c) : String.valueOf(c - 'A' + 10));
    }
    return new BigInteger(digits.toString()).mod(BigInteger.valueOf(97)).intValue() == 1;
  }
}
