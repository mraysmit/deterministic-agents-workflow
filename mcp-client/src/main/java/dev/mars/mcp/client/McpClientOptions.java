package dev.mars.mcp.client;

import java.net.URI;
import java.util.Objects;

/**
 * Settings for one {@link McpClient}, i.e. one MCP server endpoint.
 *
 * @param endpoint         the server's Streamable HTTP endpoint, e.g.
 *                         {@code http://127.0.0.1:3001/mcp}
 * @param bearerToken      sent as {@code Authorization: Bearer ...}; null or
 *                         blank for none
 * @param protocol         the protocol to speak
 * @param clientName       {@code clientInfo.name} sent to the server
 * @param clientVersion    {@code clientInfo.version} sent to the server
 * @param requestTimeoutMs how long to wait for each response
 * @param maxResponseBytes responses larger than this are rejected
 */
public record McpClientOptions(
    String endpoint,
    String bearerToken,
    McpProtocol protocol,
    String clientName,
    String clientVersion,
    long requestTimeoutMs,
    int maxResponseBytes
) {
  public static final long DEFAULT_TIMEOUT_MS = 30_000;
  public static final int DEFAULT_MAX_RESPONSE_BYTES = 4 * 1024 * 1024;

  public McpClientOptions {
    Objects.requireNonNull(endpoint, "endpoint");
    URI uri = URI.create(endpoint);
    if (!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme())) {
      throw new IllegalArgumentException("endpoint must be an http or https URL: " + endpoint);
    }
    protocol = protocol == null ? McpProtocol.AUTO : protocol;
    clientName = clientName == null || clientName.isBlank() ? "mcp-client" : clientName;
    clientVersion = clientVersion == null || clientVersion.isBlank() ? "0.1.0" : clientVersion;
    if (requestTimeoutMs <= 0) {
      throw new IllegalArgumentException("requestTimeoutMs must be > 0");
    }
    if (maxResponseBytes <= 0) {
      throw new IllegalArgumentException("maxResponseBytes must be > 0");
    }
  }

  /** Defaults for everything but the endpoint: no token, {@link McpProtocol#AUTO}. */
  public static McpClientOptions of(String endpoint) {
    return new McpClientOptions(endpoint, null, McpProtocol.AUTO, null, null,
        DEFAULT_TIMEOUT_MS, DEFAULT_MAX_RESPONSE_BYTES);
  }

  public McpClientOptions withBearerToken(String token) {
    return new McpClientOptions(endpoint, token, protocol, clientName, clientVersion,
        requestTimeoutMs, maxResponseBytes);
  }

  public McpClientOptions withProtocol(McpProtocol value) {
    return new McpClientOptions(endpoint, bearerToken, value, clientName, clientVersion,
        requestTimeoutMs, maxResponseBytes);
  }

  public McpClientOptions withClientInfo(String name, String version) {
    return new McpClientOptions(endpoint, bearerToken, protocol, name, version,
        requestTimeoutMs, maxResponseBytes);
  }

  public McpClientOptions withRequestTimeoutMs(long value) {
    return new McpClientOptions(endpoint, bearerToken, protocol, clientName, clientVersion,
        value, maxResponseBytes);
  }

  public McpClientOptions withMaxResponseBytes(int value) {
    return new McpClientOptions(endpoint, bearerToken, protocol, clientName, clientVersion,
        requestTimeoutMs, value);
  }

  @Override
  public String toString() {
    // Never print the token.
    return "McpClientOptions[endpoint=" + endpoint + ", protocol=" + protocol
        + ", bearerToken=" + (bearerToken == null || bearerToken.isBlank() ? "none" : "***")
        + ", client=" + clientName + "/" + clientVersion
        + ", requestTimeoutMs=" + requestTimeoutMs + "]";
  }
}
