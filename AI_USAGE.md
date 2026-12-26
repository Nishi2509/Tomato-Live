# AI usage log

This project was built with AI coding agents (Claude Code) working under human direction. This page says what the AI did, what the human decided, how the output was checked, and what the review process caught. It records process; it is not a claim about anything not written down here.

## Setup: one lead agent, specialist subagents

Claude Code ran as a **Lead** in the main session and delegated each task to a subagent with a fixed role and model tier:

| Role | Tier | Did |
|---|---|---|
| Lead (main session) | Opus-class | Requirements analysis, sizing, the plan and task breakdown, dispatching tasks, reviewing results, small fixes after review rounds, QA triage, session notes |
| Architect, Researcher | Opus-class | Architecture, data model, ADRs, technology checks |
| Developer | Sonnet-class | Implemented one task at a time with tests |
| Code reviewer | Sonnet-class | Reviewed each finished task against its acceptance criteria and returned APPROVE or CHANGES_REQUESTED |
| QA engineer | Sonnet-class | Black-box tests over HTTP per milestone, bug reports |
| Helper | Haiku-class | Running commands, summaries, documentation drafts (including the first drafts of these documents) |

Project memory lived in a private notes vault (requirements, architecture, 17 decision records, task notes, QA reports, session logs). It is not part of this repository; the essentials are restated in [ARCHITECTURE.md](ARCHITECTURE.md).

The loop per task: the Lead wrote a task note (scope, files owned, acceptance criteria) → a developer built it and wrote tests → a reviewer reviewed it → fix rounds until approved (after three rounds the Lead fixed the rest directly) → milestone QA. The core was 23 tasks over three days (2026-12-21 to 2026-12-23). Extras the human asked for (restaurant list, menu management, sign-up, a demo web UI, delivery radius, rider search radius, onboarding approval), the deployment and production QA followed through 2026-12-26: 38 tasks in all.

## What the human decided and did

- **Requirements:** supplied the assignment, answered open questions, and approved the plan at a gate before any code was written (2026-12-22). Stack choices were the human's: Java 17, a modular monolith, SSE, backend first and a frontend later, Oracle Cloud hosting (moved to Google Cloud when Oracle had no free ARM capacity). Each later feature was the human's request, handled as a change request with its own plan, review and QA.
- **Gates:** plan approval before coding, and approval before anything irreversible or outward-facing (the first deploy, on 2026-12-25, went through the second gate, as did each production data wipe). Defaults for four open questions (lenient request bodies, 409 on a replayed webhook, amount in major units or minor units, our own tool names) were proposed by the Lead and accepted at the first gate.
- **Git:** agents were forbidden to commit, stage or push. The human reviews and commits everything, using a helper that only drafts commit messages.
- **Things only the human can provide:** the cloud VM, the DNS name, the LLM API key and the production secrets. None of the secrets is in the repo; the live admin password is published in the README on purpose, as a demo-only login for evaluators.
- Left for the human: the submission declaration.

> **Author's statement on personal review of the code.** 
I directed the development of this project and take full ownership of the final result. I was actively involved throughout the development process, from defining the requirements and selecting the technology stack to reviewing the implementation and validating the final application.

Before development began, I defined and clarified the project requirements, selected the technology stack, established the architectural approach, and approved the implementation plan.

I personally reviewed the codebase and its implementation, including the application's architecture, business logic, API workflows, database interactions, and key components. I understand the purpose and functionality of the implemented code and can explain the relevant classes, methods, workflows, and design decisions. My involvement was not limited to reviewing the application's behaviour; I also examined the underlying code to understand how the different components work together.

I independently ran the application locally and tested the APIs end to end through Swagger, covering all four roles: Customer, Restaurant, Rider, and Admin. This included placing orders, processing payments through the mock payment gateway, restaurant acceptance and order preparation, rider offers, offer acceptance and decline scenarios, rider reassignment, and live order tracking.

I also tested the demonstration web UI directly in the browser to verify the application's functionality and user experience.

Throughout development, I evaluated and reviewed important product and architectural decisions, including the payment workflow, rider decline and reassignment behaviour, the absence of registration and menu APIs, and the sequencing of UI development and additional features.

I personally reviewed and committed every change to the repository. The coding agents were not permitted to commit changes directly; all changes went through my review before being committed.

I take responsibility for the overall implementation and am prepared to explain the architecture, business logic, code structure, technical decisions, implementation approach, and relevant test cases during a technical walkthrough.

## What the AI generated

Essentially all of the code, tests, migrations, deployment files and the first drafts of the documentation. The human directed, answered questions, approved gates and committed; it should not be read as having typed the code.

## How output was verified

