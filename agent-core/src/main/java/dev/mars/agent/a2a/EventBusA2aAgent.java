package dev.mars.agent.a2a;

import dev.mars.a2a.A2aAgent;
import dev.mars.agent.api.EventPayloadValidator;
import dev.mars.agent.config.A2aConfig;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.eventbus.DeliveryOptions;
import io.vertx.core.json.JsonObject;
import org.a2aproject.sdk.spec.AgentCapabilities;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.AgentInterface;
import org.a2aproject.sdk.spec.AgentSkill;
import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.EventKind;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.MessageSendParams;
import org.a2aproject.sdk.spec.Part;
import org.a2aproject.sdk.spec.Task;
import org.a2aproject.sdk.spec.TaskState;
import org.a2aproject.sdk.spec.TaskStatus;
import org.a2aproject.sdk.spec.TextPart;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * A2A agent that forwards each incoming message to an event-bus address
 * using request/reply — the same address the HTTP API dispatches to.
 *
 * <p>The caller sends the event as a single A2A <em>data part</em> (a JSON
 * object). The payload is validated and sanitised with the same
 * {@link EventPayloadValidator} rules as the HTTP ingress, then sent to the
 * target address. Whatever is listening there decides how to handle it;
 * this class has no domain knowledge.
 *
 * <p>Every call returns a {@link Task} in a terminal state:
 * <ul>
 *   <li>{@code COMPLETED} with the reply as a data-part artifact;</li>
 *   <li>{@code REJECTED} when the message has no usable data part or the
 *       payload fails validation — nothing is dispatched;</li>
 *   <li>{@code FAILED} when the downstream request fails or times out.</li>
 * </ul>
 *
 * <p>The call is synchronous: the A2A response is written once the reply
 * arrives. Streaming and cancellation are not advertised.
 */
public final class EventBusA2aAgent implements A2aAgent {

  private static final Logger LOG = Logger.getLogger(EventBusA2aAgent.class.getName());
  static final String RESULT_ARTIFACT_NAME = "result";

  private final Vertx vertx;
  private final String targetAddress;
  private final EventPayloadValidator validator;
  private final long timeoutMs;
  private final AgentCard card;

  /**
   * @param vertx         the Vert.x instance whose event bus is used
   * @param targetAddress the event-bus address to forward payloads to
   * @param validator     field validation shared with the HTTP ingress
   * @param timeoutMs     event-bus request timeout
   * @param card          the Agent Card served for discovery
   */
  public EventBusA2aAgent(Vertx vertx, String targetAddress, EventPayloadValidator validator,
                          long timeoutMs, AgentCard card) {
    this.vertx = Objects.requireNonNull(vertx, "vertx");
    this.targetAddress = Objects.requireNonNull(targetAddress, "targetAddress");
    this.validator = Objects.requireNonNull(validator, "validator");
    if (timeoutMs <= 0) throw new IllegalArgumentException("timeoutMs must be > 0");
    this.timeoutMs = timeoutMs;
    this.card = Objects.requireNonNull(card, "card");
  }

  /**
   * Builds the Agent Card from configuration, with the name and description
   * of the agent definition. The advertised interface URL
   * is {@code http://<host>:<port><basePath>}; put a reverse proxy's public
   * URL in front of it in deployments that need one.
   */
  public static AgentCard agentCard(A2aConfig cfg, String name, String description) {
    List<AgentSkill> skills = cfg.skills().stream()
        .map(skill -> AgentSkill.builder()
            .id(skill.id())
            .name(skill.name())
            .description(skill.description())
            .tags(skill.tags())
            .examples(skill.examples())
            .inputModes(List.of("application/json"))
            .outputModes(List.of("application/json"))
            .build())
        .toList();
    String url = "http://" + cfg.host() + ":" + cfg.port() + cfg.basePath();
    return AgentCard.builder()
        .name(name)
        .description(description)
        .version(cfg.agentVersion())
        .capabilities(AgentCapabilities.builder()
            .streaming(false)
            .pushNotifications(false)
            .extendedAgentCard(false)
            .build())
        .supportedInterfaces(List.of(new AgentInterface("HTTP+JSON", url, null, "1.0")))
        .defaultInputModes(List.of("application/json"))
        .defaultOutputModes(List.of("application/json"))
        .skills(skills)
        .build();
  }

