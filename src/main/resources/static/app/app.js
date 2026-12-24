/* Tomato Live demo UI. Plain JS, no build step. Talks only to the documented REST and SSE API on the
 * same origin. All server and user text is inserted as text nodes (never as HTML). */
(() => {
  'use strict';

  // ---- constants -------------------------------------------------------------------------------
  // The seeded demo restaurants. Their ids are the "restaurant" users' ids, derived from the email
  // (UUID.nameUUIDFromBytes("user:<email>")), so they are the same on every database with
  // DEMO_SEED=true. A custom id can be typed for any other restaurant.
  const RESTAURANTS = [
    { id: '2137529e-2173-31ee-b4a6-a9b061f5784d', name: 'Demo Biryani House' },
    { id: '95914f3c-ae8c-35de-843e-9d6a31446b80', name: 'Demo Pizza Corner' },
  ];
  const DEMO_LOGINS = [
    { role: 'customer', email: 'customer1@tomato.test', password: 'Demo@12345' },
    { role: 'restaurant', email: 'restaurant1@tomato.test', password: 'Demo@12345' },
    { role: 'rider', email: 'rider1@tomato.test', password: 'Demo@12345' },
    // The admin password differs in prod (DEMO_ADMIN_PASSWORD), so it is typed in.
    { role: 'admin', email: 'admin@tomato.test', password: '' },
  ];
  const PING_EVERY_MS = 10000; // riders go offline after 60 s of silence
  const OFFER_POLL_MS = 2000;
  const DRIVE_STEPS = 20;
  const DRIVE_STEP_MS = 700;
  const START_POS = { lat: 12.9716, lng: 77.5946 };
  const OSM_ATTRIBUTION =
    '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors';

  // ---- tiny DOM helpers ------------------------------------------------------------------------
  const view = document.getElementById('view');

  function add(el, kids) {
    for (const k of kids.flat(Infinity)) {
      if (k == null || k === false) continue;
      el.append(k instanceof Node ? k : document.createTextNode(String(k)));
    }
  }

  /** Replace the children of el; null and false entries are skipped (not rendered as "null"). */
  function fill(el, ...kids) {
    el.replaceChildren();
    add(el, kids);
  }

  function h(tag, attrs, ...kids) {
    const el = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs || {})) {
      if (v == null || v === false) continue;
      if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
      else if (k === 'class') el.className = v;
      else if (k in el) el[k] = v;
      else el.setAttribute(k, v);
    }
    add(el, kids);
    return el;
  }

  function badge(text) {
    return h('span', { class: 'badge ' + String(text).replace(/[^A-Z_]/g, '') }, text);
  }

  function table(headers, rows) {
    return h(
      'table',
      {},
      h('thead', {}, h('tr', {}, headers.map((x) => h('th', {}, x)))),
      h('tbody', {}, rows.map((r) => h('tr', {}, r.map((c) => h('td', {}, c))))),
    );
  }

  const short = (id) => (id ? String(id).slice(0, 8) : '');
  const money = (n) => (n == null ? '' : Number(n).toFixed(2));
  const fmtTime = (iso) => (iso ? new Date(iso).toLocaleTimeString() : '');

  function toast(message, isError) {
    const t = h('div', { class: 'toast' + (isError ? ' error' : '') }, message);
    document.getElementById('toasts').append(t);
    setTimeout(() => t.remove(), isError ? 7000 : 3500);
  }

  // Button handlers are async and call api(), which already toasts its own errors. Anything else that
  // escapes a handler is shown once here instead of surfacing as an unhandled rejection.
  window.addEventListener('unhandledrejection', (ev) => {
    ev.preventDefault();
    const r = ev.reason;
    if (!(r && r.shown)) toast('Something went wrong: ' + (r && r.message ? r.message : r), true);
  });

  function newKey() {
    if (window.crypto && crypto.randomUUID) return crypto.randomUUID();
    return 'ui-' + Date.now() + '-' + Math.random().toString(36).slice(2);
  }

  // ---- auth and API ----------------------------------------------------------------------------
  let auth = readAuth();

  function readAuth() {
    try {
      return JSON.parse(sessionStorage.getItem('tl_auth')) || null;
    } catch {
      return null;
    }
  }

  function logout(sessionExpired) {
    if (auth) sessionStorage.removeItem('tl_auth');
    auth = null;
    if (sessionExpired) toast('Session expired, please log in again.', true);
    location.hash = '#/login';
    route();
  }

  function problemText(status, data) {
    if (!data || typeof data !== 'object') return 'HTTP ' + status;
    let text = (data.code ? data.code + ': ' : '') + (data.detail || data.title || 'HTTP ' + status);
    if (Array.isArray(data.errors) && data.errors.length) {
      text += ' (' + data.errors.map((e) => (e.field ? e.field + ' ' : '') + (e.message || '')).join('; ') + ')';
    }
    return text;
  }

  /** opt: { body, headers, quiet }. Throws an Error with .status and .code on a non-2xx answer. */
  async function api(method, path, opt = {}) {
    const headers = { Accept: 'application/json', ...(opt.headers || {}) };
    if (auth) headers.Authorization = 'Bearer ' + auth.token;
    const init = { method, headers };
    if (opt.body !== undefined) {
      headers['Content-Type'] = 'application/json';
      init.body = JSON.stringify(opt.body);
    }
    let res;
    try {
      res = await fetch(path, init);
    } catch (e) {
      if (!opt.quiet) toast('Network error: ' + e.message, true);
      e.shown = true;
      throw e;
    }
    const raw = await res.text();
    let data = null;
    try {
      data = raw ? JSON.parse(raw) : null;
    } catch {
      data = null;
    }
    if (!res.ok) {
      const err = new Error(problemText(res.status, data));
      err.status = res.status;
      err.code = data && data.code;
      if (res.status === 401 && path !== '/api/auth/login') {
        logout(true);
      } else if (!opt.quiet) {
        toast(err.message, true);
      }
      err.shown = true;
      throw err;
    }
    return data;
  }

  const setStatus = (id, to, extra) =>
    api('POST', '/api/orders/' + id + '/status', { body: { status: to, ...(extra || {}) } });

  // ---- view lifecycle --------------------------------------------------------------------------
  let current = null;

  function makeCtx() {
    const c = {
      alive: true,
      fns: [],
      onLeave(f) {
        c.fns.push(f);
      },
      /** Run fn now and then every ms, never overlapping with itself. */
      poll(fn, ms) {
        let busy = false;
        const run = async () => {
          if (!c.alive || busy) return;
          busy = true;
          try {
            await fn();
          } catch {
            /* api() already reported it */
          } finally {
            busy = false;
          }
        };
        run();
        const t = setInterval(run, ms);
        c.fns.push(() => clearInterval(t));
      },
      stop() {
        c.alive = false;
        c.fns.forEach((f) => {
          try {
            f();
          } catch {
            /* ignore */
          }
        });
      },
    };
    return c;
  }

  function makeMap(ctx, el, center) {
    if (typeof L === 'undefined') {
      el.textContent = 'Map unavailable: the Leaflet library could not be loaded.';
      return null;
    }
    const map = L.map(el).setView(center, 13);
    L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19,
      attribution: OSM_ATTRIBUTION,
    }).addTo(map);
    ctx.onLeave(() => map.remove());
    return map;
  }

  function dot(map, pos, color, label, radius) {
    if (!map) return null;
    return L.circleMarker(pos, { radius: radius || 8, color, fillColor: color, fillOpacity: 0.85 })
      .bindTooltip(label)
      .addTo(map);
  }

  // ---- router ----------------------------------------------------------------------------------
  function route() {
    if (current) current.stop();
    const ctx = (current = makeCtx());
    view.replaceChildren();
    renderTopbar();
    const parts = location.hash.replace(/^#\/?/, '').split('/').filter(Boolean);
    if (!auth) {
      if (parts[0] !== 'login') location.hash = '#/login';
      loginView(ctx);
      return;
    }
    const role = auth.role.toLowerCase();
    if (parts[0] !== role) {
      location.hash = '#/' + role;
      return; // hashchange re-enters route()
    }
    let result;
    if (role === 'customer') {
      result = parts[1] === 'order' && parts[2] ? trackView(ctx, parts[2]) : customerView(ctx);
    } else if (role === 'restaurant') {
      result = restaurantView(ctx);
    } else if (role === 'rider') {
      result = riderView(ctx);
    } else {
      result = adminView(ctx);
    }
    Promise.resolve(result).catch(() => {});
  }

  function renderTopbar() {
    document.getElementById('who').textContent = auth ? auth.email + ' (' + auth.role.toLowerCase() + ')' : '';
    document.getElementById('logout').hidden = !auth;
  }

  document.getElementById('logout').addEventListener('click', () => logout(false));
  window.addEventListener('hashchange', route);

  // ---- login -----------------------------------------------------------------------------------
  function loginView() {
    const email = h('input', { type: 'email', placeholder: 'email', class: 'wide' });
    const password = h('input', { type: 'password', placeholder: 'password', class: 'wide' });

    async function login(e, p) {
      const res = await api('POST', '/api/auth/login', { body: { email: e, password: p } });
      auth = { token: res.access_token, role: res.role, actorId: res.actor_id, email: e };
      sessionStorage.setItem('tl_auth', JSON.stringify(auth));
      location.hash = '#/' + auth.role.toLowerCase();
      route();
    }

    const form = h(
      'form',
      {
        onsubmit: (ev) => {
          ev.preventDefault();
          login(email.value.trim(), password.value).catch(() => {});
        },
      },
      h('div', { class: 'row' }, email),
      h('div', { class: 'row', style: 'margin-top:6px' }, password),
      h('div', { class: 'row', style: 'margin-top:6px' }, h('button', { class: 'primary', type: 'submit' }, 'Log in')),
    );

    const quick = DEMO_LOGINS.map((d) =>
      h(
        'button',
        {
          type: 'button',
          onclick: () => {
            email.value = d.email;
            password.value = d.password;
            if (d.password) login(d.email, d.password).catch(() => {});
            else password.focus();
          },
        },
        'Demo ' + d.role,
      ),
    );

    view.append(
      h(
        'div',
        { class: 'card' },
        h('h2', {}, 'Log in'),
        h('p', { class: 'muted' }, 'One click for a demo account, or type credentials. The admin password is not stored here.'),
        h('div', { class: 'row' }, quick),
        h('hr'),
        form,
      ),
    );
  }

  // ---- customer: menu, cart, orders ------------------------------------------------------------
  function customerView(ctx) {
    const restSelect = h(
      'select',
      {},
      RESTAURANTS.map((r) => h('option', { value: r.id }, r.name)),
      h('option', { value: '' }, 'Other (type an id)'),
    );
    const customId = h('input', { class: 'wide', placeholder: 'restaurant id (UUID)', hidden: true });
    const menuBox = h('div');
    const ordersBox = h('div');
    const cart = new Map(); // item id -> { item, qty }
    let restaurantId = null;
    let idempotencyKey = null; // kept until the order succeeds, so a retry replays instead of duplicating

    restSelect.addEventListener('change', () => {
      customId.hidden = restSelect.value !== '';
    });

    async function loadMenu() {
      restaurantId = restSelect.value || customId.value.trim();
      if (!restaurantId) return toast('Pick or type a restaurant id first.', true);
      cart.clear();
      idempotencyKey = null;
      const res = await api('GET', '/api/restaurants/' + encodeURIComponent(restaurantId) + '/menu');
      renderMenu(res.items || []);
    }

    function renderMenu(items) {
      const total = h('strong', {}, '0.00');
      const refreshTotal = () => {
        let sum = 0;
        cart.forEach((c) => (sum += Number(c.item.price) * c.qty));
        total.textContent = sum.toFixed(2);
      };
      const rows = items.map((item) => {
        const qty = h('input', {
          type: 'number',
          min: 0,
          max: 99,
          value: 0,
          oninput: () => {
            const n = Math.max(0, Math.min(99, parseInt(qty.value, 10) || 0));
            if (n === 0) cart.delete(item.id);
            else cart.set(item.id, { item, qty: n });
            idempotencyKey = null; // the cart changed, so this is a different order
            refreshTotal();
          },
        });
        return [item.name, money(item.price), qty];
      });
      const place = h('button', { class: 'primary', type: 'button', onclick: () => placeOrder(place) }, 'Place order');
      fill(menuBox,
        table(['Item', 'Price', 'Qty'], rows),
        h('div', { class: 'row', style: 'margin-top:8px' }, 'Cart total (server recomputes): ', total, place),
      );
    }

    async function placeOrder(button) {
      if (cart.size === 0) return toast('The cart is empty.', true);
      idempotencyKey = idempotencyKey || newKey();
      button.disabled = true;
      try {
        const body = {
          restaurant_id: restaurantId,
          items: [...cart.values()].map((c) => ({ item_id: c.item.id, quantity: c.qty })),
        };
        const order = await api('POST', '/api/orders', { body, headers: { 'Idempotency-Key': idempotencyKey } });
        idempotencyKey = null;
        toast('Order ' + short(order.id) + ' placed.');
        location.hash = '#/customer/order/' + order.id;
      } finally {
        button.disabled = false;
      }
    }

    async function loadOrders() {
      const page = await api('GET', '/api/orders?size=20', { quiet: true });
      const rows = (page.items || []).map((o) => [
        h('a', { href: '#/customer/order/' + o.id }, short(o.id)),
        badge(o.status),
        badge(o.payment_status || ''),
        money(o.total),
        h(
          'span',
          { class: 'row' },
          h('a', { href: '#/customer/order/' + o.id }, 'Track'),
          o.status === 'PLACED'
            ? h(
                'button',
                {
                  class: 'danger',
                  type: 'button',
                  onclick: async () => {
                    await setStatus(o.id, 'CANCELLED', { reason: 'Cancelled by the customer' });
                    toast('Order cancelled.');
                    loadOrders().catch(() => {});
                  },
                },
                'Cancel',
              )
            : null,
        ),
      ]);
      fill(ordersBox, rows.length ? table(['Order', 'Status', 'Payment', 'Total', ''], rows) : h('p', { class: 'muted' }, 'No orders yet.'));
    }

    view.append(
      h(
        'div',
        { class: 'grid2' },
        h(
          'div',
          { class: 'card' },
          h('h2', {}, 'Order food'),
          h('div', { class: 'row' }, restSelect, customId, h('button', { type: 'button', onclick: () => loadMenu().catch(() => {}) }, 'Show menu')),
          menuBox,
        ),
        h('div', { class: 'card' }, h('h2', {}, 'My orders'), ordersBox),
      ),
    );
    ctx.poll(loadOrders, 4000);
  }

  // ---- customer: live tracking -----------------------------------------------------------------
  const TIMELINE = [
    ['Placed', 'placed_at'],
    ['Paid', 'paid_at'],
    ['Accepted by restaurant', 'accepted_at'],
    ['Ready for pickup', 'ready_at'],
    ['Rider assigned', 'assigned_at'],
    ['Picked up', 'picked_up_at'],
    ['Delivered', 'delivered_at'],
  ];

  async function trackView(ctx, orderId) {
    const summary = h('div');
    const timeline = h('ul', { class: 'timeline' });
    const etaLine = h('p', {}, 'ETA: waiting for data');
    const conn = h('span', { class: 'muted' }, 'connecting');
    const mapEl = h('div', { class: 'map' });
    const chat = h('div', { class: 'chat' });
    const question = h('input', { class: 'wide', placeholder: 'Where is my order?', maxLength: 500 });
    const askBtn = h('button', { type: 'button' }, 'Ask support');
    let order = null;
    let map = null;
    let riderDot = null;

    view.append(
      h('p', {}, h('a', { href: '#/customer' }, '< back to orders')),
      h(
        'div',
        { class: 'grid2' },
        h('div', {}, h('div', { class: 'card' }, summary, etaLine, h('div', { class: 'row' }, 'Live stream: ', conn)), h('div', { class: 'card' }, h('h3', {}, 'Status'), timeline)),
        h('div', {}, h('div', { class: 'card' }, mapEl), h('div', { class: 'card' }, h('h3', {}, 'Ask support'), chat, h('div', { class: 'row' }, question, askBtn))),
      ),
    );

    function renderOrder() {
      const cancel =
        order.status === 'PLACED'
          ? h(
              'button',
              {
                class: 'danger',
                type: 'button',
                onclick: async () => {
                  await setStatus(order.id, 'CANCELLED', { reason: 'Cancelled by the customer' });
                  await refresh();
                },
              },
              'Cancel order',
            )
          : null;
      const payNote =
        order.payment_status !== 'PAID' && order.status === 'PLACED'
          ? h('p', { class: 'muted' }, 'Awaiting payment. Payment is an admin step: log in as admin and pay order ', h('code', {}, order.id), ' (mock payment).')
          : null;
      fill(summary,
        h('h2', {}, 'Order ', short(order.id), ' ', badge(order.status), ' ', badge(order.payment_status || '')),
        h('p', {}, 'Total ', money(order.total), ' ', order.currency || ''),
        h('ul', {}, (order.items || []).map((i) => h('li', {}, i.quantity + ' x ' + i.name))),
        payNote,
        cancel,
      );
      fill(timeline,
        ...TIMELINE.map(([label, key]) =>
          h('li', { class: order[key] ? 'done' : '' }, label + (order[key] ? ' (' + fmtTime(order[key]) + ')' : '')),
        ),
        ...(order.cancelled_at
          ? [h('li', { class: 'done' }, 'Cancelled (' + fmtTime(order.cancelled_at) + ')' + (order.cancel_reason ? ': ' + order.cancel_reason : ''))]
          : []),
      );
    }

    async function refresh() {
      order = await api('GET', '/api/orders/' + orderId, { quiet: true });
      if (!ctx.alive) return;
      renderOrder();
    }

    try {
      order = await api('GET', '/api/orders/' + orderId);
    } catch {
      return;
    }
    if (!ctx.alive) return;
    renderOrder();

    const pickup = [order.pickup.lat, order.pickup.lng];
    const drop = [order.delivery.lat, order.delivery.lng];
    map = makeMap(ctx, mapEl, pickup);
    if (map) {
      dot(map, pickup, '#e08a00', 'Restaurant');
      dot(map, drop, '#1565c0', 'Drop-off');
      map.fitBounds([pickup, drop], { padding: [30, 30] });
    }

    function moveRider(lat, lng) {
      if (!map || lat == null || lng == null) return;
      if (!riderDot) riderDot = dot(map, [lat, lng], '#d63a2f', 'Rider', 10);
      else riderDot.setLatLng([lat, lng]);
      if (!map.getBounds().contains([lat, lng])) map.panTo([lat, lng]);
    }

    function showEta(seconds, at) {
      etaLine.textContent =
        seconds == null ? 'ETA: not known yet' : 'ETA: about ' + Math.max(1, Math.round(seconds / 60)) + ' min' + (at ? ' (' + fmtTime(at) + ')' : '');
    }

    const es = new EventSource('/api/orders/' + encodeURIComponent(orderId) + '/track?access_token=' + encodeURIComponent(auth.token));
    ctx.onLeave(() => es.close());
    const listen = (name, fn) => es.addEventListener(name, (e) => ctx.alive && fn(JSON.parse(e.data)));
    es.onopen = () => (conn.textContent = 'live');
    es.onerror = () => (conn.textContent = es.readyState === EventSource.CLOSED ? 'closed (refused or ended)' : 'reconnecting');
    listen('snapshot', (d) => {
      showEta(d.eta_seconds, d.eta_at);
      if (d.rider) moveRider(d.rider.lat, d.rider.lng);
      refresh().catch(() => {});
    });
    listen('status', () => refresh().catch(() => {}));
    // payment is not announced on the stream, so watch it by polling while the order is PLACED
    ctx.poll(() => (order && order.status === 'PLACED' ? refresh() : null), 4000);
    listen('location', (d) => moveRider(d.lat, d.lng));
    listen('eta', (d) => showEta(d.eta_seconds, d.eta_at));
    listen('end', (d) => {
      conn.textContent = 'ended (' + d.status + ')';
      es.close();
      refresh().catch(() => {});
    });

    async function ask() {
      const text = question.value.trim();
      if (!text) return;
      question.value = '';
      chat.append(h('p', { class: 'me' }, 'You: ' + text));
      askBtn.disabled = true;
      try {
        const res = await api('POST', '/api/support/ask', { body: { question: text, order_id: orderId } });
        const meta = [res.status, res.eta_minutes != null ? 'ETA ' + res.eta_minutes + ' min' : null, res.delay_reason, res.fallback ? 'rule-based' : null].filter(Boolean).join(' | ');
        chat.append(h('p', {}, 'Support: ' + res.answer), h('p', { class: 'muted' }, meta));
        chat.scrollTop = chat.scrollHeight;
      } finally {
        askBtn.disabled = false;
      }
    }
    askBtn.addEventListener('click', () => ask().catch(() => {}));
    question.addEventListener('keydown', (e) => e.key === 'Enter' && ask().catch(() => {}));
  }

  // ---- restaurant ------------------------------------------------------------------------------
  function restaurantView(ctx) {
    const box = h('div');
    const prep = new Map(); // order id -> prep minutes typed by the user (survives re-render)

    async function load() {
      const page = await api('GET', '/api/orders?size=50', { quiet: true });
      const rows = (page.items || []).map((o) => {
        const actions = [];
        if (o.status === 'PLACED') {
          if (o.payment_status === 'PAID') {
            const minutes = h('input', { type: 'number', min: 0, max: 240, placeholder: 'prep min', value: prep.get(o.id) || '', oninput: () => prep.set(o.id, minutes.value) });
            actions.push(
              minutes,
              h('button', { class: 'primary', type: 'button', onclick: () => act(o.id, 'ACCEPTED', minutes.value === '' ? {} : { prep_minutes: Number(minutes.value) }) }, 'Accept'),
            );
          } else {
            actions.push(h('span', { class: 'muted' }, 'awaiting payment'));
          }
        }
        if (o.status === 'ACCEPTED') actions.push(h('button', { class: 'primary', type: 'button', onclick: () => act(o.id, 'READY') }, 'Ready'));
        if (o.status === 'PLACED' || o.status === 'ACCEPTED') {
          actions.push(h('button', { class: 'danger', type: 'button', onclick: () => act(o.id, 'CANCELLED', { reason: 'Cancelled by the restaurant' }) }, 'Cancel'));
        }
        return [
          short(o.id),
          badge(o.status),
          badge(o.payment_status || ''),
          (o.items || []).map((i) => i.quantity + ' x ' + i.name).join(', '),
          money(o.total),
          o.rider_id ? 'rider ' + short(o.rider_id) : '',
          h('span', { class: 'row' }, actions),
        ];
      });
      fill(box, rows.length ? table(['Order', 'Status', 'Payment', 'Items', 'Total', 'Rider', 'Actions'], rows) : h('p', { class: 'muted' }, 'No orders yet.'));
    }

    async function act(id, to, extra) {
      await setStatus(id, to, extra);
      toast('Order ' + short(id) + ' is ' + to + '.');
      await load();
    }

    view.append(h('div', { class: 'card' }, h('h2', {}, 'Orders of my restaurant'), h('p', { class: 'muted' }, 'Refreshes every 3 s. Accept needs a paid order.'), box));
    ctx.poll(load, 3000);
  }

  // ---- rider -----------------------------------------------------------------------------------
  function riderView(ctx) {
    const key = 'tl_rider_' + auth.actorId;
    // The API has no "my active orders" read that is documented for riders, so the UI remembers
    // the orders it accepted (per tab, in sessionStorage) and reads each by id.
    let saved = {};
    try {
      saved = JSON.parse(sessionStorage.getItem(key) || '{}') || {};
    } catch {
      sessionStorage.removeItem(key); // a corrupt entry must not lock the rider screen
    }
    const rs = Object.assign({ online: false, ...START_POS, orders: [] }, saved);
    if (!Array.isArray(rs.orders)) rs.orders = [];
    const save = () => sessionStorage.setItem(key, JSON.stringify(rs));

    const posText = h('span');
    const onlineBtn = h('button', { type: 'button' });
    const driveText = h('span', { class: 'muted' });
    const stopBtn = h('button', { type: 'button', hidden: true }, 'Stop driving');
    const offersBox = h('div');
    const ordersBox = h('div');
    const mapEl = h('div', { class: 'map' });
    let offers = [];
    let countdowns = [];
    let drive = null; // timer of the running drive simulation
    let pingTimer = null;
    let map = null;
    let riderDot = null;
    const orderDots = new Map();

    view.append(
      h(
        'div',
        { class: 'grid2' },
        h(
          'div',
          {},
          h('div', { class: 'card' }, h('h2', {}, 'Rider'), h('div', { class: 'row' }, onlineBtn, 'Position: ', posText), h('div', { class: 'row', style: 'margin-top:6px' }, driveText, stopBtn), h('p', { class: 'muted' }, 'Online means a location ping every 10 s (the server marks a silent rider offline after 60 s). Click the map to move the rider.')),
          h('div', { class: 'card' }, h('h3', {}, 'Offers'), offersBox),
          h('div', { class: 'card' }, h('h3', {}, 'My orders'), ordersBox),
        ),
        h('div', { class: 'card' }, mapEl),
      ),
    );

    map = makeMap(ctx, mapEl, [rs.lat, rs.lng]);
    if (map) {
      riderDot = dot(map, [rs.lat, rs.lng], '#d63a2f', 'You', 10);
      map.on('click', (e) => {
        if (drive) return;
        setPos(e.latlng.lat, e.latlng.lng);
        ping().catch(() => {});
      });
    }

    function setPos(lat, lng) {
      rs.lat = Number(lat.toFixed(6));
      rs.lng = Number(lng.toFixed(6));
      save();
      posText.textContent = rs.lat + ', ' + rs.lng;
      if (riderDot) riderDot.setLatLng([rs.lat, rs.lng]);
    }

    const ping = (quiet) => api('POST', '/api/riders/' + auth.actorId + '/location', { body: { lat: rs.lat, lng: rs.lng }, quiet });

    function setOnline(on) {
      rs.online = on;
      save();
      onlineBtn.textContent = on ? 'Online (click to go offline)' : 'Go online';
      onlineBtn.className = on ? 'primary' : '';
      clearInterval(pingTimer);
      pingTimer = null;
      if (on) {
        ping().catch(() => {});
        pingTimer = setInterval(() => ping(true).catch(() => {}), PING_EVERY_MS);
      }
    }
    ctx.onLeave(() => {
      clearInterval(pingTimer);
      clearInterval(drive);
    });
    onlineBtn.addEventListener('click', () => setOnline(!rs.online));
    setPos(rs.lat, rs.lng);
    setOnline(rs.online);

    // -- drive simulator: moves in steps, one location ping per step
    function driveTo(target, label) {
      clearInterval(drive);
      const from = { lat: rs.lat, lng: rs.lng };
      let step = 0;
      stopBtn.hidden = false;
      drive = setInterval(() => {
        step++;
        const t = step / DRIVE_STEPS;
        setPos(from.lat + (target.lat - from.lat) * t, from.lng + (target.lng - from.lng) * t);
        ping(true).catch(() => {});
        driveText.textContent = 'Driving ' + label + ': step ' + step + '/' + DRIVE_STEPS;
        if (step >= DRIVE_STEPS) stopDrive('Arrived ' + label + '.');
      }, DRIVE_STEP_MS);
    }
    function stopDrive(text) {
      clearInterval(drive);
      drive = null;
      stopBtn.hidden = true;
      driveText.textContent = text || '';
    }
    stopBtn.addEventListener('click', () => stopDrive('Stopped.'));

    // -- offers: polled every 2 s, 30 s countdown computed from expires_at
    async function loadOffers() {
      const res = await api('GET', '/api/riders/' + auth.actorId + '/offers', { quiet: true });
      offers = res.offers || [];
      countdowns = [];
      fill(offersBox,
        ...(offers.length
          ? offers.map((o) => {
              const left = h('strong');
              const accept = h('button', { class: 'primary', type: 'button', onclick: () => answer(o, 'accept') }, 'Accept');
              const decline = h('button', { type: 'button', onclick: () => answer(o, 'decline') }, 'Decline');
              countdowns.push({ left, accept, expires: Date.parse(o.expires_at) });
              return h('div', { class: 'card offer' }, 'Order ', short(o.order_id), ', ', o.distance_m == null ? '?' : Math.round(o.distance_m), ' m to pickup. Expires in ', left, ' s ', h('div', { class: 'row', style: 'margin-top:6px' }, accept, decline));
            })
          : [h('p', { class: 'muted' }, 'No offers right now.')]),
      );
      tick();
    }
    function tick() {
      const now = Date.now();
      for (const c of countdowns) {
        const s = Math.max(0, Math.ceil((c.expires - now) / 1000));
        c.left.textContent = s;
        c.accept.disabled = s === 0;
      }
    }
    ctx.poll(loadOffers, OFFER_POLL_MS);
    const tickTimer = setInterval(tick, 500);
    ctx.onLeave(() => clearInterval(tickTimer));

    async function answer(offer, what) {
      try {
        const res = await api('POST', '/api/riders/' + auth.actorId + '/offers/' + offer.offer_id + '/' + what);
        if (what === 'accept') {
          const o = res.order;
          rs.orders = rs.orders.filter((x) => x.id !== o.id).concat([{ id: o.id, status: o.status, pickup: o.pickup, drop: o.delivery }]);
          save();
          toast('Offer accepted: order ' + short(o.id));
          renderOrders();
        } else {
          toast('Offer declined.');
        }
      } catch {
        /* reported */
      }
      loadOffers().catch(() => {});
    }

    // -- my orders: each remembered order is read by id every 3 s
    function renderOrders() {
      fill(ordersBox,
        ...(rs.orders.length
          ? rs.orders.map((o) => {
              const p = o.pickup;
              const d = o.drop;
              return h(
                'div',
                { class: 'card' },
                h('div', {}, 'Order ', short(o.id), ' ', badge(o.status || '')),
                h('div', { class: 'row', style: 'margin-top:6px' },
                  h('button', { type: 'button', onclick: () => driveTo(p, 'to pickup') }, 'Drive to pickup'),
                  h('button', { class: 'primary', type: 'button', disabled: o.status !== 'READY', onclick: () => move(o, 'PICKED_UP') }, 'Picked up'),
                  h('button', { type: 'button', onclick: () => driveTo(d, 'to customer') }, 'Drive to customer'),
                  h('button', { class: 'primary', type: 'button', disabled: o.status !== 'PICKED_UP', onclick: () => move(o, 'DELIVERED') }, 'Delivered'),
                ),
              );
            })
          : [h('p', { class: 'muted' }, 'No active order. Accept an offer to get one.')]),
      );
      if (!map) return;
      const wanted = new Set();
      for (const o of rs.orders) {
        wanted.add(o.id + 'p');
        wanted.add(o.id + 'd');
        if (!orderDots.has(o.id + 'p')) orderDots.set(o.id + 'p', dot(map, [o.pickup.lat, o.pickup.lng], '#e08a00', 'Pickup'));
        if (!orderDots.has(o.id + 'd')) orderDots.set(o.id + 'd', dot(map, [o.drop.lat, o.drop.lng], '#1565c0', 'Drop-off'));
      }
      for (const [k, m] of orderDots) {
        if (!wanted.has(k)) {
          m.remove();
          orderDots.delete(k);
        }
      }
    }

    async function move(o, to) {
      await setStatus(o.id, to);
      await loadActive();
    }

    async function loadActive() {
      const keep = [];
      for (const o of rs.orders) {
        try {
          const fresh = await api('GET', '/api/orders/' + o.id, { quiet: true });
          if (fresh.status === 'DELIVERED' || fresh.status === 'CANCELLED') {
            toast('Order ' + short(o.id) + ' is ' + fresh.status + '.');
          } else {
            keep.push({ ...o, status: fresh.status });
          }
        } catch {
          keep.push(o); // transient trouble: keep it and retry
        }
      }
      rs.orders = keep;
      save();
      if (ctx.alive) renderOrders();
    }
    renderOrders();
    ctx.poll(loadActive, 3000);
  }

  // ---- admin -----------------------------------------------------------------------------------
  function adminView(ctx) {
    const statsBox = h('div');
    const surgeBox = h('div');
    const delaysBox = h('div');
    const ordersBox = h('div');
    const payId = h('input', { class: 'wide', placeholder: 'order id (UUID)' });

    async function pay(id) {
      const res = await api('POST', '/api/admin/mock-payments/' + encodeURIComponent(id));
      toast('Mock payment: ' + res.result);
      loadOrders().catch(() => {});
    }

    async function cancel(id) {
      await setStatus(id, 'CANCELLED', { reason: 'Cancelled by an admin' });
      toast('Order ' + short(id) + ' cancelled.');
      loadOrders().catch(() => {});
    }

    async function loadStats() {
      const s = await api('GET', '/api/admin/dispatch/stats', { quiet: true });
      const invariant = new Set(['double_assignments', 'riders_over_capacity']);
      fill(statsBox,
        table(
          ['Metric', 'Value'],
          Object.entries(s).map(([k, v]) => [
            k,
            invariant.has(k) ? h('span', { class: v === 0 ? 'good' : 'bad' }, v + (v === 0 ? ' (ok, must be 0)' : ' (VIOLATION, must be 0)')) : v == null ? 'n/a' : String(v),
          ]),
        ),
      );
    }

    async function loadSurge() {
      const s = await api('GET', '/api/admin/surge', { quiet: true });
      const cells = s.cells || [];
      fill(surgeBox,
        cells.length ? table(['Cell', 'Level', 'Ratio', 'Demand', 'Supply'], cells.map((c) => [c.cell, c.level, Number(c.ratio).toFixed(2), c.demand, c.supply])) : h('p', { class: 'muted' }, 'No surge cells right now.'),
      );
    }

    async function loadDelays() {
      const d = await api('GET', '/api/admin/delays?limit=20', { quiet: true });
      const items = d.items || [];
      const counts = Object.entries(d.counts || {}).map(([k, v]) => k + ': ' + v).join(', ');
      fill(delaysBox,
        h('p', { class: 'muted' }, counts ? 'Counts: ' + counts : 'No late orders.'),
        items.length ? table(['Order', 'Reason', 'Secondary', 'Since'], items.map((i) => [short(i.order_id), i.primary_reason, i.secondary_reason || '', fmtTime(i.first_detected_at)])) : null,
      );
    }

    async function loadOrders() {
      const page = await api('GET', '/api/orders?size=20', { quiet: true });
      const rows = (page.items || []).map((o) => [
        h('code', { title: 'click to copy into the payment box', onclick: () => (payId.value = o.id) }, o.id),
        badge(o.status),
        badge(o.payment_status || ''),
        money(o.total),
        h(
          'span',
          { class: 'row' },
          o.payment_status !== 'PAID' && o.status === 'PLACED' ? h('button', { class: 'primary', type: 'button', onclick: () => pay(o.id).catch(() => {}) }, 'Mock pay') : null,
          o.status !== 'DELIVERED' && o.status !== 'CANCELLED' ? h('button', { class: 'danger', type: 'button', onclick: () => cancel(o.id).catch(() => {}) }, 'Cancel') : null,
        ),
      ]);
      fill(ordersBox, rows.length ? table(['Order id', 'Status', 'Payment', 'Total', ''], rows) : h('p', { class: 'muted' }, 'No orders.'));
    }

    view.append(
      h('div', { class: 'grid2' }, h('div', { class: 'card' }, h('h2', {}, 'Dispatch stats'), statsBox), h('div', { class: 'card' }, h('h2', {}, 'Surge cells'), surgeBox)),
      h('div', { class: 'card' }, h('h2', {}, 'Delays'), delaysBox),
      h(
        'div',
        { class: 'card' },
        h('h2', {}, 'Payments and orders'),
        h('div', { class: 'row' }, payId, h('button', { class: 'primary', type: 'button', onclick: () => pay(payId.value.trim()).catch(() => {}) }, 'Mock pay'), h('button', { class: 'danger', type: 'button', onclick: () => cancel(payId.value.trim()).catch(() => {}) }, 'Cancel order')),
        ordersBox,
      ),
    );
    ctx.poll(async () => {
      await Promise.allSettled([loadStats(), loadSurge(), loadDelays(), loadOrders()]);
    }, 3000);
  }

  route();
})();
