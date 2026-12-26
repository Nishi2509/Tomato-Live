# Architecture

Tomato Live is one Spring Boot 4.2 application (Java 17), a modular monolith checked by Spring Modulith. **PostgreSQL 18 is the single source of truth for every invariant.** **Redis 8.12 holds soft, fast state**: rider positions and presence, pub/sub fan-out for tracking, the track cache, surge levels and rate-limit buckets. See the [README](README.md) for setup and [AI_USAGE.md](AI_USAGE.md) for how the code was produced.

Contents: [Modules](#modules) · [Data model](#data-model) · [Order state machine](#order-state-machine) · [Dispatch](#dispatch) · [Surge and batching](#surge-and-batching) · [Rider locations](#rider-locations) · [Tracking](#tracking-sse-and-eta) · [Payments](#payments-webhook) · [AI support](#ai-support) · [Errors, auth and rate limits](#errors-auth-and-rate-limits) · [Deployment](#deployment) · [Trade-offs](#key-trade-offs)

## Modules

| Module | Responsibility | Owns |
|---|---|---|
| `shared` (open) | JWT security, problem-detail error handling, rate-limit filter, geo utilities (haversine, geohash), `/docs`, config properties, injected `Clock` | none |
| `identity` | Users, login, token issuing glue, sign-up (customer; restaurant and rider start PENDING), admin approval and user lists, customer and restaurant profiles, menus, demo seed | `app_user`, `customer`, `restaurant`, `menu_item` |
| `order` | Idempotent creation, server-side pricing, state machine, cancellation rules, queries | `orders`, `order_item`, `order_status_history`, `idempotency_key` |
| `payment` | Webhook verification, event dedupe, mock provider | `payment_event` |
| `rider` | Capacity counters, approval status (only APPROVED riders get offers), location ingestion (Redis GEO), presence, offline sweeper, location sampling | `rider`, `rider_location_sample`, Redis `geo:riders`, `presence:riders`, `rider:{id}:loc` |
| `dispatch` | Job queue and worker, candidate selection, offers, accept and decline, expiry, assignments, surge, batching, stats | `dispatch_job`, `offer`, `assignment`, Redis `surge:cell:*` |
| `tracking` | SSE hub, Redis pub/sub fan-out, ETA engine, track cache, heartbeats | Redis `track:order:{id}` (channel), `order:{id}:track`, `order:{id}:seq`, `rider:{id}:route` |
| `support` | `/api/support/ask`, tools, LLM client, grounding validator, rule-based fallback, delay classifier and sweeper | `delay_classification` |
| `settings` | Admin-changeable runtime settings: maximum delivery distance and the dispatch search radius steps, cached, falling back to config | `app_setting` |
| `eval` | `POST /api/eval/actors`, only when `EVAL_ENABLED=true` | none |

```mermaid
flowchart TB
  client[Customer / restaurant / rider / admin apps] -- REST + JWT --> App
  client -. SSE /track .-> App
  provider[Mock payment provider] -- signed webhook --> App
  subgraph App[Spring Boot app, modular monolith]
    shared[(shared)]
    identity
    order
    payment
    rider
    dispatch
    tracking
    support
    settings
    eval
  end
  payment --> order
  order --> identity
  rider --> identity
  dispatch --> order
  dispatch --> rider
  tracking --> order
  tracking --> rider
  tracking --> dispatch
  support --> order
  support --> rider
  support --> dispatch
  order --> settings
  dispatch --> settings
  identity --> settings
  identity --> rider
  eval --> identity
  eval --> rider
  order -. "in-transaction events: READY, CANCELLED, DELIVERED" .-> dispatch
  order -. "after-commit events" .-> tracking
  dispatch -. "after-commit RiderAssigned / OfferExpired" .-> tracking
  rider -. "in-memory RiderMoved" .-> tracking
  App --- PG[(PostgreSQL: orders, offers, assignments, jobs, payments, constraints)]
  App --- RD[(Redis: GEO + presence, pub/sub, track cache, surge, rate limits)]
  support -- tool-calling chat --> LLM[(Gemini / Groq, optional)]
```

Rules, enforced by `ModularityTests` (`ApplicationModules.verify()`): a module may use only the types in another module's root package (or a named interface such as `dispatch.surge`); sub-packages are internal; there are no cycles. Modules talk through narrow ports (`OrderAssignment`, `OrderQueries`, `PaymentPort`, `RiderCapacity`, `RiderLocator`) and events. Invariant-critical reactions use **synchronous in-transaction events** (an order turning READY inserts the dispatch job in the same transaction). Side effects (SSE, Redis publish, metrics) use **after-commit** events, so they never reflect rolled-back state.

## Data model

```mermaid
erDiagram
  app_user ||--o| customer : is
  app_user ||--o| restaurant : is
  app_user ||--o| rider : is
  restaurant ||--o{ menu_item : offers
  customer ||--o{ orders : places
  restaurant ||--o{ orders : fulfils
  rider |o--o{ orders : "rider_id when assigned"
  orders ||--|{ order_item : contains
  orders ||--o{ order_status_history : logs
  orders ||--o{ payment_event : "paid by"
  orders ||--o| dispatch_job : "queued as"
  orders ||--o{ offer : "offered via"
  rider ||--o{ offer : receives
  offer ||--o| assignment : becomes
  rider ||--o{ assignment : carries
  orders ||--o| delay_classification : classified
  rider ||--o{ rider_location_sample : sampled
  orders {
    uuid id PK
    text status "PLACED ACCEPTED READY PICKED_UP DELIVERED CANCELLED"
    text payment_status "UNPAID PAID FAILED"
    numeric total "server computed"
    uuid rider_id "null until assigned"
    text cell "restaurant geohash5"
    bigint version
  }
  rider {
    uuid id PK
    int capacity "1 to 10"
    int active_load
    int pending_offers
    text approval_status "PENDING APPROVED REJECTED"
  }
  restaurant {
    uuid id PK
    text name
    float lat
    float lng
    text approval_status "PENDING APPROVED REJECTED"
  }
  app_setting {
    text key PK
    text value
  }
  dispatch_job {
    uuid order_id PK
    text status "PENDING DONE"
    timestamptz run_at "next due time"
    int attempts
    text last_result
  }
  offer {
    uuid id PK
    uuid order_id
    uuid rider_id
    text status "PENDING ACCEPTED EXPIRED WITHDRAWN DECLINED"
    timestamptz expires_at "DB clock plus 30 s"
    boolean batched
  }
  assignment {
    uuid id PK
    uuid order_id
    uuid rider_id
    uuid offer_id UK
    text status "ACTIVE COMPLETED CANCELLED"
  }
  payment_event {
    text id PK "provider event id"
    numeric amount
    text result
  }
  idempotency_key {
    uuid customer_id PK
    text idem_key PK
    text request_hash
    jsonb response_body
  }
```

Migrations are Flyway: `V1` tables and foreign keys (plus the Spring Modulith event-publication tables), `V2` constraints and indexes, `V3` one delay classification row per order, `V4` menu item availability, `V5` the `app_setting` table, `V6` approval status, rejection reason and review time on `restaurant` and `rider` (existing rows become APPROVED; only self-registration writes PENDING). Hibernate runs with `ddl-auto: validate`.

**The constraints that carry the invariants** (the last line of defence: a buggy code path cannot commit a violation):

| Invariant | Constraint |
|---|---|
| At most one open offer per order | `UNIQUE (order_id) WHERE status = 'PENDING'` (`ux_offer_pending`) |
| At most one active assignment per order | `UNIQUE (order_id) WHERE status = 'ACTIVE'` (`ux_assignment_active`) |
| One offer becomes at most one assignment | `UNIQUE (offer_id)` on `assignment` |
| A rider never exceeds capacity | `CHECK (active_load >= 0 AND pending_offers >= 0 AND active_load + pending_offers <= capacity)` |
| Only paid orders get past PLACED | `CHECK (status IN ('PLACED','CANCELLED') OR payment_status = 'PAID')` |
| Picked up or delivered implies a rider | `CHECK (status NOT IN ('PICKED_UP','DELIVERED') OR rider_id IS NOT NULL)` |
| Sane values | quantity above 0, prices and totals not negative, latitude and longitude ranges, capacity 1 to 10 |

`GET /api/admin/dispatch/stats` runs plain SQL that counts violations of the first two and the capacity rule (`double_assignments`, `riders_over_capacity`); both should always be 0, and the simulator exits non-zero otherwise.

## Order state machine

```mermaid
stateDiagram-v2
  [*] --> PLACED: POST /api/orders (Idempotency-Key)
  PLACED --> ACCEPTED: restaurant (own) or admin, only if PAID
  ACCEPTED --> READY: restaurant (own) or admin, enqueues dispatch
  READY --> PICKED_UP: assigned rider or admin
  PICKED_UP --> DELIVERED: assigned rider or admin
  PLACED --> CANCELLED: customer (own), restaurant (own), admin
  ACCEPTED --> CANCELLED: restaurant (own), admin
  READY --> CANCELLED: admin only, withdraws the offer or ends the assignment
  DELIVERED --> [*]
  CANCELLED --> [*]
```

`OrderStateMachine` is a pure function of (from, to, role, ownership, assigned rider, paid). Checks run in this order: a legal edge exists (else **409** `illegal-transition`, which covers skips, going backwards, any change from a terminal state and same-to-same), the actor may take it (else **403**), the payment gate (else **409** `payment-required`). The change itself is a guarded update, `UPDATE orders SET status = :to, version = version + 1 WHERE id = :id AND status = :from`; zero rows means somebody else won and the caller gets 409. Every success writes an `order_status_history` row and publishes `OrderStatusChanged`. `PREPARING` is not a state.

Idempotent creation: a `(customer_id, key)` row is written in the order transaction, with the SHA-256 of the canonical JSON body. A concurrent duplicate waits on the unique index and then replays the stored response (`Idempotent-Replayed: true`); the same key with a different body gives **422**; a missing key **400**. Keys expire after 24 hours. The total is always computed server-side from menu prices; client totals are ignored.

## Dispatch

**The queue is a table.** `dispatch_job` has one row per order and acts as its dispatch cursor. Marking an order READY inserts the job **in the same transaction** as the status change, so there is no dual write and no outbox. `run_at` doubles as a timer: after an offer is made it is set to the offer's expiry, so "the offer expired" is just "the job is due again". A worker pool (`DISPATCH_WORKERS`, default 4, on its own threads) polls for due jobs every 250 ms and is woken immediately after a READY commit. The HTTP request never runs dispatch. State survives restarts because it is all in Postgres.

```mermaid
sequenceDiagram
  autonumber
  actor Re as Restaurant
  participant API as App (REST)
  participant PG as Postgres
  participant W as Dispatch worker
  participant RD as Redis
  actor Ri as Rider
  Re->>API: status READY
  API->>PG: tx: UPDATE order READY + INSERT dispatch_job
  API-->>Re: 200 (dispatch not run here)
  API--)W: wake-up after commit
  W->>PG: claim: order FOR UPDATE SKIP LOCKED, then its job FOR UPDATE
  W->>RD: GEOSEARCH near pickup, presence filter (online)
  W->>PG: reserve slot (guarded UPDATE rider), INSERT offer PENDING (expires = DB clock + 30 s), job.run_at = expires
  Ri->>API: GET /riders/id/offers
  alt accept inside 30 s
    Ri->>API: POST accept
    API->>PG: tx: lock order, guarded offer flip, claim order, rider counters, INSERT assignment, job DONE
    API-->>Ri: 200
  else no accept
    W->>PG: job due: offer EXPIRED, slot released, next iteration offers the next rider
    Ri->>API: late accept
    API-->>Ri: 410 offer-expired
  end
```

**Two-step SKIP LOCKED claim.** A worker first selects the next due order with `FOR UPDATE OF o SKIP LOCKED` (ordered by `ready_at`, so the longest-waiting order is served first), then locks that order's job row with a second `SELECT ... FOR UPDATE` and re-checks that it is still pending and due. The earlier single statement `FOR UPDATE OF j, o SKIP LOCKED` was replaced because Postgres keeps the lock on the first table when it skips a row because of the second, so workers held job rows of orders they had not claimed and deadlocked against accepts. The race tests found this.

**Lock order and guarded updates.** Every write path takes the **order row first**, then offer, then rider, then job. Each transaction touches **at most one rider row**: an expired offer is handled in its own iteration (expire it, release that rider's slot, set `run_at = now`, commit) and the re-offer happens in the next iteration. Every state change is a conditional update (`WHERE status = 'PENDING'`, `WHERE status = 'READY' AND rider_id IS NULL`, `WHERE active_load + pending_offers < capacity`), so the loser of a race sees zero rows and backs off.

**Capacity is reserved when the offer is made** (`pending_offers + 1`), so a rider is never offered more than they can carry and any offer a rider holds can always be honoured. Accepting converts a pending slot into an active one (the sum does not change).

**Accept.** One transaction: read the offer, lock the order, flip the offer with `WHERE status = 'PENDING' AND rider_id = :rider AND expires_at > clock_timestamp()`, then claim the order with `WHERE status = 'READY' AND rider_id IS NULL`, adjust the rider's counters, insert the assignment, mark the job DONE. Zero rows on the offer flip is explained in the same transaction: past `expires_at` marks the offer EXPIRED and answers **410** `offer-expired`; withdrawn, declined or already accepted answers **409** `offer-unavailable`. A foreign offer is 404, a different rider's path 403.

**Accept racing expiry.** Both need the order lock, so exactly one goes first. If the worker expires first, the accept finds an EXPIRED offer and gets 410. If the accept goes first it succeeds only if `expires_at > clock_timestamp()` at that instant, and the worker later sees the order assigned and closes the job. The Postgres clock decides (`clock_timestamp()`, not `now()`, which is frozen at transaction start), so there is no JVM clock skew, and a late accept after a restart or a stalled worker can never create an assignment after the timeout.

**Candidate selection.** `GEOSEARCH` around the pickup, widening through the radius steps 2 km, 4 km, 6 km (more under surge); drop riders who are offline (no ping for 60 s); drop riders offered this order in the last 5 minutes; free-capacity filter in the database; rank nearest first; reserve the first whose guarded update succeeds. If nobody qualifies, a fallback pass re-offers to the rider whose last offer is oldest (so one expired offer does not lock the only nearby rider out for 5 minutes). If still nobody, `run_at = now + backoff` (1, 2, 4, 8, then 10 s) and `last_result = NO_CANDIDATES`: the order stays READY and is never dropped.

**Cancellation.** Cancelling a READY order (admin) withdraws a pending offer or ends the active assignment and frees the rider's slot, inside the cancel transaction (it takes the order lock first, so it serialises against accept). Customers and restaurants cannot cancel a READY order.

**Failure handling.** An exception rolls the whole iteration back (no reservation, no offer) and the job is rescheduled in a separate short transaction, so a poison job cannot kill a worker thread. Constraint violations are mapped, counted (`dispatch.constraint_violations`) and should never occur. Metrics: `dispatch.offers{result}`, `dispatch.time_to_offer`, `dispatch.time_to_assign`, `dispatch.jobs.due`, `dispatch.job.failures`.

**How it was tested:** [README Testing](README.md#testing). Offer TTL is a config value (30 s by default); the race tests use 2 s so many iterations fit.

## Surge and batching

**Surge** (`dispatch.surge`) is computed every 5 seconds per geohash-5 cell (about 5 km square). `demand` is READY orders without a rider plus half of the ACCEPTED orders (food soon ready); `supply` is the free slots of online riders in the cell; `ratio = demand / max(supply, 1)`. Below 1.0 is NORMAL, 1.0 to 2.0 BUSY, 2.0 and above SURGE. The level rises at once and falls only after 3 consecutive lower readings (hysteresis). It is stored in Redis (`surge:cell:*`, TTL 30 s; missing means NORMAL) and shown to admins at `GET /api/admin/surge`.

| Knob | NORMAL | BUSY | SURGE |
|---|---|---|---|
| Search radius steps (minimums; the configured 2/4/6 km are never narrowed) | 2, 4, 6 km | 3, 5, 8 km | 4, 7, 10 km |
| Batching: pickup / drop-off proximity | 1 / 2 km | 1.5 / 3 km | 2 / 4 km |
| Rank factor for batched candidates | 1.0 | 0.7 | 0.5 |
| ETA buffer shown before assignment | 2 min | 4 min | 7 min |
| Offer timeout | 30 s | 30 s | 30 s |

The offer timeout is deliberately **not** shortened under surge: "accept within 30 seconds" is a tested contract. Fairness comes from claiming the oldest READY order first. `SURGE_ENABLED=false` pins everything to NORMAL. Surge never touches correctness: it only changes who is a candidate and how they rank; the guarded updates and constraints still decide.

**Batching** (`dispatch.batching`, `BATCHING_ENABLED`, default on). A rider holding exactly one order (accepted but not delivered, or an open offer) stays a candidate for a second only if `BatchingPolicy.compatible(...)`: the new pickup is within P km of the anchor (the held pickup while it is still ahead, otherwise the rider's position) and the new drop-off within D km of the held drop-off, with P and D from the surge table. A rider with two orders is out even if capacity is higher, and an idle rider is unchanged. Batched candidates rank by distance times the rank factor, and the offer is flagged `offer.batched`. It adds no write path: it only filters and reranks candidates before the usual reservation. After accept, delivery or cancel, the rider's route (pickups nearest first, then drop-offs nearest first) is recomputed from committed state and cached as `rider:{id}:route`, which the ETA engine uses for the second order. With the flag off, loaded riders are eligible on capacity alone.

## Rider locations

`POST /api/riders/{id}/location` runs one Redis Lua script and writes nothing to Postgres: `GEOADD geo:riders`, `ZADD presence:riders` (score = ping time), `HSET rider:{id}:loc`, and it returns the rider's active order ids so the tracking module can update their ETAs. An out-of-order ping (older `ts`) refreshes presence but not the position. Latitude beyond 85.0511 is clamped at the Redis write (GEOADD rejects it). A sweeper removes riders silent for 60 s; the dispatch query also filters on presence, so an unswept rider is never offered work. A sampler writes sparse position samples to Postgres off the hot path, for delay analysis.

Scaling: a ping is O(log n) in Redis with no database round trip, so 100 riders at one ping per 5 s (about 20 writes/s) is far below what a single Redis handles (tens of thousands per second). Beyond that, shard the GEO set by city or geohash prefix and batch the tracking publish; the dispatch search is bounded by the radius and a candidate limit of 50.

## Tracking, SSE and ETA

`GET /api/orders/{id}/track` is an `SseEmitter` (30 minute timeout). It sends `retry: 3000`, then a `snapshot`, then `status`, `location`, `eta` events and a final `end` (event list and payloads in the [README](README.md#live-tracking-channel-sse)). SSE rather than WebSocket because the data flows one way, the brief names an SSE endpoint, and it is simpler to authenticate, proxy and test.

```mermaid
sequenceDiagram
  autonumber
  actor Ri as Rider
  participant A as App (rider module)
  participant T as Tracking
  participant RD as Redis
  participant H as SSE hub (this or another instance)
  actor Cu as Customer
  Cu->>H: GET /track (Bearer)
  H-->>Cu: snapshot
  Ri->>A: POST /location
  A->>RD: Lua ping (GEO, presence, active orders)
  A->>T: RiderMoved (in memory)
  T->>RD: read track cache, compute ETA
  T->>RD: INCR order seq, PUBLISH track:order:id
  RD-->>H: message
  H-->>Cu: event location, event eta
  loop every 15 s
    H-->>Cu: comment heartbeat
  end
```

- **Fan-out:** every update is published to the Redis channel `track:order:{id}`. Each instance subscribes to a channel only while it has a local client for that order, so it works on one instance or many. A Redis message is only parsed and enqueued by a single dispatch thread; each client has a bounded queue (256) drained by one task on the hub's own pool, so a slow client is dropped and never blocks others.
- **Ordering and dedupe:** status events are produced on per-order **lanes** (4 single-thread executors chosen by order id hash) so two events of one order are published in order; the Redis listener dispatches on one thread so they arrive in order; each client remembers the last status and rider it was sent and skips repeats and anything after `end`. A full lane drops the event, counts `tracking.events.dropped` and deletes the order's cache entry, and the periodic catch-up repairs the clients.
- **Snapshot-first:** the client is registered before the snapshot is read and the snapshot goes to the head of its queue. 150 ms after connect the order is re-read from the database and any difference is sent as `status` (or `end`), which covers the short window before the Redis subscription is confirmed. Every 4th heartbeat a single batched query reconciles all watched orders, so a lost event cannot leave a stream open for 30 minutes.
- **Heartbeat:** a comment line every 15 s keeps proxies from closing idle streams. Caddy runs with `flush_interval -1` and does not compress `text/event-stream`.
- **Reconnect:** `Last-Event-ID` is accepted but history is not replayed; every connect starts with a full `snapshot`.
- **After-commit handlers** hand their work to bounded executors and never need a second database connection while holding one (an earlier version deadlocked the connection pool this way).
- **ETA** (`tracking.eta`, a pure calculator): distance is haversine times 1.3 at `ETA_SPEED_KMH` (default 20 km/h) plus 1 minute handover per stop. PLACED or ACCEPTED: remaining prep plus the pickup-to-drop leg plus a surge buffer; READY unassigned: buffer plus an approach estimate; assigned: rider to pickup to drop (through the batched route's stops when present); PICKED_UP: rider to drop. Smoothing `0.4 x raw + 0.6 x previous` while the status is unchanged, reset on a status change, never below 0; a rider silent for 30 s keeps the previous ETA flagged `stale`.

## Payments webhook

`POST /api/payments/webhook` reads the **raw bytes** (a request filter buffers them whatever the `Content-Type`, so form-encoded bodies verify too). Checks in order: header present and well formed (`t=<unix>,v1=<hex>`, else 400); `|now - t| <= 300 s` (else 401, stops replay of old captures); `HMAC-SHA256(secret, "<t>.<raw body>")` compared in constant time with every `v1` value (else 401); parse the body (else 400); then one transaction inserts `payment_event` with `ON CONFLICT (id) DO NOTHING` (zero rows is a replay: **409**, nothing processed, or 200 if `WEBHOOK_DUPLICATE_STATUS=200`; concurrent duplicates serialise on the unique index so exactly one applies), locks the order, compares `amount` with `total` (also accepting `total x 100` for minor units) and sets `PAID`. A mismatch is stored and answers 422. Unknown order 404. An event for an already-paid order is acknowledged without change. A payment arriving for a cancelled order is recorded with `refund_needed: true` and never auto-accepts. The secret, header and body are never logged. `POST /api/admin/mock-payments/{orderId}` (admin) signs and processes a `payment.succeeded` event in-process through the same verifier and service.

## AI support

`POST /api/support/ask {question, order_id?}`. For a customer it answers about their own orders; an admin must pass `order_id`. `AskService` builds one `OrderFacts` snapshot (order, ETA, delay verdict, rider presence) and then either runs the LLM loop or the rule-based path. No database transaction is held during an LLM call.

- **Provider:** one thin OpenAI-compatible chat client serves Gemini (its compatible endpoint) and Groq, selected by `LLM_PROVIDER`; `none` or a missing key disables it. Timeouts: connect 2 s, one call 8 s, the whole question 10 s; at most 4 tool rounds and 8 tool calls; one retry on a 5xx. The raw assistant message is echoed back unchanged (Gemini thought signatures). Keys appear only in the `Authorization` header and never in logs or errors. There is no framework abstraction, because the loop must stay under our control.
- **Tools** (executed server-side with the caller's identity; the model cannot widen access): `get_order`, `get_rider_location`, `get_eta`, `get_dispatch_history`, `classify_delay`, `list_my_active_orders`. Every tool re-checks ownership for every order id it is given; a foreign and an unknown id both return `order_not_found`. Results contain no user-typed text and no rider ids or names. The user's text only ever appears in the user message (cleaned, 500 characters at most); the system prompt says to answer only from tool results.
- **Grounding validator:** a final answer is accepted only if `get_order` was read successfully for the asked order **and** the validator finds no violation: every claimed status must equal the current one (earlier statuses only in the past tense and only if the timestamp exists; later statuses and CANCELLED never), every minute figure must match the ETA within the larger of 2 minutes or 20%, distances must match, every delay reason must be the classified primary or secondary one, invented causes (traffic, weather, breakdown) and rider names are rejected, as are clock times, links, empty or over-long answers. It is intentionally strict: a false alarm costs only a plainer correct answer.
- **Fallback:** `RuleBasedResponder` produces deterministic answers from the same facts, used with no key, on timeout, 429, 5xx, bad JSON, any exception, or a validation failure. The response says `fallback: true` and the structured fields (`status`, `eta_minutes`, `delay_reason`, `tools_used`) **always come from the facts**, never from the model's text.
- **Delay taxonomy** (`DelayClassifier`, a pure function over timestamps, dispatch history and rider presence): `NOT_LATE`, `PAYMENT_PENDING`, `RESTAURANT_ACCEPT_DELAY`, `RESTAURANT_PREP`, `OFFER_TIMEOUTS`, `NO_RIDER_AVAILABLE`, `HIGH_DEMAND` (secondary), `RIDER_DELAYED`, `UNKNOWN`. A 60 s sweeper persists classifications of late active orders; `GET /api/admin/delays` serves ops. The "ETA grew more than 5 minutes since assignment" trigger of `RIDER_DELAYED` is implemented in the classifier but its input is not wired yet.

## Errors, auth and rate limits

- **Errors:** one `@RestControllerAdvice`, plus the security entry point and denied handler, produce the same RFC 9457 `application/problem+json` shape everywhere: `type` (`https://tomato-live/problems/<code>`), `title`, `status`, `detail`, `instance`, `code`, `trace_id`, and `errors[]` (`field`, `message`, `rejected_value`) for validation. Codes include `validation-failed`, `illegal-transition`, `payment-required`, `invalid-signature`, `duplicate-event`, `offer-expired`, `offer-unavailable`, `idempotency-key-reused`, `amount-mismatch`, `rate-limited`. A transient Redis or database failure (command timeout, connection or pool exhausted) is a **503 with `Retry-After: 1`**, not a 500. Stack traces never reach the client.
- **Auth:** the app issues its own HS256 JWTs (`JWT_SECRET`, at least 32 bytes, required in prod) and validates them as a Spring resource server. Claims: subject = actor UUID, role. Stateless, no cookies, CSRF off. Route rules are coarse (public: login, eval hook, webhook, docs, health; `/api/admin/**` and other actuator endpoints admin-only; everything else authenticated); ownership and role checks live in handlers and services, and a non-owner of an existing order gets 403 (unknown id 404). Passwords are BCrypt. The only token-in-URL case is `?access_token=` on the SSE route.
- **Rate limits** (`RATE_LIMIT_ENABLED`): a Redis Lua token bucket per principal (the JWT subject; per client IP for anonymous routes), run atomically and shared across instances. 429 carries `Retry-After`. Defaults (rate, burst): login 10/min, 60 per IP; support 10/min, 10 per user; location ping 2/s, 30 per rider; order creation 20/s, 300; webhook 200/s, 1000 per IP; every other `/api` route 50/s, 200. Exempt: `/api/eval/**` and the SSE stream. If Redis is unavailable the limiter **fails open** and logs. The limits are generous on purpose so an evaluator sending a whole load test from one IP is never throttled; HMAC verification is the real webhook abuse control. Client IPs come from `X-Forwarded-For` as set by the Caddy proxy.

## Deployment

Docker Compose (`compose.prod.yaml`) runs Caddy (HTTPS from Let's Encrypt, SSE flushing, `access_token` stripped from logs), the app (Temurin 17 JRE, non-root, 1.5 GB heap in a 2.5 GB limit), Postgres 18 and Redis 8.12 (`noeviction`, a snapshot every 60 s if 1000 keys changed), each with health checks, `restart: unless-stopped` and log rotation; a nightly `pg_dump` keeps 7 backups. **Live:** https://tomato-our-first-choice.duckdns.org on a Google Cloud e2-medium VM (2 vCPU, 4 GB RAM plus 2 GB swap, asia-south1), with a small override that sets the heap to 1 GB and Postgres `shared_buffers` to 256 MB; Caddy adds HSTS and answers oversize bodies with problem+json. The runbook was written for an Oracle Cloud Always Free ARM VM (no capacity was available) and the same steps were used on Google Cloud: [deploy/RUNBOOK.md](deploy/RUNBOOK.md).

## Key trade-offs

| Decision | Chosen | Alternatives, and why not |
|---|---|---|
| Dispatch queue | Postgres job table with `SKIP LOCKED`; `run_at` as the expiry timer | Redis Streams or RabbitMQ: a dual write after the READY commit (needs an outbox), a second structure for delayed delivery, more to run on a small VM. The table makes the job atomic with the READY transition. Ceiling is Postgres write throughput, far above one city's load |
| Preventing double assignment | Guarded conditional updates under row locks with a fixed lock order, plus unique indexes and CHECKs | Application checks only (check-then-act races); a Redis Lua arbiter (two stores must agree, a crash between them drifts); SERIALIZABLE (retry loops everywhere, harder to explain). All invariant state sits in one ACID store |
| Capacity | Reserved when the offer is made | Reserve on accept: a rider could hold several offers they cannot all honour |
| Expiry decisions | The Postgres clock (`clock_timestamp()`) | Application clocks: skew at the 30 s boundary |
| Rider locations | Redis GEO plus presence set, one Lua call, no database write | PostGIS: a durable write per ping at 20+ per second for data that is only useful while fresh. Positions are soft state; a Redis loss costs one ping interval |
| Realtime | SSE with Redis pub/sub fan-out | WebSocket: bidirectional machinery for one-way data |
| Idempotency | Keys in Postgres inside the order transaction | A Redis key: the key and the order could disagree after a crash |
| Webhook replay | 409 on a repeated event id, flag to return 200 | 200 is the usual provider convention; 409 follows the brief's wording that replays are rejected |
| LLM | One thin OpenAI-compatible client, our own tool loop, strict validator, deterministic fallback | A framework hides the point where claims must be checked against tool results. The cost is a validator that sometimes rejects good answers |
| Rate limiting | Redis Lua bucket, generous limits | A library (more dependencies) or in-memory limits (not shared across instances) |
| Surge and batching | Greedy nearest-first, tuned by a per-cell level; rule-based batching | Global matching or demand forecasting: hard to explain, test, or combine with sequential offers. The cost is non-optimal assignments and hard cell edges |
| Structure | Modular monolith, packages by module, boundaries tested | Microservices: operational cost with no benefit at this scale; layer-based packages: no enforceable boundaries |
| Java 17 | Boot 4.2 supports it; it was already installed | No virtual threads, so LLM calls block a request thread (bounded by the rate limit) |
| Auth tokens | One access JWT, 24 h, no refresh token | Refresh tokens with rotation and revocation: the right next step for real users, but extra endpoints, storage and client logic beyond this brief; listed as future work |
| Onboarding | Self-registered restaurants and riders start PENDING; the admin approves, rejects or suspends; demo, admin-created and eval accounts start APPROVED | Open sign-up: anyone could appear to customers or take orders. Approving eval actors too: would break the evaluator's automated flow |
| Delivery range and search radius | Stored in `app_setting`, changed by the admin at runtime, validated, cached, config as fallback | Config only: a restart for every change. Per-restaurant radius: more realistic, more UI, not needed for the brief |
