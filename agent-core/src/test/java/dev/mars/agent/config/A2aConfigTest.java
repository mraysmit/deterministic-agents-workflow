package dev.mars.agent.config;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class A2aConfigTest {

  private static final List<A2aSkillConfig> SKILLS = List.of(
      new A2aSkillConfig("triage", "Triage", "Triages failures", null, null));

  private static A2aConfig enabled(String authToken) {
    return new A2aConfig(true, null, 3002, null, authToken,
        "Agent", "Does things", null, SKILLS);
  }

  @Test
  void defaults_are_applied() {
    var cfg = enabled(null);
    assertEquals("127.0.0.1", cfg.host());
    assertEquals("/a2a", cfg.basePath());
    assertEquals("", cfg.authToken());
    assertEquals("1.0.0", cfg.agentVersion());
  }

  @Test
  void negative_port_throws() {
    assertThrows(IllegalArgumentException.class, () -> new A2aConfig(
        false, null, -1, null, null, null, null, null, null));
  }

  @Test
  void disabled_config_needs_no_card_details() {
    var cfg = new A2aConfig(false, null, 3002, null, null, null, null, null, null);
    assertFalse(cfg.enabled());
    assertEquals(List.of(), cfg.skills());
  }

  @Test
  void enabled_config_requires_name_description_and_a_skill() {
    assertThrows(IllegalArgumentException.class, () -> new A2aConfig(
        true, null, 3002, null, null, " ", "desc", null, SKILLS));
    assertThrows(IllegalArgumentException.class, () -> new A2aConfig(
        true, null, 3002, null, null, "name", null, null, SKILLS));
    assertThrows(IllegalArgumentException.class, () -> new A2aConfig(
        true, null, 3002, null, null, "name", "desc", null, List.of()));
  }

  @Test
  void skills_are_defensively_copied() {
    var skills = new ArrayList<>(SKILLS);
    var cfg = new A2aConfig(true, null, 3002, null, null, "Agent", "desc", null, skills);
    skills.clear();
    assertEquals(1, cfg.skills().size());
    assertThrows(UnsupportedOperationException.class, () -> cfg.skills().clear());
  }

  @Test
  void literal_token_is_returned_as_is() {
    assertEquals("secret", enabled("secret").resolvedAuthToken());
  }

  @Test
  void unset_environment_variable_resolves_to_empty() {
    assertEquals("", enabled("${A2A_CONFIG_TEST_VARIABLE_THAT_IS_NOT_SET}")
        .resolvedAuthToken());
  }

  @Test
  void skill_requires_id_name_and_description() {
    assertThrows(IllegalArgumentException.class,
        () -> new A2aSkillConfig(null, "n", "d", null, null));
    assertThrows(IllegalArgumentException.class,
        () -> new A2aSkillConfig("i", "", "d", null, null));
    assertThrows(IllegalArgumentException.class,
        () -> new A2aSkillConfig("i", "n", null, null, null));
    var skill = new A2aSkillConfig("i", "n", "d", null, null);
    assertEquals(List.of(), skill.tags());
    assertEquals(List.of(), skill.examples());
  }
}
