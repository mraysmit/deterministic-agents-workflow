---
name: trade-failure-investigation
description: How to investigate a trade failure - gather the trade's reference data, read the signals in it to choose the failure category, and order the corrective actions. Use for every trade failure before classifying or escalating.
---

# Trade failure investigation

### data.lookup
Use this as the FIRST step in every investigation, before any other action. Call it
with the `tradeId` and without `fields`: omitting `fields` returns every section, and
which sections hold the evidence depends on the failure. Do not skip this step even
if the failure reason seems obvious.

Every record has `trade`, `counterparty`, `security` and `settlement`. A failure adds
the sections it is about: `fx`, `relatedTrades`, `screening`, `surveillance`,
`tradeStructure`, `positions`, `netting`, `staticData`.

If the result's `status` is `not_found`, no reference data is held for the trade:
classify from the failure reason alone, and say so in the ticket.

## Reading the result

Match the data against these signals to choose the category. When several match,
the first in the table decides; mention the others in the ticket. The
failure-classification skill sets the severity.

| Signal in the data | What it means | Category |
|---|---|---|
| `screening.status` = `FLAGGED` (settlement `SCREENING_HOLD`) | possible sanctions match | `Compliance` |
| `surveillance.status` = `ALERT_OPEN` (settlement `SURVEILLANCE_HOLD`) | possible market abuse | `Compliance` |
| `counterparty.previousRating` present (settlement `CREDIT_HOLD`) | counterparty downgraded | `CreditRisk` |
| `settlement.hoursRemaining` ≤ 0 and the trade unsettled | regulatory settlement deadline missed | `Regulatory` |
| a `relatedTrades` entry with `matchScore` > 0.95 (settlement `PENDING_REVIEW`) | probable duplicate booking | `Duplicate` |
| `settlement.status` = `FAILED` | settlement failed: read `failReason` and the `instructions` the trade carried | `Settlement` |
| `settlement.status` = `AMOUNT_MISMATCH` | the amounts disagree: compare `fx.ourRate` and `fx.counterpartyRate` and their dates, and check whether the rate difference accounts for the `discrepancy` | `Settlement` |
| `settlement.hoursRemaining` > 0 and the trade unmatched | regulatory deadline at risk, not yet missed | `Settlement` |
| `counterparty.lei` = `MISSING` | the counterparty has no LEI in our static data | `ReferenceData` |
| another `counterparty` field is `MISSING`, and `settlement.status` = `MATCHED` | a static data gap that does not stop the trade settling: `staticData` says where the value can be found | `ReferenceData` |

Two sections change the severity rather than the category:
- `tradeStructure`: if the failed trade blocks a linked leg or leaves hedges
  mismatched, the failure cascades.
- `positions` and `netting`: after a downgrade, the exposure is the counterparty's
  whole portfolio, `netting.netAfterCollateral`, not the single trade.

## What you do not decide

- Do not clear a sanctions or surveillance alert, however weak the match looks.
  Record the evidence for and against a true match in the ticket: Compliance decides
  and releases the hold.
- Do not instruct unwinds or close-outs after a credit event. Record the netting
  effect of each position in the ticket: RiskManagement decides.

## Order of actions

1. `data.lookup`, then any other lookup tool your instructions name — gather the data.
2. `case.classify` — category and severity (see the failure-classification skill).
3. `comms.notify`, then `events.publish`, as the escalation-routing skill says.
4. `case.raiseTicket` — required for every case, with the classification's category and
   severity.

Raising a ticket ends the investigation: after it, finish with a short summary instead
of calling another tool. The case cannot finish until it is classified and its
ticket is raised.
