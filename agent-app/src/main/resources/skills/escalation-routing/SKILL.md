---
name: escalation-routing
description: Who to notify on which channel, which domain events to publish, and when to raise a ticket, by severity. Use after classifying a trade failure.
---

# Escalation routing

### comms.notify
Alert the appropriate team after classification. Match channel to severity:
- LOW / MEDIUM → `email`   — team: Operations or ReferenceData
- HIGH         → `Symphony`   — team: TradingDesk or SeniorOperations
- CRITICAL     → `pagerduty` — team: RiskManagement or Compliance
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
Publishing an event is a terminal action for compliance/credit events.

### case.raiseTicket
Create a support ticket when the failure requires manual human investigation.
Always raise a ticket for MEDIUM, HIGH, or CRITICAL severity.
For LOW severity, a ticket is optional — use judgment based on recurrence risk.
- `category` must match the case.classify output.
- `summary` should be one concise sentence (≤ 120 chars) describing the problem.
- `detail` should include: what was found in lookup, classification reasoning,
  what has already been done (notifications, events published), and suggested next action.
Raising a ticket is a terminal action — do not continue investigation afterwards.
