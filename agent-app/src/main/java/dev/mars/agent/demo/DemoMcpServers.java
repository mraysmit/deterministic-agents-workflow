package dev.mars.agent.demo;

import dev.mars.mcp.McpServerVerticle;
import dev.mars.mcp.tool.Tool;
import io.vertx.core.DeploymentOptions;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;

import java.util.Map;

/**
 * Demo MCP servers for the remote-tools path (see
 * {@code pipeline-demo-mcp.yaml}). Each is a separate MCP server on its own
 * port, as if run by a different team; they share one process only for
 * convenience:
 * <ul>
 *   <li>LEI registry, {@code registry.lei} ({@link LeiRegistryTool}):
 *       {@code 127.0.0.1:3101/mcp}</li>
 *   <li>SSI database, {@code ssi.lookup} ({@link SsiTool}):
 *       {@code 127.0.0.1:3102/mcp}</li>
 * </ul>
 * Ports can be changed with the {@code demo.lei.port} and
 * {@code demo.ssi.port} system properties. All their data is invented.
 * <pre>
 * mvn exec:java -pl agent-app -Dexec.mainClass=dev.mars.agent.demo.DemoMcpServers
 * </pre>
 */
public final class DemoMcpServers {

  public static final int LEI_PORT = 3101;
  public static final int SSI_PORT = 3102;

  private DemoMcpServers() {}

  public static void main(String[] args) {
    Vertx vertx = Vertx.vertx();
    serve(vertx, "LEI registry", new LeiRegistryTool(), Integer.getInteger("demo.lei.port", LEI_PORT))
        .compose(ignored -> serve(vertx, "SSI database", new SsiTool(),
            Integer.getInteger("demo.ssi.port", SSI_PORT)))
        .onFailure(err -> {
          System.err.println("Demo MCP servers failed to start: " + err.getMessage());
          vertx.close();
        });
  }

  /** Deploys one MCP server, on loopback, serving one tool. */
  public static Future<String> serve(Vertx vertx, String label, Tool tool, int port) {
    return vertx.deployVerticle(new McpServerVerticle(Map.of(tool.name(), tool)),
            new DeploymentOptions().setConfig(new JsonObject()
                .put("mcp.host", "127.0.0.1")
                .put("mcp.port", port)))
        .onSuccess(id -> System.out.println(label + " MCP server ready: http://127.0.0.1:"
            + port + "/mcp (tool: " + tool.name() + ")"));
  }
}
