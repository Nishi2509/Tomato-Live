#!/usr/bin/env node
// Tomato Live simulator (REQ-011, Architecture section 13). Node 18+, no dependencies.
// Creates eval actors, places orders paid by signed webhooks, drives riders that ping, poll
// offers, accept (or ignore), pick up and deliver, tails one SSE stream and prints a summary.
import { createHmac, randomUUID } from 'node:crypto';

const env = (k, d) => (process.env[k] !== undefined && process.env[k] !== '' ? process.env[k] : d);
const num = (k, d) => {
  const v = Number(env(k, d));
  if (!Number.isFinite(v) || v <= 0) {
    console.error(`${k} must be a positive number`);
    process.exit(2);
  }
  return v;
};

const BASE_URL = env('BASE_URL', 'http://localhost:8081').replace(/\/+$/, '');
const WEBHOOK_SECRET = env('WEBHOOK_SECRET', '');
const ORDERS = Math.floor(num('ORDERS', 200));
const RIDERS = Math.floor(num('RIDERS', 100));
const RESTAURANTS = Math.floor(num('RESTAURANTS', 20));
const CUSTOMERS = Math.floor(num('CUSTOMERS', 50));
const CAPACITY = Math.floor(num('RIDER_CAPACITY', 2));
const DURATION_S = num('DURATION_S', 300);
const ORDER_SPAN_S = num('ORDER_SPAN_S', 90);
const SPEED_KMH = num('SPEED_KMH', 25);
const RIDER_SPREAD_KM = num('RIDER_SPREAD_KM', 1.0);
const IGNORE_RATE = Number(env('IGNORE_RATE', '0.1'));
const ADMIN_EMAIL = env('ADMIN_EMAIL', 'admin@tomato.test');
const ADMIN_PASSWORD = env('ADMIN_PASSWORD', 'Demo@12345');
const CENTER = { lat: 12.9716, lng: 77.5946 };

if (!WEBHOOK_SECRET) {
  console.error('WEBHOOK_SECRET is required (the deployment PAYMENT_WEBHOOK_SECRET).');
  process.exit(2);
}
if (typeof fetch !== 'function') {
  console.error('Node 18+ is required (global fetch).');
  process.exit(2);
}

// ---------- state ----------
const t0 = Date.now();
let stopping = false;
const timers = new Set();
const sseAbort = new AbortController();
const stat = {
  requests: 0,
  rate_limited_429: 0,
  network_errors: 0,
  orders_placed: 0,
  orders_paid: 0,
  orders_accepted_by_restaurant: 0,
  orders_ready: 0,
  offers_seen: 0,
  offers_accepted: 0,
  offers_ignored: 0,
  offers_expired_unanswered: 0,
  accept_410_late: 0,
  accept_other_conflict: 0,
  pickups: 0,
  deliveries: 0,
  pings: 0,
  orders_reoffered: 0,
};
const errorsByStatus = new Map();
const noteError = (key) => errorsByStatus.set(key, (errorsByStatus.get(key) ?? 0) + 1);
let loggedUnexpected = 0;

const log = (msg) => console.log(`[${((Date.now() - t0) / 1000).toFixed(1).padStart(6)}s] ${msg}`);
const sleep = (ms) =>
  new Promise((resolve) => {
    const t = setTimeout(() => {
      timers.delete(t);
      resolve();
    }, ms);
    timers.add(t);
  });
const rand = (a, b) => a + Math.random() * (b - a);
const pick = (arr) => arr[Math.floor(Math.random() * arr.length)];

// ---------- http ----------
/** expected: statuses that are normal for this call; anything else is logged and counted. */
async function http(method, path, { token, body, headers = {}, raw, expected = [] } = {}) {
  const h = { ...headers };
  if (token) h.Authorization = `Bearer ${token}`;
  let payload = raw;
  if (body !== undefined) {
    payload = JSON.stringify(body);
    h['Content-Type'] = 'application/json';
  }
  for (let attempt = 0; attempt < 3; attempt++) {
    stat.requests++;
    let res;
    try {
      res = await fetch(BASE_URL + path, { method, headers: h, body: payload });
    } catch (e) {
      if (stopping) return { status: 0, json: null, text: '' };
      stat.network_errors++;
      noteError('network');
      return { status: 0, json: null, text: String(e.cause?.code ?? e.message) };
    }
    const text = await res.text();
    let json = null;
    try {
      json = text ? JSON.parse(text) : null;
    } catch {
      /* non-JSON body */
    }
    if (res.status === 429) {
      stat.rate_limited_429++;
      const wait = Math.min(5, Number(res.headers.get('retry-after')) || 1);
      await sleep(wait * 1000 * (0.8 + Math.random() * 0.4));
      if (stopping) return { status: 429, json, text };
      continue;
    }
    if (res.status >= 400 && !expected.includes(res.status)) {
      noteError(`${method} ${path.replace(/[0-9a-f-]{36}/g, ':id').replace(/\?.*/, '')} -> ${res.status}`);
      if (loggedUnexpected++ < 15) log(`unexpected ${res.status} on ${method} ${path}: ${text.slice(0, 200)}`);
    }
    return { status: res.status, json, text };
  }
  return { status: 429, json: null, text: 'rate limited after retries' };
}

