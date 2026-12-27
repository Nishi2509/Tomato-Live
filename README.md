# Tomato Live

An order dispatch and live tracking backend for one city (target: about 50,000 orders a day). It takes paid orders, offers each READY order to the nearest free rider within seconds without ever double-assigning an order or exceeding a rider's capacity, and streams the rider's location, the order status and an ETA to the customer.

- **Live link:** https://tomato-our-first-choice.duckdns.org (demo UI at `/`, health at `/actuator/health`; how it is hosted is in [Deployment](#deployment))
- **API docs (OpenAPI / Swagger UI):** https://tomato-our-first-choice.duckdns.org/docs, or `http://localhost:8080/docs` when run locally
- **Design:** [ARCHITECTURE.md](ARCHITECTURE.md) · **How AI tools were used:** [AI_USAGE.md](AI_USAGE.md)

Stack: Java 17, Spring Boot 4.2.1 (Spring Modulith 2.2), PostgreSQL 18, Redis 8.12, Flyway, Spring Security (JWT resource server), springdoc-openapi, Docker Compose and Caddy for the deployment. It is one deployable, a modular monolith.

## Contents
1. [Quick start](#quick-start)
2. [Configuration (.env.example)](#configuration)
3. [Demo logins](#demo-logins)
4. [API overview](#api-overview)
5. [Evaluator walkthrough with curl](#evaluator-walkthrough-with-curl)
6. [Live tracking channel (SSE)](#live-tracking-channel-sse)
7. [Payment webhook signing](#payment-webhook-signing)
8. [Web UI](#web-ui)
9. [Feature status](#feature-status)
10. [Known limitations](#known-limitations)
11. [Testing](#testing)
12. [Simulator and results](#simulator-and-results)
13. [Why the packages are organised by module, not by layer](#why-the-packages-are-organised-by-module-not-by-layer)
14. [Deployment](#deployment)
15. [AI usage log](#ai-usage-log)

## Quick start

Prerequisites: **Java 17** and **Docker** (Postgres and Redis run in containers; the tests also use Docker through Testcontainers). No local Maven is needed, the wrapper is included.

```bash
# 1. Start the app. The "local" profile uses Spring Boot's Docker Compose support to start
#    Postgres 18 and Redis 8.12 from compose.yaml, enables the eval hook and seeds the demo accounts.
PAYMENT_WEBHOOK_SECRET=whsec_local_example ./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```

On Windows PowerShell use `$env:PAYMENT_WEBHOOK_SECRET="whsec_local_example"; .\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"`.

- The app listens on `http://localhost:8080`. Check `http://localhost:8080/actuator/health` and open `http://localhost:8080/docs`.
- `PAYMENT_WEBHOOK_SECRET` is the HMAC secret for `POST /api/payments/webhook`. Without it the webhook answers 503 (outside the `prod` profile the app still starts). Use any string locally; the deployment uses the secret the assignment names.
- `JWT_SECRET` is optional outside `prod`: a random key is generated per process, so tokens stop working after a restart. In `prod` it is required (at least 32 bytes).
- To start only the databases yourself: `docker compose up -d` (this is the local-development `compose.yaml`: Postgres and Redis only).
- `compose.yaml` publishes host ports **5432** and **6379**. If another Postgres or Redis already uses them, set `POSTGRES_HOST_PORT` and/or `REDIS_HOST_PORT` (for example `6380`) before starting; Spring Boot picks up the mapped port automatically.

Build and test:

```bash
./mvnw -q verify                              # compile, format check, all tests (needs Docker)
./mvnw -q test -DexcludedGroups=slow          # skip the long race and load tests
./mvnw -q test -Dtest=ModularityTests         # one class
./mvnw spotless:apply                         # fix formatting if the check fails
```

Full production-like stack (app, Postgres, Redis, Caddy with automatic HTTPS):

```bash
cp .env.example .env     # then fill in real values; never commit .env
docker compose -f compose.prod.yaml up -d --build
```

For a local run of that stack set `DOMAIN=localhost` (Caddy then serves a locally trusted certificate). The full VM procedure is in [deploy/RUNBOOK.md](deploy/RUNBOOK.md).

## Configuration

All settings are environment variables. `.env.example` lists them with placeholder values; the defaults below are what `src/main/resources/application.yml` uses when a variable is unset. **No real secret is in the repo.**

| Variable | Default (application.yml) | Meaning |
|---|---|---|
| `DOMAIN`, `ACME_EMAIL` | none | Prod compose only: Caddy hostname and Let's Encrypt contact |
| `SPRING_PROFILES_ACTIVE` | none (compose.prod sets `prod`) | `local`, `test` or `prod` |
| `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD` | `tomato` / `tomato` / empty | Database credentials (`change-me` is a placeholder) |
| `DB_URL` | `jdbc:postgresql://localhost:5432/tomato` | JDBC URL (compose.prod uses the `postgres` service) |
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` | `localhost` / `6379` / empty | Redis connection |
| `JWT_SECRET` | empty | HS256 signing secret, at least 32 bytes. Required in `prod` |
| `JWT_TTL` | `PT24H` | Lifetime of tokens issued by login |
| `EVAL_TOKEN_TTL` | `P7D` | Lifetime of tokens issued by `/api/eval/actors` |
| `PAYMENT_WEBHOOK_SECRET` | empty | Webhook HMAC secret. Required in `prod` |
| `WEBHOOK_TOLERANCE_SECONDS` | `300` | Allowed clock difference for the signed timestamp |
| `WEBHOOK_DUPLICATE_STATUS` | `409` | HTTP status for a replayed event id (`409` or `200`) |
| `AUTO_ACCEPT_ON_PAYMENT` | `false` | Move PLACED to ACCEPTED automatically when payment succeeds (off: the restaurant accepts) |
| `EVAL_ENABLED` | `false` | Enables `POST /api/eval/actors`. When false the route returns 404 |
| `EVAL_SPREAD_KM` | `1.5` | Radius in which eval actors are scattered around `near` |
| `DISPATCH_WORKERS` | `4` | Dispatch worker threads |
| `DISPATCH_OFFER_TIMEOUT_SECONDS` | `30` | How long a rider has to accept an offer |
| `RIDER_OFFLINE_AFTER_SECONDS` | `60` | A rider silent for this long is offline |
| `DISPATCH_RADIUS_STEPS_M` | `2000,4000,6000` | Default rider search radii in metres (1-5 strictly ascending, 500-20000; anything else stops startup). A value saved through `PUT /api/admin/settings/dispatch` overrides it |
| `DISPATCH_IDLE_SLEEP_MS`, `DISPATCH_CANDIDATE_LIMIT` | `250` / `50` | Not in `.env.example`; idle poll sleep, candidates considered |
| `SURGE_ENABLED`, `SURGE_INTERVAL_MS` | `true`, `5000` | Surge-aware assignment and its recompute interval |
| `BATCHING_ENABLED` | `true` | Offer a second order to a rider who is already carrying one, when it is on the route |
| `RATE_LIMIT_ENABLED` | `true` | Redis token-bucket rate limiting |
| `ETA_SPEED_KMH` | `20` | Assumed city speed for the ETA |
| `DELIVERY_MAX_KM` | `10` | Delivery radius in km (1-100, straight line from the restaurant). Customers only see restaurants within it and orders beyond it are refused. A value saved through `PUT /api/admin/settings/delivery` overrides it |
| `DEFAULT_ITEM_PRICE` | `199.00` | Price used for an order item that is not on the menu and carries no price |
| `LOCATION_SAMPLING_ENABLED` | `true` | Periodic location samples to Postgres (history for delay analysis, not on the ping path) |
| `LLM_PROVIDER` | `none` | `gemini`, `groq` or `none` |
| `GEMINI_API_KEY`, `GEMINI_MODEL` | empty / `gemini-3.5-flash-lite` | **Optional** |
| `GROQ_API_KEY`, `GROQ_MODEL` | empty / `openai/gpt-oss-120b` | **Optional** |
| `GEMINI_BASE_URL`, `GROQ_BASE_URL` | the providers' OpenAI-compatible endpoints | Only for tests or a proxy |
| `LLM_CONNECT_TIMEOUT`, `LLM_CALL_TIMEOUT`, `LLM_TOTAL_TIMEOUT` | `PT2S`, `PT8S`, `PT10S` | Any overrun falls back to the rule-based answer |
| `LLM_TEMPERATURE` | unset | Unset means the provider default |
| `CORS_ALLOWED_ORIGINS` | empty | Comma-separated origins for a future browser frontend |
| `DEMO_SEED` | `false` in the app; `true` in `.env.example` and `compose.prod.yaml` | Create the demo accounts |
| `DEMO_ADMIN_PASSWORD` | empty | Password of `admin@tomato.test`. In `prod` the admin is **not created** while this is empty |
| `DEMO_CUSTOMER_PAY` | `false` | `true` enables `POST /api/orders/{id}/pay` (the order's own customer pays through the mock gateway, same effects as the admin mock payment). When `false` the route answers 404 |

**The LLM keys are optional.** With `LLM_PROVIDER=none`, or a provider selected without its key, `POST /api/support/ask` answers from a deterministic rule-based responder that reads the same order data. The same fallback is used on any provider timeout, error, rate limit, or when the model's answer fails the grounding check (`"fallback": true` in the response).

## Demo logins

When `DEMO_SEED=true` the app creates these accounts at startup (idempotent). **They work on the live site, https://tomato-our-first-choice.duckdns.org, as well as locally.**

| Role | Email | Password |
|---|---|---|
| customer | `customer1@tomato.test`, `customer2@tomato.test`, `customer3@tomato.test` | `Demo@12345` |
| restaurant | `restaurant1@tomato.test` (Demo Biryani House), `restaurant2@tomato.test` (Demo Pizza Corner), `restaurant3@tomato.test` (Demo Dosa Point) | `Demo@12345` |
| rider | `rider1@tomato.test`, `rider2@tomato.test`, `rider3@tomato.test` (capacity 2) | `Demo@12345` |
| admin | `admin@tomato.test` | **Live site: `Admin@12345`** (set with `DEMO_ADMIN_PASSWORD`; a demo-only account on demo data). Local profile: `Demo@12345` |

How they work: `POST /api/auth/login` with `{"email","password"}` returns `{access_token, token_type, expires_in, role, actor_id}`. Send the token as `Authorization: Bearer <token>`. `actor_id` is the user's id (for a rider it is the id used in `/api/riders/{id}/...`; for a restaurant it is the restaurant id).

For automated tests there is a second route to tokens: `POST /api/eval/actors` (only when `EVAL_ENABLED=true`) creates riders, restaurants and customers near a point and returns a token for each.

```bash
curl -s -X POST http://localhost:8080/api/eval/actors -H 'Content-Type: application/json' \
  -d '{"riders":3,"restaurants":1,"customers":1,"near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}'
# {"riders":[{"id","token","capacity"}],"restaurants":[{"id","token"}],"customers":[{"id","token"}]}
```

Eval riders start online at their placed position, and follow the normal 60 s offline rule afterwards, so keep pinging them.

## API overview

Interactive docs and the OpenAPI document: `GET /docs` (Swagger UI for browsers, OpenAPI JSON when the request asks for `application/json`), `GET /docs/openapi.json` and `GET /v3/api-docs`. JSON uses snake_case. Errors are RFC 9457 problem details (see [ARCHITECTURE.md](ARCHITECTURE.md#errors-auth-and-rate-limits)).

| Method and path | Who | Purpose |
|---|---|---|
| `POST /api/auth/login`, `GET /api/auth/me` | public / any | Login, current actor; `me` adds `approval_status` and `rejection_reason` for restaurants and riders |
| `POST /api/auth/register` `{email, password, name, home_lat?, home_lng?}` | public | Customer sign-up; replies like login |
| `POST /api/auth/register/restaurant` `{email, password, name, lat, lng, default_prep_minutes?}` | public | Restaurant sign-up, PENDING until approved; replies like login |
| `POST /api/auth/register/rider` `{email, password, name, phone?}` | public | Rider sign-up, PENDING until approved; replies like login |
| `GET`, `PATCH /api/me/profile` `{name?, phone?, home_lat?, home_lng?, lat?, lng?}` | any authenticated (own) | `{id, role, email, name, phone, home_lat, home_lng, lat, lng}`; absent fields stay unchanged. `name` is the restaurant name for a restaurant (409 `conflict` if another restaurant has it), `phone` is for riders (empty removes it), `home_*` for customers, `lat`/`lng` for restaurants; a wrong-role field is 400. Email and role are not editable |
| `POST /api/me/password` `{current_password, new_password}` | any authenticated (own) | 204; 400 `wrong-current-password`; 403 `forbidden` for the shared demo accounts (their published passwords must keep working). Tokens already issued stay valid until they expire (24 h) |
| `GET /api/restaurants` | any authenticated | Restaurants; a customer with a home location gets those within the delivery radius, closest first, with `distance_km` on each and `filtered_by_distance: true`. Unapproved restaurants are listed only for the admin, with `approval_status` |
| `GET /api/restaurants/{id}/menu` | any authenticated | Menu items and prices; 404 for an unapproved restaurant unless owner or admin |
| `POST /api/orders` (header `Idempotency-Key`) | customer | Create an order in status PLACED; the total is computed server-side; 422 `restaurant-not-approved` for an unapproved restaurant |
| `GET /api/orders/{id}` | owner customer, own restaurant, assigned rider, admin | Order with items, rider, timestamps, `eta_seconds` |
| `GET /api/orders` (`page`, `size` up to 50) | customer, restaurant, admin | Own orders, newest first |
| `POST /api/orders/{id}/status` `{"status": ...}` | restaurant, rider, customer, admin per transition | ACCEPTED, READY, PICKED_UP, DELIVERED, CANCELLED |
| `GET /api/orders/{id}/track` | owner customer, admin | SSE stream: snapshot, status, location, eta, end |
| `POST /api/payments/webhook` | HMAC-signed provider | `payment.succeeded` marks the order paid |
| `POST /api/admin/mock-payments/{orderId}` | admin | Mock provider: sends a correctly signed event for the order |
| `POST /api/riders/{id}/location` `{lat,lng,heading?,speed?,ts?}` | the rider (own id) | Location ping (Redis only, 202) |
| `GET /api/riders/{id}` | the rider, admin | Capacity, load, online, last position |
| `GET /api/riders/{id}/offers` | the rider, admin | `{"offers":[{"offer_id","order_id","expires_at","distance_m","pickup","drop"}]}` |
| `POST /api/riders/{id}/offers/{offerId}/accept` | the rider (own id) | 200 assigned; 410 after the 30 s timeout; 409 if withdrawn, declined or already accepted |
| `POST /api/riders/{id}/offers/{offerId}/decline` | the rider | Releases the offer at once |
| `POST /api/support/ask` `{question, order_id?}` | customer (own orders), admin (needs `order_id`) | AI support answer with tools |
| `GET /api/admin/users?role=CUSTOMER\|RIDER\|RESTAURANT&status=&q=&page=&size=` | admin | `{items, page, size, total, pending}`, newest first; `status` (riders and restaurants) filters by approval, `q` matches name or email, size up to 100 |
| `PATCH /api/admin/users/{actorId}` | admin | Edit a customer, rider or restaurant with the fields of `PATCH /api/me/profile` for its role; returns the list row; 404 unknown id or an admin |
| `POST /api/admin/approvals/{actorId}/approve` | admin | Approve a restaurant or rider (idempotent; also after a rejection) |
| `POST /api/admin/approvals/{actorId}/reject` `{reason}` | admin | Reject with a reason of 1-200 characters |
| `POST /api/admin/restaurants` `{email, password, name, lat, lng, default_prep_minutes?, menu_items?}` | admin | Add an approved restaurant |
| `POST /api/admin/riders` `{email, password, name, phone?}` | admin | Add an approved rider (capacity 2) |
| `GET /api/admin/delays` | admin | Delay classifications for ops |
| `GET`, `PUT /api/admin/settings/delivery` `{"max_delivery_km": 10}` | admin | Read or change the delivery radius |
| `GET`, `PUT /api/admin/settings/dispatch` `{"radius_steps_km": [2, 4, 6]}` | admin | Read or change the rider search radius steps |
| `GET /api/admin/surge` | admin | Surge level per geohash-5 cell |
| `GET /api/admin/dispatch/stats` | admin | Queue depth, `double_assignments` and `riders_over_capacity` (both should be 0), time-to-offer and time-to-assign percentiles |
| `POST /api/eval/actors` | public, only when `EVAL_ENABLED=true` | Test hook |
| `GET /actuator/health` | public | Liveness and readiness (database and Redis); other actuator endpoints are admin-only |

Status code summary: 400 validation (with an `errors[]` list), 401 missing or invalid token or bad webhook signature, 403 wrong role or not the owner, 404 unknown id, 409 illegal transition or conflict, 410 late offer accept, 422 idempotency key reused with a different body or webhook amount mismatch, 429 rate limited (with `Retry-After`), 503 transient Redis or database trouble (with `Retry-After: 1`).

## Evaluator walkthrough with curl

This walks one order from login to delivery against a local run. It needs `curl`, `jq` and `openssl` (install `jq` first if it is missing: `winget install jqlang.jq`, `brew install jq` or `apt install jq`). For a deployed server replace `BASE` and use that server's webhook secret.

```bash
BASE=http://localhost:8080
SECRET=whsec_local_example        # must equal the server's PAYMENT_WEBHOOK_SECRET
J='Content-Type: application/json'

login() { curl -s -X POST $BASE/api/auth/login -H "$J" -d "{\"email\":\"$1\",\"password\":\"Demo@12345\"}"; }

# 1. Login as a customer, the restaurant and a rider
CUST=$(login customer1@tomato.test | jq -r .access_token)
R=$(login restaurant1@tomato.test);  REST=$(jq -r .access_token <<<"$R");  REST_ID=$(jq -r .actor_id <<<"$R")
D=$(login rider1@tomato.test);       RIDER=$(jq -r .access_token <<<"$D"); RIDER_ID=$(jq -r .actor_id <<<"$D")

# 2. Rider comes online near the restaurant (a rider silent for 60 s is offline)
curl -s -X POST $BASE/api/riders/$RIDER_ID/location -H "Authorization: Bearer $RIDER" -H "$J" \
  -d '{"lat":12.9716,"lng":77.5946}'

# 3. Create an order (Idempotency-Key is required; repeating the same key and body returns the same order)
ITEM=$(curl -s $BASE/api/restaurants/$REST_ID/menu -H "Authorization: Bearer $CUST" | jq -r '.items[0].id')
ORDER_JSON=$(curl -s -X POST $BASE/api/orders -H "Authorization: Bearer $CUST" -H "$J" \
  -H "Idempotency-Key: demo-$(date +%s)" \
  -d "{\"restaurant_id\":\"$REST_ID\",\"items\":[{\"item_id\":\"$ITEM\",\"quantity\":2}]}")
ORDER=$(jq -r .id <<<"$ORDER_JSON"); TOTAL=$(jq -r .total <<<"$ORDER_JSON")
echo "$ORDER_JSON" | jq '{id,status,total}'            # status PLACED

# 4. Open the live stream in a second terminal (or background it)
curl -N $BASE/api/orders/$ORDER/track -H "Authorization: Bearer $CUST" &

# 5. Payment webhook with an HMAC signature over "<t>.<raw body>"
BODY="{\"id\":\"evt_demo_$(date +%s)\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"$ORDER\",\"amount\":$TOTAL}}"
T=$(date +%s)
SIG=$(printf '%s.%s' "$T" "$BODY" | openssl dgst -sha256 -hmac "$SECRET" -hex | sed 's/^.* //')
curl -s -X POST $BASE/api/payments/webhook -H "$J" -H "X-Signature: t=$T,v1=$SIG" -d "$BODY"
# {"received":true,"payment_status":"PAID"}. Sending the same body again returns 409 (duplicate event id)

# 6. Restaurant accepts and marks READY (accepting before payment is a 409)
curl -s -X POST $BASE/api/orders/$ORDER/status -H "Authorization: Bearer $REST" -H "$J" -d '{"status":"ACCEPTED"}' | jq .status
curl -s -X POST $BASE/api/orders/$ORDER/status -H "Authorization: Bearer $REST" -H "$J" -d '{"status":"READY"}'    | jq .status

# 7. The dispatch worker offers the order to the nearest free rider; the rider sees and accepts the offer
sleep 2
curl -s -X POST $BASE/api/riders/$RIDER_ID/location -H "Authorization: Bearer $RIDER" -H "$J" -d '{"lat":12.9716,"lng":77.5946}' >/dev/null
OFFER=$(curl -s $BASE/api/riders/$RIDER_ID/offers -H "Authorization: Bearer $RIDER" | jq -r '.offers[0].offer_id')
curl -s -X POST $BASE/api/riders/$RIDER_ID/offers/$OFFER/accept -H "Authorization: Bearer $RIDER" | jq '{status,order_id,rider_id}'

# 8. Move the rider (SSE shows location and eta events), then pick up and deliver
curl -s -X POST $BASE/api/riders/$RIDER_ID/location -H "Authorization: Bearer $RIDER" -H "$J" -d '{"lat":12.9700,"lng":77.5930}'
curl -s -X POST $BASE/api/orders/$ORDER/status -H "Authorization: Bearer $RIDER" -H "$J" -d '{"status":"PICKED_UP"}' | jq .status
curl -s -X POST $BASE/api/orders/$ORDER/status -H "Authorization: Bearer $RIDER" -H "$J" -d '{"status":"DELIVERED"}' | jq .status

# 9. Final status (the SSE stream ended with an "end" event)
curl -s $BASE/api/orders/$ORDER -H "Authorization: Bearer $CUST" | jq '{id,status,total,rider,delivered_at}'
```

Notes: the offer appears within a fraction of a second after READY when a rider is online within 2 km of the restaurant; the search widens to 4 km then 6 km. The demo customer lives about 5 km from restaurant 1, which does not matter for the offer (it is based on the pickup point). If the offer list is empty, ping again (a rider silent for 60 s is offline) and retry. A late accept (after 30 s) returns 410.

To ask the support assistant: `curl -s -X POST $BASE/api/support/ask -H "Authorization: Bearer $CUST" -H "$J" -d '{"question":"Where is my order?","order_id":"'$ORDER'"}'`. The response shape is described in [ARCHITECTURE.md](ARCHITECTURE.md) (AI support section); `"fallback": true` marks a rule-based answer. The limit is 10 questions a minute per user (bucket of 10, refilled one every 6 s); every call counts, including rejected ones.

## Live tracking channel (SSE)

`GET /api/orders/{id}/track` is a Server-Sent Events stream (`text/event-stream`).

- **Auth:** the order's customer, or an admin. Send `Authorization: Bearer <JWT>`. Browsers' `EventSource` cannot set headers, so on this one route the token may be passed as `?access_token=<JWT>`. Other users get 403, no token 401, unknown order 404. The deployed Caddy removes `access_token` from its logs.
- **Events** (JSON payloads, snake_case):

| Event | When | Data |
|---|---|---|
| `snapshot` | on every connect and reconnect | `order_id, status, payment_status, rider{id, lat, lng, last_seen, online}?, eta_seconds, eta_at, promised_at` |
| `status` | each status change, rider assignment, expired offer | `status, at, rider_id?, note?` |
| `location` | every ping of the assigned rider | `lat, lng, heading, speed, at` |
| `eta` | after each ping and status change | `eta_seconds, eta_at, basis{status, legs_m, stale, surge_buffer_s}` |
| `end` | order DELIVERED or CANCELLED; the server then closes the stream | `status, at` |

- **Keep-alive and reconnect:** the stream sends `retry: 3000`, and a comment line (`: hb`) every 15 s. Events carry a per-order sequence `id`; treat it as an ordering hint, not a unique key, because a snapshot or catch-up event can reuse the latest id. On reconnect (`Last-Event-ID` is accepted) the server does not replay history; it sends a fresh `snapshot`, which holds the full current state. The stream times out after 30 minutes and the client reconnects.
- Response headers: `Cache-Control: no-cache`, `X-Accel-Buffering: no`. Updates reach the client about a second after the underlying change (measured through Caddy: a cancel produced a `status` event about 0.8 s later).

```bash
curl -N "$BASE/api/orders/$ORDER/track" -H "Authorization: Bearer $CUST"
curl -N "$BASE/api/orders/$ORDER/track?access_token=$CUST"       # browser-style
```

## Payment webhook signing

`POST /api/payments/webhook` with body `{"id","type":"payment.succeeded","data":{"order_id","amount"}}` and header `X-Signature: t=<unix seconds>,v1=<hex>` where `v1 = HMAC-SHA256(secret, "<t>.<raw body>")` over the exact bytes sent. Shell, Node and Java examples of the computation are in the walkthrough above, `sim/simulate.mjs` and `payment/internal/WebhookSigner.java`.

| Case | Result |
|---|---|
| Missing or malformed header | 400 |
| Timestamp more than 300 s away from the server clock, or wrong signature | 401, nothing processed |
| Event id seen before | 409 (set `WEBHOOK_DUPLICATE_STATUS=200` for a 200 acknowledgement), not processed again |
| `amount` equals the order `total` (or `total x 100`, minor units) | order marked PAID, 200 |
| Any other amount | 422, order stays unpaid |
| Unknown order | 404 |

The body is verified as raw bytes whatever its `Content-Type` (a form-encoded `curl -d` works). Only PAID orders can move PLACED to ACCEPTED, enforced both in the state machine and by a database CHECK. With `AUTO_ACCEPT_ON_PAYMENT=false` (default) the restaurant makes the ACCEPTED call after payment.

## Web UI

An optional demo UI is served by the app itself at `/` (for example `http://localhost:8080/`, or https://tomato-our-first-choice.duckdns.org/). It is plain HTML, CSS and JavaScript in `src/main/resources/static/` (no build step, no npm) and uses only the endpoints in the [API overview](#api-overview) and the SSE stream, on the same origin. Leaflet 1.9.4 (from unpkg, with an integrity hash) and OpenStreetMap tiles draw the maps, so the browser needs internet access for the maps. Only `GET /`, `/index.html` and `/app/**` are public; every `/api/**` rule is unchanged. The token is kept in `sessionStorage`; API text is inserted as text, never as HTML. Errors appear as a toast with the problem `code` and `detail`.

| Role | Screen |
|---|---|
| any | One-click demo logins for customer, restaurant and rider; for the admin the email is filled and the password is typed (live site: `Admin@12345`) |
| customer | Pick a demo restaurant (or type any restaurant id), menu, cart, place the order (a fresh `Idempotency-Key`, reused on a retry), my orders with Cancel while PLACED, and an order page with a live map (restaurant, drop-off, moving rider), status timeline, ETA, the stream state and an "Ask support" box. Payment is an admin step, the page says so |
| restaurant | Own orders, refreshed every 3 s: Accept (optional prep minutes, needs a paid order), Ready, Cancel |
| rider | Go online (a ping every 10 s), click the map to move, "Drive to pickup" and "Drive to customer" simulators (a ping every step), offers polled every 2 s with a 30 s countdown and Accept or Decline, Picked up and Delivered. The orders the rider accepted are remembered in the tab (`sessionStorage`) |
| admin | Dispatch stats (`double_assignments` and `riders_over_capacity` shown green at 0), surge cells, delays, mock payment and cancel for any order |

To take one order through all four roles you can use four browser windows (each keeps its own login) or a private window per role.

## Feature status

"Independent QA" means a black-box pass by the QA agent over HTTP (reports in the project's private notes: M1-M2, M3 and M4-M6 are complete). Statuses are about what the code does today.

| Brief item | Status | Notes |
|---|---|---|
| **M1** Auth, roles, validation, one error format | Done | HS256 JWT for customer, restaurant, rider, admin. Bean validation with field-level `errors[]`. RFC 9457 everywhere, including 401/403/404/405/429. `/docs` returns 200. Independent QA: pass |
| **M2** Order state machine, idempotent creation | Done | Legal transitions only, 409 otherwise, role and owner checks (403), guarded `UPDATE ... WHERE status = :from` so concurrent changes have one winner. `Idempotency-Key` required (400), same key and body replays the stored response, different body 422. Independent QA: pass with 5 minor bugs, all fixed |
| **M3** Rider locations | Done | Redis GEO plus a presence set, one Lua call per ping, no database write on the hot path. Offline after 60 s. Independent QA: pass; one minor bug (latitude beyond 85.05 gave 500) fixed. On the deployment, location ping p95 was about 400 ms measured from a laptop in India (mostly network time) |
| **M4** Dispatch | Done | Postgres job table plus `FOR UPDATE SKIP LOCKED`, nearest free online rider within an expanding radius, 30 s offer, re-offer on expiry, backoff when nobody is free, never dropped. Race tests and load runs show 0 double assignments and 0 over-capacity. Independent QA: pass (100 riders, 300 orders, real 30 s timeout) |
| **M5** Live tracking and ETA | Done | SSE with Redis pub/sub fan-out; ETA recomputed on every ping and status change. Independent QA: pass (ownership, ordering, no duplicates, heartbeat, end of stream, reconnect, several subscribers, ETA decreasing); access tokens verified absent from the Caddy log |
| **M6** Payments | Done | HMAC-SHA256 over the raw body, constant-time compare, 300 s tolerance, event-id dedupe, amount check. Deviation: a replayed event returns **409** (the brief says replays must be rejected); flag to switch |
| **M7** AI support | Done | Six server-side tools with ownership checks, strict grounding validator, rule-based fallback. Verified with a fake model and a local stub server, and live: the deployment runs with `LLM_PROVIDER=gemini` and real Gemini answers were checked in production QA (Groq is supported but was not exercised live). Delay classification into a fixed taxonomy: done, with one dormant trigger (see limitations). Independent QA: pass (ownership, rate limit, fallback, delay reasons) |
| **G1** Dispatch race integration tests | Done | Testcontainers, `CyclicBarrier`, repeated runs, invariant sampling |
| **G2** Simulator | Done | `sim/simulate.mjs`: 100 riders and 200 orders against any deployment |
| Bonus: rate limiting | Done | Redis Lua token bucket per user or IP, 429 with `Retry-After`; limits are generous on purpose |
| Bonus: surge-aware assignment | Done | Per-cell demand/supply ratio gives NORMAL, BUSY or SURGE, which widens the search radius, relaxes batching and adds an ETA buffer. `GET /api/admin/surge`. The 30 s offer timeout is kept at every level because it is a tested contract. Independent QA: pass |
| Bonus: batching | Done, default on (`BATCHING_ENABLED`) | A rider holding one order can be offered a second only if it is on the route (pickup and drop-off proximity); at most 2 orders per rider. Race runs with batching on; independent QA: pass (expiry, cancel of either order, at most 2 per rider, 0 double assignments) |
| Demo web UI | Done | Optional browser UI at `/` (plain HTML/JS, no build, no new endpoints): login, customer ordering and live tracking map, restaurant, rider and admin screens. See [Web UI](#web-ui) |
| Extras beyond the brief | Done | Restaurant list and menu management, customer sign-up, Pay now (mock), restaurant and rider self-registration with admin approval (unapproved riders get no offers, unapproved restaurants are hidden), admin user lists, admin-set delivery radius and rider search radius, optional "Use my location" for riders. Independent QA locally and on the live site: pass |
| Profile editing | Done | Every role edits its own name (and phone or location) and changes its password; the admin edits any customer, rider or restaurant. A new location applies to new orders only |
| Deployment, live link | Done | https://tomato-our-first-choice.duckdns.org on a Google Cloud VM (Compose: Caddy with Let's Encrypt HTTPS and HSTS, app, Postgres, Redis). Two production end-to-end QA rounds on 2026-12-26: pass, 0 critical, 0 major; load of 100 riders and 300 orders gave 0 double assignments and 0 over capacity |

## Known limitations

- **Batched ETA is not recomputed on pickup.** The route is refreshed on accept, delivery and cancel. After the first pickup the batched order's ETA can be slightly high until the next such event.
- **Freed slots do not wake backed-off jobs.** When no rider is free a job retries with backoff (1, 2, 4, 8, then 10 s). A delivery or cancel does not wake it early, so it can wait up to 10 s.
- **The delay classifier's "ETA grew since assignment" trigger is dormant.** The value is not wired in, so `RIDER_DELAYED` fires only for an offline rider or one that has not moved. Other reasons work.
- **Riders go offline after 60 s without a ping**, including riders created by `/api/eval/actors`. If nothing pings them, new orders stay READY and are retried until a rider pings (never dropped).
- **A trailing slash gives 404** (`/api/riders/{id}/offers/`). `PREPARING` is not a state (the brief's machine has none), so it gives 400.
- **The streamed ETA is smoothed; `GET /api/orders/{id}` is not.** Near the end of a trip the two can differ by up to about two minutes (for example, about 95 s on the stream against about 6 s from the endpoint with the rider almost at the door). The stream catches up on the next pings.
- **SSE reconnects get a fresh snapshot, not a replay.** An event published in the first milliseconds after a connect can be missed; a connect-time reconcile and a periodic catch-up repair the status.
- **The AI answer is strict.** The grounding validator rejects any claim it cannot match to tool data, so some good answers fall back to the plainer rule-based text. English only. The Gemini call is exercised live on the deployment; Groq follows its OpenAI-compatible docs but was not exercised live.
- **A client-supplied price is trusted for an item that is not on the restaurant's menu**; items on the menu are priced by the server. A free-text delivery address is accepted and ignored (the customer's home location is used).
- **Replayed webhook returns 409, not 200** (deliberate, see above).
- **Greedy dispatch.** Nearest-first with surge and batching tuning; not a global optimum. Distances are haversine times 1.3, with no road routing.
- **Single VM, no high availability.** The design supports several instances (Redis fan-out, SKIP LOCKED) but only one is deployed. Surge hysteresis state is per instance.
- **LLM calls block a request thread for up to 10 s.** The rate limit of 10 questions a minute per user bounds the effect. Virtual threads are not enabled (Java 17).
- **The limiter fails open** if Redis is unavailable, and its limits are generous so they never throttle an evaluator's single-IP load.
- **No refresh tokens (future work).** Today one access token is issued and it can not be revoked; a restaurant or rider rejected after signing in keeps the token until it expires (the approval gates are checked on every request that matters). Planned: a 15-minute access token plus a rotating refresh token stored hashed, `/api/auth/refresh` with reuse detection, server-side logout, and SSE reconnect when the token is renewed.
- **A password change does not sign other sessions out.** Tokens already issued stay valid until they expire (24 h).
- **One prep time per restaurant (future work).** Per-dish prep time is not modelled.
- **Rejecting a rider does not take back work already given.** An offer that is already open (30 s) can still be accepted, and accepted orders can still be delivered.
- A few timing-sensitive race tests are load-sensitive; they were green when run alone, and one accept-versus-expiry test failed once on a cold, loaded machine.

## Testing

```bash
./mvnw -q verify                              # everything (Docker must be running)
./mvnw test -Dtest='AcceptRaceTests,FleetRaceTests'   # dispatch race tests
./mvnw test -Dtest='*QaTests'                 # the QA agent's black-box suites (121 tests, over 20 minutes with the load tests)
./mvnw -q test -DexcludedGroups=slow          # skip the long ones
```

- **Docker is required.** Integration tests use Testcontainers with real PostgreSQL 18 and Redis 8.12 (H2 is not used). When Docker is not running, the container-based tests are skipped, not failed, so a "green" run without Docker proves little.
- 704 tests, all passing, in the last full `verify` run (2026-12-23, about 25 minutes): unit tests (state machine matrix, ETA, surge, batching geometry, webhook verifier, delay classifier, grounding validator), web and security slices, API integration tests, schema constraint tests, the Spring Modulith boundary check (`ModularityTests`), and the race and load tests.
- **Race and load tests** (`com.tomatolive.dispatch.race`): 50 concurrent accepts of one offer give exactly one 200; accept versus expiry at the boundary gives exactly one outcome in each of 50 iterations per run; accept versus admin cancel; capacity under 5 riders and 30 orders; a mini evaluator with 100 riders and 300 orders over HTTP. They sample the database invariants every 15 ms and fail on any deadlock log line, job failure or constraint violation. Recorded runs: the whole race package passed ten consecutive times after the dispatch worker fix, and three more times with batching on.
- Format check: Spotless (palantir-java-format) runs in `verify`. Run `./mvnw spotless:apply` to fix.
- The test profile pins a UTC time zone (the JVM zone `Asia/Calcutta` is rejected by Postgres 18).

## Simulator and results

`sim/simulate.mjs` (Node 18 or newer, no dependencies) drives a running deployment like the evaluator does: eval actors, orders paid by signed webhooks, riders that ping every 5 s, poll offers, accept after 0-8 s (10% of offers ignored so they time out and are re-offered), drive to the pickup and the drop-off, and one SSE stream tailed to the console. It prints a summary and `GET /api/admin/dispatch/stats`, and exits non-zero if `double_assignments` or `riders_over_capacity` is not 0.

```bash
BASE_URL=http://localhost:8080 WEBHOOK_SECRET=whsec_local_example node sim/simulate.mjs
```

The target needs `EVAL_ENABLED=true` and the demo admin (set `ADMIN_PASSWORD` to match). All options are in [sim/README.md](sim/README.md).

Local results (development machine, Docker Desktop, so latencies are pessimistic compared with a Linux VM):

| Run | Result |
|---|---|
| Simulator, 100 riders, 200 orders, 25 km/h, 153 s | 18.9k requests, no 429, no errors; 222 offers, 198 accepted, 24 ignored then expired, 20 orders re-offered. **double_assignments 0, riders_over_capacity 0.** Time to offer p50 54 ms, p95 274 ms; time to assign p50 5.3 s, p95 35.0 s (ignored offers wait out the 30 s timeout) |
| Simulator, 100 riders, 200 orders, 120 km/h, 303 s | 35.6k requests; 202 pickups, 195 deliveries (7 in flight at the stop). **0 and 0.** The SSE of one order showed snapshot, ACCEPTED, READY, READY with rider, PICKED_UP, DELIVERED, end |
| QA load, real 30 s timeout, 100 riders, 300 orders (3 a second) | All 300 delivered in 242 s, time to offer p50 587 ms and p95 1.3 s, **0 double assignments, 0 over capacity, no 5xx** |
| Race tests (developer), mini evaluator with batching on | 300 orders, 100 riders: about 185 of the 300 accepted offers were batched; invariants held in three consecutive runs |
| Production QA load (2026-12-26, deployment, 100 riders, 300 orders) | All 300 paid and assigned; **0 double assignments, 0 over capacity**, no 429; READY to offer p50 0.64 s, p95 26 s; READY to assigned p50 5.7 s, p95 57 s (the tail is when every rider is full) |

One simulator run found that a Redis command timeout surfaced as a 500; it now returns 503 with `Retry-After: 1`. The rows above are from a development machine; the last row is from the deployment. The simulator runs were recorded before batching was finished; the batching-on numbers come from the race tests in the last row.

## Why the packages are organised by module, not by layer

The code is a **modular monolith**: one deployable, divided into business modules (`order`, `dispatch`, `rider`, `tracking`, `payment`, `identity`, `support`, `eval`, plus an open `shared` module). Packages are named after the module (the business capability), not after the technical layer (`controller/`, `service/`, `repository/` across the whole app). Reasons:

- **Boundaries are enforced, not just agreed.** [Spring Modulith](https://spring.io/projects/spring-modulith) treats each top-level package as a module. Only types in a module's root package are visible to other modules; anything in a sub-package is internal. `ModularityTests` calls `ApplicationModules.verify()` and fails the build on a forbidden dependency or a cycle. A layer-based layout cannot express that.
- **The dispatch core can be reasoned about alone.** Everything about offers, accepts and capacity lives in `dispatch`; the order module only exposes narrow ports (`OrderAssignment`, `OrderQueries`, `PaymentPort`) and domain events.
- **Inside a module, the usual layers still exist** where a module is big enough: `api` (controllers and request/response records), `application` (use cases and transaction boundaries), `infrastructure` (SQL and repositories). `order` and `dispatch` follow it strictly. The smaller modules (`identity`, `payment`, `rider`) keep everything non-public under a single `internal` package, and `tracking` and `support` are split by feature (`sse`, `state`, `eta`; `ask`, `delay`, `api`). It is a deliberate compromise rather than one rigid template.
- A module can later be split into its own service along the lines that already exist (events and ports).

```
com.tomatolive
  TomatoLiveApplication
  shared/                open module: security (JWT), error handling, rate limiting, geo, config, /docs
  identity/              public API: ActorDirectory, ActorProvisioning; internal/ (login, menus, demo seed)
  order/                 public API: OrderQueries, OrderAssignment, PaymentPort, events (OrderPaid ...)
    api/ application/ infrastructure/   (controllers, state machine + idempotency + pricing, repositories)
  payment/               internal/ (webhook controller, signature verifier, mock provider, dedupe)
  rider/                 public API: RiderCapacity, RiderLocator, ...; internal/ (pings, Redis GEO, presence)
  dispatch/              public API: events (OfferCreated, RiderAssigned ...)
    api/ application/ infrastructure/   (job worker, accept/decline, candidate selection, SQL)
    surge/ batching/                    (bonus features, plugged in behind small interfaces)
  tracking/              sse/ (stream, hub, heartbeat) state/ (track cache) eta/ (pure ETA calculator)
  support/               api/ ask/ (LLM client, tools, validator, fallback) delay/ (classifier, sweeper)
  eval/                  the test hook (only when EVAL_ENABLED=true)
src/main/resources/db/migration/   V1 schema, V2 constraints and indexes, V3 delay classification
```

## Deployment

`Dockerfile` (multi-stage, Temurin 17, non-root), `compose.prod.yaml` (Caddy with automatic HTTPS, app, Postgres, Redis, memory limits, health checks, restart policies, log rotation), `deploy/Caddyfile`, `deploy/backup.sh` (nightly `pg_dump`, keeps 7) and the step-by-step [deploy/RUNBOOK.md](deploy/RUNBOOK.md) for a Linux VM with a DuckDNS hostname (written for Oracle Cloud; the same steps were used on Google Cloud). **Live:** https://tomato-our-first-choice.duckdns.org runs on a Google Cloud e2-medium VM (asia-south1, Ubuntu 24.04, 4 GB RAM plus 2 GB swap) with `compose.prod.yaml` and a small override that sets the JVM heap to 1 GB and Postgres `shared_buffers` to 256 MB. HTTP redirects to HTTPS; the certificate is from Let's Encrypt via Caddy.

## AI usage log

Built with AI coding agents (Claude Code) under human direction; the full log, including what the review and QA process caught and where the process went wrong, is in [AI_USAGE.md](AI_USAGE.md). In short:

- **Who did what:** a lead agent planned and reviewed; developer agents wrote the code and tests one task at a time; separate reviewer and QA agents checked each task and each milestone. The human set the requirements and stack, approved the plan before any code and every irreversible step (deploys, data wipes), asked for the extra features, tested the app, and committed every change; agents could not commit.
- **Generated by AI:** essentially all code, tests, migrations, deployment files and first drafts of the documentation.
- **How it was verified:** 785 automated tests against real PostgreSQL and Redis (Testcontainers), including dispatch race tests; Spring Modulith boundary checks; black-box QA per milestone; two end-to-end QA rounds on the live site with an evaluator-style load (100 riders, 300 orders: 0 double assignments, 0 riders over capacity).
- **Notable catches:** a deadlock in the dispatch claim query, a connection-pool deadlock in tracking, SSE ordering gaps, hallucination gaps in the AI answer validator, and a JWT leaking into proxy logs; all fixed with tests.