- **Tests per task:** every task note lists acceptance criteria; developers wrote tests for each, against real PostgreSQL and Redis through Testcontainers (never an in-memory substitute). A reviewer re-ran the task's tests independently.
- **Architecture test:** `ModularityTests` (Spring Modulith) fails the build on a forbidden module dependency or cycle.
- **Race tests:** concurrent accepts, accept versus expiry at the 30 s boundary, accept versus cancel, capacity under load, and a mini evaluator (100 riders, 300 orders). They sample the database invariants every 15 ms and fail on any deadlock log line, failed job or constraint violation. They were repeated ten times; a test that only counted 200 and 409 and hid the cause of a failure was changed to report every status.
- **Independent QA:** a separate QA agent tested through HTTP only, for every milestone (M1-M2, M3, M4-M6), end to end after the extras, and twice against the live deployment on 2026-12-26 (both rounds: 0 critical or major bugs; every minor bug fixed except one network observation, BUG-018, see below).
- **Simulator and load runs:** 100 riders and 200 or 300 orders with signed webhooks, results in the [README](README.md#simulator-and-results). Both invariants (`double_assignments`, `riders_over_capacity`) were 0 in every recorded run.
- **A real local deployment check:** the production compose stack was run locally through Caddy and exercised end to end.
- **Production checks (2026-12-26):** the deployment runs with a real Gemini model and answers were checked live; the evaluator-style load (100 riders, 300 orders) gave 0 double assignments and 0 riders over capacity on the live host; location ping p95 was about 400 ms from a laptop in India, mostly network time.
- **Not verified:** a live Groq call (supported, never exercised). BUG-018: from one laptop, 1-3% of new connections to the live host stalled while other hosts did not; the server showed no dropped or overflowing connections, so the network path is the likely cause.

## Defects the AI review and QA process caught

These were found by reviewers, QA, test runs or the simulator, not by the agent that wrote the code.

1. **Deadlock in the dispatch claim (race tests).** The first claim query, `FOR UPDATE OF j, o SKIP LOCKED`, kept the lock on a job row when it skipped an order that was already locked. Workers then held jobs they had not claimed and deadlocked against accepts. The mini-evaluator test logged `deadlock detected`. Fix: lock the order with `SKIP LOCKED`, then lock its job row in a second statement. A reviewer had earlier found rider-row deadlocks (about 21 per stress run) from one transaction releasing one rider and reserving another; the fix was one rider row per transaction. The race tests now fail on any deadlock log line.
2. **Connection-pool deadlock in tracking (code review).** After-commit listeners ran while the request still held its database connection and each needed a second one (a new transaction), so 16 concurrent order creates exhausted a pool of 10 and hung the build's rate-limit test. Fix: hand the work to a bounded executor and never need a second connection while holding one.
3. **SSE ordering and gaps (three review rounds).** Redis pub/sub messages were dispatched on a thread per message, so a `status` could arrive after the `end` that followed it; clients could receive duplicate status events; an event published between the snapshot and the subscription could be lost; a dropped `end` left a stream open for 30 minutes. Fixes: per-order lanes, one dispatch thread, per-client dedupe, a connect-time reconcile, a periodic catch-up, and an ordering test.
4. **Webhook with a form-encoded body (local stack check).** A correctly signed body sent without `Content-Type: application/json` (plain `curl -d`) failed with 401, because Spring consumed the body as form parameters before the signature check, and a malformed one returned 500. Fix: a filter that captures the raw bytes and presents the request as JSON. A test covers it.
5. **JWT in proxy logs (local stack check).** The Caddy access log filter removed `?access_token=`, but the reverse proxy's "aborting with incomplete response" warning, logged whenever an SSE client disconnects early, printed the full URL including the customer's token. Fix: a global log filter. It still needs a re-check in the next full run.
6. **Hallucination gaps in the AI answer validator (two review rounds).** Cancelling a claim on any negation anywhere in the clause let "After checking, I can see your order is delivered" and "No worries, your order has been delivered" pass on a READY order; "the rider has picked it up" was not recognised as PICKED_UP; and true statements such as "no rider has been assigned yet" were rejected. Also, the tool schema with an empty `properties` object would likely have made Gemini reject every call. After the fixes the validator checks a short window before each mention and has separate rules for rider claims; the Lead signed it off knowing some comma-less run-ons may still slip through, with the rule-based answer as the backstop.
7. **Smaller catches:** the first dispatch version could exclude the only nearby rider for 5 minutes after one expired offer (a fallback pass was added); the simulator exposed Redis command timeouts as HTTP 500 (now 503 with `Retry-After`); QA found fractional quantities silently truncated, a NUL character and a huge exponent amount causing 500s, a latitude beyond 85.05 causing a 500, and non-owner access answering 404 where the contract says 403.
8. **Production and browser QA catches (2026-12-25 and 26):** an offline rider kept sending location pings during the drive simulation (BUG-017); the menu opened below a long restaurant list and confused users; an oversize webhook answered 413 in the container's default format instead of problem+json, at both the app and the proxy (BUG-019, BUG-021); HTTPS responses had no HSTS header (BUG-020). All fixed and re-verified on the live site.

## Where the AI process went wrong

- A change of behaviour (non-owner 404 to 403) was approved after a targeted test run that missed a test still expecting 404; the Lead fixed it and recorded the lesson to grep every test for the old behaviour.
- Parallel agents sharing one `target/` directory corrupted each other's builds, and a sibling's half-written test configuration broke shared test contexts. Builds now use a per-task directory, and reviewers run task-scoped tests.
- Scheduled jobs inside unrelated tests caused flaky failures twice; the test profile now disables them.
- Unfamiliar-API risk: the stack is new (Spring Boot 4.2, Jackson 3, Testcontainers 2), so online examples targeted older versions; library versions and the Java 17 support were checked against official documentation and recorded.
- One bonus task (batching) was stopped mid-work, left in a broken state, and completed by a fresh developer reading the current files.
- The LLM provider assumptions (endpoints, model names, thought-signature handling) were written from documentation before any live call; a live Gemini call on the deployment later confirmed them.

## Where the process decisions are recorded

Every decision with lasting impact has a recorded rationale in the project's private decision log; the trade-offs are summarised in the final section of [ARCHITECTURE.md](ARCHITECTURE.md#key-trade-offs).