// ---------- webhook signing (mirrors QaSupport) ----------
function signedWebhookHeaders(rawBody) {
  const t = Math.floor(Date.now() / 1000);
  const v1 = createHmac('sha256', WEBHOOK_SECRET).update(`${t}.${rawBody}`).digest('hex');
  return { 'X-Signature': `t=${t},v1=${v1}`, 'Content-Type': 'application/json' };
}

// ---------- geometry ----------
const M_PER_DEG = 111_000;
function metersBetween(a, b) {
  const dy = (b.lat - a.lat) * M_PER_DEG;
  const dx = (b.lng - a.lng) * M_PER_DEG * Math.cos((a.lat * Math.PI) / 180);
  return Math.hypot(dx, dy);
}
function stepToward(from, to, meters) {
  const d = metersBetween(from, to);
  if (d <= meters) return { lat: to.lat, lng: to.lng, arrived: true };
  const f = meters / d;
  return { lat: from.lat + (to.lat - from.lat) * f, lng: from.lng + (to.lng - from.lng) * f, arrived: false };
}

// ---------- riders ----------
const orderOfferIds = new Map(); // order_id -> Set(offer_id), to count re-offers
const placed = new Map(); // order_id -> { delivered, terminal }
let deliveredCount = 0;

class Rider {
  constructor(actor) {
    this.id = actor.id;
    this.token = actor.token;
    const r = RIDER_SPREAD_KM * 1000;
    this.pos = {
      lat: CENTER.lat + rand(-r, r) / M_PER_DEG,
      lng: CENTER.lng + rand(-r, r) / (M_PER_DEG * Math.cos((CENTER.lat * Math.PI) / 180)),
    };
    this.seen = new Set(); // offer ids already handled
    this.tasks = []; // { orderId, pickup, drop, stage: 'TO_PICKUP' | 'TO_DROP' }
    this.lastPing = 0;
    this.busy = false;
  }

  async tick(dtSeconds) {
    if (this.busy || stopping) return;
    this.busy = true;
    try {
      this.move(dtSeconds);
      if (Date.now() - this.lastPing >= 5000) {
        this.lastPing = Date.now();
        await this.ping();
      }
      await this.pollOffers();
      await this.progressTask();
    } finally {
      this.busy = false;
    }
  }

  move(dt) {
    const task = this.tasks[0];
    if (!task) return;
    const target = task.stage === 'TO_PICKUP' ? task.pickup : task.drop;
    const next = stepToward(this.pos, target, ((SPEED_KMH * 1000) / 3600) * dt);
    this.pos = { lat: next.lat, lng: next.lng };
    task.arrived = next.arrived;
  }

  async ping() {
    stat.pings++;
    await http('POST', `/api/riders/${this.id}/location`, {
      token: this.token,
      body: { lat: this.pos.lat, lng: this.pos.lng, speed: this.tasks.length ? (SPEED_KMH * 1000) / 3600 : 0 },
      expected: [],
    });
  }

  async pollOffers() {
    const res = await http('GET', `/api/riders/${this.id}/offers`, { token: this.token });
    if (res.status !== 200) return;
    for (const o of res.json?.offers ?? []) {
      const offerId = o.offer_id;
      if (this.seen.has(offerId)) continue;
      this.seen.add(offerId);
      stat.offers_seen++;
      const set = orderOfferIds.get(o.order_id) ?? new Set();
      if (set.size === 1 && !set.has(offerId)) stat.orders_reoffered++;
      set.add(offerId);
      orderOfferIds.set(o.order_id, set);
      if (Math.random() < IGNORE_RATE) {
        stat.offers_ignored++;
        stat.offers_expired_unanswered++; // an ignored offer can only end by timing out
        continue;
      }
      // Fire and forget so polling continues while this rider "thinks".
      this.answerLater(o);
    }
  }

