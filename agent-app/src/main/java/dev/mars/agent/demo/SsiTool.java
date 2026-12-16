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
 * {@code ssi.lookup}: looks up a counterparty's standing settlement
 * instructions (SSIs) in a fictional SSI database, the current ones and
 * those they replaced. Served by {@link DemoMcpServers}. All data, including
 * BICs and accounts, is invented.
 *
 * <p>Global Bank AG's USD instructions changed on 2026-03-02, after T-900
 * was traded on 2026-02-27: a trade enriched with the old instructions
 * fails to match, which is the most common kind of settlement fail.
 */
public final class SsiTool implements Tool {

  /** One instruction set for a counterparty and currency. */
  record Ssi(String counterpartyLei, String counterparty, String currency, String status,
             String effectiveFrom, String effectiveTo, String beneficiaryBic,
             String agentBic, String account, String placeOfSettlement, String note) {
    JsonObject toJson() {
      JsonObject json = new JsonObject()
          .put("counterparty", counterparty)
          .put("counterpartyLei", counterpartyLei)
          .put("currency", currency)
          .put("status", status)
          .put("effectiveFrom", effectiveFrom)
          .put("beneficiaryBic", beneficiaryBic)
          .put("agentBic", agentBic)
          .put("account", account)
          .put("placeOfSettlement", placeOfSettlement);
      if (effectiveTo != null) json.put("effectiveTo", effectiveTo);
      if (note != null) json.put("note", note);
      return json;
    }
  }

  static final List<Ssi> RECORDS = List.of(
      new Ssi("529900GLOBALBANK0008", "Global Bank AG", "USD", "ACTIVE",
          "2026-03-02", null, "GBAGDEFFXXX", "CHASUS33XXX", "GB-USD-0042-7781", "FEDWIRE",
          "Re-issued by the counterparty on 2026-02-18 (notice SSI-2026-0218): USD moved "
              + "to a new correspondent, and the beneficiary BIC is now given in full "
              + "11-character form. Trades enriched before 2026-03-02 carry the old "
              + "instructions and must be re-enriched and re-instructed."),
      new Ssi("529900GLOBALBANK0008", "Global Bank AG", "USD", "SUPERSEDED",
          "2021-05-10", "2026-03-01", "GBAGDEFF", "CITIUS33XXX", "GB-USD-0042-1150", "FEDWIRE",
          null),
      new Ssi("529900GLOBALBANK0008", "Global Bank AG", "EUR", "ACTIVE",
          "2024-01-15", null, "GBAGDEFFXXX", "GBAGDEFFXXX", "DE89 3704 0044 0532 0130 00",
          "TARGET2", null),
      new Ssi("529900HNOAA1KXQJUH54", "Acme Corp", "USD", "ACTIVE",
          "2023-07-01", null, "ACMEUS33XXX", "IRVTUS3NXXX", "DTC-PART-0901", "DTCC", null),
      new Ssi("529900STERLINGHAR034", "Sterling & Hart Capital", "GBP", "ACTIVE",
          "2022-11-20", null, "STHAGB2LXXX", "STHAGB2LXXX", "CREST-PART-4471", "CREST", null));

  @Override
  public String name() {
    return "ssi.lookup";
  }

  @Override
  public String description() {
    return "Looks up a counterparty's standing settlement instructions (SSIs) by "
        + "counterparty name or LEI, optionally for one currency. Returns the active "
        + "instructions and the ones they replaced, with effective dates, beneficiary and "
        + "agent BICs, account and place of settlement.";
  }

  @Override
  public JsonObject schema() {
    return new JsonObject()
        .put("type", "object")
        .put("properties", new JsonObject()
            .put("counterparty", new JsonObject()
                .put("type", "string")
                .put("description", "The counterparty's name (or part of it) or its LEI"))
            .put("currency", new JsonObject()
                .put("type", "string")
                .put("description", "ISO 4217 settlement currency, e.g. USD; omit for all")))
        .put("required", new JsonArray().add("counterparty"));
  }

  @Override
  public Future<JsonObject> invoke(JsonObject args, ToolContext context) {
    String counterparty = args.getString("counterparty", "").strip();
    String currency = args.getString("currency", "").strip().toUpperCase(Locale.ROOT);
    if (counterparty.isEmpty()) {
      return Future.failedFuture(new ToolExecutionException("invalid_arguments",
          "Give a counterparty name or LEI", false, null));
    }
    String needle = counterparty.toLowerCase(Locale.ROOT);
    JsonArray matches = new JsonArray();
    for (Ssi ssi : RECORDS) {
      boolean who = ssi.counterpartyLei().equalsIgnoreCase(counterparty)
          || ssi.counterparty().toLowerCase(Locale.ROOT).contains(needle);
      boolean ccy = currency.isEmpty() || ssi.currency().equals(currency);
      if (who && ccy) matches.add(ssi.toJson());
    }
    return Future.succeededFuture(new JsonObject()
        .put("query", new JsonObject().put("counterparty", counterparty)
            .put("currency", currency))
        .put("found", !matches.isEmpty())
        .put("instructions", matches));
  }
}
