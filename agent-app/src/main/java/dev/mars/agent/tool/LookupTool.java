package dev.mars.agent.tool;

import dev.mars.agent.runner.AgentContext;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.logging.Logger;

/**
 * Agent tool that simulates looking up reference and enrichment data for a
 * trade: the external-system query an agent makes before deciding what to do.
 *
 * <p><b>Tool name:</b> {@code data.lookup}<br>
 * <b>Side effects:</b> none (read-only simulation).
 *
 * <h2>Data</h2>
 * The records come from {@value #DATA_RESOURCE} on the classpath, keyed by
 * trade ID. They describe the same trades as the upstream trade XML in
 * {@code trades/} and the Workflow UI's {@code webroot/scenarios.json};
 * {@code ScenarioDataConsistencyTest} keeps the three in agreement. Every
 * record has {@code trade}, {@code counterparty}, {@code security} and
 * {@code settlement} sections; a scenario adds the sections its failure is
 * about ({@code fx}, {@code relatedTrades}, {@code screening},
 * {@code surveillance}, {@code tradeStructure}, {@code positions},
 * {@code netting}). A trade with no record returns {@code status: "not_found"}.
 *
 * <h2>Expected args</h2>
 * <pre>
 * {
 *   "tradeId":  "T-300",
 *   "fields":   ["counterparty", "settlement"]   // optional; omit for every section
 * }
 * </pre>
 *
 * <h2>Return value</h2>
 * <pre>
 * {
 *   "status":   "found",
 *   "tradeId":  "T-300",
 *   "sections": ["trade", "counterparty", "security", "settlement"],
 *   "data":     { "counterparty": { "name": "Acme Corp", "lei": "MISSING", ... }, ... }
 * }
 * </pre>
 */
public class LookupTool implements AgentTool {

  private static final Logger LOG = Logger.getLogger(LookupTool.class.getName());

  /** Classpath resource holding the reference data, keyed by trade ID. */
  public static final String DATA_RESOURCE = "trades/reference-data.json";

  private static final JsonObject DATA = load();

  private static JsonObject load() {
    try (InputStream in = LookupTool.class.getClassLoader().getResourceAsStream(DATA_RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("Missing classpath resource " + DATA_RESOURCE);
      }
      return new JsonObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot read " + DATA_RESOURCE, e);
    }
  }

  /** A copy of the record for {@code tradeId}, or {@code null} when there is none. */
  public static JsonObject record(String tradeId) {
    JsonObject record = DATA.getJsonObject(tradeId);
    return record == null ? null : record.copy();
  }

  @Override
  public String name() {
    return "data.lookup";
  }

  @Override
  public String description() {
    return "Looks up reference and enrichment data for a trade: the trade itself, the "
        + "counterparty, the security and settlement, plus whatever sections bear on its "
        + "failure (FX rates, related trades, sanctions screening, surveillance alerts, "
        + "linked trade structure, positions and netting).";
  }

  @Override
  public JsonObject schema() {
    return new JsonObject()
        .put("type", "object")
        .put("properties", new JsonObject()
            .put("tradeId", new JsonObject()
                .put("type", "string")
                .put("description", "The trade identifier to look up"))
            .put("fields", new JsonObject()
                .put("type", "array")
                .put("items", new JsonObject().put("type", "string"))
                .put("description", "Sections to return. Omit it to get every section: "
                    + "which sections a trade has depends on its failure.")))
        .put("required", new JsonArray().add("tradeId"));
  }

  @Override
  public Future<JsonObject> invoke(JsonObject args, AgentContext ctx) {
    String tradeId = args.getString("tradeId", ctx.caseId());
    LOG.info("Looking up data for tradeId=" + tradeId + " caseId=" + ctx.caseId());

    JsonObject fullData = record(tradeId);
    if (fullData == null) {
      LOG.info("No reference data for tradeId=" + tradeId);
      return Future.succeededFuture(new JsonObject()
          .put("status", "not_found")
          .put("tradeId", tradeId)
          .put("message", "No reference data is held for trade " + tradeId));
    }

    JsonArray fields = args.getJsonArray("fields");
    JsonObject data;
    if (fields != null && !fields.isEmpty()) {
      data = new JsonObject();
      for (int i = 0; i < fields.size(); i++) {
        String field = fields.getString(i);
        if (fullData.containsKey(field)) {
          data.put(field, fullData.getValue(field));
        }
      }
    } else {
      data = fullData;
    }

    // Name every section the record has, so a caller that asked for a subset
    // can see what it left out.
    JsonObject result = new JsonObject()
        .put("status", "found")
        .put("tradeId", tradeId)
        .put("sections", new JsonArray(fullData.fieldNames().stream().toList()))
        .put("data", data);

    LOG.info("Lookup completed for tradeId=" + tradeId + ": " + data.fieldNames().size()
        + " sections returned");
    return Future.succeededFuture(result);
  }
}
