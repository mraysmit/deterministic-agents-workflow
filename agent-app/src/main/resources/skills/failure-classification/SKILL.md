---
name: failure-classification
description: Categories, exposure and severity rules for classifying a trade failure with case.classify. Use after gathering trade data and before notifying, publishing events or raising tickets.
---

# Failure classification

### case.classify
Use this AFTER data.lookup, once per case: the category from the signals in the
trade-failure-investigation skill, the severity below, and a `reason` that cites the
data behind both.

Categories:
- `ReferenceData`   — missing or invalid LEI, ISIN, counterparty static data
- `Settlement`      — amount mismatch, unmatched or failed settlement, deadline at risk
- `Duplicate`       — probable duplicate booking: a related trade with matchScore > 0.95
- `Compliance`      — sanctions screening or market surveillance hold
- `Regulatory`      — regulatory deadline missed, so a reporting obligation applies
- `CreditRisk`      — counterparty credit event or rating downgrade

Exposure is the amount, in USD, that is wrong or would be left unsettled:
- for an amount mismatch, the `discrepancy`;
- otherwise the settlement `amount`. A trade that cannot settle — whatever the
  cause, a missing LEI included — leaves its whole settlement amount unsettled,
  so its exposure is never zero. A matched trade that will settle on its value date has
  no exposure.
Count an amount in EUR or GBP at no less than its face value in USD.

In the `reason`, state the exposure and the severity rule that matched, for example
`HIGH: exposure $1,982,500 is $500k or more` or `CRITICAL: cascading failure`.

Severity rules — apply the first that matches:
- CRITICAL — sanctions screening flag, counterparty credit event, cascading failure
  (a failed trade blocks linked trades or leaves hedges mismatched), or regulatory
  deadline missed. These hold whatever the exposure.
- HIGH     — surveillance alert, regulatory deadline at risk, or exposure of $500k or more
- MEDIUM   — exposure above zero and under $500k
- LOW      — a data gap on a trade that will still settle (`settlement.status` = `MATCHED`): no exposure
