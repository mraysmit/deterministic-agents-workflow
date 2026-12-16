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
import io.vertx.core.Vertx;
import io.vertx.junit5.VertxExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;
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
        "CRITICAL — sanctions hit, credit event, cascading failure, or regulatory breach",
        "CRITICAL     → `pagerduty`",
        "`ReferenceData` → `ReferenceData`",
        "`CreditRisk`    → `RiskManagement`",
        "Always raise a ticket for MEDIUM, HIGH, or CRITICAL severity",
        "`ComplianceHold`    — REQUIRED for any sanctions or AML issue (CRITICAL)",
        "Raising a ticket is a terminal action")) {
      assertTrue(all.contains(rule), "missing rule: " + rule);
    }
  }
}