  async answerLater(offer) {
    await sleep(rand(0, 8000));
    if (stopping) return;
    const res = await http('POST', `/api/riders/${this.id}/offers/${offer.offer_id}/accept`, {
      token: this.token,
      expected: [409, 410],
    });
    if (res.status === 200) {
      stat.offers_accepted++;
      this.tasks.push({
        orderId: offer.order_id,
        pickup: offer.pickup,
        drop: offer.drop,
        stage: 'TO_PICKUP',
        arrived: false,
      });
    } else if (res.status === 410) {
      stat.accept_410_late++;
    } else if (res.status === 409) {
      stat.accept_other_conflict++;
    }
  }

  async progressTask() {
    const task = this.tasks[0];
    if (!task || !task.arrived) return;
    if (task.stage === 'TO_PICKUP') {
      // 409 means the kitchen has not marked READY yet; try again next tick.
      const res = await http('POST', `/api/orders/${task.orderId}/status`, {
        token: this.token,
        body: { status: 'PICKED_UP' },
        expected: [409],
      });
      if (res.status === 200) {
        stat.pickups++;
        task.stage = 'TO_DROP';
        task.arrived = false;
      }
    } else {
      const res = await http('POST', `/api/orders/${task.orderId}/status`, {
        token: this.token,
        body: { status: 'DELIVERED' },
      });
      if (res.status === 200) {
        stat.deliveries++;
        deliveredCount++;
        const p = placed.get(task.orderId);
        if (p) p.delivered = true;
        this.tasks.shift();
      }
    }
  }
}

// ---------- orders ----------
async function placeAndServe(customer, restaurant, index) {
  const placedRes = await http('POST', '/api/orders', {
    token: customer.token,
    headers: { 'Idempotency-Key': `sim-${randomUUID()}` },
    body: {
      restaurant_id: restaurant.id,
      items: [{ item_id: randomUUID(), quantity: 1 + Math.floor(Math.random() * 3), price: 100 + Math.floor(Math.random() * 200) }],
    },
  });
  if (placedRes.status !== 201) return;
  const orderId = placedRes.json.id;
  stat.orders_placed++;
  placed.set(orderId, { delivered: false });
  if (!sseStarted) {
    sseStarted = true;
    tailSse(orderId, customer.token);
  }

  const raw = JSON.stringify({
    id: `evt_${randomUUID()}`,
    type: 'payment.succeeded',
    data: { order_id: orderId, amount: placedRes.json.total },
  });
  const pay = await http('POST', '/api/payments/webhook', { raw, headers: signedWebhookHeaders(raw) });
  if (pay.status !== 200) return;
  stat.orders_paid++;

  const acc = await http('POST', `/api/orders/${orderId}/status`, { token: restaurant.token, body: { status: 'ACCEPTED' } });
  if (acc.status !== 200) return;
  stat.orders_accepted_by_restaurant++;
  await sleep(rand(5000, 20000));
  if (stopping) return;
  const rdy = await http('POST', `/api/orders/${orderId}/status`, { token: restaurant.token, body: { status: 'READY' } });
  if (rdy.status === 200) stat.orders_ready++;
}

// ---------- SSE ----------
let sseStarted = false;
async function tailSse(orderId, token) {
  log(`SSE: tailing order ${orderId}`);
  try {
    const res = await fetch(`${BASE_URL}/api/orders/${orderId}/track`, {
      headers: { Authorization: `Bearer ${token}`, Accept: 'text/event-stream' },
      signal: sseAbort.signal,
    });
    if (res.status !== 200) {
      noteError(`GET /api/orders/:id/track -> ${res.status}`);
      log(`SSE: unexpected status ${res.status}`);
      return;
    }
    const decoder = new TextDecoder();
    let buf = '';
    for await (const chunk of res.body) {
      buf += decoder.decode(chunk, { stream: true });
      let idx;
      while ((idx = buf.indexOf('\n\n')) >= 0) {
        const block = buf.slice(0, idx);
        buf = buf.slice(idx + 2);
        let event = 'message';
        const data = [];
        for (const line of block.split('\n')) {
          if (line.startsWith('event:')) event = line.slice(6).trim();
          else if (line.startsWith('data:')) data.push(line.slice(5).trim());
        }
        if (data.length) log(`SSE ${event}: ${data.join('').slice(0, 160)}`);
      }
    }
    log('SSE: stream closed');
  } catch (e) {
    if (!stopping) log(`SSE: stream error ${e.message}`);
  }
}

// ---------- main ----------
let riders = [];
let exitCode = 1;

async function fetchStats(adminToken) {
  const res = await http('GET', '/api/admin/dispatch/stats', { token: adminToken });
  return res.status === 200 ? res.json : null;
}

