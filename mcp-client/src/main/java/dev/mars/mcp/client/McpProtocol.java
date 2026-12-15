package dev.mars.mcp.client;

/**
 * Which MCP Streamable HTTP protocol the client speaks.
 */
public enum McpProtocol {

  /**
   * The stateless 2026-07-28 protocol: no handshake; every request carries
   * its protocol version, client info and capabilities in
   * {@code params._meta}, and mirrors routing fields into the
   * {@code MCP-Protocol-Version}, {@code Mcp-Method} and {@code Mcp-Name}
   * headers. Discovery is {@code server/discover}.
   */
  STATELESS("2026-07-28"),

  /**
   * The 2025-11-25 protocol: an {@code initialize} request and an
   * {@code notifications/initialized} notification, then requests carrying
   * the {@code MCP-Protocol-Version} header and, if the server issued one,
   * {@code Mcp-Session-Id}.
   */
  SESSION("2025-11-25"),

  /**
   * Try {@link #STATELESS} with {@code server/discover}; if the server
   * rejects it as a protocol error, fall back to {@link #SESSION}.
   */
  AUTO(null);

  private final String version;

  McpProtocol(String version) {
    this.version = version;
  }

  /** The protocol revision string, or {@code null} for {@link #AUTO}. */
  public String version() {
    return version;
  }
}
