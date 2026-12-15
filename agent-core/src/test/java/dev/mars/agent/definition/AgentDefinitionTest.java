package dev.mars.agent.definition;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AgentDefinitionTest {

  private static final String FULL = """
      ---
      name: triage
      description: Triages things. Use for every case.
      tools: [data.lookup, case.classify, case.raiseTicket]
      disallowedTools: case.raiseTicket
      model: gpt-4o
      maxTurns: 7
      skills: [routing, classification]
      color: blue
      permissionMode: default
      ---

      You are the triage agent.

      Be precise.
      """;

  @Test
  void parses_anthropic_style_frontmatter_and_body() {
    AgentDefinition def = AgentDefinition.parse(FULL, "test");
    assertEquals("triage", def.name());
    assertEquals("Triages things. Use for every case.", def.description());
    assertEquals(List.of("data.lookup", "case.classify", "case.raiseTicket"), def.tools());
    assertEquals(List.of("case.raiseTicket"), def.disallowedTools());
    assertEquals("gpt-4o", def.model());
    assertEquals(7, def.maxTurns());
    assertEquals(List.of("routing", "classification"), def.skills());
    assertEquals("You are the triage agent.\n\nBe precise.", def.systemPrompt());
  }

  @Test
  void comma_separated_tools_are_accepted_as_in_claude_code() {
    AgentDefinition def = AgentDefinition.parse("""
        ---
        name: a
        description: d
        tools: Read, Grep,  Glob
        ---
        body
        """, "test");
    assertEquals(List.of("Read", "Grep", "Glob"), def.tools());
  }

  @Test
  void only_name_description_and_body_are_required() {
    AgentDefinition def = AgentDefinition.parse("---\nname: a\ndescription: d\n---\nbody", "t");
    assertNull(def.tools());
    assertNull(def.model());
    assertNull(def.maxTurns());
    assertEquals(List.of(), def.skills());
    assertEquals(List.of(), def.disallowedTools());
  }

  @Test
  void allowed_tools_apply_the_list_then_remove_disallowed() {
    AgentDefinition def = AgentDefinition.parse(FULL, "test");
    assertEquals(List.of("data.lookup", "case.classify"), def.allowedTools(
        Set.of("data.lookup", "case.classify", "case.raiseTicket", "comms.notify")));
  }

  @Test
  void omitted_tools_means_every_configured_tool() {
    AgentDefinition def = AgentDefinition.parse("---\nname: a\ndescription: d\n---\nbody", "t");
    assertEquals(List.of("a.tool", "b.tool"), def.allowedTools(Set.of("b.tool", "a.tool")));
  }

  @Test
  void listing_an_unconfigured_tool_fails() {
    AgentDefinition def = AgentDefinition.parse(FULL, "test");
    var err = assertThrows(IllegalArgumentException.class,
        () -> def.allowedTools(Set.of("data.lookup")));
    assertTrue(err.getMessage().contains("case.classify"));
  }

  @Test
  void invalid_definitions_are_rejected_with_their_source() {
    var noName = assertThrows(IllegalArgumentException.class,
        () -> AgentDefinition.parse("---\ndescription: d\n---\nbody", "agents/x.md"));
    assertTrue(noName.getMessage().contains("agents/x.md"));
    assertThrows(IllegalArgumentException.class,
        () -> AgentDefinition.parse("---\nname: a\n---\nbody", "t"));
    assertThrows(IllegalArgumentException.class,
        () -> AgentDefinition.parse("---\nname: a:b\ndescription: d\n---\nbody", "t"));
    assertThrows(IllegalArgumentException.class,
        () -> AgentDefinition.parse("---\nname: a\ndescription: d\n---\n", "t"));
    assertThrows(IllegalArgumentException.class,
        () -> AgentDefinition.parse("---\nname: a\ndescription: d\nmaxTurns: 0\n---\nb", "t"));
    assertThrows(IllegalArgumentException.class,
        () -> AgentDefinition.parse("name: a\ndescription: d\n", "t"));
  }

  @Test
  void missing_file_fails_clearly() {
    var err = assertThrows(IllegalStateException.class,
        () -> AgentDefinition.load("agents/does-not-exist.md"));
    assertTrue(err.getMessage().contains("does-not-exist"));
  }

  @Test
  void frontmatter_tolerates_crlf_bom_and_null_values() {
    MarkdownDocument doc = MarkdownDocument.parse(
        "﻿---\r\nname: a\r\nmodel:\r\n---\r\nbody\r\n");
    assertEquals("a", doc.string("name"));
    assertNull(doc.string("model"));
    assertEquals("body", doc.body());
  }

  @Test
  void a_dashed_line_inside_frontmatter_values_does_not_close_it() {
    MarkdownDocument doc = MarkdownDocument.parse("---\nname: a\nnote: ---x\n---\nbody");
    assertEquals("---x", doc.string("note"));
    assertEquals("body", doc.body());
  }
}
