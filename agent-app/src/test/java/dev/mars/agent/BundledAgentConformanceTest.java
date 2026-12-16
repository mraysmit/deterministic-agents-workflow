package dev.mars.agent;

import dev.mars.agent.config.PipelineConfig;
import dev.mars.agent.config.PipelineConfigLoader;
import dev.mars.agent.config.ToolFactory;
import dev.mars.agent.definition.AgentDefinition;
import dev.mars.agent.skills.AgentSkills;
import dev.mars.agent.skills.Skill;
import dev.mars.agent.skills.SkillCatalog;
import dev.mars.agent.skills.SkillValidator;
import dev.mars.agent.tool.AgentTool;
import dev.mars.agent.tool.ClassifyTool;
import dev.mars.agent.tool.NotifyTool;
import dev.mars.agent.tool.PublishEventTool;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.core.Vertx;
import io.vertx.junit5.VertxExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Build-time conformance of the bundled agent definition and Agent Skills:
 * every SKILL.md passes the specification's strict checks, and the agent
 * definitions in the bundled pipeline configs load and references only tools and skills
 * that exist.
 */
@ExtendWith(VertxExtension.class)
class BundledAgentConformanceTest {

  @Test
  void every_bundled_skill_conforms_to_the_agent_skills_specification() {
    List<Skill> skills = SkillCatalog.fromClasspath("skills");
    assertFalse(skills.isEmpty(), "no bundled skills found on the classpath");
    List<String> problems = skills.stream()
        .flatMap(skill -> SkillValidator.validate(skill).stream())
        .toList();
    assertEquals(List.of(), problems);
  }

  /** The bundled configs: the default and the demo MCP servers. */
  @ParameterizedTest
  @ValueSource(strings = {"pipeline.yaml", "pipeline-demo-mcp.yaml"})
  void configured_agent_definition_references_existing_tools_and_skills(String config) {
    Vertx vertx = Vertx.vertx();
    PipelineConfig cfg = PipelineConfigLoader.load(config);
    AgentDefinition definition = AgentDefinition.load(cfg.agent().definition());

    // Remote tools count as configured when a server's tools filter names
    // them; the server itself is not contacted here.
    Set<String> configuredTools = Stream.concat(
            cfg.tools().stream()
                .map(tc -> ToolFactory.create(tc.type(), vertx, "events"))
                .map(AgentTool::name),
            cfg.mcpServers().stream().flatMap(server -> server.tools().stream()))
        .collect(Collectors.toSet());
    vertx.close();
    List<String> allowed = definition.allowedTools(configuredTools);
    assertFalse(allowed.isEmpty());

    SkillCatalog catalog = SkillCatalog.load("skills", List.of());
    AgentSkills skills = AgentSkills.of(catalog, definition.skills());
    assertEquals(definition.skills(), skills.preloaded().stream().map(Skill::name).toList());

    assertNotNull(definition.maxTurns(), "set maxTurns explicitly: it is the safety stop");
    assertNotNull(definition.model());
  }

  @Test
  void agent_definition_body_and_skills_carry_all_domain_guidance() {
    AgentDefinition definition = AgentDefinition.load("agents/trade-failure-triage.md");
    assertTrue(definition.systemPrompt().contains("trade-failure resolution agent"));
    SkillCatalog catalog = SkillCatalog.load("skills", List.of());
    String all = catalog.all().stream().map(Skill::body).collect(Collectors.joining("\n"));
    for (String rule : List.of(
        "Use this as the FIRST step in every investigation",
        "omitting `fields` returns every section",
        "| `screening.status` = `FLAGGED` (settlement `SCREENING_HOLD`) | possible sanctions match | `Compliance` |",
        "Do not clear a sanctions or surveillance alert",
        "Exposure is the amount, in USD, that is wrong or would be left unsettled",
        "CRITICAL — sanctions screening flag, counterparty credit event, cascading failure",
        "CRITICAL     → `pagerduty`",
        "`ReferenceData` → `ReferenceData`",
        "`CreditRisk`    → `RiskManagement`",
        "Always raise a ticket for MEDIUM, HIGH, or CRITICAL severity",
        "| `Settlement`, `ReferenceData` | any other case: escalated to a person by the ticket | `TradeEscalated` |",
        "Raising a ticket is a terminal action")) {
      assertTrue(all.contains(rule), "missing rule: " + rule);
    }
  }

  /**
   * The skills name the values the tools accept: a team, channel, event or
   * category a skill names but a tool schema rejects fails the model's call.
   */
  @Test
  void skills_name_exactly_the_values_the_tool_schemas_accept() {
    SkillCatalog catalog = SkillCatalog.load("skills", List.of());
    String routing = body(catalog, "escalation-routing");
    String classification = body(catalog, "failure-classification");
    String investigation = body(catalog, "trade-failure-investigation");

    Set<String> categories = values(ClassifyTool.categories());
    assertEquals(categories, backticked(between(classification, "Categories:", "Exposure")));
    Set<String> tableCategories = new java.util.TreeSet<>();
    Matcher row = Pattern.compile("\\| `(\\w+)` \\|\\n").matcher(investigation);
    while (row.find()) tableCategories.add(row.group(1));
    assertFalse(tableCategories.isEmpty());
    assertTrue(categories.containsAll(tableCategories), tableCategories.toString());

    Set<String> teamsAndCategories = new java.util.TreeSet<>(categories);
    teamsAndCategories.addAll(values(NotifyTool.teams()));
    assertEquals(teamsAndCategories, backticked(
        between(routing, "The category decides the team:", "The severity decides the channel:")));

    JsonObject notify = new NotifyTool(null, "events").schema().getJsonObject("properties");
    assertEquals(values(notify.getJsonObject("channel").getJsonArray("enum")),
        backticked(between(routing, "The severity decides the channel:", "Subject format")));

    JsonArray events = new PublishEventTool(null, "events").schema()
        .getJsonObject("properties").getJsonObject("type").getJsonArray("enum");
    Set<String> named = new java.util.TreeSet<>();
    Matcher event = Pattern.compile("\\| `(\\w+)` \\|\\n")
        .matcher(between(routing, "### events.publish", "### case.raiseTicket"));
    while (event.find()) named.add(event.group(1));
    assertEquals(values(events), named);
  }

  private static String body(SkillCatalog catalog, String name) {
    return catalog.all().stream().filter(s -> s.name().equals(name)).findFirst()
        .orElseThrow().body().replace("\r\n", "\n");
  }

  private static String between(String text, String from, String to) {
    int start = text.indexOf(from);
    int end = text.indexOf(to, start + from.length());
    assertTrue(start >= 0 && end > start, "no section between '" + from + "' and '" + to + "'");
    return text.substring(start + from.length(), end);
  }

  private static Set<String> backticked(String text) {
    Set<String> found = new java.util.TreeSet<>();
    Matcher m = Pattern.compile("`(\\w+)`").matcher(text);
    while (m.find()) found.add(m.group(1));
    return found;
  }

  private static Set<String> values(JsonArray array) {
    Set<String> found = new java.util.TreeSet<>();
    array.forEach(v -> found.add((String) v));
    return found;
  }
}
