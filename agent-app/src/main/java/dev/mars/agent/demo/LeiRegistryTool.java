package dev.mars.agent.demo;

import dev.mars.mcp.tool.Tool;
import dev.mars.mcp.tool.ToolContext;
import dev.mars.mcp.tool.ToolExecutionException;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.List;
import java.util.Locale;

/**
 * {@code registry.lei}: looks up a fictional Legal Entity Identifier
 * registry by LEI or by legal name. Served by {@link DemoMcpServers}. The
 * records are invented: their LEIs carry valid ISO 17442 check digits but
 * identify no real entity. The counterparties match the pipeline's
 * reference data ({@code trades/reference-data.json}).
 */
public final class LeiRegistryTool implements Tool {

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
      new LeiRecord("529900HNOAA1KXQJUH54", "Acme Corp", "US", "ACTIVE", "LAPSED",
          "2025-02-11", "2026-02-11",
          "Registration lapsed: annual renewal is overdue. The entity is still active, "
              + "so the LEI is valid as an identifier but fails regulatory reporting checks "
              + "until renewed."),
      new LeiRecord("213800NORTHGATE00008", "Northgate Capital LLP", "GB", "ACTIVE", "ISSUED",
          "2025-11-04", "2026-11-04", null),
      new LeiRecord("5493001BRIGHTWATER42", "Brightwater Asset Management", "US", "ACTIVE",
          "ISSUED", "2025-08-19", "2026-08-19", null),
      new LeiRecord("549300HALCYONPTNR074", "Halcyon Partners LP", "US", "ACTIVE", "ISSUED",
          "2025-10-01", "2026-10-01", null),
      new LeiRecord("549300WESTBROOKCAP46", "Westbrook Capital LLC", "US", "ACTIVE", "ISSUED",
          "2025-12-15", "2026-12-15", null),
      new LeiRecord("549300MERIDIANFZE026", "Meridian Trading FZE", "AE", "ACTIVE", "ISSUED",
          "2025-06-30", "2026-06-30", null),
      new LeiRecord("529900GLOBALBANK0008", "Global Bank AG", "DE", "ACTIVE", "ISSUED",
          "2025-09-01", "2026-09-01", null),
      new LeiRecord("529900STERLINGHAR034", "Sterling & Hart Capital", "GB", "ACTIVE", "ISSUED",
          "2026-03-02", "2027-03-02", null));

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
