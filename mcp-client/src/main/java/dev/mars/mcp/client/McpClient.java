package dev.mars.mcp.client;

import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.DecodeException;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.HttpRequest;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * A Model Context Protocol client for one server over Streamable HTTP.
 *
 * <p>Speaks the stateless 2026-07-28 protocol ({@code server/discover}, no
 * handshake, metadata in every request) and the 2025-11-25 protocol
 * ({@code initialize} handshake, optional {@code Mcp-Session-Id}). With
 * {@link McpProtocol#AUTO} it tries the first and falls back to the second.
 *
 * <p>Supported: {@code tools/list} (with pagination) and {@code tools/call},
 * including the 2026-07-28 header mirroring of {@code Mcp-Name} and of
 * arguments whose schema carries {@code x-mcp-header}. Responses may be
 * {@code application/json} or a {@code text/event-stream}. The client
 * advertises no client capabilities (no sampling, elicitation or roots), so
 * a server cannot ask it for input mid-call.
 *
 * <p>All methods return Vert.x futures and are safe to call from any
 * thread. {@link #connect()} is implicit: the first request negotiates.
 *
 * <pre>
 * McpClient client = McpClient.create(vertx, McpClientOptions.of("http://127.0.0.1:3001/mcp"));
 * client.listTools()
 *     .compose(tools -> client.callTool("data.lookup", new JsonObject().put("tradeId", "T-1")))
 *     .onSuccess(result -> System.out.println(result.asJsonObject()));
 * </pre>
 */
public final class McpClient implements AutoCloseable {

  private static final Logger LOG = Logger.getLogger(McpClient.class.getName());

  static final String PROTOCOL_VERSION_HEADER = "MCP-Protocol-Version";
  static final String METHOD_HEADER = "Mcp-Method";
  static final String NAME_HEADER = "Mcp-Name";
  static final String SESSION_HEADER = "Mcp-Session-Id";
  static final String PARAM_HEADER_PREFIX = "Mcp-Param-";
  static final String META_PROTOCOL_VERSION = "io.modelcontextprotocol/protocolVersion";
  static final String META_CLIENT_INFO = "io.modelcontextprotocol/clientInfo";
  static final String META_CLIENT_CAPABILITIES = "io.modelcontextprotocol/clientCapabilities";
  private static final String ACCEPT = "application/json, text/event-stream";
  private static final int MAX_PAGES = 100;

  private final McpClientOptions options;
  private final WebClient web;
  private final AtomicLong nextId = new AtomicLong(1);
  private final Map<String, McpToolDefinition> definitions = new ConcurrentHashMap<>();

  private volatile McpProtocol protocol;
  private volatile String protocolVersion;
  private volatile String sessionId;
  private volatile JsonObject serverInfo = new JsonObject();
  private Future<JsonObject> connection;

  private McpClient(Vertx vertx, McpClientOptions options) {
    this.options = Objects.requireNonNull(options, "options");
    this.web = WebClient.create(Objects.requireNonNull(vertx, "vertx"), new WebClientOptions()
        .setConnectTimeout((int) Math.min(Integer.MAX_VALUE, options.requestTimeoutMs()))
        .setUserAgent(options.clientName() + "/" + options.clientVersion()));
  }

  public static McpClient create(Vertx vertx, McpClientOptions options) {
    LOG.info("MCP client created: " + options);
    return new McpClient(vertx, options);
  }

  public McpClientOptions options() {
    return options;
  }

  /** The negotiated protocol, or {@code null} before the first connection. */
  public McpProtocol protocol() {
    return protocol;
  }

  /** The negotiated protocol revision, or {@code null} before connecting. */
  public String protocolVersion() {
    return protocolVersion;
  }

  /**
   * Negotiates the protocol, once. Returns the server's {@code server/discover}
   * or {@code initialize} result. A failed attempt is retried by the next call.
   */
  public synchronized Future<JsonObject> connect() {
    if (connection == null) {
      Future<JsonObject> attempt = negotiate();
      connection = attempt;
      attempt.onFailure(err -> {
        synchronized (this) {
          if (connection == attempt) connection = null;
        }
      });
    }
    return connection;
  }

  /** The server's discovery or initialization result. */
  public Future<JsonObject> serverInfo() {
    return connect().map(ignored -> serverInfo.copy());
  }

  /** Lists every tool, following {@code nextCursor} pagination. */
  public Future<List<McpToolDefinition>> listTools() {
    return connect().compose(ignored -> listPage(null, new ArrayList<>(), 0))
        .map(tools -> {
          definitions.clear();
          tools.forEach(tool -> definitions.put(tool.name(), tool));
          LOG.info("MCP tools listed from " + options.endpoint() + ": "
              + tools.stream().map(McpToolDefinition::name).toList());
          return List.copyOf(tools);
        });
  }

  /**
   * Calls a tool. A tool that runs and fails is a successful future holding
   * a result with {@code isError} set; the future fails only when the server
   * refuses the request or cannot be reached.
   */
  public Future<McpToolResult> callTool(String name, JsonObject arguments) {
    Objects.requireNonNull(name, "name");
    JsonObject args = arguments == null ? new JsonObject() : arguments;
    return connect()
        .compose(ignored -> definitionOf(name))
        .compose(definition -> {
          MultiMap headers = MultiMap.caseInsensitiveMultiMap();
          if (protocol == McpProtocol.STATELESS) {
            headers.add(NAME_HEADER, headerValue(name));
          }
          // Mirrored argument headers are sent in both protocols: 2026
          // servers require them, and other headers are ignored by servers
          // that do not use them.
          if (definition != null) {
            mirroredHeaders(definition.inputSchema(), args).forEach(headers::add);
          }
          JsonObject params = new JsonObject().put("name", name).put("arguments", args);
          LOG.fine("MCP tools/call " + name + " on " + options.endpoint());
          return rpc("tools/call", params, headers);
        })
        .map(McpToolResult::fromJson);
  }

  @Override
  public void close() {
    web.close();
  }

  // ── Negotiation ─────────────────────────────────────────────────────

  private Future<JsonObject> negotiate() {
    return switch (options.protocol()) {
      case STATELESS -> discover();
      case SESSION -> initialize();
      case AUTO -> discover().recover(err -> {
        if (shouldFallBack(err)) {
          LOG.info("MCP server at " + options.endpoint() + " rejected server/discover ("
              + err.getMessage() + "); falling back to " + McpProtocol.SESSION.version());
          return initialize();
        }
        return Future.failedFuture(err);
      });
    };
  }

  private static boolean shouldFallBack(Throwable err) {
    if (!(err instanceof McpClientException e) || e.isAuthFailure()) return false;
    return e.code() != McpClientException.NO_RPC_CODE
        || (e.httpStatus() >= 400 && e.httpStatus() < 500);
  }

  private Future<JsonObject> discover() {
    String version = McpProtocol.STATELESS.version();
    return exchange(McpProtocol.STATELESS, version, "server/discover", new JsonObject(),
            MultiMap.caseInsensitiveMultiMap(), false)
        .map(result -> {
          JsonArray supported = result.getJsonArray("supportedVersions");
          if (supported != null && !supported.contains(version)) {
            throw new McpClientException(McpClientException.NO_RPC_CODE,
                "Server does not support " + version + ": " + supported, null, 200);
          }
          protocol = McpProtocol.STATELESS;
          protocolVersion = version;
          serverInfo = result;
          LOG.info("MCP connected to " + options.endpoint() + " with " + version);
          return result;
        });
  }

  private Future<JsonObject> initialize() {
    String requested = McpProtocol.SESSION.version();
    JsonObject params = new JsonObject()
        .put("protocolVersion", requested)
        .put("capabilities", new JsonObject())
        .put("clientInfo", clientInfo());
    return exchange(McpProtocol.SESSION, requested, "initialize", params,
            MultiMap.caseInsensitiveMultiMap(), false)
        .compose(result -> {
          String negotiated = result.getString("protocolVersion", requested);
          protocol = McpProtocol.SESSION;
          protocolVersion = negotiated;
          serverInfo = result;
          return exchange(McpProtocol.SESSION, negotiated, "notifications/initialized",
                  new JsonObject(), MultiMap.caseInsensitiveMultiMap(), true)
              .map(ignored -> {
                LOG.info("MCP connected to " + options.endpoint() + " with " + negotiated
                    + (sessionId == null ? "" : " (session)"));
                return result;
              });
        });
  }

  // ── Requests ────────────────────────────────────────────────────────

  private Future<List<McpToolDefinition>> listPage(String cursor, List<McpToolDefinition> acc,
                                                   int page) {
    if (page >= MAX_PAGES) {
      return Future.failedFuture(new McpClientException(McpClientException.NO_RPC_CODE,
          "tools/list exceeded " + MAX_PAGES + " pages", null, 200));
    }
    JsonObject params = new JsonObject();
    if (cursor != null) params.put("cursor", cursor);
    return rpc("tools/list", params, MultiMap.caseInsensitiveMultiMap()).compose(result -> {
      for (Object tool : result.getJsonArray("tools", new JsonArray())) {
        if (tool instanceof JsonObject json) acc.add(McpToolDefinition.fromJson(json));
      }
      String next = result.getString("nextCursor");
      return next == null || next.isEmpty() ? Future.succeededFuture(acc)
          : listPage(next, acc, page + 1);
    });
  }

  private Future<McpToolDefinition> definitionOf(String name) {
    McpToolDefinition known = definitions.get(name);
    if (known != null) {
      return Future.succeededFuture(known);
    }
    // Header mirroring needs the schema: learn it before the first call.
    // If listing fails, call anyway and let the server decide.
    return listTools().map(ignored -> definitions.get(name))
        .recover(err -> Future.succeededFuture(null));
  }

  private Future<JsonObject> rpc(String method, JsonObject params, MultiMap headers) {
    return exchange(protocol, protocolVersion, method, params, headers, false);
  }

  private Future<JsonObject> exchange(McpProtocol mode, String version, String method,
                                      JsonObject params, MultiMap headers,
                                      boolean notification) {
    JsonObject body = new JsonObject().put("jsonrpc", "2.0").put("method", method);
    String id = notification ? null : options.clientName() + "-" + nextId.getAndIncrement();
    if (id != null) body.put("id", id);
    JsonObject p = params.copy();
    if (mode == McpProtocol.STATELESS) {
      JsonObject meta = p.getJsonObject("_meta", new JsonObject());
      meta.put(META_PROTOCOL_VERSION, version)
          .put(META_CLIENT_INFO, clientInfo())
          .put(META_CLIENT_CAPABILITIES, new JsonObject());
      p.put("_meta", meta);
    }
    body.put("params", p);

    HttpRequest<Buffer> request = web.postAbs(options.endpoint())
        .putHeader("Content-Type", "application/json")
        .putHeader("Accept", ACCEPT)
        .putHeader(PROTOCOL_VERSION_HEADER, version)
        .idleTimeout(options.requestTimeoutMs());
    if (mode == McpProtocol.STATELESS) {
      request.putHeader(METHOD_HEADER, method);
    } else if (sessionId != null) {
      request.putHeader(SESSION_HEADER, sessionId);
    }
    String token = options.bearerToken();
    if (token != null && !token.isBlank()) {
      request.putHeader("Authorization", "Bearer " + token);
    }
    headers.forEach(request::putHeader);

    return request.sendBuffer(Buffer.buffer(body.encode()))
        .timeout(options.requestTimeoutMs(), TimeUnit.MILLISECONDS)
        .recover(err -> Future.failedFuture(err instanceof McpClientException ? err
            : new McpClientException(method + " to " + options.endpoint() + " failed: "
                + err.getMessage(), err)))
        .map(response -> handle(response, method, id, notification));
  }

  private JsonObject handle(HttpResponse<Buffer> response, String method, String id,
                            boolean notification) {
    int status = response.statusCode();
    String session = response.getHeader(SESSION_HEADER);
    if (session != null && !session.isBlank() && "initialize".equals(method)) {
      sessionId = session;
    }
    Buffer buffer = response.body();
    int size = buffer == null ? 0 : buffer.length();
    if (size > options.maxResponseBytes()) {
      throw new McpClientException(McpClientException.NO_RPC_CODE, method + " response of "
          + size + " bytes exceeds the " + options.maxResponseBytes() + "-byte limit", null, status);
    }
    String text = buffer == null ? "" : buffer.toString(StandardCharsets.UTF_8);
    if (notification && status >= 200 && status < 300) {
      return new JsonObject();
    }

    JsonObject envelope = null;
    String contentType = response.getHeader("Content-Type");
    if (contentType != null && contentType.toLowerCase().startsWith("text/event-stream")) {
      envelope = fromEventStream(text, id);
    } else if (!text.isBlank()) {
      try {
        envelope = new JsonObject(text);
      } catch (DecodeException e) {
        envelope = null;
      }
    }

    if (envelope != null && envelope.getValue("error") instanceof JsonObject error) {
      throw new McpClientException(error.getInteger("code", McpClientException.NO_RPC_CODE),
          method + ": " + error.getString("message", "error"), error.getJsonObject("data"), status);
    }
    if (status < 200 || status >= 300) {
      throw new McpClientException(McpClientException.NO_RPC_CODE,
          method + ": HTTP " + status + excerpt(text), null, status);
    }
    if (envelope == null || !(envelope.getValue("result") instanceof JsonObject result)) {
      throw new McpClientException(McpClientException.NO_RPC_CODE,
          method + ": response is not a JSON-RPC result" + excerpt(text), null, status);
    }
    Object echoed = envelope.getValue("id");
    if (id != null && echoed != null && !id.equals(String.valueOf(echoed))) {
      throw new McpClientException(McpClientException.NO_RPC_CODE,
          method + ": response id " + echoed + " does not match request id " + id, null, status);
    }
    return result;
  }

  private JsonObject clientInfo() {
    return new JsonObject().put("name", options.clientName())
        .put("version", options.clientVersion());
  }

  // ── Wire helpers (package-private for tests) ────────────────────────

  /** The JSON-RPC response for {@code id} in a {@code text/event-stream} body. */
  static JsonObject fromEventStream(String body, String id) {
    for (String event : body.split("\\r?\\n\\r?\\n")) {
      StringBuilder data = new StringBuilder();
      for (String line : event.split("\\r?\\n")) {
        if (!line.startsWith("data:")) continue;
        String value = line.substring(5);
        if (value.startsWith(" ")) value = value.substring(1);
        if (!data.isEmpty()) data.append('\n');
        data.append(value);
      }
      if (data.isEmpty()) continue;
      try {
        JsonObject message = new JsonObject(data.toString());
        boolean isResponse = message.containsKey("result") || message.containsKey("error");
        if (isResponse && (id == null || id.equals(String.valueOf(message.getValue("id"))))) {
          return message;
        }
      } catch (DecodeException ignored) {
        // Not a JSON-RPC message: skip it.
      }
    }
    return null;
  }

  /**
   * The {@code Mcp-Param-*} headers for arguments whose input-schema
   * property carries {@code x-mcp-header} (2026-07-28). Absent or null
   * arguments produce no header.
   */
  static Map<String, String> mirroredHeaders(JsonObject inputSchema, JsonObject arguments) {
    Map<String, String> headers = new LinkedHashMap<>();
    collect(inputSchema, new ArrayList<>(), arguments, headers);
    return headers;
  }

  private static void collect(JsonObject schema, List<String> path, JsonObject arguments,
                              Map<String, String> headers) {
    if (schema == null || !(schema.getValue("properties") instanceof JsonObject properties)) {
      return;
    }
    for (String key : properties.fieldNames()) {
      if (!(properties.getValue(key) instanceof JsonObject property)) continue;
      List<String> childPath = new ArrayList<>(path);
      childPath.add(key);
      if (property.getValue("x-mcp-header") instanceof String headerName) {
        Object value = locate(arguments, childPath);
        if (value != null) {
          headers.put(PARAM_HEADER_PREFIX + headerName, headerValue(scalar(value)));
        }
      }
      collect(property, childPath, arguments, headers);
    }
  }

  private static Object locate(JsonObject root, List<String> path) {
    Object current = root;
    for (String segment : path) {
      if (!(current instanceof JsonObject obj) || !obj.containsKey(segment)) return null;
      current = obj.getValue(segment);
    }
    return current;
  }

  private static String scalar(Object value) {
    if (value instanceof Double d && d == Math.rint(d) && !d.isInfinite()) {
      return Long.toString(d.longValue());
    }
    if (value instanceof Float f && f == Math.rint(f) && !f.isInfinite()) {
      return Long.toString(f.longValue());
    }
    return String.valueOf(value);
  }

  /**
   * A header value as the 2026-07-28 transport requires: as-is when it is
   * visible ASCII without surrounding whitespace, otherwise
   * {@code =?base64?...?=} of its UTF-8 bytes.
   */
  static String headerValue(String value) {
    boolean plain = !value.startsWith(" ") && !value.startsWith("\t")
        && !value.endsWith(" ") && !value.endsWith("\t")
        && !(value.startsWith("=?base64?") && value.endsWith("?="));
    for (int i = 0; plain && i < value.length(); i++) {
      char c = value.charAt(i);
      plain = c >= 0x20 && c <= 0x7e;
    }
    return plain ? value
        : "=?base64?" + Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8))
            + "?=";
  }

  private static String excerpt(String text) {
    if (text == null || text.isBlank()) return "";
    String flat = text.replaceAll("\\s+", " ").strip();
    return ": " + (flat.length() > 200 ? flat.substring(0, 200) + "..." : flat);
  }
}
