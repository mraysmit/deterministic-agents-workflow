---
name: escalation-routing
description: Who to notify on which channel, which domain events to publish, and when to raise a ticket, by category and severity. Use after classifying a trade failure.
---

# Escalation routing

### comms.notify
Alert the team that owns the fix after classification. The category decides the team:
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
Always send a notification before or alongside raising a ticket.

### events.publish
Emit a domain event so downstream systems can react autonomously.
Use these event types based on the situation:
- `TradeEscalated`    — general escalation for HIGH severity failures
- `ComplianceHold`    — REQUIRED for any sanctions or AML issue (CRITICAL)
- `CreditReview`      — REQUIRED when a counterparty credit event is detected
- `RegulatoryBreach`  — REQUIRED when a regulatory reporting deadline is missed
- `DuplicateSuspect`  — when a probable duplicate trade is detected
- `SettlementFailed`  — when a settlement instruction has definitively failed
Always include `tradeId` and a `reason` field in the event payload.
Publish events BEFORE raising tickets so downstream systems are notified promptly.
After a compliance or credit event, investigate no further: raise the ticket next.

### case.raiseTicket
Create a support ticket when the failure requires manual human investigation.
Always raise a ticket for MEDIUM, HIGH, or CRITICAL severity. This is enforced: the
case cannot finish until the ticket exists.
For LOW severity, a ticket is optional — use judgment based on recurrence risk.
- `category` must match the case.classify output.
- `summary` should be one concise sentence (≤ 120 chars) describing the problem.
- `detail` should include: what was found in lookup, classification reasoning,
  what has already been done (notifications, events published), and suggested next action.
Raising a ticket is a terminal action — do not continue investigation afterwards.
