package dev.mars.agent.runner;

import dev.mars.agent.llm.AgentPrompt;
import dev.mars.agent.llm.LlmClient;
import dev.mars.agent.memory.MemoryStore;
import dev.mars.agent.skills.AgentSkills;
import dev.mars.agent.tool.AgentTool;
import dev.mars.mcp.tool.ToolSchemaValidator;
import io.vertx.core.AbstractVerticle;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * LLM-based agent verticle that listens on an injected event bus address
 * and runs a decide → execute → record loop until the model finishes or the
 * safety turn limit is reached.
 *
 * <h2>Key design point: the runner does NOT choose tools</h2>
 * This class is a generic execution engine with <b>no domain logic</b>. What
 * to do is decided entirely by the injected {@link LlmClient}. The runner:
 * <ul>
 *   <li>asks the {@link LlmClient} for the next command;</li>
 *   <li>enforces the tool <b>allow-list</b> (security boundary) and validates
 *       arguments against each tool's JSON Schema — the same validator the
 *       MCP transport uses — returning violations to the model so it can
 *       correct them;</li>
 *   <li>runs each {@link PreToolHook} before invoking a tool; a hook that
 *       refuses the call returns its reason to the model as the call's error
 *       result, and the tool is not invoked;</li>
 *   <li>activates Agent Skills on request, at most once each per case, and
 *       returns files bundled with loaded skills;</li>
 *   <li>records every turn in the {@link MemoryStore} for audit and
 *       context;</li>
 *   <li>stops on {@code FINISH}, on a command with {@code stop: true}, or at
 *       the turn limit — unless a {@link StopHook} blocks the stop, in which
 *       case its reason is recorded on the turn and the loop continues.</li>
 * </ul>
 *
 * <h2>Command protocol</h2>
 * <pre>
 * { "intent": "CALL_TOOL", "tool": "...", "args": {...}, "stop": false }
 * { "intent": "ACTIVATE_SKILL", "skill": "..." }
 * { "intent": "READ_SKILL_FILE", "skill": "...", "path": "references/..." }
 * { "intent": "FINISH", "message": "summary of what was done" }
 * </pre>
 *
 * <h2>Configuration (Vert.x config)</h2>
 * <ul>
 *   <li>{@code agent.max.turns} — maximum model turns per case before a
 *       safety stop (default {@code 5}); set from the agent definition's
 *       {@code maxTurns}.</li>
 *   <li>{@code agent.timeout.ms} — total execution budget per case.</li>
 * </ul>
 *
 * @see LlmClient
 * @see AgentTool
 * @see MemoryStore
 * @see AgentContext
 */
public class AgentRunnerVerticle extends AbstractVerticle {

  private static final Logger LOG = Logger.getLogger(AgentRunnerVerticle.class.getName());
  private static final int DEFAULT_MAX_TURNS = 5;
  private static final long DEFAULT_EXECUTION_TIMEOUT_MS = 60_000;

  private final String listenAddress;
  private final LlmClient llm;
  private final Map<String, AgentTool> tools;
  private final MemoryStore memory;
  private final String caseIdField;
  private final AgentSkills skills;
  private final List<StopHook> stopHooks;
  private final List<PreToolHook> preToolHooks;
  private final ToolSchemaValidator validator;


  private int maxTurns;
  private long executionTimeoutMs;

  /** Creates a runner with no Agent Skills. */
  public AgentRunnerVerticle(String listenAddress, LlmClient llm,
                             Map<String, AgentTool> tools,
                             MemoryStore memory, String caseIdField) {
    this(listenAddress, llm, tools, memory, caseIdField, AgentSkills.none());
  }

  /**
   * Creates a new agent runner verticle.
   *
   * @param listenAddress the event bus address to consume agent requests from
   * @param llm           the LLM client used to decide each turn
   * @param tools         allow-listed tool map (name → tool)
   * @param memory        the memory store for case state
   * @param caseIdField   the JSON field name used to extract the case
   *                      identifier from incoming events (e.g. {@code "tradeId"})
   * @param skills        the skills this agent may activate
   */
  public AgentRunnerVerticle(String listenAddress, LlmClient llm,
                             Map<String, AgentTool> tools,
                             MemoryStore memory, String caseIdField,
                             AgentSkills skills) {
    this(listenAddress, llm, tools, memory, caseIdField, skills, List.of());
  }

