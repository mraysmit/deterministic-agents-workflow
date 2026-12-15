# AGENTS.md

Guidance for coding agents working in this repository. Read the README for
what the project does; this file records the rules that are not obvious from
the code.

## Setup

- **JDK 27** and Maven 3.9+. This repo's modules target release 25, but
  `mcp-vertx` 0.3.0 is compiled for release 27, so building and running need
  JDK 27. On Windows the launcher uses `%USERPROFILE%\.jdks\openjdk-27`.
- **`../mcp-vertx` must be checked out beside this repo.** The root `pom.xml`
  lists it as a reactor module; the build fails without it. Its Maven
  coordinates are `io.github.mraysmit:mcp-vertx`, and its Java packages are
  `dev.mars.mcp` and `dev.mars.a2a`. Keep `mcp-vertx.version` in the root
  `pom.xml` equal to the version in `../mcp-vertx/pom.xml`.
- Run: `.\scripts\run.ps1` (build + start) or `.\scripts\run.ps1 -SkipBuild`.
  Stop: `.\scripts\shutdown.ps1`.
- Ports: 8080 API, 8081 pipeline UI, 8082 workflow UI, 3001 MCP, 3002 A2A.
  If you add a listener, add its port to both scripts.

## Tests

- `mvn test` from the repo root runs `mcp-vertx`, `agent-core` and `agent-app`.
- Single module: `mvn -pl agent-core -am test`.
- **If `OPENAI_API_KEY` is set, the live tier runs and makes billable API
  calls.** Unset it for hermetic runs.

## Hard rules

- Never commit `.env` or any API key or token.
- No stub, fake or rule-based `LlmClient` in main code, and `llm.type` accepts
  only `openai`. The one allowed substitute is an inline `LlmClient` lambda in
  test code (see `AgentRunnerVerticleTest`).
- Tests of the live LLM path assert structure only (it routed, terminated and
  produced a result), never which tool was chosen or what text came back.
- README text about agent behaviour says "typical", never "guaranteed": the
  model does not repeat itself.

## Where code goes

- **No MCP or A2A transport code in this repo.** Transports live in
  `../mcp-vertx` (`McpServerVerticle`, `A2aServerVerticle`); this repo only
  adapts to them and wires them up in `MainVerticle`.
- `agent-core` stays domain-agnostic: no trade-specific names or rules.
  Trade-specific code, fixtures and configuration go in `agent-app`.
- All wiring is in `agent-app/src/main/resources/pipeline.yaml`, resolved by
  the factories in `agent-app/.../config/`. New config sections get a record
  in `agent-core/.../config/` and a field on `PipelineConfig`.
- Logging is `java.util.logging` (`logging.properties`), not SLF4J/Logback.
  `mcp-vertx` uses SLF4J; leave it that way.

## Security notes

- Every tool listed in `pipeline.yaml` goes into one shared registry used by
  the agent runner **and** the MCP server. Adding a tool exposes it over MCP.
- The A2A entry point forwards to the same inbound address as the HTTP API,
  so it gets the same field allow-list. Binding A2A to a non-loopback host
  requires `a2a.authToken`.
- `.gitignore` ignores every `META-INF/` directory, so `ServiceLoader`
  descriptors would never be committed. Construct verticles directly instead.

## Checklist: adding a trade-failure scenario

1. Trade XML in `agent-app/src/main/resources/trades/T-<id>.xml`.
2. Fixture data in `LookupTool` and a case in `LookupToolTest`.
3. An entry in `agent-app/src/main/resources/webroot/scenarios.json`.
4. A curl example in the README "Try it" section.
5. The same request in `deterministic-agents-workflow.http`.
