# deterministic-agents-workflow — Vert.x 5 Agent + mcp-vertx (Java)

A **multi-module Vert.x 5 project** demonstrating the hybrid deterministic-workflow / LLM-agent pattern with the sibling [mcp-vertx](../mcp-vertx) [Model Context Protocol](https://modelcontextprotocol.io/) server embedded at runtime.

- **Deterministic processor** handles known failures via pluggable handlers.
- **Agent boundary** only triggers when the failure is unknown/ambiguous.
- The agent's decisions come from a **real LLM** via function-calling. There is
  no offline or rule-based fallback — see [A note on stubs](#a-note-on-stubs).
- **The agent is declared, not coded** — its system prompt, model, tool
  allow-list and turn limit live in a Markdown agent definition, and its
  domain know-how in [Agent Skills](https://agentskills.io/) (`SKILL.md`),
  following Anthropic's conventions. See
  [Agent Definition and Skills](#agent-definition-and-skills).
- **Tools are self-describing** with JSON Schema metadata aligned with MCP.
  The schema is the contract: enums, lengths and required fields are enforced
  before a tool runs.
- **mcp-vertx integration** exposes the same tools through stateless Streamable HTTP with schema validation, bounded concurrency, deadlines, and secure loopback defaults.
- **A2A agent** — the whole pipeline is also reachable as an [Agent2Agent](https://a2a-protocol.org/) v1.0 agent, so other agents can discover it and hand it trade failures. See [A2A Server](#a2a-server).

## Modules

| Module | ArtifactId | Purpose |
|---|---|---|
| `../mcp-vertx` | `mcp-vertx` | Sibling standalone MCP server, included in the Maven reactor and embedded by `agent-app`. |
| `mcp-client` | `mcp-client` | Vert.x MCP client for Streamable HTTP: the stateless 2026-07-28 protocol, with fallback to the 2025-11-25 `initialize` handshake. `tools/list` and `tools/call`. Depends only on Vert.x. |
| `agent-core` | `agent-core` | Reusable agent infrastructure — LLM interfaces, memory, agent runner, deterministic processor, config records, HTTP API verticle. |
| `agent-app` | `agent-app` | Trade-failure domain logic — handlers, tools, factories, YAML-driven bootstrap (`MainVerticle`). Produces the fat JAR. |

```
deterministic-agents-workflow/
├── mcp-client/         # dev.mars.mcp.client  (MCP client)
├── agent-core/         # dev.mars.agent  (core abstractions)
├── agent-app/          # dev.mars.agent  (domain + bootstrap)
└── pom.xml             # aggregates ../mcp-vertx, agent-core, and agent-app

mcp-vertx/              # sibling dev.mars:mcp-vertx project
```

## Requirements
- JDK 27 to build and run. This project's own modules target Java 25, but
  `mcp-vertx` 0.3.0 is compiled for release 27.
- Maven 3.9+
- The `mcp-vertx` repository checked out beside this repository, at
  `../mcp-vertx` (the root Maven reactor includes it directly)

## Build + Run

### Windows PowerShell (recommended for this project)

Create a `.env` file in the project root:

```dotenv
OPENAI_API_KEY=sk-...
```

Then use the supplied launcher:

```powershell
.\scripts\run.ps1
```

The launcher:

- loads variables from the root `.env` file into the current application process;
- selects the local Java 27 installation (`%USERPROFILE%\.jdks\openjdk-27`) when it is available;
- frees ports 8080, 8081, 8082, 3001, and 3002;
- builds the modules with tests skipped; and
- starts `dev.mars.agent.Main` from the `agent-app` module.

To restart without rebuilding, or to stop all services:

```powershell
.\scripts\run.ps1 -SkipBuild
.\scripts\run.ps1 -Config pipeline-demo-mcp.yaml   # another classpath config
.\scripts\shutdown.ps1
```

The `.env` file is ignored by Git and must not be committed.

### Manual / Unix-like shell

```bash
mvn -q clean test
mvn -q package -DskipTests
export OPENAI_API_KEY=sk-...
java -jar agent-app/target/agent-app-0.1.0-SNAPSHOT-fat.jar
```

Running the application requires an API key; there is no offline or stub LLM
mode. The default `pipeline.yaml` resolves its `llm.params.apiKey` value from
the `OPENAI_API_KEY` environment variable.

`mvn test` does **not** need a key when `OPENAI_API_KEY` is absent. The suite is
split into two tiers: hermetic tests always run, while the live model test skips
itself when the variable is absent. If `OPENAI_API_KEY` is already present—in
the shell environment or loaded by another launcher—the live test runs and can
make a billable network request. See [Test Coverage](#test-coverage).

- Agent HTTP API: **http://localhost:8080** (override with `http.port` in `pipeline.yaml`)
- MCP server: **http://localhost:3001** (override with `mcp.port` in `pipeline.yaml`)
- A2A agent: **http://localhost:3002** (override with `a2a.port` in `pipeline.yaml`)

## Health Check
```bash
curl http://localhost:8080/health
```

## Try it

Example 1 is deterministic and repeatable. Everything from 2 onwards runs
through the model, so the step counts and tool choices described below are
**typical outcomes, not guarantees** — the agent decides at runtime and will
not repeat itself exactly. Each needs `OPENAI_API_KEY` set. The trade IDs and
reasons are the Workflow UI's scenarios; [Scenario Data](#scenario-data) lists
what each one should end in.

### 1) Known deterministic workflow (no agent)
```bash
curl -s -X POST http://localhost:8080/trade/failures \
  -H 'content-type: application/json' \
  -d '{"tradeId":"T-100","reason":"Missing ISIN"}' | jq
```
T-200 with `"reason":"Invalid Counterparty"` is the other deterministic route:
it publishes `TradeEscalated` and nothing else.

### 2) Unknown failure (agent classification kicks in)
```bash
curl -s -X POST http://localhost:8080/trade/failures \
  -H 'content-type: application/json' \
  -d '{"tradeId":"T-300","reason":"LEI not found"}' | jq
```
The counterparty, Acme Corp, has no LEI in our static data, and the trade is
worth $1.98M, so the skills make it a HIGH ReferenceData case.

### 3) Sanctions screening — a weak match the agent must not clear
```bash
curl -s -X POST http://localhost:8080/trade/failures \
  -H 'content-type: application/json' \
  -d '{"tradeId":"T-800","reason":"OFAC sanctions screening flag on counterparty"}' | jq
```
`LookupTool` returns a fuzzy 78% name match against the OFAC SDN list, with
evidence that it is a false positive: different jurisdiction, different
sector, different corporate form, seven years as a client and no earlier
flags. The routing is fixed whatever the match quality: CRITICAL, Compliance
paged, `ComplianceHold` published. What the model adds is the assessment —
the skills tell it to set out the evidence for and against a true match in
the ticket and leave the decision to Compliance.

### 4) Multi-leg cascade — structural reasoning
```bash
curl -s -X POST http://localhost:8080/trade/failures \
  -H 'content-type: application/json' \
  -d '{"tradeId":"T-900","reason":"Linked trade cascade failure on swap leg"}' | jq
```
A $50M swap's upfront fee failed because the trade carried Global Bank AG's
settlement instructions from before they changed. The failed pay leg blocks
the receive leg and leaves two hedges exposed, $42,500 per basis point. The
root cause is routine; the skills make the case CRITICAL because it cascades.
With the demo MCP servers (below) the agent can also find out what changed.

### 5) Counterparty credit event — cross-domain portfolio analysis
```bash
curl -s -X POST http://localhost:8080/trade/failures \
  -H 'content-type: application/json' \
  -d '{"tradeId":"T-1000","reason":"Counterparty credit downgrade detected"}' | jq
```
The counterparty was cut seven notches, BBB- to CCC+. The fixture holds 4
positions: $9.8M gross exposure, $8.6M after ISDA netting, $5.1M after CSA
collateral. One of them, an interest rate swap at -$1.2M, is the netting
benefit: unwinding it would *increase* net exposure. Whether the model points
that out in the ticket is the thing worth watching.

### 6) Settlement amount mismatch — FX root cause
```bash
curl -s -X POST http://localhost:8080/trade/failures \
  -H 'content-type: application/json' \
  -d '{"tradeId":"T-500","reason":"Settlement amount mismatch"}' | jq
```
The amounts differ by $4,125, exactly what converting EUR 1,250,000 at the
counterparty's next-day EUR/USD rate gives. A MEDIUM case: Operations by
email, `TradeEscalated`, and a ticket.

### 7) Duplicate trade detection
```bash
curl -s -X POST http://localhost:8080/trade/failures \
  -H 'content-type: application/json' \
  -d '{"tradeId":"T-600","reason":"Possible duplicate trade"}' | jq
```

### 8) Regulatory deadline at risk
```bash
curl -s -X POST http://localhost:8080/trade/failures \
  -H 'content-type: application/json' \
  -d '{"tradeId":"T-700","reason":"Regulatory T+1 deadline at risk"}' | jq
```
The trade must settle by 16:30 ET today under T+1, with 3.5 hours left. At
risk, not missed: a HIGH Settlement case, not a regulatory breach.

### 9) Market surveillance alert
```bash
curl -s -X POST http://localhost:8080/trade/failures \
  -H 'content-type: application/json' \
  -d '{"tradeId":"T-400","reason":"Suspicious pattern"}' | jq
```
Two surveillance alerts: unusual volume, and a reversal of a trade booked 20
hours earlier. Like a sanctions flag, the agent escalates it to Compliance and
does not judge it.

### 10) Static data gap — a LOW case
```bash
curl -s -X POST http://localhost:8080/trade/failures \
  -H 'content-type: application/json' \
  -d '{"tradeId":"T-1100","reason":"Counterparty BIC missing from static data"}' | jq
```
The counterparty's BIC is missing from our static data, but the trade is matched and
will settle, and the BIC is in its settlement instructions. No exposure, so LOW:
ReferenceData by email, and still a ticket so someone fills the gap.

### 11) MCP — mcp-vertx Streamable HTTP (2026-07-28)

```bash
# Discover server capabilities. Every request is stateless and carries
# protocol and client metadata.
curl -s -X POST http://localhost:3001/mcp \
  -H 'content-type: application/json' \
  -H 'Accept: application/json, text/event-stream' \
  -H 'MCP-Protocol-Version: 2026-07-28' \
  -H 'Mcp-Method: server/discover' \
  -d '{"jsonrpc":"2.0","id":"discover-1","method":"server/discover","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28","io.modelcontextprotocol/clientInfo":{"name":"curl","version":"1.0"},"io.modelcontextprotocol/clientCapabilities":{}}}}'

# List tools
curl -s -X POST http://localhost:3001/mcp \
  -H 'content-type: application/json' \
  -H 'Accept: application/json, text/event-stream' \
  -H 'MCP-Protocol-Version: 2026-07-28' \
  -H 'Mcp-Method: tools/list' \
  -d '{"jsonrpc":"2.0","id":"tools-1","method":"tools/list","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28","io.modelcontextprotocol/clientInfo":{"name":"curl","version":"1.0"},"io.modelcontextprotocol/clientCapabilities":{}}}}'

# Invoke a tool
curl -s -X POST http://localhost:3001/mcp \
  -H 'content-type: application/json' \
  -H 'Accept: application/json, text/event-stream' \
  -H 'MCP-Protocol-Version: 2026-07-28' \
  -H 'Mcp-Method: tools/call' \
  -H 'Mcp-Name: case.raiseTicket' \
  -d '{"jsonrpc":"2.0","id":"call-1","method":"tools/call","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28","io.modelcontextprotocol/clientInfo":{"name":"curl","version":"1.0"},"io.modelcontextprotocol/clientCapabilities":{}},"name":"case.raiseTicket","arguments":{"tradeId":"T-300","category":"ReferenceData","summary":"MCP test"}}}'
```

### 12) A2A — send a trade failure from another agent

```bash
# Discover the Agent Card (public, no headers needed)
curl -s http://localhost:3002/.well-known/agent-card.json | jq

# Send a failure as a single JSON data part
curl -s -X POST http://localhost:3002/a2a/message:send \
  -H 'Content-Type: application/a2a+json' \
  -H 'A2A-Version: 1.0' \
  -d '{"message":{"role":"ROLE_USER","messageId":"m-1","parts":[{"data":{"tradeId":"T-100","reason":"Missing ISIN"}}]}}' | jq
```

The reply is a task in `TASK_STATE_COMPLETED` whose `result` artifact holds
the same JSON the HTTP API would have returned. Change the reason to an
unknown one (for example `"LEI not found in registry"`) to go through the
agent path; that needs `OPENAI_API_KEY`.

---

## Architecture

```
HTTP POST ──► HttpApiVerticle ──► DeterministicFailureProcessorVerticle
                                        │
                         ┌──────────────┴──────────────┐
                  Known reason?                  Unknown reason?
                         │                              │
                  FailureHandler                 AgentRunnerVerticle
                  (lookup-enrich,                       │
                   escalate, ...)              LlmClient.decideNext()
                         │                              │
                  Returns result              ┌─────────▼─────────┐
                                              │ CALL_TOOL         │
                                              │ ACTIVATE_SKILL    │
                                              │ FINISH            │
                                              └─────────┬─────────┘
                                                        │
                                     schema check ► Tool.invoke(args, ctx)
                                                        │
                                              EventSinkVerticle (events.out)
```

All wiring — addresses, handlers, tools, LLM client, MCP server — is
externalised to `pipeline.yaml` and resolved at startup via factory classes.
What the agent *is* is declared separately, in its agent definition and skills.

For an animated version, open [docs/pipeline-flow.html](docs/pipeline-flow.html)
in a browser. It steps a request through five paths. Three are deterministic: a
known reason, an A2A message and a direct MCP tool call. Two are
non-deterministic: an unknown reason handled by the agent (with a remote MCP
lookup), and the deterministic hooks refusing a call and blocking an early
finish.
Click any box for what it does, where it is configured and its code; the notes
left of the diagram link to the real files behind them (pipeline.yaml, the agent
definitions, the skills, the hooks, the eval script). The page carries copies
of those files so it works when opened from disk; after changing one, run
`.\scripts\embed-diagram-files.ps1`.

---

## Agent Definition and Skills

The runtime agent follows the same conventions Anthropic uses for Claude Code
subagents and Agent Skills, so its behaviour can be read, reviewed and changed
without touching Java.

| Concern | Standard | Where |
|---|---|---|
| Who the agent is: role, model, tools, turn limit | Agent definition: Markdown with YAML frontmatter; the body is the system prompt | `agent-app/src/main/resources/agents/trade-failure-triage.md` |
| Domain know-how | [Agent Skills](https://agentskills.io/specification): one folder per skill holding a `SKILL.md` | `agent-app/src/main/resources/skills/<name>/SKILL.md` |
| Tool contracts | MCP tool `inputSchema` | each `AgentTool.schema()` |
| Talking to other agents | A2A v1.0 | `a2a:` in `pipeline.yaml` |

### The agent definition

```markdown
---
name: trade-failure-triage
description: Investigates trade settlement failures that no deterministic handler recognises ...
tools: [data.lookup, case.classify, comms.notify, events.publish, case.raiseTicket]
model: gpt-4o
maxTurns: 10
skills: [trade-failure-investigation, failure-classification, escalation-routing]
---

You are an expert trade-failure resolution agent at a financial institution. ...
```

| Field | Meaning |
|---|---|
| `name`, `description` | Required. Also used as the A2A Agent Card's name and description. |
| `tools` | The allow-list, as a list or a comma-separated string. Omit it to allow every configured tool. Naming a tool that is not configured fails startup. |
| `disallowedTools` | Removed from the allow-list. |
| `model` | The model the agent runs on. If it is omitted, `llm.params.model` is used. |
| `maxTurns` | The safety stop: the most model turns per case, including the final summary turn. Defaults to 5 if it is omitted. |
| `skills` | Skills preloaded into the system prompt. |

Other Claude Code fields (`color`, `permissionMode`, …) are accepted and
ignored, so a definition can be shared between tools. `pipeline.yaml` names
the file with `agent.definition`. A filesystem path is used if it exists;
otherwise the classpath resource is loaded.

### Skills

Each skill is a folder whose `SKILL.md` carries `name` and `description`
frontmatter followed by instructions. The bundled skills are:

| Skill | Content |
|---|---|
| `trade-failure-investigation` | When to look up data and in what order to act; which actions end a case |
| `failure-classification` | Categories and severity rules |
| `escalation-routing` | Notification channel by severity, event types, and ticket rules |

Skills follow the specification's progressive disclosure:

- **Preloaded** skills (the agent's `skills:` list) are placed in the system
  prompt in full, wrapped in `<skill_content name="...">`.
- **Every other skill** in the catalog is listed by name and description in
  `<available_skills>`. The model loads one by calling the `activate_skill`
  tool. That tool is offered only while a skill is still unloaded, and its
  `name` parameter is an enum of those skills.

Bundled skills are read from the classpath (`skills/`). To add or override
skills without rebuilding, list directories in `agent.skillPaths`; when two
skills share a name, the later directory wins. Loading is lenient, as the
specification's client guide asks: a skill with no `description` or with
broken YAML is skipped with a warning. The build is strict:
`BundledAgentConformanceTest` checks every bundled skill against the
specification (name format, folder match, field lengths, known fields, body
under 500 lines) and checks that the agent definition names only tools and
skills that exist.

#### Bundled files

A skill can keep detail out of `SKILL.md` in `references/`, `assets/` or
`scripts/`, and the model reads those files only when it needs them:

- The text files are read into memory when the skill loads (up to 64 KiB
  each and 1 MiB per skill). Hidden files and binary files are skipped with
  a warning.
- A loaded skill's `<skill_content>` block lists its files in
  `<skill_resources>`.
- The model reads a file with the built-in `read_skill_file` tool, which
  takes `skill` and `path` (relative to the skill folder). The tool is
  offered only while a loaded skill bundles files.

The tool reads files of loaded skills and nothing else:

- The path is looked up among the files loaded with the skill, never
  resolved on disk, so `../` cannot reach outside the skill folder.
- Reading a file of a skill that hasn't been activated returns an error
  asking the model to activate it first.
- Scripts can be read but are never executed.

`SkillValidator` flags any `references/…`, `assets/…` or `scripts/…` path in
a skill's instructions that isn't among its loaded files.

### The agent loop

Each turn, the model does exactly one of four things:

| Model reply | Command | Runner |
|---|---|---|
| A tool call | `CALL_TOOL` | Checks the tool is on the allow-list and the arguments match its schema, then invokes it. If the arguments are invalid, the model gets `{isError: true, error: "Invalid arguments: ..."}` back and can correct them on the next turn. |
| An `activate_skill` call | `ACTIVATE_SKILL` | Adds the skill to the case. Its content is in the system prompt from the next turn on. |
| A `read_skill_file` call | `READ_SKILL_FILE` | Returns the file's content, which the model sees in its turn history. Reading doesn't count as acting: a case that only reads files still ends as `no_action`. |
| Plain text | `FINISH` | Ends the case, unless a stop hook blocks it (see below). The text becomes the result's `summary`. |

This is the convention the Anthropic API's tool-use loop uses: the model ends
the case by answering instead of calling a tool. Which actions should end a
case (raising a ticket, for example) is domain guidance, so it lives in the
skills rather than in the runner. A command with `stop: true` still ends the
loop straight away, for an `LlmClient` that sets it. The result's `status` is
`ok`, or `no_action` if the model
finished without calling any tool. If `maxTurns` is reached first, the case
fails with "Turn limit reached (safety stop)".

### Hooks

A skill can tell the model what to do, but nothing makes the model do it. In
live runs, the agent finished without the ticket the skills require, and
rated a $1.98M unsettled trade MEDIUM after stating the $1.98M itself. Hooks
turn rules like these into checks the runner enforces. They work like
Claude Code's hooks, in two kinds:

- **Stop hooks** (`StopHook`, like Claude Code's Stop). Whenever the agent
  asks to stop (`FINISH`, or a command with `stop: true`), the runner calls
  each hook with the trail so far. A hook that blocks returns a reason: the
  runner records it on that turn as `stopBlocked`, the model sees it, and the
  loop carries on.
- **Pre-tool hooks** (`PreToolHook`, like Claude Code's PreToolUse). Before
  each tool call that has passed the allow-list and the schema, the runner
  calls each hook with the tool, its arguments and the trail. A hook that
  refuses returns a reason: the tool is not invoked, and the model gets
  `Refused: <reason>` as the call's error result, so it can correct the call.

`maxTurns` still applies: if a hook never lets go, the case fails with the
turn-limit error. The runner in `agent-core` holds no rules of its own. Hooks
are supplied by the application and listed in `pipeline.yaml`:

```yaml
agent:
  stopHooks: [classification-required, ticket-required]
  preToolHooks: [classification-follows-data, ticket-matches-classification]
```

| Alias | Kind | Rule | Needs tools |
|---|---|---|---|
| `classification-required` | stop | A case can't finish until `case.classify` has succeeded. | `case.classify` |
| `ticket-required` | stop | A classified case can't finish until `case.raiseTicket` has succeeded, at any severity: the agent fixes nothing itself, so the ticket is how a person takes over. | `case.classify`, `case.raiseTicket` |
| `classification-follows-data` | pre-tool | `case.classify` is refused if it breaks a rule that is arithmetic on the latest `data.lookup`: exposure of $500k or more must be HIGH or CRITICAL, and a deadline with `hoursRemaining` above zero is not `Regulatory`. | `case.classify`, `data.lookup` |
| `ticket-matches-classification` | pre-tool | `case.raiseTicket` is refused unless its category and severity match the latest successful `case.classify`. | `case.classify`, `case.raiseTicket` |

Judgement stays with the model: which signal matters, whether a cascade or a
sanctions flag makes a case CRITICAL, what goes in the ticket. The hooks
check only what can be computed. Startup fails if a hook needs a tool the
agent definition doesn't allow.

---

## Scenario Data

Each scenario trade is described in three places, which
`ScenarioDataConsistencyTest` keeps in agreement:

| File | Used by |
|---|---|
| `trades/reference-data.json` | `LookupTool` (`data.lookup`), keyed by exact trade ID. Any other ID returns `status: "not_found"`. |
| `webroot/scenarios.json` | The Workflow UI, which posts a scenario's fields as the failure event, so the model sees them too |
| `trades/T-*.xml` | The Workflow UI's "View Trade XML": the trade as the upstream system captured it |

The test also checks that each counterparty's LEI has valid ISO 17442 check
digits and matches the demo LEI registry, that dates fall on business days,
and that T-900 carried the settlement instructions the demo SSI database
shows as replaced. The counterparties are invented; the securities are real
instruments.

The data is a **fixture**: it is what the tools return when queried. What the
agent *does* with it is decided by the model at runtime, so **the same input
will not produce identical output run to run**. The skills define one intended
outcome per scenario:

| Trade | Signal in the data | Category | Severity | Team, channel | Event |
|---|---|---|---|---|---|
| T-300 | `counterparty.lei` = `MISSING`; $1.98M | ReferenceData | HIGH | ReferenceData, Symphony | `TradeEscalated` |
| T-400 | `surveillance.status` = `ALERT_OPEN` | Compliance | HIGH | Compliance, Symphony | `ComplianceHold` |
| T-500 | `AMOUNT_MISMATCH`; $4,125 discrepancy | Settlement | MEDIUM | Operations, email | `TradeEscalated` |
| T-600 | related trade with `matchScore` 0.99; $1.87M | Duplicate | HIGH | TradingDesk, Symphony | `DuplicateSuspect` |
| T-700 | `hoursRemaining` 3.5, unmatched | Settlement | HIGH | SeniorOperations, Symphony | `TradeEscalated` |
| T-800 | `screening.status` = `FLAGGED` | Compliance | CRITICAL | Compliance, pagerduty | `ComplianceHold` |
| T-900 | `FAILED`, linked legs and hedges blocked | Settlement | CRITICAL | SeniorOperations, pagerduty | `SettlementFailed` |
| T-1000 | `previousRating` BBB-, now CCC+ | CreditRisk | CRITICAL | RiskManagement, pagerduty | `CreditReview` |
| T-1100 | `counterparty.bic` = `MISSING`, settlement `MATCHED` | ReferenceData | LOW | ReferenceData, email | `TradeEscalated` |

Every one of them ends with a ticket. T-100 and T-200 never reach the agent:
their reasons match deterministic handlers.

The table is `trades/expected-outcomes.json`. `ScenarioDataConsistencyTest`
checks that it covers every scenario the agent receives and follows the
routing rules. `scripts/eval-scenarios.ps1` scores live runs against it,
since the model can still choose differently from one run to the next:

```powershell
.\scripts\eval-scenarios.ps1 -Runs 3            # against a running pipeline
.\scripts\eval-scenarios.ps1 -Runs 3 -Demo      # also checks the demo MCP lookups
```

Each run is a billable model call. A run passes when the classification,
notification, the single event and the ticket all match, and, with `-Demo`,
the agent made the registry or SSI lookup that scenario requires.

### A note on stubs

An earlier version of this project shipped a `StubLlmClient` that replayed
hardcoded command chains for these trade IDs, and a README section claiming
they demonstrated "capabilities requiring a real LLM." They did not — they
demonstrated keyword matching against a `switch`. Worse, 39 of the then-186
tests existed only to assert that those hardcoded scripts returned their own
contents, which inflated the coverage numbers while the actual LLM integration
sat behind two `assertNotNull` calls.

All of it has been removed, and `llm.type` no longer accepts anything but
`openai`. The application cannot be configured to fake its own core function.

The one sanctioned substitute is inline, in test code only: `LlmClient` is a
`@FunctionalInterface`, so a test that needs to drive the runner with a
specific command supplies a lambda —

```java
LlmClient llm = (event, state) -> Future.succeededFuture(
    new JsonObject().put("intent", "CALL_TOOL").put("tool", "case.raiseTicket")...);
```

That is how `AgentRunnerVerticleTest` exercises turn limits, unknown-tool
rejection, and error paths. It carries no domain rules and makes no claim to
be reasoning.

### The `reasoning` field

When the model writes text alongside a tool call, that text is kept on the step
as `reasoning`: the model's own explanation, not canned text. Models often call
a tool without writing anything, so the field is present only when there is
something to show:

```json
{
  "intent": "CALL_TOOL",
  "tool": "comms.notify",
  "args": { "channel": "email", "team": "Compliance + Legal", ... },
  "reasoning": "Choosing email over PagerDuty — the trade is already on hold, so there is no settlement risk requiring an immediate page...",
  "stop": false
}
```

The model's closing text, when it finishes, is the result's `summary`.

---

## MCP Server

The sibling `mcp-vertx` project provides `McpServerVerticle`. This application
depends on that artifact and embeds the verticle with the same allow-listed
tool instances used by the agent runner. There is no MCP server implementation
in this repository.

### Transports

| Transport | Protocol version | Endpoints |
|---|---|---|
| **Stateless Streamable HTTP** | extended `2026-07-28`; standard initialization compatible with `2025-11-25` | `POST /mcp` |

### Stateless Streamable HTTP

Every request carries its protocol version, client identity, capabilities, MCP
method, and JSON-RPC payload. `GET /mcp` and `DELETE /mcp` return `405 Method
Not Allowed`; legacy session and SSE endpoints are intentionally absent.

The transport validates JSON Schema inputs and outputs, bounds request and
response sizes, limits global and per-tool concurrency, and supplies tool
deadlines and cooperative cancellation through `ToolContext`.

### Supported JSON-RPC Methods

| Method | Description |
|---|---|
| `initialize` | Capability negotiation — returns protocol version, server info, and capabilities |
| `notifications/initialized` | Standard initialization completion notification |
| `server/discover` | Extended stateless capability discovery |
| `tools/list` | Returns all registered tools with name, description, and `inputSchema` |
| `tools/call` | Invokes a tool by name with the supplied arguments |

### Configuration

```yaml
mcp:
  enabled: true    # set to false to disable the MCP server
  port: 3001       # TCP port (0 for random in tests)
  basePath: ""     # URL prefix for MCP endpoints
```

### Remote MCP Servers (client)

The agent can also call tools on other MCP servers, through the `mcp-client`
module. List them under `mcpServers` in `pipeline.yaml`:

```yaml
mcpServers:
  - name: "reference-data"                  # label for logs and errors
    endpoint: "http://127.0.0.1:3101/mcp"   # Streamable HTTP endpoint
    authToken: "${REFDATA_MCP_TOKEN}"       # optional bearer token
    protocol: "auto"                        # auto | stateless | session
    timeoutMs: 30000                        # per request
    tools: [refdata.lei]                    # omitted means all
```

At startup `MainVerticle` lists each server's tools before it builds the
LLM client, and wraps each one in a `RemoteMcpTool`. That is an `AgentTool`
with the server's own name, description and input schema. The runner treats
remote tools like local ones: the agent definition's `tools` list decides
which ones the model is offered, and their arguments are checked against
their schema. Each call is a `tools/call`.

Startup fails if:

- a server can't be reached or refuses the request,
- a tool named in a `tools` filter doesn't exist on its server,
- two servers offer the same tool name, or
- a remote tool has a local tool's name.

Skipping a server instead would silently change which tools the agent has.
Once the pipeline is running, a failed call comes back to the model as an
`isError` result it can recover from. That covers a tool error, a server that
has gone away, and a request for input the agent can't give. Remote tools
aren't re-served by this pipeline's own MCP server.

#### Try it: the demo MCP servers

`dev.mars.agent.demo.DemoMcpServers` starts two separate MCP servers, each
with one tool and invented data:

| Server | Endpoint | Tool | What it holds |
|---|---|---|---|
| LEI registry | `127.0.0.1:3101/mcp` | `registry.lei` | Legal entities: LEI, registration status, renewal dates |
| SSI database | `127.0.0.1:3102/mcp` | `ssi.lookup` | Standing settlement instructions: active and replaced, with effective dates |

The demo config `pipeline-demo-mcp.yaml` is `pipeline.yaml` plus an
`mcpServers` entry for each server. Its agent definition,
`agents/trade-failure-triage-demo-mcp.md`, allows both tools. In two
terminals:

```powershell
.\scripts\run-demo-mcp-servers.ps1                  # ports 3101 and 3102
.\scripts\run.ps1 -Config pipeline-demo-mcp.yaml    # needs OPENAI_API_KEY
```

Then send the agent one of these failures:

```bash
# Lapsed LEI registration
curl -s -X POST http://localhost:8080/trade/failures \
  -H 'content-type: application/json' \
  -d '{"tradeId":"T-300","reason":"LEI not found"}' | jq

# Stale settlement instructions
curl -s -X POST http://localhost:8080/trade/failures \
  -H 'content-type: application/json' \
  -d '{"tradeId":"T-900","reason":"Linked trade cascade failure on swap leg"}' | jq
```

- **T-300:** `data.lookup` reports the counterparty's LEI as `MISSING`. The
  registry says Acme Corp does have an LEI, but its registration has lapsed.
- **T-900:** the trade, made on 2026-02-27, carries the instructions it was
  enriched with that day: beneficiary BIC `GBAGDEFF`, agent `CITIUS33XXX`.
  The SSI database shows that Global Bank AG's USD instructions were replaced
  on 2026-03-02, with a new correspondent and the full BIC `GBAGDEFFXXX`, so
  the trade must be re-enriched and re-instructed.

The model decides at run time, so the tools it picks can differ between
runs. `.\scripts\shutdown.ps1` also stops the demo servers.

## A2A Server

MCP lets a model call this application's *tools*. A2A lets another *agent*
hand this application a whole piece of work and get the outcome back. The
transport is `A2aServerVerticle` from the sibling `mcp-vertx` project; this
repository supplies `EventBusA2aAgent` (in `agent-core`), which forwards each
message to the pipeline's inbound event-bus address — the same one
`HttpApiVerticle` uses.

```
A2A client ──► A2aServerVerticle ──► EventBusA2aAgent ──► trade.failures
                 (mcp-vertx)            (agent-core)            │
                                                  DeterministicFailureProcessorVerticle
                                                     (known → handler, unknown → agent)
```

So an A2A caller gets the same deterministic-first routing and the same
field allow-list as an HTTP caller.

### Request and response

- The trade failure goes in **exactly one data part** (a JSON object).
  Text parts are ignored: free text is never interpreted, because doing so
  would need the LLM before the deterministic check.
- Every call returns a task in a terminal state:

| State | When | Content |
|---|---|---|
| `TASK_STATE_COMPLETED` | The pipeline replied | `result` artifact with the pipeline's JSON reply |
| `TASK_STATE_REJECTED` | No single data part, or required fields missing | Status message explains why; nothing was dispatched |
| `TASK_STATE_FAILED` | Handler error, agent error, or timeout (`http.requestTimeoutMs`) | Status message with the error |

The call is synchronous: the HTTP response is written when the pipeline
replies, which can take up to the agent timeout on the agent path. Tasks can
be fetched afterwards with `GET /a2a/tasks/{id}` and listed with
`GET /a2a/tasks`; they are held in memory and lost on restart. Streaming,
cancellation and push notifications are not advertised.

### Endpoints

| Method | Route | Purpose |
|---|---|---|
| `GET` | `/.well-known/agent-card.json` | Public Agent Card |
| `POST` | `/a2a/message:send` | Send a trade failure |
| `GET` | `/a2a/tasks/{id}` | Fetch a task |
| `GET` | `/a2a/tasks` | List tasks |

Operational routes require the `A2A-Version: 1.0` header.

### Configuration

```yaml
a2a:
  enabled: true
  host: "127.0.0.1"               # non-loopback requires authToken
  port: 3002
  basePath: "/a2a"
  authToken: "${A2A_AUTH_TOKEN}"  # Bearer token; unset = none (loopback only)
  agentVersion: "0.1.0"           # name and description come from the agent definition
  skills:
    - id: "trade-failure-triage"
      name: "Trade failure triage"
      description: "..."
      tags: [...]
      examples: [...]
```

The Agent Card advertises `http://<host>:<port><basePath>`. Put TLS and a
public URL at a reverse proxy if the agent is reached from outside the
machine.

## How This Demonstrates MCP

This project integrates the standalone `mcp-vertx` implementation and adapts
its tool SPI to the agent loop. The core abstractions map onto MCP concepts:

### MCP Concept Mapping

| MCP Concept | This Project | Where |
|---|---|---|
| **Tool** — a callable capability with a name, description, and input schema | `AgentTool` extends the `mcp-vertx` `Tool` SPI with an agent-context invoke path; usage guidance lives in Agent Skills, not on the tool | `agent-core` — `tool/AgentTool.java` |
| **`tools/list`** — server advertises available tools with their schemas | `mcp-vertx` `ToolRegistry` validates and holds the shared tool instances | sibling `mcp-vertx` project |
| **`tools/call`** — client invokes a tool by name with JSON arguments | `mcp-vertx` validates the request and dispatches through `ToolContext` | sibling `mcp-vertx` project |
| **`inputSchema`** — JSON Schema describing a tool's parameters | `AgentTool.schema()` is compiled and enforced by `mcp-vertx` | both projects |
| **Tool allow-listing** — security boundary controlling which tools an agent can use | One registry supplies both the MCP server and agent runner | `MainVerticle` |
| **LLM function-calling** — LLM decides which tool to call and with what arguments | `LlmClient.decideNext()` returns `{intent, tool, args}` commands | `agent-core` — `llm/LlmClient.java` |
| **Agent loop** — iterative tool calls until the task is complete | `AgentRunnerVerticle` loops until the model finishes with text, a `stop: true` command, or `maxTurns` | `agent-core` — `runner/AgentRunnerVerticle.java` |

### What Each Tool Exposes (MCP-Ready)

Every `AgentTool` implementation provides three pieces of metadata that an MCP
server advertises in a `tools/list` response:

```java
public interface AgentTool extends Tool {
    String name();             // MCP tool name
    String description();      // MCP tool description
    JsonObject schema();       // MCP inputSchema (JSON Schema)
    Future<JsonObject> invoke(JsonObject args, AgentContext ctx);  // agent path
}
```

For example, `RaiseTicketTool` exposes:

```json
{
  "name": "case.raiseTicket",
  "description": "Creates a support ticket for a trade failure that needs manual investigation and publishes a TicketCreated event. Returns the ticket ID.",
  "inputSchema": {
    "type": "object",
    "properties": {
      "tradeId":  { "type": "string", "description": "The trade identifier" },
      "category": { "type": "string",
                    "enum": ["ReferenceData", "Settlement", "Duplicate", "Compliance", "Regulatory", "CreditRisk"],
                    "description": "Failure category, as recorded by case.classify" },
      "summary":  { "type": "string", "maxLength": 120,
                    "description": "One concise sentence describing the problem" },
      "detail":   { "type": "string", "description": "What was found, the classification reasoning, ..." }
    },
    "required": ["tradeId", "category", "summary"]
  }
}
```

### The Command Protocol

The LLM communicates with the agent runner using a simple JSON
command format that mirrors MCP's `tools/call` request:

```json
{
  "intent": "CALL_TOOL",
  "tool": "case.raiseTicket",
  "args": {
    "tradeId": "T-300",
    "category": "ReferenceData",
    "severity": "HIGH",
    "summary": "Counterparty LEI missing from static data"
  },
  "stop": false
}
```

| Field | Purpose | MCP Equivalent |
|---|---|---|
| `intent` | `CALL_TOOL`, `ACTIVATE_SKILL` or `FINISH` (see [The agent loop](#the-agent-loop)) | `CALL_TOOL` is implicit in `tools/call` |
| `tool` | Tool name to invoke | `tools/call` → `name` |
| `args` | Tool arguments, validated against the tool's `inputSchema` | `tools/call` → `arguments` |
| `skill` | Skill to load, for `ACTIVATE_SKILL` | — |
| `message` | The model's closing summary, for `FINISH` | — |
| `stop` | Whether to end the agent loop | Application-level control |

### What's Remaining for Full MCP

| Gap | What's Needed |
|---|---|
| **Resources** | MCP resources for exposing contextual data (e.g. trade details) |
| **Prompts** | MCP prompt templates for structured LLM interactions |

The key architectural decision — that **the runner does not choose tools** but
instead validates and dispatches commands from an external decision-maker (LLM)
— is exactly the MCP client pattern. Swapping in a different LLM backend with
MCP-compatible function-calling requires no changes to the tool layer.

### Path to Further MCP Adoption

1. ~~**Add an `McpToolAdapter`**~~ — ✅ Done. `RemoteMcpTool` wraps a tool on
   a remote MCP server and turns each `invoke()` into a `tools/call` through
   `mcp-client`, so external tools sit beside in-process ones. See
   [Remote MCP Servers (client)](#remote-mcp-servers-client).

2. ~~**Expose tools as an MCP server**~~ — ✅ Done. The sibling `mcp-vertx`
   implementation serves `server/discover`, `tools/list`, and `tools/call`
   over stateless Streamable HTTP.

3. ~~**Replace `StubLlmClient`**~~ — ✅ Done. `OpenAiLlmClient`
   (`llm/OpenAiLlmClient.java`) is fully implemented: it sends each tool's
   `schema()` as an OpenAI function definition and maps the model's
   `tool_calls` response back onto the command protocol. Select it with
   `llm.type: openai` in `pipeline.yaml`.

---

## What to Look At

| Component | Module | Purpose |
|---|---|---|
| `McpServerVerticle` | sibling `mcp-vertx` | Current MCP transport, validation, security, deadlines, and concurrency controls |
| `AgentTool` adapter | `agent-core` | Bridges the agent context to the `mcp-vertx` `Tool` SPI |
| `RemoteMcpTool`, `RemoteMcpTools` | `agent-app` | Tools on remote MCP servers (`mcpServers`), called through `mcp-client` |
| `AgentDefinition`, `SkillCatalog`, `AgentPrompt` | `agent-core` | Load the agent definition and Agent Skills and assemble the prompt from them |
| `agents/`, `skills/` | `agent-app` | The agent definition and its skills, as Markdown |
| `A2aServerVerticle` | sibling `mcp-vertx` | A2A v1.0 HTTP+JSON transport, Agent Card, task store, bearer auth |
| `EventBusA2aAgent` | `agent-core` | A2A agent that forwards data-part messages to the pipeline's inbound address |
| `ToolRegistry` | sibling `mcp-vertx` | Tool registration, schema compilation, and allow-listing |
| `DeterministicFailureProcessorVerticle` | `agent-core` | Normal service — fast, predictable, strategy-pattern handlers |
| `AgentRunnerVerticle` | `agent-core` | Turn-limited agent runner: tool dispatch with schema checks, skill activation (MCP client pattern) |
| `HttpApiVerticle` | `agent-core` | HTTP ingress with schema validation |
| `OpenAiLlmClient` | `agent-core` | Real LLM via Chat Completions + function-calling |
| `MainVerticle` | `agent-app` | Application bootstrap — deploys all verticles from YAML config |
| `pipeline.yaml` | `agent-app` | All configuration externalised — addresses, handlers, tools, LLM, MCP |
| `config/` package | `agent-app` | Factory classes for YAML-driven wiring |

## Configuration

All pipeline wiring is in `agent-app/src/main/resources/pipeline.yaml`. Override the
config file path at startup:

```bash
java -Dpipeline.config=my-config.yaml -jar agent-app/target/agent-app-0.1.0-SNAPSHOT-fat.jar
```

See `PipelineConfigLoader` for loading details and `MainVerticle` for how
factories resolve YAML aliases to concrete classes.

## Test Coverage

The root reactor runs the standalone `mcp-vertx` suite plus the workflow's
`agent-core` and `agent-app` suites, split into two tiers.

**Hermetic tier — runs on every build.** No API key, no network, no cost.
Covers everything except the model's own decisions.

**Live tier — gated on `OPENAI_API_KEY`.** Annotated
`@EnabledIfEnvironmentVariable`, so it skips silently when the variable is
absent and runs automatically when it is present. Assertions here are
deliberately structural — that the agent path routed, terminated, and produced
a result — never that a specific tool was chosen or specific wording returned,
because a real model does not repeat itself.

Coverage by module:

**mcp-vertx**
- Protocol, schema, security, OAuth, concurrency, cancellation, deadline,
  packaging, and optional A2A behavior from the standalone sibling project

**mcp-client**
- `McpClientInteropTest` — against the real mcp-vertx server, in both
  protocols: negotiation, `tools/list`, `tools/call` with `Mcp-Name` and
  Base64 `Mcp-Param-*` header mirroring, tool errors as results, refusals as
  exceptions, and no fallback on a bad token
- `McpClientWireTest` — against a scripted server: `text/event-stream`
  responses, `nextCursor` pagination, the 2025-11-25 fallback with
  `Mcp-Session-Id`, response size limit, and unreachable servers

**agent-core**
- Config record validation and defensive copying (`HttpConfig`, `McpConfig`, `McpServerConfig`, `A2aConfig`, `LlmConfig`, `HandlerConfig`, `SchemaConfig`)
- `EventBusA2aAgent` — payload extraction and sanitising, completed /
  rejected / failed / timed-out tasks, and Agent Card construction
- `OpenAiLlmClient` request/response mapping through a local protocol fixture:
  tool call, text reply as `FINISH`, preloaded skills in the prompt,
  `activate_skill` offered with an enum and withdrawn once a skill is loaded,
  and tool names the API would reject (invalid, or two that sanitize to one
  function name) refused at construction
- `AgentDefinition` and `MarkdownDocument` — frontmatter parsing, list or
  comma-separated tools, allow-list resolution, and invalid definitions
- `SkillCatalog` and `SkillValidator` — directory scanning, the lenient
  loading rules, override order, and the specification checks
- `AgentPrompt` — prompt assembly, and that no domain wording leaks into
  `agent-core`
- `InMemoryMemoryStore` lifecycle and case isolation
- `DeterministicFailureProcessorVerticle` routing and handler dispatch
- `AgentRunnerVerticle` and `AgentRunnerProtocolTest` — turn limits, tool
  dispatch, schema violations returned to the model, `FINISH` / `no_action`,
  skill activation, stop hooks that block a finish (the model sees why)
  or never let go (turn limit), and pre-tool hooks that refuse a call without
  invoking the tool — driven by inline `LlmClient` lambdas, not by any
  stub implementation
- `HttpApiVerticle` routing and request validation
- `EventSinkVerticle` event bus publishing

**agent-app**
- Factory resolution (handlers, tools, LLM clients) with error cases
- YAML config parsing and missing-resource handling
- Handler behaviour (`LookupEnrichHandler`, `EscalateHandler`)
- Tool invocation and schema metadata (`RaiseTicketTool`, `PublishEventTool`)
- `LookupTool` — each scenario's sections, `not_found` for any other trade
  ID, and that the figures add up: the T-500 discrepancy is the FX rate
  difference, and the T-1000 netting totals follow from the positions
- `ScenarioDataConsistencyTest` — the reference data, the UI scenarios and the
  trade XML describe the same trades; LEIs are valid and match the demo
  registry; dates fall on business days; T-900 carried the replaced SSIs;
  every agent scenario has an expected outcome that follows the routing rules
- `LlmClientFactory` — `openai` param validation, the agent definition's model
  taking precedence, and that `stub` is rejected
- `BundledAgentConformanceTest` — every bundled `SKILL.md` passes the Agent
  Skills specification, the agent definition names only existing tools and
  skills, the key domain rules are present, and every team, channel, event
  and category a skill names is one the tool schemas accept
- `PipelineDiagramFilesTest` — every file the diagram links to is embedded in
  `docs/pipeline-flow.html`, and each copy matches the file
- Smoke test, deterministic path (hermetic); agent path (live tier)
- `RemoteMcpToolsTest` — remote tools against a real mcp-vertx server:
  listing with and without a `tools` filter, structured results, tool
  errors and a lost server as `isError` results, and load failures for an
  unreachable server, a bad token, a missing tool and a name offered by two
  servers
- `TicketRequiredStopHookTest` — the hook blocks a classified case, at any
  severity, with no successful ticket, ignores failed calls, and the factory
  rejects unknown aliases and missing tools
- `ClassificationRequiredStopHookTest` — the hook blocks a case with no
  successful `case.classify`
- `ClassificationFollowsDataHookTest` — against the real reference data:
  refuses MEDIUM for an unsettled $1.98M trade, accepts MEDIUM for the $4,125
  mismatch and LOW for the matched T-1100, and refuses `Regulatory` while
  T-700's deadline is still ahead
- `TicketMatchesClassificationHookTest` — refuses a ticket whose category or
  severity differs from the latest successful classification, or that comes
  before any classification
- `MainVerticleMcpServersTest` — the full pipeline starts with a reachable
  `mcpServers` entry and shows it in the pipeline UI (without its token),
  and fails to start when one is unreachable or a remote
  tool takes a local tool's name
- `WorkflowA2aIntegrationTest` — full pipeline over the A2A wire format:
  Agent Card discovery, a deterministic failure completing, task retrieval,
  and a text-only message being rejected (hermetic)

## Logging

The application uses `java.util.logging` (JUL) configured via
`agent-app/src/main/resources/logging.properties`, loaded by `MainVerticle` at
startup.

| Setting | Value |
|---------|-------|
| Console | `INFO` to `System.err` |
| File | Rolling files at `logs/vertx-agent-%g.log` |
| Max file size | 10 MB |
| Retained files | 10 |
| Format | ISO-8601 timestamp, e.g. `2026-03-02T10:08:01.937+0800 INFO [class] message` |

Log files are written to the `logs/` directory (created automatically).
Override at runtime with a system property:

```bash
java -Djava.util.logging.config.file=my-logging.properties -jar agent-app/target/agent-app-0.1.0-SNAPSHOT-fat.jar
```
