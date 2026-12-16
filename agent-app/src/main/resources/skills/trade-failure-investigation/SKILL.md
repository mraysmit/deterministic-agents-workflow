---
name: trade-failure-investigation
description: How to investigate a trade failure - gather reference data first, read the key risk signals in it, and order the corrective actions. Use for every trade failure before classifying or escalating.
---

# Trade failure investigation

### data.lookup
Use this as the FIRST step in every investigation. Retrieve reference and enrichment
data for the trade before taking any action.
- Request all relevant fields: counterparty, security, settlement, fx, relatedTrades.
- Key signals to look for in the result:
  - `counterparty.lei = "MISSING"` → ReferenceData failure, likely HIGH severity.
  - `settlement.status = "AMOUNT_MISMATCH"` → check `fx` for rate discrepancy.
  - `settlement.status = "PENDING_REVIEW"` + `relatedTrades` present → probable duplicate.
  - `counterparty.sanctions` present → CRITICAL, must publish ComplianceHold.
  - `counterparty.creditEvent` present → CRITICAL, must publish CreditReview.
  - `settlement.regulatoryDeadline` in the past → HIGH, publish RegulatoryBreach.
- Do not skip this step even if the failure reason seems obvious.

## Order of actions

1. `data.lookup` — gather the data.
2. `case.classify` — categorise the failure (see the failure-classification skill).
3. Notify, publish events and raise a ticket as the escalation-routing skill requires.

Raising a ticket ends the investigation: after it, finish with a short summary instead
of calling another tool. A ticket is required for MEDIUM severity and above, so raise
it before finishing, including after a compliance or credit event.