  /**
   * Creates a new agent runner verticle with stop hooks.
   *
   * @param stopHooks checked, in order, whenever the agent asks to stop;
   *                  the first to block keeps it going (see {@link StopHook})
   */
  public AgentRunnerVerticle(String listenAddress, LlmClient llm,
                             Map<String, AgentTool> tools,
                             MemoryStore memory, String caseIdField,
                             AgentSkills skills, List<StopHook> stopHooks) {
    this(listenAddress, llm, tools, memory, caseIdField, skills, stopHooks, List.of());
  }

  /**
   * Creates a new agent runner verticle with stop hooks and pre-tool hooks.
   *
   * @param stopHooks    checked, in order, whenever the agent asks to stop;
   *                     the first to block keeps it going (see {@link StopHook})
   * @param preToolHooks checked, in order, before each tool call; the first to
   *                     block refuses the call (see {@link PreToolHook})
   */
  public AgentRunnerVerticle(String listenAddress, LlmClient llm,
                             Map<String, AgentTool> tools,
                             MemoryStore memory, String caseIdField,
                             AgentSkills skills, List<StopHook> stopHooks,
                             List<PreToolHook> preToolHooks) {
    this.listenAddress = listenAddress;
    this.llm = llm;
    this.tools = tools;
    this.memory = memory;
    this.caseIdField = caseIdField;
    this.skills = Objects.requireNonNull(skills, "skills");
    this.stopHooks = List.copyOf(stopHooks);
    this.preToolHooks = List.copyOf(preToolHooks);
    Map<String, JsonObject> schemas = new LinkedHashMap<>();
    tools.forEach((name, tool) -> schemas.put(name, tool.schema()));
    this.validator = new ToolSchemaValidator(schemas);
  }

  @Override
  public void start(Promise<Void> startPromise) {
    maxTurns = config().getInteger("agent.max.turns", DEFAULT_MAX_TURNS);
    executionTimeoutMs = config().getLong(
        "agent.timeout.ms", DEFAULT_EXECUTION_TIMEOUT_MS);
    if (maxTurns <= 0) {
      startPromise.fail("agent.max.turns must be > 0");
      return;
    }
    if (executionTimeoutMs <= 0) {
      startPromise.fail("agent.timeout.ms must be > 0");
      return;
    }

    LOG.info("AgentRunner starting: address=" + listenAddress
        + " maxTurns=" + maxTurns
        + " timeout=" + executionTimeoutMs + "ms"
        + " tools=" + tools.keySet()
        + " activatableSkills=" + skills.activatable().stream().map(s -> s.name()).toList());

    vertx.eventBus().consumer(listenAddress, msg -> {
      JsonObject event = (JsonObject) msg.body();
      String caseId = event.getString(caseIdField);
      String corrId = event.getString("correlationId", UUID.randomUUID().toString());
      long deadlineNanos = System.nanoTime()
          + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(executionTimeoutMs);

      LOG.info("Agent invoked for case=" + caseId + " correlationId=" + corrId);

      memory.load(caseId)
        .compose(state -> {
          state.put("maxTurns", maxTurns);
          state.put(AgentPrompt.ACTIVE_SKILLS, new JsonArray());
          return runLoop(event, new AgentContext(corrId, caseId, state), 0,
              new JsonArray(), deadlineNanos);
        })
        .onSuccess(msg::reply)
        .onFailure(err -> {
          LOG.log(Level.SEVERE, "Agent failed for case=" + caseId, err);
          msg.fail(500, err.getMessage());
        });
    });

    startPromise.complete();
  }

