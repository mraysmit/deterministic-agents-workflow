package dev.mars.agent.tool;

import dev.mars.agent.config.McpServerConfig;
import dev.mars.mcp.client.McpClient;
import dev.mars.mcp.client.McpClientOptions;
import dev.mars.mcp.client.McpProtocol;
import dev.mars.mcp.client.McpToolDefinition;
import io.vertx.core.Future;
import io.vertx.core.Vertx;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Logger;

/**
 * The tools of the remote MCP servers configured under {@code mcpServers},
 * as {@link RemoteMcpTool}s.
 *
 * <p>{@link #load()} lists every server's tools. It fails, so that startup
 * fails, when a server cannot be reached or refuses, when a tool named in a
 * server's {@code tools} filter does not exist there, or when two servers
 * offer the same tool name. Skipping a server instead would quietly change
 * which tools the agent has.
 *
 * <p>Owns one {@link McpClient} per server; {@link #close()} closes them.
 */
public final class RemoteMcpTools implements AutoCloseable {

  private static final Logger LOG = Logger.getLogger(RemoteMcpTools.class.getName());

  private final Map<McpServerConfig, McpClient> clients = new LinkedHashMap<>();

  private RemoteMcpTools() {}

  /**
   * Creates one client per server. Nothing is sent until {@link #load()}.
   *
   * @param clientName    {@code clientInfo.name} sent to every server
   * @param clientVersion {@code clientInfo.version} sent to every server
   * @throws IllegalArgumentException if two servers share a name
   */
  public static RemoteMcpTools create(Vertx vertx, List<McpServerConfig> servers,
                                      String clientName, String clientVersion) {
    Objects.requireNonNull(vertx, "vertx");
    RemoteMcpTools tools = new RemoteMcpTools();
    Set<String> names = new HashSet<>();
    for (McpServerConfig server : servers) {
      if (!names.add(server.name())) {
        throw new IllegalArgumentException("mcpServers: duplicate name: " + server.name());
      }
    }
    for (McpServerConfig server : servers) {
      McpClientOptions options = McpClientOptions.of(server.endpoint())
          .withBearerToken(server.resolvedAuthToken())
          .withProtocol(protocol(server.protocol()))
          .withClientInfo(clientName, clientVersion);
      if (server.timeoutMs() > 0) {
        options = options.withRequestTimeoutMs(server.timeoutMs());
      }
      tools.clients.put(server, McpClient.create(vertx, options));
    }
    return tools;
  }

  /** Lists every server's tools, in configuration order. */
  public Future<List<AgentTool>> load() {
    List<Future<List<RemoteMcpTool>>> perServer = new ArrayList<>();
    clients.forEach((server, client) -> perServer.add(load(server, client)));
    return Future.all(perServer).map(all -> {
      Map<String, RemoteMcpTool> byName = new LinkedHashMap<>();
      for (int i = 0; i < perServer.size(); i++) {
        List<RemoteMcpTool> serverTools = all.resultAt(i);
        for (RemoteMcpTool remote : serverTools) {
          RemoteMcpTool other = byName.putIfAbsent(remote.name(), remote);
          if (other != null) {
            throw new IllegalStateException("Tool " + remote.name() + " is offered by MCP servers '"
                + other.serverName() + "' and '" + remote.serverName()
                + "'; use a tools filter to take it from one of them");
          }
        }
      }
      return List.<AgentTool>copyOf(byName.values());
    });
  }

  private static Future<List<RemoteMcpTool>> load(McpServerConfig server, McpClient client) {
    return client.listTools()
        .recover(err -> Future.failedFuture(new IllegalStateException("MCP server '"
            + server.name() + "' at " + server.endpoint() + " could not list its tools: "
            + err.getMessage(), err)))
        .map(listed -> {
          Map<String, McpToolDefinition> available = new LinkedHashMap<>();
          listed.forEach(def -> available.put(def.name(), def));
          List<String> wanted = server.tools().isEmpty()
              ? List.copyOf(available.keySet()) : server.tools();
          List<String> missing = wanted.stream().filter(n -> !available.containsKey(n)).toList();
          if (!missing.isEmpty()) {
            throw new IllegalStateException("MCP server '" + server.name() + "' has no tool "
                + missing + "; it offers " + available.keySet());
          }
          List<RemoteMcpTool> tools = wanted.stream()
              .map(n -> new RemoteMcpTool(server.name(), client, available.get(n)))
              .toList();
          LOG.info("MCP server '" + server.name() + "' (" + client.protocolVersion() + "): tools "
              + wanted + (server.tools().isEmpty() ? "" : " of " + available.keySet()));
          return tools;
        });
  }

  @Override
  public void close() {
    clients.values().forEach(McpClient::close);
  }

  private static McpProtocol protocol(String value) {
    return switch (value) {
      case "stateless" -> McpProtocol.STATELESS;
      case "session" -> McpProtocol.SESSION;
      default -> McpProtocol.AUTO;
    };
  }
}
