package dev.mars.agent.config;

import dev.mars.agent.definition.AgentDefinition;
import dev.mars.agent.llm.AgentPrompt;
import dev.mars.agent.llm.LlmClient;
import dev.mars.agent.llm.OpenAiLlmClient;
import dev.mars.agent.skills.AgentSkills;
import io.vertx.core.Vertx;
import io.vertx.junit5.VertxExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(VertxExtension.class)
class LlmClientFactoryTest {

  private static AgentPrompt prompt(String model) {
    return new AgentPrompt(new AgentDefinition("test-agent", "Test agent", null, null,
        model, null, null, "You are a test agent.", "test"), AgentSkills.none());
  }

  private static LlmClient create(String type, Map<String, String> params, Vertx vertx,
                                  String definitionModel) {
    return LlmClientFactory.create(type, params, vertx, List.of(), prompt(definitionModel));
  }

  @Test
  void stub_type_is_no_longer_supported(Vertx vertx) {
    var ex = assertThrows(IllegalArgumentException.class,
        () -> create("stub", Map.of(), vertx, null));
    assertTrue(ex.getMessage().contains("stub"));
  }

  @Test
  void openai_requires_endpoint(Vertx vertx) {
    var ex = assertThrows(IllegalArgumentException.class,
        () -> create("openai", Map.of("apiKey", "key", "model", "gpt-4"), vertx, null));
    assertTrue(ex.getMessage().contains("endpoint"));
  }

  @Test
  void openai_requires_api_key(Vertx vertx) {
    var ex = assertThrows(IllegalArgumentException.class,
        () -> create("openai",
            Map.of("endpoint", "https://api.example.com", "model", "gpt-4"), vertx, null));
    assertTrue(ex.getMessage().contains("apiKey"));
  }

  @Test
  void openai_requires_a_model_from_definition_or_params(Vertx vertx) {
    var ex = assertThrows(IllegalArgumentException.class,
        () -> create("openai",
            Map.of("endpoint", "https://api.example.com", "apiKey", "key"), vertx, null));
    assertTrue(ex.getMessage().contains("model"));
  }

  @Test
  void definition_model_removes_the_need_for_a_model_param(Vertx vertx) {
    LlmClient client = create("openai",
        Map.of("endpoint", "https://api.example.com", "apiKey", "sk-literal-key"),
        vertx, "gpt-4o");
    assertInstanceOf(OpenAiLlmClient.class, client);
  }

  @Test
  void openai_creates_client_with_literal_key(Vertx vertx) {
    // Use a literal apiKey (not ${...}) so env var resolution is skipped
    LlmClient client = create("openai",
        Map.of("endpoint", "https://api.example.com",
               "apiKey", "sk-literal-key",
               "model", "gpt-4"), vertx, null);
    assertInstanceOf(OpenAiLlmClient.class, client);
  }

  @Test
  void unknown_type_throws(Vertx vertx) {
    var ex = assertThrows(IllegalArgumentException.class,
        () -> create("unknown", Map.of(), vertx, null));
    assertTrue(ex.getMessage().contains("unknown"));
  }
}
