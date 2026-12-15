package dev.mars.mcp.client;

import io.vertx.core.json.JsonObject;

/**
 * A request the server refused or the client could not complete: a JSON-RPC
 * error response, an HTTP error without one, or a malformed response.
 *
 * <p>A tool that ran and failed is <em>not</em> an exception: it is a
 * {@link McpToolResult} with {@code isError} set.
 */
public class McpClientException extends RuntimeException {

  /** Not a JSON-RPC error: transport or response-format problem. */
  public static final int NO_RPC_CODE = 0;
  public static final int METHOD_NOT_FOUND = -32601;
  public static final int INVALID_PARAMS = -32602;

  private final int code;
  private final int httpStatus;
  private final transient JsonObject data;

  public McpClientException(int code, String message, JsonObject data, int httpStatus) {
    super(message);
    this.code = code;
    this.data = data;
    this.httpStatus = httpStatus;
  }

  public McpClientException(String message, Throwable cause) {
    super(message, cause);
    this.code = NO_RPC_CODE;
    this.data = null;
    this.httpStatus = 0;
  }

  /** The JSON-RPC error code, or {@link #NO_RPC_CODE}. */
  public int code() {
    return code;
  }

  /** The HTTP status, or 0 if no response was received. */
  public int httpStatus() {
    return httpStatus;
  }

  /** The JSON-RPC error's {@code data}, if any. */
  public JsonObject data() {
    return data;
  }

  /** True when the server rejected the credentials (HTTP 401 or 403). */
  public boolean isAuthFailure() {
    return httpStatus == 401 || httpStatus == 403;
  }
}