  private Future<JsonObject> runLoop(JsonObject event, AgentContext ctx,
                                     int step, JsonArray trail,
                                     long deadlineNanos) {
    if (deadlineExceeded(deadlineNanos)) {
      return Future.failedFuture("Agent execution deadline exceeded");
    }
    if (step >= maxTurns) {
      LOG.warning("Turn limit reached for case=" + ctx.caseId());
      return Future.succeededFuture(new JsonObject()
        .put("status", "error")
        .put("path", "agent")
        .put("reason", "Turn limit reached (safety stop)")
        .put("trail", trail)
        .put(caseIdField, ctx.caseId()));
    }

    LOG.fine("Agent turn " + (step + 1) + " for case=" + ctx.caseId());

    // Keep the state snapshot current so the LLM sees where it is.
    ctx.state().put("step", step);

    return llm.decideNext(event, ctx.state())
      .compose(cmd -> {
        if (deadlineExceeded(deadlineNanos)) {
          return Future.failedFuture("Agent execution deadline exceeded before tool invocation");
        }
        LOG.info("LLM decided: intent=" + cmd.getString("intent")
            + " tool=" + cmd.getString("tool")
            + " skill=" + cmd.getString("skill")
            + " stop=" + cmd.getBoolean("stop", true)
            + " for case=" + ctx.caseId());
        return executeCommand(cmd, ctx);
      })
      // Record the turn in memory for audit and future LLM context
      .compose(outcome -> {
        JsonObject entry = new JsonObject()
            .put("step", step)
            .put("command", outcome.getJsonObject("command"))
            .put("at", System.currentTimeMillis());
        if (outcome.getJsonObject("toolResult") != null) {
          entry.put("toolResult", outcome.getJsonObject("toolResult"));
        }
        if (outcome.getBoolean("stop", true)) {
          String blocked = blockingReason(event, trail, entry);
          if (blocked != null) {
            LOG.info("Stop blocked by hook for case=" + ctx.caseId() + ": " + blocked);
            entry.put(AgentPrompt.STOP_BLOCKED, blocked);
            outcome.put("stop", false);
          }
        }
        trail.add(entry);
        ctx.state().put("trail", trail);
        ctx.state().put("last", entry);
        return memory.append(ctx.caseId(), entry).map(v -> outcome);
      })
      .compose(outcome -> {
        if (!outcome.getBoolean("stop", true)) {
          return runLoop(event, ctx, step + 1, trail, deadlineNanos);
        }
        LOG.info("Agent completed for case=" + ctx.caseId() + " after " + (step + 1) + " turn(s)");
        return Future.succeededFuture(result(outcome, trail, ctx));
      });
  }

  /**
   * The first stop hook's reason for not letting the agent stop after
   * {@code entry}, or {@code null} if every hook allows it.
   */
  private String blockingReason(JsonObject event, JsonArray trail, JsonObject entry) {
    if (stopHooks.isEmpty()) return null;
    JsonArray withEntry = trail.copy().add(entry.copy());
    for (StopHook hook : stopHooks) {
      var reason = hook.check(event.copy(), withEntry);
      if (reason.isPresent()) return reason.get();
    }
    return null;
  }

  private JsonObject result(JsonObject outcome, JsonArray trail, AgentContext ctx) {
    JsonObject command = outcome.getJsonObject("command");
    JsonObject result = new JsonObject()
        .put("path", "agent")
        .put("trail", trail)
        .put(caseIdField, ctx.caseId());
    if (!"FINISH".equals(command.getString("intent"))) {
      return result.put("status", "ok").put("result", outcome.getJsonObject("toolResult"));
    }
    // Finished by the model: report the last tool result and its summary.
    JsonObject lastToolResult = null;
    int toolCalls = 0;
    for (int i = 0; i < trail.size(); i++) {
      JsonObject entry = trail.getJsonObject(i);
      if ("CALL_TOOL".equals(entry.getJsonObject("command").getString("intent"))) {
        toolCalls++;
        lastToolResult = entry.getJsonObject("toolResult");
      }
    }
    return result
        .put("status", toolCalls == 0 ? "no_action" : "ok")
        .put("result", lastToolResult)
        .put("summary", command.getString("message", ""));
  }

  private static boolean deadlineExceeded(long deadlineNanos) {
    return System.nanoTime() - deadlineNanos >= 0;
  }

  /** Validate and execute one command returned by the LLM. */
  private Future<JsonObject> executeCommand(JsonObject cmd, AgentContext ctx) {
    String intent = cmd.getString("intent", "");
    return switch (intent) {
      case "FINISH" -> Future.succeededFuture(new JsonObject()
          .put("stop", true)
          .put("command", cmd));
      case "ACTIVATE_SKILL" -> Future.succeededFuture(activateSkill(cmd, ctx));
      case "READ_SKILL_FILE" -> Future.succeededFuture(readSkillFile(cmd, ctx));
      case "CALL_TOOL" -> callTool(cmd, ctx);
      default -> {
        LOG.warning("Unsupported intent='" + intent + "' for case=" + ctx.caseId());
        yield Future.failedFuture("Unsupported intent: " + intent);
      }
    };
  }

