# Simulator

`simulate.mjs` drives a running Tomato Live deployment the way the evaluator does: 100 riders and
200 orders, all through the public HTTP API. One file, Node 18+ (tested on 22), no dependencies.

## What it does
1. Logs in as the demo admin (for the stats) and calls `POST /api/eval/actors` (needs `EVAL_ENABLED=true`).
2. Places `ORDERS` orders spread over `ORDER_SPAN_S` seconds. Each is paid by a webhook signed in
   the script (`X-Signature: t=<unix>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>`).
3. The restaurant accepts after payment and marks the order READY after 5-20 s.
4. Each rider moves in a straight line at `SPEED_KMH`, pings every 5 s and polls offers every 1 s.
   It accepts after a random 0-8 s and ignores `IGNORE_RATE` (10%) of offers, which then expire
   and are re-offered. Then it drives to the pickup, PICKED_UP, drives to the drop, DELIVERED.
5. Tails the SSE stream of the first order to the console.
6. Prints a summary and `GET /api/admin/dispatch/stats`.

A 429 is retried after a short backoff and counted. Ctrl+C or the end of `DURATION_S` still prints
the summary. It also stops early once every order is delivered.

## Run
```
BASE_URL=http://localhost:8081 WEBHOOK_SECRET=<PAYMENT_WEBHOOK_SECRET of the target> node sim/simulate.mjs
```
Exit code 0 when `double_assignments = 0` and `riders_over_capacity = 0`, otherwise 1 (also 1 if the
stats cannot be read, 2 for bad configuration).

| Env | Default | Meaning |
|---|---|---|
| `BASE_URL` | `http://localhost:8081` | target |
| `WEBHOOK_SECRET` | required | the target's `PAYMENT_WEBHOOK_SECRET` |
| `ORDERS` / `RIDERS` | 200 / 100 | sizes |
| `RESTAURANTS` / `CUSTOMERS` / `RIDER_CAPACITY` | 20 / 50 / 2 | eval actors |
| `DURATION_S` | 300 | hard stop |
| `ORDER_SPAN_S` | 90 | placement window |
| `SPEED_KMH` | 25 | rider speed (raise it to see more deliveries in a short run) |
| `RIDER_SPREAD_KM` | 1.0 | riders start within this distance of the centre |
| `IGNORE_RATE` | 0.1 | share of offers a rider ignores |
| `ADMIN_EMAIL` / `ADMIN_PASSWORD` | `admin@tomato.test` / `Demo@12345` | stats login |

## Reading the summary
- `offers_expired_unanswered` counts ignored offers (they can only end by timing out);
  `orders_reoffered` counts orders that got a second offer.
- `accept_410_late` is an accept that arrived after the offer expired (expected, not an error).
- "errors by status" lists every unexpected non-2xx; it should be `none`.
- Stats percentiles cover the last 24 h on the target, so repeated runs accumulate.

## Local results
See the T-022 task note (Implementation notes) for the recorded runs.
