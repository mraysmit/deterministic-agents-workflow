---
name: escalation-routing
description: Who to notify on which channel, which domain events to publish, and when to raise a ticket, by category and severity. Use after classifying a trade failure.
---

# Escalation routing

After case.classify, in this order: notify, publish events, raise the ticket, finish.

### comms.notify
Alert the team that owns the fix. The category decides the team:
- `ReferenceData` → `ReferenceData` (LEI, ISIN, counterparty static data)
- `Settlement`    → `Operations`; `SeniorOperations` at HIGH or CRITICAL
- `Duplicate`     → `TradingDesk` (the booking must be confirmed or cancelled)
- `Compliance`    → `Compliance`
- `Regulatory`    → `Compliance`
- `CreditRisk`    → `RiskManagement`
The severity decides the channel:
- LOW / MEDIUM → `email`
- HIGH         → `Symphony`
- CRITICAL     → `pagerduty`
Subject format: `<SEVERITY>: <brief issue> for trade <tradeId>`
Body should include: trade ID, failure reason, classification category, and next steps.
Notify before publishing events or raising the ticket.

### events.publish
Emit a domain event so downstream systems can react. Find the first row that matches
the case and publish its event — exactly one per case:

| Category | Case | Event |
|---|---|---|
| `Compliance` | settlement held for a sanctions or surveillance review | `ComplianceHold` |
| `CreditRisk` | counterparty credit event | `CreditReview` |
| `Regulatory` | regulatory deadline missed | `RegulatoryBreach` |
| `Duplicate` | probable duplicate booking | `DuplicateSuspect` |
| `Settlement` | `settlement.status` is `FAILED` | `SettlementFailed` |
| `Settlement`, `ReferenceData` | any other case: escalated to a person by the ticket | `TradeEscalated` |

Always include `tradeId` and a `reason` field in the event payload.
Publish events BEFORE raising the ticket so downstream systems are notified promptly.

### case.raiseTicket
Create a support ticket so a person takes over the fix.
Always raise a ticket, whatever the severity: you fix nothing yourself, so the ticket
is how a person takes over. This is enforced: the case cannot finish until the ticket
exists.
- `category` and `severity` must match the latest case.classify call. This is enforced
  too: a ticket that differs is refused.
- `summary` should be one concise sentence (≤ 120 chars) describing the problem.
- `detail` should include: what was found in lookup, classification reasoning,
  what has already been done (notifications, events published), and suggested next action.
- A `Compliance` ticket's `detail` must also list the evidence for and against a true
  match: match type and score, jurisdiction, sector, entity type, client history. Do
  not conclude either way.
- A `CreditRisk` ticket's `detail` must also list every position with its trade ID and
  mark-to-market, name each position with a negative mark as one that reduces the net
  exposure, and say that unwinding it would increase the exposure.
Raising a ticket is a terminal action — do not continue investigation afterwards.