  private JsonObject activateSkill(JsonObject cmd, AgentContext ctx) {
    String name = cmd.getString("skill", "");
    JsonArray active = ctx.state().getJsonArray(AgentPrompt.ACTIVE_SKILLS);
    JsonObject result;
    if (skills.get(name).isEmpty()) {
      LOG.warning("Unknown skill '" + name + "' requested for case=" + ctx.caseId());
      result = new JsonObject().put("isError", true)
          .put("error", "Unknown skill: " + name);
    } else if (skills.isPreloaded(name) || active.contains(name)) {
      result = new JsonObject().put("skill", name).put("status", "already_active");
    } else {
      active.add(name);
      LOG.info("Skill activated: " + name + " for case=" + ctx.caseId());
      result = new JsonObject().put("skill", name).put("status", "activated");
    }
    return new JsonObject().put("stop", false).put("command", cmd).put("toolResult", result);
  }

  /**
   * Returns a file bundled with a skill that is loaded in this case
   * (preloaded or activated). Files are looked up by exact relative path in
   * what was read at load time, so no path can reach outside the skill.
   * Every refusal is an error result the model can recover from.
   */
  private JsonObject readSkillFile(JsonObject cmd, AgentContext ctx) {
    String name = cmd.getString("skill", "");
    String path = cmd.getString("path", "").strip();
    if (path.startsWith("./")) path = path.substring(2);
    JsonArray active = ctx.state().getJsonArray(AgentPrompt.ACTIVE_SKILLS, new JsonArray());
    JsonObject result;
    var skill = skills.get(name);
    if (skill.isEmpty()) {
      result = new JsonObject().put("isError", true).put("error", "Unknown skill: " + name);
    } else if (!skills.isPreloaded(name) && !active.contains(name)) {
      result = new JsonObject().put("isError", true)
          .put("error", "Skill '" + name + "' is not loaded; activate it first");
    } else if (!skill.get().files().containsKey(path)) {
      result = new JsonObject().put("isError", true)
          .put("error", "No file '" + path + "' in skill '" + name + "'")
          .put("files", new JsonArray(List.copyOf(skill.get().files().keySet())));
    } else {
      LOG.info("Skill file read: " + name + "/" + path + " for case=" + ctx.caseId());
      result = new JsonObject().put("skill", name).put("path", path)
          .put("content", skill.get().files().get(path));
    }
    if (result.getBoolean("isError", false)) {
      LOG.warning("Skill file read refused for case=" + ctx.caseId() + ": "
          + result.getString("error"));
    }
    return new JsonObject().put("stop", false).put("command", cmd).put("toolResult", result);
  }

  /**
   * Enforces the allow-list, validates arguments against the tool's schema,
   * then invokes it. A schema violation is returned to the model as an error
   * result (not a failure) so it can correct the call.
   */
  private Future<JsonObject> callTool(JsonObject cmd, AgentContext ctx) {
    String toolName = cmd.getString("tool", "");
    JsonObject args = cmd.getJsonObject("args", new JsonObject());

    AgentTool tool = tools.get(toolName);
    if (tool == null) {
      LOG.warning("Tool not allowlisted: " + toolName
          + " (available: " + tools.keySet() + ") for case=" + ctx.caseId());
      return Future.failedFuture("Tool not allowlisted: " + toolName);
    }

    String violation = validator.validate(toolName, args);
    if (!violation.isEmpty()) {
      LOG.warning("Invalid arguments for tool=" + toolName + " case=" + ctx.caseId()
          + ": " + violation);
      return Future.succeededFuture(new JsonObject()
          .put("stop", false)
          .put("command", cmd)
          .put("toolResult", new JsonObject()
              .put("isError", true)
              .put("error", "Invalid arguments: " + violation)));
    }

    JsonArray trail = ctx.state().getJsonArray("trail", new JsonArray());
    for (PreToolHook hook : preToolHooks) {
      var refused = hook.check(toolName, args.copy(), trail.copy());
      if (refused.isPresent()) {
        LOG.info("Tool call refused by hook: tool=" + toolName + " case=" + ctx.caseId()
            + ": " + refused.get());
        return Future.succeededFuture(new JsonObject()
            .put("stop", false)
            .put("command", cmd)
            .put("toolResult", new JsonObject()
                .put("isError", true)
                .put("error", "Refused: " + refused.get())));
      }
    }

    LOG.info("Invoking tool=" + toolName + " for case=" + ctx.caseId() + " args=" + args.encode());
    return tool.invoke(args, ctx).map(result -> {
      LOG.info("Tool " + toolName + " completed for case=" + ctx.caseId()
          + " result=" + result.encode());
      return new JsonObject()
        .put("stop", cmd.getBoolean("stop", true))
        .put("command", cmd)
        .put("toolResult", result);
    });
  }
}
