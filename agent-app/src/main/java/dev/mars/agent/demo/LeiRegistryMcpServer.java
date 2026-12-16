package dev.mars.agent.demo;

import dev.mars.mcp.McpServerVerticle;
import dev.mars.mcp.tool.Tool;
import dev.mars.mcp.tool.ToolContext;
import dev.mars.mcp.tool.ToolExecutionException;
import io.vertx.core.DeploymentOptions;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A stand-alone MCP server with one tool, {@code registry.lei}: a fictional
 * Legal Entity Identifier registry, for demonstrating the agent calling a
 * tool on a remote MCP server (see {@code pipeline-lei-registry.yaml}).
 *
 * <p>It runs in its own process, on {@code 127.0.0.1:3101/mcp} by default:
 * <pre>
 * mvn exec:java -pl agent-app -Dexec.mainClass=dev.mars.agent.demo.LeiRegistryMcpServer
 * </pre>
 * The port can be changed with the {@code lei.registry.port} system
 * property. The records are invented and their LEIs are not real.
 */
public final class LeiRegistryMcpServer {

  public static final int DEFAULT_PORT = 3101;

  private LeiRegistryMcpServer() {}

  public static void main(String[] args) {
    int port = Integer.getInteger("lei.registry.port", DEFAULT_PORT);
    Vertx vertx = Vertx.vertx();
    Tool tool = new LeiRegistryTool();
    vertx.deployVerticle(new McpServerVerticle(Map.of(tool.name(), tool)),
            new DeploymentOptions().setConfig(new JsonObject()
                .put("mcp.host", "127.0.0.1")
                .put("mcp.port", port)))
        .onSuccess(id -> System.out.println("LEI registry MCP server ready: http://127.0.0.1:"
            + port + "/mcp (tool: " + tool.name() + ")"))
        .onFailure(err -> {
          System.err.println("LEI registry MCP server failed to start: " + err.getMessage());
          vertx.close();
        });
  }

  /** One registry record, shaped loosely on GLEIF's Level 1 data. */
  record LeiRecord(String lei, String legalName, String jurisdiction, String entityStatus,
                   String registrationStatus, String lastUpdate, String nextRenewal,
                   String note) {
    JsonObject toJson() {
      JsonObject json = new JsonObject()
          .put("lei", lei)
          .put("legalName", legalName)
          .put("jurisdiction", jurisdiction)
          .put("entityStatus", entityStatus)
          .put("registrationStatus", registrationStatus)
          .put("lastUpdate", lastUpdate)
          .put("nextRenewal", nextRenewal);
      if (note != null) json.put("note", note);
      return json;
    }
  }

  static final List<LeiRecord> RECORDS = List.of(
      new LeiRecord("529900HNOAA1KXQJUH35", "Acme Corp", "US", "ACTIVE", "LAPSED",
          "2025-02-11", "2026-02-11",
          "Registration lapsed: annual renewal is overdue. The entity is still active, "
              + "so the LEI is valid as an identifier but fails regulatory reporting checks "
              + "until renewed."),
      new LeiRecord("549300EXAMPLE99999", "Meridian Trading FZE", "AE", "ACTIVE", "ISSUED",
          "2026-06-30", "2027-06-30", null),
      new LeiRecord("529900GLOBALBANK001", "Global Bank AG", "DE", "ACTIVE", "ISSUED",
          "2026-09-01", "2027-09-01", null),
      new LeiRecord("529900STERLINGHART1", "Sterling & Hart Capital", "GB", "ACTIVE", "ISSUED",
          "2026-03-02", "2027-03-02", null));

  /** Looks up registry records by LEI or by legal name. */
  static final class LeiRegistryTool implements Tool {

    @Override
    public String name() {
      return "registry.lei";
    }

    @Override
    public String description() {
      return "Looks up a legal entity in the LEI registry by LEI or by legal name. Returns "
          + "the registered legal name, jurisdiction, entity status, registration status "
          + "(ISSUED, LAPSED, RETIRED ...) and renewal dates.";
    }

    @Override
    public JsonObject schema() {
      return new JsonObject()
          .put("type", "object")
          .put("properties", new JsonObject()
              .put("lei", new JsonObject()
                  .put("type", "string")
                  .put("description", "The 20-character LEI to look up"))
              .put("legalName", new JsonObject()
                  .put("type", "string")
                  .put("description", "The entity's legal name, or part of it, "
                      + "when the LEI is unknown")));
    }

    @Override
    public Future<JsonObject> invoke(JsonObject args, ToolContext context) {
      String lei = args.getString("lei", "").strip().toUpperCase(Locale.ROOT);
      String name = args.getString("legalName", "").strip().toLowerCase(Locale.ROOT);
      if (lei.isEmpty() && name.isEmpty()) {
        return Future.failedFuture(new ToolExecutionException("invalid_arguments",
            "Give an lei or a legalName", false, null));
      }
      JsonArray matches = new JsonArray();
      for (LeiRecord record : RECORDS) {
        boolean hit = !lei.isEmpty() ? record.lei().equals(lei)
            : record.legalName().toLowerCase(Locale.ROOT).contains(name);
        if (hit) matches.add(record.toJson());
      }
      return Future.succeededFuture(new JsonObject()
          .put("query", new JsonObject().put("lei", lei).put("legalName", name))
          .put("found", !matches.isEmpty())
          .put("records", matches));
    }
  }
}
