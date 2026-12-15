package dev.mars.agent.config;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AgentConfigTest {

  @Test
  void accepts_a_definition_and_positive_timeout() {
    AgentConfig config = new AgentConfig("agents/a.md", 60_000, null);
    assertEquals("agents/a.md", config.definition());
    assertEquals(60_000, config.timeoutMs());
    assertEquals(List.of(), config.skillPaths());
  }

  @Test
  void rejects_missing_definition_and_non_positive_timeout() {
    assertThrows(IllegalArgumentException.class, () -> new AgentConfig(" ", 1, null));
    assertThrows(IllegalArgumentException.class, () -> new AgentConfig("a.md", 0, null));
  }

  @Test
  void skill_paths_are_defensively_copied() {
    var paths = new ArrayList<>(List.of("/skills"));
    AgentConfig config = new AgentConfig("a.md", 1, paths);
    paths.clear();
    assertEquals(List.of("/skills"), config.skillPaths());
  }
}