  @Override
  public AgentCard agentCard() {
    return card;
  }

  @Override
  public Future<EventKind> sendMessage(MessageSendParams params) {
    Message request = params.message();
    String taskId = UUID.randomUUID().toString();
    String contextId = request.contextId() == null || request.contextId().isBlank()
        ? UUID.randomUUID().toString() : request.contextId();

    JsonObject payload;
    try {
      payload = validator.validateAndSanitize(extractPayload(request));
    } catch (IllegalArgumentException err) {
      LOG.info("A2A message rejected: taskId=" + taskId + " reason=" + err.getMessage());
      return Future.succeededFuture(
          task(taskId, contextId, request, TaskState.TASK_STATE_REJECTED, err.getMessage(), null));
    }

    LOG.info("A2A message accepted: taskId=" + taskId + " target=" + targetAddress);
    DeliveryOptions opts = new DeliveryOptions().setSendTimeout(timeoutMs);
    return vertx.eventBus().<JsonObject>request(targetAddress, payload, opts)
        .map(reply -> {
          LOG.info("A2A task completed: taskId=" + taskId);
          return (EventKind) task(taskId, contextId, request,
              TaskState.TASK_STATE_COMPLETED, null, reply.body());
        })
        .recover(err -> {
          LOG.warning("A2A task failed: taskId=" + taskId + " error=" + err.getMessage());
          return Future.succeededFuture(task(taskId, contextId, request,
              TaskState.TASK_STATE_FAILED, String.valueOf(err.getMessage()), null));
        });
  }

  /**
   * Returns the single data part of the message as a JSON object. Text
   * parts are ignored; free text is never interpreted.
   */
  static JsonObject extractPayload(Message message) {
    List<DataPart> dataParts = message.parts() == null ? List.of() : message.parts().stream()
        .filter(DataPart.class::isInstance)
        .map(DataPart.class::cast)
        .toList();
    if (dataParts.size() != 1) {
      throw new IllegalArgumentException(
          "Expected exactly one data part containing the event as a JSON object, found "
              + dataParts.size());
    }
    Object data = dataParts.getFirst().data();
    if (data instanceof Map<?, ?> map) {
      @SuppressWarnings("unchecked")
      Map<String, Object> fields = (Map<String, Object>) map;
      return new JsonObject(fields);
    }
    if (data instanceof JsonObject json) {
      return json;
    }
    throw new IllegalArgumentException("The data part must contain a JSON object");
  }

  private static Task task(String taskId, String contextId, Message request, TaskState state,
                           String statusText, JsonObject result) {
    Message statusMessage = statusText == null ? null : Message.builder()
        .role(Message.Role.ROLE_AGENT)
        .messageId(UUID.randomUUID().toString())
        .contextId(contextId)
        .taskId(taskId)
        .parts(List.<Part<?>>of(new TextPart(statusText)))
        .build();
    Task.Builder builder = Task.builder()
        .id(taskId)
        .contextId(contextId)
        .status(new TaskStatus(state, statusMessage, OffsetDateTime.now(ZoneOffset.UTC)))
        .history(List.of(request));
    if (result != null) {
      // Round-trip through JSON so nested values are plain Maps and Lists.
      Map<String, Object> data = new JsonObject(result.encode()).getMap();
      builder.artifacts(List.of(Artifact.builder()
          .artifactId(UUID.randomUUID().toString())
          .name(RESULT_ARTIFACT_NAME)
          .parts(List.<Part<?>>of(new DataPart(data)))
          .build()));
    }
    return builder.build();
  }
}
