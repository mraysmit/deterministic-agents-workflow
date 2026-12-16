package dev.mars.agent.llm;

import dev.mars.agent.skills.AgentSkills;
import dev.mars.agent.skills.Skill;
import dev.mars.agent.tool.AgentTool;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * {@link LlmClient} implementation that calls a real LLM via the
 * <a href="https://platform.openai.com/docs/api-reference/chat">OpenAI
 * Chat Completions API</a> (also compatible with Azure OpenAI and any
 * provider that exposes the same REST shape).
 *
 * <p>The system prompt and user message come from {@link AgentPrompt}
 * (the agent definition plus its skills); this class only maps them onto
 * the provider's wire format. Function-calling results map onto the
 * runner's command protocol:
 * <ul>
 *   <li>a tool call → {@code CALL_TOOL} with {@code stop: false};</li>
 *   <li>an {@value AgentSkills#ACTIVATE_TOOL} call → {@code ACTIVATE_SKILL};</li>
 *   <li>a {@value AgentSkills#READ_FILE_TOOL} call → {@code READ_SKILL_FILE}
 *       (offered only while a loaded skill bundles files);</li>
 *   <li>a text reply (no tool call) → {@code FINISH}, which ends the case.</li>
 * </ul>
 *
 * <h2>Configuration</h2>
 * <pre>
 * llm:
 *   type: "openai"
 *   params:
 *     endpoint: "https://api.openai.com/v1"
 *     apiKey: "${OPENAI_API_KEY}"
 * </pre>
 * The model comes from the agent definition's {@code model} field, or
 * {@code llm.params.model} when the definition omits it.
 *
 * @see LlmClient
 * @see AgentPrompt
 */
public class OpenAiLlmClient implements LlmClient {

  private static final Logger LOG = Logger.getLogger(OpenAiLlmClient.class.getName());

  private final WebClient webClient;
  private final String endpoint;
  private final String apiKey;
  private final String model;
  private final JsonArray toolsDef;
  private final AgentPrompt prompt;
  /** A function name the Chat Completions API accepts. */
  private static final java.util.regex.Pattern API_NAME =
      java.util.regex.Pattern.compile("^[a-zA-Z0-9_-]{1,64}$");
  /** Maps sanitized API name (dots replaced with underscores) back to real tool name. */
  private final Map<String, String> apiNameToToolName = new HashMap<>();

  /**
   * Creates a new OpenAI LLM client.
   *
   * @param vertx    the Vert.x instance
   * @param endpoint the LLM API base URL (e.g. {@code "https://api.openai.com/v1"})
   * @param apiKey   the API key for authentication
   * @param model    the model identifier (e.g. {@code "gpt-4o"})
   * @param tools    the tools this agent may call; their schemas are sent
   *                 to the model for function-calling
   * @param prompt   the agent definition and skills that make up the prompt
   */
  public OpenAiLlmClient(Vertx vertx, String endpoint, String apiKey,
                         String model, Collection<AgentTool> tools, AgentPrompt prompt) {
    this.endpoint = endpoint.endsWith("/") ? endpoint.substring(0, endpoint.length() - 1) : endpoint;
    this.apiKey = apiKey;
    this.model = model;
    this.prompt = Objects.requireNonNull(prompt, "prompt");
    this.webClient = WebClient.create(vertx, new WebClientOptions()
        .setSsl(this.endpoint.startsWith("https"))
        .setTrustAll(false)
        .setConnectTimeout(30_000)
        .setIdleTimeout(120));
    this.toolsDef = buildToolsDef(tools, apiNameToToolName);
    LOG.info("OpenAiLlmClient created: endpoint=" + this.endpoint
        + " model=" + model + " agent=" + prompt.definition().name()
        + " tools=" + toolsDef.size()
        + " preloadedSkills=" + prompt.skills().preloaded().size()
        + " activatableSkills=" + prompt.skills().activatable().size());
  }

  @Override
  public Future<JsonObject> decideNext(JsonObject event, JsonObject state) {
    LOG.info("decideNext: agent=" + prompt.definition().name()
        + " turn=" + (state.getInteger("step", 0) + 1));

    JsonArray messages = new JsonArray()
        .add(new JsonObject().put("role", "system").put("content", prompt.systemPrompt(state)))
        .add(new JsonObject().put("role", "user").put("content", prompt.userMessage(event, state)));

    JsonArray tools = toolsDef.copy();
    List<Skill> activatable = prompt.activatable(state);
    if (!activatable.isEmpty()) {
      tools.add(activateSkillTool(activatable));
    }
    List<Skill> readable = prompt.readableSkills(state);
    if (!readable.isEmpty()) {
      tools.add(readSkillFileTool(readable));
    }

    JsonObject requestBody = new JsonObject()
        .put("model", model)
        .put("messages", messages)
        .put("temperature", 0.1);
    if (!tools.isEmpty()) {
      requestBody.put("tools", tools).put("tool_choice", "auto");
    }

    String url = endpoint + "/chat/completions";

    return webClient.postAbs(url)
        .putHeader("Authorization", "Bearer " + apiKey)
        .putHeader("Content-Type", "application/json")
        .sendJsonObject(requestBody)
        .map(response -> {
          int status = response.statusCode();
          if (status < 200 || status >= 300) {
            String body = response.bodyAsString();
            LOG.severe("LLM API error: status=" + status + " body=" + body);
            throw new RuntimeException("LLM API returned " + status + ": " + body);
          }
          return parseResponse(response.bodyAsJsonObject());
        });
  }

  // ── Response parsing ──────────────────────────────────────────────

  /**
   * Parse the OpenAI chat completion response into the command schema
   * expected by AgentRunnerVerticle.
   */
  private JsonObject parseResponse(JsonObject responseBody) {
    LOG.fine("LLM response: " + responseBody.encode());

    JsonArray choices = responseBody.getJsonArray("choices");
    if (choices == null || choices.isEmpty()) {
      throw new RuntimeException("LLM returned no choices: " + responseBody.encode());
    }

    JsonObject message = choices.getJsonObject(0).getJsonObject("message");
    JsonArray toolCalls = message.getJsonArray("tool_calls");

    if (toolCalls != null && !toolCalls.isEmpty()) {
      JsonObject function = toolCalls.getJsonObject(0).getJsonObject("function");
      String apiName = function.getString("name");
      JsonObject args = parseArguments(function.getString("arguments", "{}"));

      if (AgentSkills.ACTIVATE_TOOL.equals(apiName)) {
        String skill = args.getString("name", "");
        LOG.info("LLM decided: activate skill=" + skill);
        return new JsonObject()
            .put("intent", "ACTIVATE_SKILL")
            .put("skill", skill)
            .put("stop", false);
      }

      if (AgentSkills.READ_FILE_TOOL.equals(apiName)) {
        LOG.info("LLM decided: read skill file " + args.getString("skill") + "/" + args.getString("path"));
        return new JsonObject()
            .put("intent", "READ_SKILL_FILE")
            .put("skill", args.getString("skill", ""))
            .put("path", args.getString("path", ""))
            .put("stop", false);
      }

      // Reverse-map the sanitized API name back to the real tool name (e.g. events_publish → events.publish)
      String toolName = apiNameToToolName.getOrDefault(apiName, apiName);
      LOG.info("LLM decided: tool=" + toolName + " args=" + args.encode());
      JsonObject command = new JsonObject()
          .put("intent", "CALL_TOOL")
          .put("tool", toolName)
          .put("args", args)
          .put("stop", false);
      // Text the model wrote alongside the tool call is its own explanation.
      String reasoning = message.getString("content");
      if (reasoning != null && !reasoning.isBlank()) {
        command.put("reasoning", reasoning.strip());
      }
      return command;
    }

    // No tool call: the model has finished the case.
    String content = message.getString("content", "");
    LOG.info("LLM finished with a text reply (" + content.length() + " chars)");
    return new JsonObject()
        .put("intent", "FINISH")
        .put("message", content)
        .put("stop", true);
  }

  private static JsonObject parseArguments(String argsStr) {
    try {
      return new JsonObject(argsStr);
    } catch (Exception e) {
      LOG.warning("Failed to parse function arguments as JSON: " + argsStr);
      return new JsonObject();
    }
  }

  // ── Tool definitions for function-calling ─────────────────────────

  /**
   * Converts the agent's {@link AgentTool} list into the OpenAI
   * {@code tools} array format for function-calling.
   * Tool names containing dots are sanitized to underscores (OpenAI requires
   * {@code ^[a-zA-Z0-9_-]{1,64}$}). A name that is still invalid, or that
   * sanitizes to another tool's name, is rejected here rather than by the
   * API on the first agent turn.
   */
  private static JsonArray buildToolsDef(Collection<AgentTool> tools,
                                         Map<String, String> reverseMap) {
    JsonArray arr = new JsonArray();
    for (AgentTool tool : tools) {
      String apiName = tool.name().replace('.', '_');
      if (AgentSkills.ACTIVATE_TOOL.equals(apiName) || AgentSkills.READ_FILE_TOOL.equals(apiName)) {
        throw new IllegalArgumentException("Tool name '" + tool.name()
            + "' is reserved for Agent Skills");
      }
      if (!API_NAME.matcher(apiName).matches()) {
        throw new IllegalArgumentException("Tool name '" + tool.name() + "' cannot be sent to "
            + "the OpenAI API: after replacing dots with underscores it must match "
            + API_NAME.pattern());
      }
      String other = reverseMap.putIfAbsent(apiName, tool.name());
      if (other != null) {
        throw new IllegalArgumentException("Tool names '" + other + "' and '" + tool.name()
            + "' are both sent to the OpenAI API as '" + apiName + "'");
      }
      arr.add(new JsonObject()
          .put("type", "function")
          .put("function", new JsonObject()
              .put("name", apiName)
              .put("description", tool.description())
              .put("parameters", tool.schema())));
    }
    return arr;
  }

  private static JsonObject activateSkillTool(List<Skill> activatable) {
    JsonArray names = new JsonArray();
    activatable.forEach(skill -> names.add(skill.name()));
    return new JsonObject()
        .put("type", "function")
        .put("function", new JsonObject()
            .put("name", AgentSkills.ACTIVATE_TOOL)
            .put("description", "Load the full instructions of an available skill.")
            .put("parameters", new JsonObject()
                .put("type", "object")
                .put("properties", new JsonObject()
                    .put("name", new JsonObject()
                        .put("type", "string")
                        .put("enum", names)
                        .put("description", "Name of the skill to activate")))
                .put("required", new JsonArray().add("name"))
                .put("additionalProperties", false)));
  }

  private static JsonObject readSkillFileTool(List<Skill> readable) {
    JsonArray names = new JsonArray();
    readable.forEach(skill -> names.add(skill.name()));
    return new JsonObject()
        .put("type", "function")
        .put("function", new JsonObject()
            .put("name", AgentSkills.READ_FILE_TOOL)
            .put("description", "Read a file bundled with a loaded skill, by its path relative "
                + "to the skill directory, as listed in that skill's <skill_resources>.")
            .put("parameters", new JsonObject()
                .put("type", "object")
                .put("properties", new JsonObject()
                    .put("skill", new JsonObject()
                        .put("type", "string")
                        .put("enum", names)
                        .put("description", "Name of the skill that bundles the file"))
                    .put("path", new JsonObject()
                        .put("type", "string")
                        .put("description", "Path relative to the skill directory, "
                            + "e.g. references/guide.md")))
                .put("required", new JsonArray().add("skill").add("path"))
                .put("additionalProperties", false)));
  }
}
