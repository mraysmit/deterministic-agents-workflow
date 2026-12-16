package dev.mars.agent.config;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class McpServerConfigTest {

  private static McpServerConfig of(String endpoint, String protocol) {
    return new McpServerConfig("refdata", endpoint, null, protocol, 0, null);
  }

  @Test
  void defaults() {
    var cfg = of("http://127.0.0.1:3101/mcp", null);
    assertEquals("", cfg.authToken());
    assertEquals("", cfg.resolvedAuthToken());
    assertEquals("auto", cfg.protocol());
    assertEquals(0, cfg.timeoutMs());
    assertEquals(List.of(), cfg.tools());
  }

  @Test
  void protocol_is_case_insensitive() {
    assertEquals("stateless", of("https://mcp.example/mcp", "Stateless").protocol());
    assertEquals("session", of("https://mcp.example/mcp", " session ").protocol());
  }

  @Test
  void unknown_protocol_throws() {
    var err = assertThrows(IllegalArgumentException.class,
        () -> of("http://127.0.0.1/mcp", "2025-11-25"));
    assertTrue(err.getMessage().contains("protocol must be one of"));
  }

  @Test
  void name_and_endpoint_are_required() {
    assertThrows(IllegalArgumentException.class,
        () -> new McpServerConfig(" ", "http://127.0.0.1/mcp", null, null, 0, null));
    assertThrows(IllegalArgumentException.class,
        () -> new McpServerConfig("refdata", null, null, null, 0, null));
  }

  @Test
  void endpoint_must_be_http() {
    assertThrows(IllegalArgumentException.class, () -> of("ws://127.0.0.1/mcp", null));
    assertThrows(IllegalArgumentException.class, () -> of("not a url", null));
  }

  @Test
  void negative_timeout_throws() {
    assertThrows(IllegalArgumentException.class,
        () -> new McpServerConfig("refdata", "http://127.0.0.1/mcp", null, null, -1, null));
  }

  @Test
  void literal_token_is_used_as_is() {
    var cfg = new McpServerConfig("refdata", "http://127.0.0.1/mcp", "abc", null, 0, null);
    assertEquals("abc", cfg.resolvedAuthToken());
  }

  @Test
  void unset_env_token_resolves_to_empty() {
    var cfg = new McpServerConfig("refdata", "http://127.0.0.1/mcp",
        "${MCP_SERVER_CONFIG_TEST_UNSET_VARIABLE}", null, 0, null);
    assertEquals("", cfg.resolvedAuthToken());
  }

  @Test
  void to_string_hides_the_token() {
    var cfg = new McpServerConfig("refdata", "http://127.0.0.1/mcp", "secret", null, 0, null);
    assertFalse(cfg.toString().contains("secret"));
  }

  @Test
  void pipeline_config_treats_absent_servers_as_none() {
    var cfg = new PipelineConfig(null, null, null, null, null, null, null, null, null, null);
    assertEquals(List.of(), cfg.mcpServers());
  }
}
