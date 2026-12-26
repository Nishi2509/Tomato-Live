/* Tomato Live demo UI. Plain JS, no build step. Talks only to the documented REST and SSE API on the
 * same origin. All server and user text is inserted as text nodes (never as HTML). */
(() => {
  'use strict';

  // ---- constants -------------------------------------------------------------------------------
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

  /**
   * For a box that is refreshed in the background: paint(data, build) rebuilds it only when the data
   * changed, so focus, caret and scroll are left alone otherwise. When it does rebuild, keyboard focus
   * goes back to the same node (a reused input) or to the one with the same data-key.
   * paint.reset() forces the next rebuild, for example to re-enable a button.
   */
  function painter(box) {
    let last = null;
    const paint = (data, build) => {
      const next = JSON.stringify(data);
      if (next === last) return;
      const focused = box.contains(document.activeElement) ? document.activeElement : null;
      fill(box, build());
      last = next;
      if (!focused) return;
      const key = focused.dataset.key;
      const again = box.contains(focused) ? focused : key && box.querySelector('[data-key="' + CSS.escape(key) + '"]');
      if (again) again.focus({ preventScroll: true });
    };
    paint.reset = () => (last = null);
    return paint;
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

  // Inline SVG icons (24x24 viewBox, stroke based). Paths are constants, never user text.
  const ICONS = {
    tomato: 'M12 6c-4.4 0-8 2.9-8 7s3.6 7 8 7 8-2.9 8-7-3.6-7-8-7zM12 6V3M12 6c-1.5-1.2-3-1.4-4.5-1M12 6c1.5-1.2 3-1.4 4.5-1',
    user: 'M12 12a4 4 0 100-8 4 4 0 000 8zM4 21c0-4 3.6-6 8-6s8 2 8 6',
    store: 'M3 9l1.5-5h15L21 9M3 9h18M3 9v1a3 3 0 006 0 3 3 0 006 0 3 3 0 006 0V9M5 13v8h14v-8M10 21v-5h4v5',
    bike: 'M6 18a3.5 3.5 0 100-7 3.5 3.5 0 000 7zM18 18a3.5 3.5 0 100-7 3.5 3.5 0 000 7zM6 14.5l3-6h6l3 6M9 8.5L8 6H6M13 8.5l-2 6',
    shield: 'M12 3l8 3v6c0 5-3.5 8-8 9-4.5-1-8-4-8-9V6l8-3zM9 12l2 2 4-4',
    receipt: 'M6 3h12v18l-3-2-3 2-3-2-3 2V3zM9 8h6M9 12h6',
    check: 'M5 12.5l4.5 4.5L19 7.5',
    chef: 'M7 14a4 4 0 01-.5-7.9A5 5 0 0116.5 6 4 4 0 0117 14v6H7v-6zM7 17h10',
    bag: 'M5 8h14l-1 12H6L5 8zM9 8V6a3 3 0 016 0v2',
    scooter: 'M5 18a2.5 2.5 0 100-5 2.5 2.5 0 000 5zM19 18a2.5 2.5 0 100-5 2.5 2.5 0 000 5zM7.5 15.5H14l3-8h-3M17 7.5h2',
    home: 'M4 11l8-7 8 7M6 10v10h12V10M10 20v-6h4v6',
    clock: 'M12 21a9 9 0 100-18 9 9 0 000 18zM12 7v5l3 2',
    x: 'M6 6l12 12M18 6L6 18',
    alert: 'M12 3l10 18H2L12 3zM12 10v5M12 18v.5',
    info: 'M12 21a9 9 0 100-18 9 9 0 000 18zM12 11v6M12 7.5v.5',
    inbox: 'M3 13l3-8h12l3 8M3 13v6h18v-6M3 13h5a4 4 0 008 0h5',
    bell: 'M6 17V11a6 6 0 0112 0v6l2 2H4l2-2zM10 21h4',
    chart: 'M4 20V10M10 20V4M16 20v-8M22 20H2',
    dish: 'M3 15h18M5 15a7 7 0 0114 0M12 8V6M4 19h16',
  };
  const SVG_NS = 'http://www.w3.org/2000/svg';

  function icon(name, extraClass) {
    const svg = document.createElementNS(SVG_NS, 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('class', 'icon' + (extraClass ? ' ' + extraClass : ''));
    svg.setAttribute('fill', 'none');
    svg.setAttribute('stroke', 'currentColor');
    svg.setAttribute('stroke-width', '1.8');
    svg.setAttribute('stroke-linecap', 'round');
    svg.setAttribute('stroke-linejoin', 'round');
    svg.setAttribute('aria-hidden', 'true');
    const p = document.createElementNS(SVG_NS, 'path');
    p.setAttribute('d', ICONS[name] || ICONS.info);
    svg.append(p);
    return svg;
  }

  function badge(text) {
    const label = String(text);
    return h('span', { class: 'badge ' + label.replace(/[^A-Z_]/g, '') }, label.replace(/_/g, ' '));
  }

  /** Rows are arrays of cells; the header text becomes data-label so phones get a stacked card layout. */
  function table(headers, rows) {
    return h(
      'div',
      { class: 'table-wrap' },
      h(
        'table',
        {},
        h('thead', {}, h('tr', {}, headers.map((x) => h('th', { scope: 'col' }, x)))),
        h('tbody', {}, rows.map((r) => h('tr', {}, r.map((c, i) => h('td', { 'data-label': headers[i] || '' }, c))))),
      ),
    );
  }

  function empty(iconName, title, text) {
    return h('div', { class: 'empty' }, icon(iconName), h('strong', {}, title), text ? h('span', {}, text) : null);
  }

  function skeleton() {
    return h('div', { class: 'skeleton', 'aria-busy': 'true' }, h('i'), h('i'), h('i'));
  }

  const short = (id) => (id ? String(id).slice(0, 8) : '');
  const money = (n) => (n == null ? '' : Number(n).toFixed(2));
  const fmtTime = (iso) => (iso ? new Date(iso).toLocaleTimeString() : '');

  function toast(message, isError) {
    const t = h('div', { class: 'toast' + (isError ? ' error' : '') }, icon(isError ? 'alert' : 'check'), h('span', {}, message));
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
      err.detail = data && data.detail;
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

  // "Pay now" is behind a server flag. A 404 means it is off, so the button stays hidden for the
  // rest of the browser session (sessionStorage key tl_nopay).
  let payOff = sessionStorage.getItem('tl_nopay') === '1';
  const canPay = (o) => !payOff && o.payment_status !== 'PAID' && o.status !== 'CANCELLED';

  /** Returns true when the call went through (any result), false otherwise. Errors are toasted here. */
  async function payNow(orderId) {
    try {
      const res = await api('POST', '/api/orders/' + encodeURIComponent(orderId) + '/pay', { quiet: true });
      toast(res && res.result === 'ALREADY_PAID' ? 'This order was already paid.' : 'Payment received.');
      return true;
    } catch (e) {
      if (e.status === 404 && e.detail !== 'Order not found.') {
        // the route itself is off (DEMO_CUSTOMER_PAY=false); an unknown order is just an error
        payOff = true;
        sessionStorage.setItem('tl_nopay', '1');
        toast('Payment is done by the admin in this deployment.', true);
      } else if (e.status !== 401) {
        toast(e.message, true);
      }
      return false;
    }
  }

  /** Parse an optional numeric input: empty gives undefined. */
  const optNum = (el) => (el.value.trim() === '' ? undefined : Number(el.value));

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
      el.classList.add('map-msg');
      el.textContent = 'Map unavailable: the Leaflet library could not be loaded.';
      return null;
    }
    const map = L.map(el, { zoomControl: true }).setView(center, 14);
    L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19,
      attribution: OSM_ATTRIBUTION,
    }).addTo(map);
    // Removing a map while a zoom is animating makes Leaflet throw from the timer that ends the zoom
    // (250 ms). The view is detached right after this runs, so remove the map after that timer has run.
    ctx.onLeave(() => {
      map.stop();
      setTimeout(() => map.remove(), 500);
    });
    return map;
  }

  // Map pin as a divIcon with inline SVG. color and label are code constants, never server text.
  // glyph is one of: store, home, bike (a small symbol inside the pin head).
  const PIN_GLYPHS = {
    store: '<path d="M8 9.5l1-3h6l1 3M8 9.5h8v4H8z" fill="none" stroke="#fff" stroke-width="1.3" stroke-linejoin="round"/>',
    home: '<path d="M8 11l4-3.5 4 3.5v3.5H8z" fill="none" stroke="#fff" stroke-width="1.3" stroke-linejoin="round"/>',
    bike: '<circle cx="12" cy="11" r="3" fill="#fff"/>',
  };
  function dot(map, pos, color, label, radius, glyph) {
    if (!map) return null;
    const big = (radius || 8) > 8;
    const w = big ? 40 : 34;
    const kind = glyph || 'bike';
    const html =
      '<svg width="' + w + '" height="' + Math.round(w * 1.25) + '" viewBox="0 0 24 30" aria-hidden="true">' +
      '<path d="M12 29C12 29 2 18.5 2 11a10 10 0 0120 0c0 7.5-10 18-10 18z" fill="' + color + '" stroke="#fff" stroke-width="1.5"/>' +
      PIN_GLYPHS[kind] + '</svg>' + (big ? '<span class="pulse"></span>' : '');
    const marker = L.marker(pos, {
      icon: L.divIcon({
        className: 'pin' + (big ? ' rider' : ''),
        html,
        iconSize: [w, Math.round(w * 1.25)],
        iconAnchor: [w / 2, Math.round(w * 1.25)],
        tooltipAnchor: [0, -Math.round(w * 1.1)],
      }),
      title: label,
      keyboard: false,
    });
    return marker.bindTooltip(label).addTo(map);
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
    const brand = document.getElementById('brand');
    if (!brand.firstChild) fill(brand, icon('tomato'), 'Tomato Live');
    document.getElementById('who').textContent = auth ? auth.email + ' (' + auth.role.toLowerCase() + ')' : '';
    document.getElementById('logout').hidden = !auth;
  }

  document.getElementById('logout').addEventListener('click', () => logout(false));
  window.addEventListener('hashchange', route);

  // ---- login -----------------------------------------------------------------------------------
  function loginView() {
    const email = h('input', { type: 'email', placeholder: 'you@example.com', id: 'login-email', autocomplete: 'username' });
    const password = h('input', { type: 'password', placeholder: 'password', id: 'login-password', autocomplete: 'current-password' });

    function signIn(res, e) {
      auth = { token: res.access_token, role: res.role, actorId: res.actor_id, email: e };
      sessionStorage.setItem('tl_auth', JSON.stringify(auth));
      location.hash = '#/' + auth.role.toLowerCase();
      route();
    }

    async function login(e, p) {
      signIn(await api('POST', '/api/auth/login', { body: { email: e, password: p } }), e);
    }

    // -- customer sign-up: same token handling as login
    const rName = h('input', { id: 'reg-name', autocomplete: 'name', maxLength: 100 });
    const rEmail = h('input', { id: 'reg-email', type: 'email', autocomplete: 'email', placeholder: 'you@example.com' });
    const rPass = h('input', { id: 'reg-password', type: 'password', autocomplete: 'new-password', minLength: 8, maxLength: 72 });
    // A delivery location is needed to order (the UI sends no drop-off), so it is required here and
    // prefilled with a point near the demo restaurants (BUG-012).
    const rLat = h('input', { id: 'reg-lat', type: 'number', step: 'any', min: -90, max: 90, value: '12.9616', required: true });
    const rLng = h('input', { id: 'reg-lng', type: 'number', step: 'any', min: -180, max: 180, value: '77.6000', required: true });
    const regBtn = h('button', { class: 'primary block', type: 'submit' }, 'Create account');
    const regForm = h(
      'form',
      {
        id: 'register-panel',
        role: 'tabpanel',
        'aria-labelledby': 'tab-register',
        hidden: true,
        onsubmit: async (ev) => {
          ev.preventDefault();
          const lat = optNum(rLat);
          const lng = optNum(rLng);
          if (lat === undefined || lng === undefined) return toast('Give your delivery latitude and longitude.', true);
          const body = { email: rEmail.value.trim(), password: rPass.value, name: rName.value.trim(), home_lat: lat, home_lng: lng };
          regBtn.disabled = true;
          try {
            signIn(await api('POST', '/api/auth/register', { body }), body.email);
          } catch {
            /* reported by api() */
          } finally {
            regBtn.disabled = false;
          }
        },
      },
      h('div', { class: 'stack' },
        h('div', { class: 'field' }, h('label', { for: 'reg-name' }, 'Name'), rName),
        h('div', { class: 'field' }, h('label', { for: 'reg-email' }, 'Email'), rEmail),
        h('div', { class: 'field' }, h('label', { for: 'reg-password' }, 'Password'), rPass, h('small', { class: 'muted' }, '8 to 72 characters, with a letter and a digit.')),
        h('div', { class: 'row2' },
          h('div', { class: 'field' }, h('label', { for: 'reg-lat' }, 'Delivery latitude'), rLat),
          h('div', { class: 'field' }, h('label', { for: 'reg-lng' }, 'Delivery longitude'), rLng),
        ),
        h('small', { class: 'muted' }, 'Orders are delivered here. The default is near the demo restaurants.'),
        regBtn,
      ),
    );

    const tabLogin = h('button', { type: 'button', role: 'tab', id: 'tab-login', 'aria-selected': 'true', 'aria-controls': 'login-panel' }, 'Log in');
    const tabReg = h('button', { type: 'button', role: 'tab', id: 'tab-register', 'aria-selected': 'false', 'aria-controls': 'register-panel' }, 'Create a customer account');
    function showTab(register) {
      tabLogin.setAttribute('aria-selected', String(!register));
      tabReg.setAttribute('aria-selected', String(register));
      loginForm.hidden = register;
      regForm.hidden = !register;
    }
    tabLogin.addEventListener('click', () => showTab(false));
    tabReg.addEventListener('click', () => showTab(true));

    const loginForm = h(
      'form',
      {
        id: 'login-panel',
        role: 'tabpanel',
        'aria-labelledby': 'tab-login',
        onsubmit: (ev) => {
          ev.preventDefault();
          login(email.value.trim(), password.value).catch(() => {});
        },
      },
      h('div', { class: 'stack' },
        h('div', { class: 'field' }, h('label', { for: 'login-email' }, 'Email'), email),
        h('div', { class: 'field' }, h('label', { for: 'login-password' }, 'Password'), password),
        h('button', { class: 'primary block', type: 'submit' }, 'Log in'),
      ),
    );

    const ROLE_INFO = {
      customer: ['user', 'Order food and track it live'],
      restaurant: ['store', 'Accept and prepare orders'],
      rider: ['bike', 'Take offers and deliver'],
      admin: ['shield', 'Stats, surge and payments'],
    };
    const quick = DEMO_LOGINS.map((d) =>
      h(
        'button',
        {
          type: 'button',
          class: 'role-card',
          onclick: () => {
            email.value = d.email;
            password.value = d.password;
            if (d.password) login(d.email, d.password).catch(() => {});
            else password.focus();
          },
        },
        icon(ROLE_INFO[d.role][0]),
        h('strong', {}, 'Demo ' + d.role),
        h('span', {}, ROLE_INFO[d.role][1]),
      ),
    );

    view.append(
      h(
        'div',
        { class: 'login-grid' },
        h('div', { class: 'hero' }, icon('tomato'), h('h1', {}, 'Tomato Live'), h('p', {}, 'Fresh food, tracked live to your door.')),
        h(
          'div',
          { class: 'card' },
          h('h2', {}, 'Choose a demo account'),
          h('p', { class: 'muted' }, 'One click to jump in. The admin password is not stored here, so it is typed in.'),
          h('div', { class: 'roles' }, quick),
          h('div', { class: 'divider' }, 'or use your own account'),
          h('div', { class: 'tabs', role: 'tablist', 'aria-label': 'Account' }, tabLogin, tabReg),
          loginForm,
          regForm,
        ),
      ),
    );
  }

  // ---- customer: menu, cart, orders ------------------------------------------------------------
  function customerView(ctx) {
    // Restaurant cards: one tap opens the menu. A custom restaurant id can still be typed below.
    const restList = h('div', { class: 'rest-list', role: 'group', 'aria-label': 'Restaurants' }, skeleton());

    async function loadRestaurants() {
      let res;
      try {
        res = await api('GET', '/api/restaurants');
      } catch {
        fill(restList, empty('store', 'Could not load restaurants', 'You can still type a restaurant id below.'));
        return;
      }
      const items = res.items || [];
      // Only a list narrowed by the customer's home location may say that nobody delivers there.
      const nearbyOnly = res.filtered_by_distance === true;
      items.forEach((r) => restNames.set(r.id, r.name));
      const restDetails = (r) =>
        [
          r.distance_km != null ? Number(r.distance_km).toFixed(1) + ' km' : null,
          r.default_prep_minutes != null ? 'About ' + r.default_prep_minutes + ' min to prepare' : null,
        ].filter(Boolean).join(' · ');
      fill(restList,
        ...(items.length
          ? items.map((r) => {
              const card = h(
                'button',
                { type: 'button', class: 'rest-card', 'aria-pressed': 'false', onclick: () => loadMenu(r.id).catch(() => {}) },
                h('span', { class: 'rest-icon' }, icon('store')),
                h('span', { class: 'rest-text' }, h('strong', {}, r.name), h('span', { class: 'muted' }, restDetails(r))),
                h('span', { class: 'rest-go' }, 'Menu ›'),
              );
              card.dataset.id = r.id;
              return card;
            })
          : [nearbyOnly
            ? empty('store', 'No restaurants deliver to your location yet', 'Only restaurants within the delivery radius of your saved location are listed. Check back later.')
            : empty('store', 'No restaurants yet')]),
      );
      if (restaurantId) markSelected(restaurantId);
    }

    function markSelected(id) {
      restList.querySelectorAll('.rest-card').forEach((c) => {
        const on = c.dataset.id === id;
        c.classList.toggle('selected', on);
        c.setAttribute('aria-pressed', String(on));
      });
    }
    const customId = h('input', { class: 'wide', placeholder: 'restaurant id (UUID)', 'aria-label': 'Restaurant id' });
    const customBox = h(
      'details',
      { class: 'rest-other' },
      h('summary', {}, 'Other restaurant (type an id)'),
      h('div', { class: 'row' }, customId, h('button', { type: 'button', onclick: () => loadMenu(customId.value.trim()).catch(() => {}) }, 'Show menu')),
    );
    // The list and the menu take turns: picking a restaurant shows only its menu, "All restaurants" goes back.
    const picker = h('div', { class: 'rest-picker' }, restList, customBox);
    const menuTitle = h('h3', { class: 'menu-title', tabindex: '-1' }, '');
    const backBtn = h('button', { type: 'button', class: 'sm', onclick: () => showList() }, '‹ All restaurants');
    const menuBox = h('div', {});
    const menuPane = h('div', { class: 'menu-pane' }, h('div', { class: 'menu-head' }, backBtn, menuTitle), menuBox);
    menuPane.hidden = true;
    const restNames = new Map(); // restaurant id -> name, for the menu heading
    const ordersBox = h('div', {}, skeleton());
    const paintOrders = painter(ordersBox);
    const cart = new Map(); // item id -> { item, qty }
    let restaurantId = null;
    let idempotencyKey = null; // kept until the order succeeds, so a retry replays instead of duplicating
    let menuRequest = 0; // only the latest menu request may render

    function showList() {
      menuRequest++; // any menu still loading is now stale
      restaurantId = null;
      cart.clear();
      idempotencyKey = null;
      markSelected(null);
      menuPane.hidden = true;
      picker.hidden = false;
      const first = restList.querySelector('.rest-card');
      if (first) first.focus();
    }

    async function loadMenu(id) {
      if (!id) return toast('Pick or type a restaurant id first.', true);
      const req = ++menuRequest;
      restaurantId = id;
      markSelected(id);
      cart.clear();
      idempotencyKey = null;
      menuTitle.textContent = restNames.get(id) || 'Menu';
      fill(menuBox, skeleton());
      picker.hidden = true;
      menuPane.hidden = false;
      menuPane.scrollIntoView({ block: 'start', behavior: 'smooth' });
      menuTitle.focus({ preventScroll: true });
      let res;
      try {
        res = await api('GET', '/api/restaurants/' + encodeURIComponent(id) + '/menu');
      } catch (e) {
        if (req !== menuRequest) return; // the user already moved on; stay quiet
        showList();
        throw e;
      }
      if (req !== menuRequest) return; // a newer pick or "All restaurants" won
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
          'aria-label': 'Quantity of ' + item.name,
          oninput: () => {
            const n = Math.max(0, Math.min(99, parseInt(qty.value, 10) || 0));
            if (qty.value !== '' && String(n) !== qty.value) qty.value = n; // show the clamped amount
            if (n === 0) cart.delete(item.id);
            else cart.set(item.id, { item, qty: n });
            idempotencyKey = null; // the cart changed, so this is a different order
            refreshTotal();
          },
        });
        const step = (d) => () => {
          qty.value = Math.max(0, Math.min(99, (parseInt(qty.value, 10) || 0) + d));
          qty.dispatchEvent(new Event('input'));
        };
        return h(
          'div',
          { class: 'menu-item' },
          h('div', { class: 'menu-thumb' }, icon('dish')),
          h('div', { class: 'menu-info' }, h('strong', {}, item.name), h('span', { class: 'price' }, money(item.price))),
          h(
            'div',
            { class: 'qty' },
            h('button', { type: 'button', 'aria-label': 'Remove one ' + item.name, onclick: step(-1) }, '-'),
            qty,
            h('button', { type: 'button', 'aria-label': 'Add one ' + item.name, onclick: step(1) }, '+'),
          ),
        );
      });
      const place = h('button', { class: 'primary', type: 'button', onclick: () => placeOrder(place) }, 'Place order');
      fill(menuBox,
        rows.length ? h('div', { class: 'menu' }, rows) : empty('dish', 'No items', 'This restaurant has no menu items yet.'),
        rows.length
          ? h('div', { class: 'cartbar' }, h('div', {}, h('span', { class: 'total' }, total), h('small', {}, 'Cart total (server recomputes)')), place)
          : null,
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
      const items = page.items || [];
      paintOrders([payOff, items], () => (items.length ? h('div', { class: 'order-list' }, items.map(orderRow)) : empty('receipt', 'No orders yet', 'Your orders will show up here.')));
    }

    function orderRow(o) {
      return h(
        'div',
        { class: 'order-row' },
        h('div', { class: 'top' }, h('a', { href: '#/customer/order/' + o.id, 'data-key': 'open:' + o.id }, 'Order ' + short(o.id)), h('span', { class: 'row' }, badge(o.status), badge(o.payment_status || ''))),
        h('div', { class: 'items' }, (o.items || []).map((i) => i.quantity + ' x ' + i.name).join(', ')),
        h(
          'div',
          { class: 'top' },
          h('strong', {}, money(o.total)),
          h(
            'span',
            { class: 'row' },
            h('a', { href: '#/customer/order/' + o.id, 'data-key': 'track:' + o.id }, 'Track'),
            canPay(o)
              ? h(
                  'button',
                  {
                    class: 'primary sm',
                    type: 'button',
                    'data-key': 'pay:' + o.id,
                    onclick: async (ev) => {
                      ev.currentTarget.disabled = true;
                      await payNow(o.id);
                      paintOrders.reset();
                      loadOrders().catch(() => {});
                    },
                  },
                  'Pay now',
                )
              : null,
            o.status === 'PLACED'
              ? h(
                  'button',
                  {
                    class: 'danger sm',
                    type: 'button',
                    'data-key': 'cancel:' + o.id,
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
        ),
      );
    }

    view.append(
      h('div', { class: 'page-head' }, h('h1', {}, 'Hungry?'), h('p', {}, 'Pick a restaurant, build your cart and follow your order live.')),
      h(
        'div',
        { class: 'grid2' },
        h(
          'div',
          { class: 'card' },
          h('h2', {}, icon('store'), 'Order food'),
          picker,
          menuPane,
        ),
        h('div', { class: 'card' }, h('h2', {}, icon('receipt'), 'My orders'), ordersBox),
      ),
    );
    loadRestaurants().catch(() => {});
    ctx.poll(loadOrders, 4000);
  }

  // ---- customer: live tracking -----------------------------------------------------------------
  // Big five-step status timeline. Paid and rider-assigned times are shown as chips under it.
  const TIMELINE = [
    ['Placed', 'placed_at', 'receipt'],
    ['Accepted', 'accepted_at', 'chef'],
    ['Ready', 'ready_at', 'bag'],
    ['Picked up', 'picked_up_at', 'scooter'],
    ['Delivered', 'delivered_at', 'home'],
  ];

  async function trackView(ctx, orderId) {
    const summary = h('div', {}, skeleton());
    const timeline = h('ol', { class: 'stepper', 'aria-label': 'Order status' });
    const timelineMeta = h('div', { class: 'meta-chips' });
    const cancelNote = h('div');
    const etaText = h('span', {}, 'ETA: waiting for data');
    const etaLine = h('div', { class: 'eta' }, icon('clock'), etaText);
    const conn = h('span', { class: 'muted' }, 'connecting');
    const liveDot = h('span', { class: 'live-dot', 'aria-hidden': 'true' });
    const mapEl = h('div', { class: 'map' });
    const chat = h('div', { class: 'chat', 'aria-live': 'polite' });
    const question = h('input', { placeholder: 'Where is my order?', maxLength: 500, 'aria-label': 'Your question' });
    const askBtn = h('button', { type: 'button', class: 'primary' }, 'Ask');
    let order = null;
    let map = null;
    let riderDot = null;
    const paintSummary = painter(summary);
    const FINISHED = { DELIVERED: 'Delivered', CANCELLED: 'Cancelled' }; // no ETA on these

    view.append(
      h('p', {}, h('a', { href: '#/customer' }, '< back to orders')),
      h('div', { class: 'card' }, h('h3', {}, 'Order status'), timeline, timelineMeta, cancelNote),
      h(
        'div',
        { class: 'grid2', style: 'margin-top:16px' },
        h('div', { class: 'col' }, h('div', { class: 'card' }, summary, etaLine, h('p', { class: 'small muted', style: 'margin-top:8px' }, liveDot, 'Live stream: ', conn))),
        h('div', { class: 'col' }, h('div', { class: 'card mapcard' }, mapEl), h('div', { class: 'card' }, h('h3', {}, 'Ask support'), chat, h('div', { class: 'chat-form' }, question, askBtn))),
      ),
    );

    function renderOrder() {
      if (FINISHED[order.status]) etaText.textContent = FINISHED[order.status];
      paintSummary([payOff, order], buildSummary);
      renderTimeline();
    }

    function buildSummary() {
      const cancel =
        order.status === 'PLACED'
          ? h(
              'button',
              {
                class: 'danger',
                type: 'button',
                'data-key': 'cancel',
                onclick: async () => {
                  await setStatus(order.id, 'CANCELLED', { reason: 'Cancelled by the customer' });
                  await refresh();
                },
              },
              'Cancel order',
            )
          : null;
      let payNote = null;
      if (order.payment_status !== 'PAID' && order.status === 'PLACED') {
        payNote = canPay(order)
          ? h(
              'div',
              { class: 'row', style: 'margin:8px 0' },
              h(
                'button',
                {
                  class: 'primary',
                  type: 'button',
                  'data-key': 'pay',
                  onclick: async (ev) => {
                    ev.currentTarget.disabled = true;
                    const ok = await payNow(order.id);
                    paintSummary.reset();
                    if (!ok) renderOrder();
                    else await refresh();
                  },
                },
                'Pay now',
              ),
              h('span', { class: 'muted small' }, 'Awaiting payment (mock).'),
            )
          : h('p', { class: 'muted' }, 'Awaiting payment. Payment is an admin step: log in as admin and pay order ', h('code', {}, order.id), ' (mock payment).');
      }
      return [
        h('h2', {}, 'Order ', short(order.id), ' ', badge(order.status), ' ', badge(order.payment_status || '')),
        h('ul', { class: 'item-list' }, (order.items || []).map((i) => h('li', {}, h('b', {}, i.quantity + ' x'), i.name))),
        h('p', {}, h('strong', {}, 'Total ' + money(order.total) + ' ' + (order.currency || ''))),
        payNote,
        cancel,
      ];
    }

    function renderTimeline() {
      const currentIdx = order.cancelled_at ? -1 : TIMELINE.findIndex(([, key]) => !order[key]);
      fill(timeline,
        ...TIMELINE.map(([label, key, ic], i) => {
          const state = order[key] ? 'done' : i === currentIdx ? 'current' : '';
          return h(
            'li',
            { class: 'step ' + state, 'aria-current': state === 'current' ? 'step' : null },
            h('span', { class: 'step-dot' }, icon(order[key] ? 'check' : ic)),
            h('span', { class: 'step-label' }, label),
            h('span', { class: 'step-time' }, order[key] ? fmtTime(order[key]) : ''),
          );
        }),
      );
      fill(timelineMeta,
        order.paid_at ? h('span', { class: 'chip' }, 'Paid ' + fmtTime(order.paid_at)) : null,
        order.assigned_at ? h('span', { class: 'chip' }, 'Rider assigned ' + fmtTime(order.assigned_at)) : null,
      );
      fill(cancelNote,
        order.cancelled_at
          ? h('div', { class: 'cancel-banner', style: 'margin-top:12px' }, icon('x'), 'Cancelled (' + fmtTime(order.cancelled_at) + ')' + (order.cancel_reason ? ': ' + order.cancel_reason : ''))
          : null,
      );
    }

    let refreshSeq = 0; // a slow, older refresh must not overwrite a newer answer
    async function refresh() {
      const seq = ++refreshSeq;
      const fresh = await api('GET', '/api/orders/' + orderId, { quiet: true });
      if (!ctx.alive || seq !== refreshSeq) return;
      order = fresh;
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
      dot(map, pickup, '#b86e00', 'Restaurant', 8, 'store');
      dot(map, drop, '#0b5ea8', 'Drop-off', 8, 'home');
      map.fitBounds([pickup, drop], { padding: [50, 50], maxZoom: 16 });
    }

    function moveRider(lat, lng) {
      if (!map || lat == null || lng == null) return;
      if (!riderDot) riderDot = dot(map, [lat, lng], '#cf2e22', 'Rider', 10, 'bike');
      else riderDot.setLatLng([lat, lng]);
      if (!map.getBounds().contains([lat, lng])) map.panTo([lat, lng]);
    }

    function showEta(seconds, at) {
      if (order && FINISHED[order.status]) return;
      etaText.textContent =
        seconds == null ? 'ETA: not known yet' : 'ETA: about ' + Math.max(1, Math.round(seconds / 60)) + ' min' + (at ? ' (' + fmtTime(at) + ')' : '');
    }

    const es = new EventSource('/api/orders/' + encodeURIComponent(orderId) + '/track?access_token=' + encodeURIComponent(auth.token));
    ctx.onLeave(() => es.close());
    const listen = (name, fn) => es.addEventListener(name, (e) => ctx.alive && fn(JSON.parse(e.data)));
    es.onopen = () => {
      conn.textContent = 'live';
      liveDot.classList.add('on');
    };
    es.onerror = () => {
      conn.textContent = es.readyState === EventSource.CLOSED ? 'closed (refused or ended)' : 'reconnecting';
      liveDot.classList.remove('on');
    };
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
      if (FINISHED[d.status]) etaText.textContent = FINISHED[d.status];
      refresh().catch(() => {});
    });

    async function ask() {
      const text = question.value.trim();
      if (!text) return;
      question.value = '';
      chat.append(h('div', { class: 'bubble me' }, text));
      askBtn.disabled = true;
      try {
        const res = await api('POST', '/api/support/ask', { body: { question: text, order_id: orderId } });
        const meta = [res.status, res.eta_minutes != null ? 'ETA ' + res.eta_minutes + ' min' : null, res.delay_reason, res.fallback ? 'rule-based' : null].filter(Boolean).join(' | ');
        add(chat, [h('div', { class: 'bubble bot' }, res.answer), meta ? h('div', { class: 'bubble-meta' }, meta) : null]);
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
    const tabOrders = h('button', { type: 'button', role: 'tab', id: 'tab-rest-orders', 'aria-controls': 'rest-orders-panel' }, 'Orders');
    const tabMenu = h('button', { type: 'button', role: 'tab', id: 'tab-rest-menu', 'aria-controls': 'rest-menu-panel' }, 'My menu');
    const box = h('div', {}, skeleton());
    const prep = new Map(); // order id -> prep minutes input, reused so typed text and caret survive
    const paint = painter(box);

    async function load() {
      const page = await api('GET', '/api/orders?size=50', { quiet: true });
      const items = page.items || [];
      const active = items.filter((o) => o.status !== 'DELIVERED' && o.status !== 'CANCELLED').length;
      tabOrders.textContent = 'Orders' + (active ? ' (' + active + ' active)' : '');
      paint(items, () => (items.length ? h('div', { class: 'order-list' }, items.map(orderRow)) : empty('inbox', 'No orders yet', 'New orders appear here as customers place and pay them.')));
    }

    function prepInput(id) {
      if (!prep.has(id)) prep.set(id, h('input', { type: 'number', min: 0, max: 240, placeholder: 'prep min', 'aria-label': 'Prep minutes' }));
      return prep.get(id);
    }

    function orderRow(o) {
      const actions = [];
      if (o.status === 'PLACED') {
        if (o.payment_status === 'PAID') {
          const minutes = prepInput(o.id);
          actions.push(
            minutes,
            h('button', { class: 'primary', type: 'button', 'data-key': 'accept:' + o.id, onclick: () => act(o.id, 'ACCEPTED', minutes.value === '' ? {} : { prep_minutes: Number(minutes.value) }) }, 'Accept'),
          );
        } else {
          actions.push(h('span', { class: 'muted' }, 'awaiting payment'));
        }
      }
      if (o.status === 'ACCEPTED') actions.push(h('button', { class: 'primary', type: 'button', 'data-key': 'ready:' + o.id, onclick: () => act(o.id, 'READY') }, 'Ready'));
      if (o.status === 'PLACED' || o.status === 'ACCEPTED') {
        actions.push(h('button', { class: 'danger', type: 'button', 'data-key': 'cancel:' + o.id, onclick: () => act(o.id, 'CANCELLED', { reason: 'Cancelled by the restaurant' }) }, 'Cancel'));
      }
      return h(
        'div',
        { class: 'order-row' },
        h('div', { class: 'top' }, h('strong', {}, 'Order ' + short(o.id)), h('span', { class: 'row' }, badge(o.status), badge(o.payment_status || ''))),
        h('div', { class: 'items' }, (o.items || []).map((i) => i.quantity + ' x ' + i.name).join(', ')),
        h('div', { class: 'small muted' }, 'Total ' + money(o.total) + (o.rider_id ? ' | rider ' + short(o.rider_id) : '')),
        actions.length ? h('div', { class: 'row' }, actions) : null,
      );
    }

    async function act(id, to, extra) {
      await setStatus(id, to, extra);
      toast('Order ' + short(id) + ' is ' + to + '.');
      await load();
    }

    // Orders and menu take turns behind two tabs, so a long order list never buries the menu.
    const ordersPanel = h('div', { role: 'tabpanel', id: 'rest-orders-panel', 'aria-labelledby': 'tab-rest-orders' },
      h('div', { class: 'card' }, h('h2', {}, icon('chef'), 'Orders of my restaurant'), h('p', { class: 'muted' }, 'Refreshes every 3 s. Accept needs a paid order.'), box));
    const menuPanel = h('div', { role: 'tabpanel', id: 'rest-menu-panel', 'aria-labelledby': 'tab-rest-menu' },
      myMenuCard((n) => (tabMenu.textContent = 'My menu (' + n + ')')));
    const selectTab = (which) => {
      const orders = which !== 'menu';
      tabOrders.setAttribute('aria-selected', String(orders));
      tabMenu.setAttribute('aria-selected', String(!orders));
      tabOrders.tabIndex = orders ? 0 : -1;
      tabMenu.tabIndex = orders ? -1 : 0;
      ordersPanel.hidden = !orders;
      menuPanel.hidden = orders;
      sessionStorage.setItem('tl_rest_tab', orders ? 'orders' : 'menu');
    };
    const onTabKey = (ev) => {
      if (ev.key !== 'ArrowLeft' && ev.key !== 'ArrowRight') return;
      const next = ev.currentTarget === tabOrders ? tabMenu : tabOrders;
      selectTab(next === tabMenu ? 'menu' : 'orders');
      next.focus();
    };
    tabOrders.addEventListener('click', () => selectTab('orders'));
    tabMenu.addEventListener('click', () => selectTab('menu'));
    tabOrders.addEventListener('keydown', onTabKey);
    tabMenu.addEventListener('keydown', onTabKey);
    view.append(
      h('div', { class: 'tabs rest-tabs', role: 'tablist', 'aria-label': 'Restaurant sections' }, tabOrders, tabMenu),
      ordersPanel,
      menuPanel,
    );
    selectTab(sessionStorage.getItem('tl_rest_tab') || 'orders');
    ctx.poll(load, 3000);
  }

  /** "My menu" card: list with inline edit, hide/show and an add form. Loaded once and after each change. */
  function myMenuCard(onCount) {
    const base = '/api/restaurants/' + encodeURIComponent(auth.actorId) + '/menu/items';
    const listBox = h('div', {}, skeleton());
    let editing = null; // id of the item being edited
    let items = [];

    async function load() {
      const res = await api('GET', base);
      items = res.items || [];
      if (onCount) onCount(items.length);
      render();
    }

    async function patch(item, body, message) {
      try {
        await api('PATCH', base + '/' + encodeURIComponent(item.id), { body });
        if (message) toast(message);
        editing = null;
        await load();
      } catch {
        /* reported by api(); keep the editor open so the input can be fixed */
      }
    }

    function itemRow(item) {
      const hidden = item.available === false;
      if (editing === item.id) {
        const name = h('input', { value: item.name, maxLength: 80, 'aria-label': 'Name of ' + item.name });
        const price = h('input', { type: 'number', step: '0.01', min: 0, value: item.price, 'aria-label': 'Price of ' + item.name });
        return h(
          'div',
          { class: 'menu-item editing' },
          h('div', { class: 'menu-edit' }, name, price),
          h('div', { class: 'row' },
            h('button', { class: 'primary sm', type: 'button', onclick: () => patch(item, { name: name.value.trim(), price: Number(price.value) }, 'Item saved.') }, 'Save'),
            h('button', { class: 'sm', type: 'button', onclick: () => { editing = null; render(); } }, 'Cancel'),
          ),
        );
      }
      return h(
        'div',
        { class: 'menu-item' + (hidden ? ' is-hidden' : '') },
        h('div', { class: 'menu-thumb' }, icon('dish')),
        h('div', { class: 'menu-info' }, h('strong', {}, item.name), h('span', { class: 'price' }, money(item.price)), hidden ? h('span', { class: 'chip' }, 'Hidden from customers') : null),
        h('div', { class: 'row' },
          h('button', { class: 'sm', type: 'button', onclick: () => { editing = item.id; render(); } }, 'Edit'),
          h('button', { class: 'sm', type: 'button', 'aria-label': (hidden ? 'Show ' : 'Hide ') + item.name, onclick: () => patch(item, { available: hidden }, hidden ? 'Item is visible again.' : 'Item hidden.') }, hidden ? 'Show' : 'Hide'),
        ),
      );
    }

    function render() {
      fill(listBox, items.length ? h('div', { class: 'menu' }, items.map(itemRow)) : empty('dish', 'No menu items yet', 'Use "+ Add menu item" to add your first dish.'));
    }

    const newName = h('input', { id: 'new-item-name', maxLength: 80, required: true });
    const newPrice = h('input', { id: 'new-item-price', type: 'number', step: '0.01', min: 0, required: true });
    const addBtn = h('button', { class: 'primary', type: 'submit' }, 'Add item');
    const addForm = h(
      'form',
      {
        class: 'add-form',
        onsubmit: async (ev) => {
          ev.preventDefault();
          addBtn.disabled = true;
          try {
            await api('POST', base, { body: { name: newName.value.trim(), price: Number(newPrice.value) } });
            toast('Item added.');
            newName.value = '';
            newPrice.value = '';
            addDialog.close();
            await load();
          } catch {
            /* reported by api() */
          } finally {
            addBtn.disabled = false;
          }
        },
      },
      h('div', { class: 'field' }, h('label', { for: 'new-item-name' }, 'Item name'), newName),
      h('div', { class: 'field price-field' }, h('label', { for: 'new-item-price' }, 'Price'), newPrice),
      addBtn,
    );

    // Adding opens a modal from the card header, so the action is visible without scrolling past the list.
    const addDialog = h(
      'dialog',
      { class: 'modal', 'aria-labelledby': 'new-item-title' },
      h('div', { class: 'modal-head' },
        h('h2', { id: 'new-item-title' }, icon('dish'), 'Add menu item'),
        h('button', { class: 'sm', type: 'button', 'aria-label': 'Close', onclick: () => addDialog.close() }, icon('x'))),
      h('p', { class: 'muted' }, 'New items are visible to customers right away.'),
      addForm,
    );
    const openAdd = h('button', {
      class: 'primary sm', type: 'button', 'aria-haspopup': 'dialog',
      onclick: () => { addDialog.showModal(); newName.focus(); },
    }, '+ Add menu item');

    load().catch(() => {});
    return h('div', { class: 'card', style: 'margin-top:16px' },
      h('div', { class: 'card-head' }, h('h2', {}, icon('dish'), 'My menu'), openAdd),
      h('p', { class: 'muted' }, 'Hidden items are not shown to customers.'),
      listBox,
      addDialog);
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
    const offersBox = h('div', {}, skeleton());
    const ordersBox = h('div');
    const paintOffers = painter(offersBox);
    const paintMine = painter(ordersBox);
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
          h('div', { class: 'card' }, h('h2', {}, icon('scooter'), 'Rider'), h('div', { class: 'row' }, onlineBtn, h('span', { class: 'small muted' }, 'Position: ', posText)), h('div', { class: 'row', style: 'margin-top:8px' }, driveText, stopBtn), h('p', { class: 'muted small', style: 'margin-top:8px' }, 'Online means a location ping every 10 s (the server marks a silent rider offline after 60 s). Click the map to move the rider.')),
          h('div', { class: 'card' }, h('h3', {}, icon('bell'), 'Offers'), offersBox),
          h('div', { class: 'card' }, h('h3', {}, icon('bag'), 'My orders'), ordersBox),
        ),
        h('div', { class: 'card mapcard' }, mapEl),
      ),
    );

    map = makeMap(ctx, mapEl, [rs.lat, rs.lng]);
    if (map) {
      riderDot = dot(map, [rs.lat, rs.lng], '#cf2e22', 'You', 10, 'bike');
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
      onlineBtn.setAttribute('aria-pressed', String(on));
      clearInterval(pingTimer);
      pingTimer = null;
      if (!on && drive) stopDrive('Stopped: you went offline.'); // BUG-017: an offline rider must stop pinging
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
        if (rs.online) ping(true).catch(() => {}); // offline riders move on the map but send nothing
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
      paintOffers(offers, () => {
        countdowns = [];
        return offers.length
          ? offers.map((o) => {
              const left = h('strong');
              const accept = h('button', { class: 'primary', type: 'button', 'data-key': 'accept:' + o.offer_id, onclick: () => answer(o, 'accept') }, 'Accept');
              const decline = h('button', { type: 'button', 'data-key': 'decline:' + o.offer_id, onclick: () => answer(o, 'decline') }, 'Decline');
              countdowns.push({ left, accept, expires: Date.parse(o.expires_at) });
              return h('div', { class: 'card offer' }, h('strong', {}, 'Order ', short(o.order_id)), h('p', { class: 'muted' }, o.distance_m == null ? '?' : Math.round(o.distance_m), ' m to pickup. Expires in ', left, ' s'), h('div', { class: 'row', style: 'margin-top:8px' }, accept, decline));
            })
          : [empty('bell', 'No offers right now', 'Stay online and new delivery offers will pop up here.')];
      });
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
      paintMine(rs.orders, () =>
        rs.orders.length
          ? rs.orders.map((o) => {
              const p = o.pickup;
              const d = o.drop;
              return h(
                'div',
                { class: 'card flat' },
                h('div', {}, h('strong', {}, 'Order ', short(o.id)), ' ', badge(o.status || '')),
                h('div', { class: 'row', style: 'margin-top:8px' },
                  h('button', { type: 'button', 'data-key': 'topickup:' + o.id, onclick: () => driveTo(p, 'to pickup') }, 'Drive to pickup'),
                  h('button', { class: 'primary', type: 'button', disabled: o.status !== 'READY', 'data-key': 'picked:' + o.id, onclick: () => move(o, 'PICKED_UP') }, 'Picked up'),
                  h('button', { type: 'button', 'data-key': 'todrop:' + o.id, onclick: () => driveTo(d, 'to customer') }, 'Drive to customer'),
                  h('button', { class: 'primary', type: 'button', disabled: o.status !== 'PICKED_UP', 'data-key': 'delivered:' + o.id, onclick: () => move(o, 'DELIVERED') }, 'Delivered'),
                ),
              );
            })
          : [empty('bag', 'No active order', 'Accept an offer to get one.')],
      );
      if (!map) return;
      const wanted = new Set();
      for (const o of rs.orders) {
        wanted.add(o.id + 'p');
        wanted.add(o.id + 'd');
        if (!orderDots.has(o.id + 'p')) orderDots.set(o.id + 'p', dot(map, [o.pickup.lat, o.pickup.lng], '#b86e00', 'Pickup', 8, 'store'));
        if (!orderDots.has(o.id + 'd')) orderDots.set(o.id + 'd', dot(map, [o.drop.lat, o.drop.lng], '#0b5ea8', 'Drop-off', 8, 'home'));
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
    const statsBox = h('div', {}, skeleton());
    const surgeBox = h('div', {}, skeleton());
    const delaysBox = h('div', {}, skeleton());
    const ordersBox = h('div', {}, skeleton());
    const payId = h('input', { class: 'wide', placeholder: 'order id (UUID)', 'aria-label': 'Order id' });
    const paintOrders = painter(ordersBox);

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
        h(
          'div',
          { class: 'stat-grid' },
          Object.entries(s).map(([k, v]) =>
            h(
              'div',
              { class: 'stat' },
              h('div', { class: 'k' }, k),
              h('div', { class: 'v' }, invariant.has(k) ? h('span', { class: v === 0 ? 'good' : 'bad' }, v + (v === 0 ? ' (ok, must be 0)' : ' (VIOLATION, must be 0)')) : v == null ? 'n/a' : String(v)),
            ),
          ),
        ),
      );
    }

    async function loadSurge() {
      const s = await api('GET', '/api/admin/surge', { quiet: true });
      const cells = s.cells || [];
      fill(surgeBox,
        cells.length ? table(['Cell', 'Level', 'Ratio', 'Demand', 'Supply'], cells.map((c) => [c.cell, c.level, Number(c.ratio).toFixed(2), c.demand, c.supply])) : empty('chart', 'No surge cells right now', 'Demand and supply are balanced.'),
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
      const items = page.items || [];
      const orderCells = (o) => [
        h('code', { class: 'pick', title: 'click to copy into the payment box', onclick: () => (payId.value = o.id) }, o.id),
        badge(o.status),
        badge(o.payment_status || ''),
        money(o.total),
        h(
          'span',
          { class: 'row' },
          o.payment_status !== 'PAID' && o.status === 'PLACED' ? h('button', { class: 'primary sm', type: 'button', 'data-key': 'pay:' + o.id, onclick: () => pay(o.id).catch(() => {}) }, 'Mock pay') : null,
          o.status !== 'DELIVERED' && o.status !== 'CANCELLED' ? h('button', { class: 'danger sm', type: 'button', 'data-key': 'cancel:' + o.id, onclick: () => cancel(o.id).catch(() => {}) }, 'Cancel') : null,
        ),
      ];
      paintOrders(items, () => (items.length ? table(['Order id', 'Status', 'Payment', 'Total', 'Actions'], items.map(orderCells)) : empty('receipt', 'No orders', 'Orders will be listed here.')));
    }

    // -- delivery radius (static and loaded once, so the 3 s refresh never wipes what is typed)
    const radiusInput = h('input', { id: 'dr-km', type: 'number', min: 1, max: 100, step: 'any' });
    const radiusNow = h('span', { class: 'muted', 'aria-live': 'polite' }, 'Loading…');
    const radiusSave = h('button', { class: 'primary', type: 'button', onclick: () => saveRadius().catch(() => {}) }, 'Save');
    const showRadius = (km) => (radiusNow.textContent = 'Current: ' + km + ' km');

    async function loadRadius() {
      const s = await api('GET', '/api/admin/settings/delivery');
      showRadius(s.max_delivery_km);
      if (radiusInput.value === '') radiusInput.value = s.max_delivery_km;
    }

    async function saveRadius() {
      const km = optNum(radiusInput);
      if (km === undefined) return toast('Enter a delivery radius from 1 to 100 km.', true);
      radiusSave.disabled = true;
      try {
        const s = await api('PUT', '/api/admin/settings/delivery', { body: { max_delivery_km: km } });
        showRadius(s.max_delivery_km);
        toast('Delivery radius set to ' + s.max_delivery_km + ' km.');
      } finally {
        radiusSave.disabled = false;
      }
    }

    // -- rider search radius steps (static and loaded once, like the delivery radius)
    const stepsInput = h('input', { id: 'rs-km', type: 'text', autocomplete: 'off', placeholder: '2, 4, 6', 'aria-describedby': 'rs-help' });
    const stepsNow = h('span', { class: 'muted', 'aria-live': 'polite' }, 'Loading…');
    const stepsSave = h('button', { class: 'primary', type: 'button', onclick: () => saveSteps().catch(() => {}) }, 'Save');
    const showSteps = (steps) => (stepsNow.textContent = 'Current: ' + steps.join(', ') + ' km');

    async function loadSteps() {
      const s = await api('GET', '/api/admin/settings/dispatch');
      showSteps(s.radius_steps_km);
      if (stepsInput.value === '') stepsInput.value = s.radius_steps_km.join(', ');
    }

    async function saveSteps() {
      const parts = stepsInput.value.split(',').map((x) => x.trim());
      const steps = parts.map(Number);
      if (parts.some((x) => x === '') || !steps.every(Number.isFinite)) return toast('Enter radius steps in km separated by commas, for example 2, 4, 6.', true);
      stepsSave.disabled = true;
      try {
        const s = await api('PUT', '/api/admin/settings/dispatch', { body: { radius_steps_km: steps } });
        showSteps(s.radius_steps_km);
        stepsInput.value = s.radius_steps_km.join(', ');
        toast('Rider search radius set to ' + s.radius_steps_km.join(', ') + ' km.');
      } finally {
        stepsSave.disabled = false;
      }
    }

    // -- add restaurant form (static, so the 3 s refresh never wipes what is typed)
    const f = {
      name: h('input', { id: 'ar-name', maxLength: 100, required: true }),
      email: h('input', { id: 'ar-email', type: 'email', required: true, autocomplete: 'off' }),
      password: h('input', { id: 'ar-password', type: 'password', required: true, minLength: 8, maxLength: 72, autocomplete: 'new-password' }),
      lat: h('input', { id: 'ar-lat', type: 'number', step: 'any', min: -85.05, max: 85.05, required: true }),
      lng: h('input', { id: 'ar-lng', type: 'number', step: 'any', min: -180, max: 180, required: true }),
      prep: h('input', { id: 'ar-prep', type: 'number', min: 1, max: 120, placeholder: 'default' }),
    };
    const starterBox = h('div', { class: 'starter-list' });
    const resultBox = h('div', { 'aria-live': 'polite' });
    const addRestBtn = h('button', { class: 'primary', type: 'submit' }, 'Add restaurant');

    function addStarterRow() {
      const n = h('input', { placeholder: 'Item name', 'aria-label': 'Starter item name', maxLength: 100 });
      const p = h('input', { type: 'number', step: '0.01', min: 0, placeholder: 'Price', 'aria-label': 'Starter item price' });
      const row = h('div', { class: 'starter-row' }, n, p, h('button', { class: 'sm danger', type: 'button', 'aria-label': 'Remove this starter item', onclick: () => row.remove() }, icon('x')));
      row._read = () => ({ name: n.value.trim(), price: p.value });
      starterBox.append(row);
    }

    const restForm = h(
      'form',
      {
        onsubmit: async (ev) => {
          ev.preventDefault();
          const menu_items = [];
          for (const row of starterBox.children) {
            const it = row._read();
            if (!it.name && it.price === '') continue; // an untouched row is ignored
            if (!it.name || it.price === '') return toast('A starter item needs both a name and a price.', true);
            menu_items.push({ name: it.name, price: Number(it.price) });
          }
          const body = { email: f.email.value.trim(), password: f.password.value, name: f.name.value.trim(), lat: Number(f.lat.value), lng: Number(f.lng.value) };
          const prep = optNum(f.prep);
          if (prep !== undefined) body.default_prep_minutes = prep;
          if (menu_items.length) body.menu_items = menu_items;
          addRestBtn.disabled = true;
          try {
            const res = await api('POST', '/api/admin/restaurants', { body });
            toast('Restaurant "' + res.name + '" added.');
            fill(resultBox, h('p', { class: 'ok-note' }, icon('check'), 'Created ', h('strong', {}, res.name), ' (', res.email, '). Restaurant id: ', h('code', {}, res.id)));
            restForm.reset();
            starterBox.replaceChildren();
          } catch {
            /* reported by api(); the form keeps its values */
          } finally {
            addRestBtn.disabled = false;
          }
        },
      },
      h('div', { class: 'form-grid' },
        h('div', { class: 'field' }, h('label', { for: 'ar-name' }, 'Restaurant name'), f.name),
        h('div', { class: 'field' }, h('label', { for: 'ar-email' }, 'Login email'), f.email),
        h('div', { class: 'field' }, h('label', { for: 'ar-password' }, 'Password'), f.password),
        h('div', { class: 'field' }, h('label', { for: 'ar-prep' }, 'Prep minutes (optional)'), f.prep),
        h('div', { class: 'field' }, h('label', { for: 'ar-lat' }, 'Latitude'), f.lat),
        h('div', { class: 'field' }, h('label', { for: 'ar-lng' }, 'Longitude'), f.lng),
      ),
      h('h3', { style: 'margin-top:16px' }, 'Starter menu items (optional)'),
      starterBox,
      h('div', { class: 'row', style: 'margin-top:8px' }, h('button', { class: 'sm', type: 'button', onclick: addStarterRow }, '+ Add starter item'), addRestBtn),
      resultBox,
    );

    // The form lives in a modal dialog opened from the page header, so the main admin action is visible at once.
    const restDialog = h(
      'dialog',
      { class: 'modal', 'aria-labelledby': 'ar-title' },
      h('div', { class: 'modal-head' },
        h('h2', { id: 'ar-title' }, icon('store'), 'Add restaurant'),
        h('button', { class: 'sm', type: 'button', 'aria-label': 'Close', onclick: () => restDialog.close() }, icon('x'))),
      h('p', { class: 'muted' }, 'Creates the restaurant login and, optionally, its first menu items.'),
      restForm,
    );
    restDialog.addEventListener('close', () => resultBox.replaceChildren());
    const openAddRest = h('button', {
      class: 'primary', type: 'button', 'aria-haspopup': 'dialog',
      onclick: () => { restDialog.showModal(); f.name.focus(); },
    }, '+ Add restaurant');

    view.append(
      h('div', { class: 'page-head with-action' },
        h('div', {}, h('h1', {}, 'Operations'), h('p', {}, 'Dispatch health, surge, delays and payments. Refreshes every 3 s.')),
        openAddRest),
      restDialog,
      h('div', { class: 'card', style: 'margin-bottom:16px' },
        h('h2', {}, icon('home'), 'Delivery radius'),
        h('p', { class: 'muted' }, 'Customers see and can order from restaurants within this straight-line distance.'),
        h('div', { class: 'row' }, h('label', { for: 'dr-km' }, 'Radius (km)'), radiusInput, radiusSave, radiusNow)),
      h('div', { class: 'card', style: 'margin-bottom:16px' },
        h('h2', {}, icon('bike'), 'Rider search radius'),
        h('p', { class: 'muted', id: 'rs-help' }, 'Riders are searched within each distance in turn until one can be offered the order. 1 to 5 ascending values from 0.5 to 20 km.'),
        h('div', { class: 'row' }, h('label', { for: 'rs-km' }, 'Rider search radius (km)'), stepsInput, stepsSave, stepsNow)),
      h('div', { class: 'grid2' }, h('div', { class: 'card' }, h('h2', {}, icon('shield'), 'Dispatch stats'), statsBox), h('div', { class: 'card' }, h('h2', {}, icon('chart'), 'Surge cells'), surgeBox)),
      h('div', { class: 'card', style: 'margin-top:16px' }, h('h2', {}, icon('clock'), 'Delays'), delaysBox),
      h(
        'div',
        { class: 'card', style: 'margin-top:16px' },
        h('h2', {}, icon('receipt'), 'Payments and orders'),
        h('div', { class: 'row' }, payId, h('button', { class: 'primary', type: 'button', onclick: () => pay(payId.value.trim()).catch(() => {}) }, 'Mock pay'), h('button', { class: 'danger', type: 'button', onclick: () => cancel(payId.value.trim()).catch(() => {}) }, 'Cancel order')),
        ordersBox,
      ),
    );
    loadSteps().catch(() => {
      stepsNow.textContent = 'Could not load the current steps.';
    });
    loadRadius().catch(() => {
      radiusNow.textContent = 'Could not load the current radius.';
    });
    ctx.poll(async () => {
      await Promise.allSettled([loadStats(), loadSurge(), loadDelays(), loadOrders()]);
    }, 3000);
  }

  route();
})();