async function summarize(adminToken) {
  const stats = adminToken ? await fetchStats(adminToken) : null;
  const elapsed = ((Date.now() - t0) / 1000).toFixed(1);
  console.log('\n==================== SUMMARY ====================');
  console.log(`elapsed: ${elapsed}s  target: ${BASE_URL}  riders: ${RIDERS}  orders: ${ORDERS}  speed: ${SPEED_KMH} km/h`);
  console.log('client counters:');
  for (const [k, v] of Object.entries(stat)) console.log(`  ${k}: ${v}`);
  console.log('errors by status:');
  if (errorsByStatus.size === 0) console.log('  none');
  for (const [k, v] of [...errorsByStatus.entries()].sort()) console.log(`  ${k}: ${v}`);
  if (!stats) {
    console.log('dispatch stats: UNAVAILABLE (cannot verify invariants)');
    return 1;
  }
  console.log('dispatch stats (/api/admin/dispatch/stats):');
  for (const [k, v] of Object.entries(stats)) console.log(`  ${k}: ${v}`);
  const ok = stats.double_assignments === 0 && stats.riders_over_capacity === 0;
  console.log(ok ? 'RESULT: PASS (double_assignments = 0, riders_over_capacity = 0)' : 'RESULT: FAIL (invariant violated)');
  return ok ? 0 : 1;
}

async function main() {
  log(`target ${BASE_URL}; ${RIDERS} riders, ${ORDERS} orders over ${ORDER_SPAN_S}s, run limit ${DURATION_S}s`);
  const login = await http('POST', '/api/auth/login', { body: { email: ADMIN_EMAIL, password: ADMIN_PASSWORD } });
  const adminToken = login.json?.access_token;
  if (!adminToken) log(`admin login failed (${login.status}); stats will be unavailable`);

  const actorsRes = await http('POST', '/api/eval/actors', {
    body: { riders: RIDERS, restaurants: RESTAURANTS, customers: CUSTOMERS, near: CENTER, rider_capacity: CAPACITY },
  });
  if (actorsRes.status !== 200) {
    log(`cannot create eval actors (${actorsRes.status}); is EVAL_ENABLED=true?`);
    return summarize(adminToken);
  }
  const { riders: riderActors, restaurants, customers } = actorsRes.json;
  riders = riderActors.map((a) => new Rider(a));
  log(`actors ready: ${riders.length} riders, ${restaurants.length} restaurants, ${customers.length} customers`);

  // Rider loops: one 1 s tick each, staggered so requests do not arrive in bursts.
  const deadline = t0 + DURATION_S * 1000;
  const riderLoops = riders.map(async (rider) => {
    await sleep(rand(0, 1000));
    let last = Date.now();
    while (!stopping) {
      const now = Date.now();
      await rider.tick(Math.min(5, (now - last) / 1000));
      last = now;
      await sleep(Math.max(0, 1000 - (Date.now() - now)));
    }
  });

  // Order placement spread over ORDER_SPAN_S.
  const orderTasks = [];
  const orderLoop = (async () => {
    const gap = (ORDER_SPAN_S * 1000) / ORDERS;
    for (let i = 0; i < ORDERS && !stopping; i++) {
      orderTasks.push(placeAndServe(pick(customers), pick(restaurants), i));
      await sleep(gap);
    }
  })();

  // Stop on the deadline, on Ctrl+C, or once every order has been delivered.
  await new Promise((resolve) => {
    const finish = () => resolve();
    process.once('SIGINT', () => {
      log('SIGINT: stopping and summarising');
      finish();
    });
    const watch = setInterval(() => {
      if (Date.now() >= deadline) finish();
      else if (stat.orders_placed >= ORDERS && deliveredCount >= stat.orders_placed) finish();
    }, 500);
    resolve.watch = watch;
    const progress = setInterval(() => {
      log(`progress: placed ${stat.orders_placed}, ready ${stat.orders_ready}, accepted offers ${stat.offers_accepted}, delivered ${stat.deliveries}, 429s ${stat.rate_limited_429}`);
    }, 10000);
    timers.add(watch);
    timers.add(progress);
  });

  stopping = true;
  sseAbort.abort();
  for (const t of timers) {
    clearTimeout(t);
    clearInterval(t);
  }
  timers.clear();
  await Promise.race([Promise.allSettled([orderLoop, ...riderLoops, ...orderTasks]), new Promise((r) => setTimeout(r, 3000))]);
  return summarize(adminToken);
}

process.on('unhandledRejection', (e) => {
  noteError(`unhandled ${e?.message ?? e}`);
});

main()
  .then((code) => {
    exitCode = code;
  })
  .catch((e) => {
    console.error('simulator failed:', e);
    exitCode = 1;
  })
  .finally(() => process.exit(exitCode));
