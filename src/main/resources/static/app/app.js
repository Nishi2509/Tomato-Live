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
  const PHONE_PATTERN = '\\+?[0-9]{7,15}';
  const PHONE_HINT = '7 to 15 digits, with an optional +.';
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
    pin: 'M12 21s-7-6.2-7-11.5a7 7 0 0114 0C19 14.8 12 21 12 21zM12 12a2.5 2.5 0 100-5 2.5 2.5 0 000 5z',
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

  /** Error line inside a dialog: a toast would sit under the modal backdrop. say() with no text clears it. */
  function errorLine() {
    const el = h('p', { class: 'form-error', role: 'alert' });
    el.say = (text) => (el.textContent = text || '');
    return el;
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

  /** WAI-ARIA tab keys: arrows, Home and End move to a tab, select it and focus it. */
  function tabKeys(tabs, select) {
    tabs.forEach((tab, i) =>
      tab.addEventListener('keydown', (ev) => {
        const to = { ArrowLeft: i - 1, ArrowRight: i + 1, Home: 0, End: tabs.length - 1 }[ev.key];
        if (to === undefined) return;
        ev.preventDefault();
        const next = (to + tabs.length) % tabs.length;
        select(next);
        tabs[next].focus();
      }),
    );
  }

  // ---- restaurant and rider approval (CR-003) --------------------------------------------------
  const APPROVAL_POLL_MS = 15000;

  /**
   * Banner for an account that is not approved, kept current by reading /api/auth/me. The last answer
   * is kept with the login, so a re-render gates the screen at once. An older server sends no
   * approval_status, which counts as approved. onStatus runs on the first and on every changed status.
   */
  function approvalWatch(ctx, pendingHint, onStatus) {
    const banner = h('div', { class: 'approval', id: 'approval-banner', role: 'status' });
    const paint = painter(banner);
    let status = null;

    function show(next, reason) {
      banner.className = 'approval' + (next === 'REJECTED' ? ' rejected' : '');
      banner.hidden = next !== 'PENDING' && next !== 'REJECTED';
      paint([next, reason], () => {
        if (next === 'PENDING') return [icon('clock'), h('div', {}, h('strong', {}, 'Waiting for admin approval.'), ' ' + pendingHint)];
        if (next === 'REJECTED') return [icon('alert'), h('div', {}, h('strong', {}, 'Your account was rejected.'), ' Reason: ' + (reason || 'not given'))];
        return null;
      });
      if (next === status) return;
      if (status && next === 'APPROVED') toast('Your account is approved.');
      status = next;
      onStatus(next);
    }

    return {
      banner,
      blocked: () => status === 'PENDING' || status === 'REJECTED',
      /** Shows the cached status at once; the promise resolves after the first /me answer or failure. */
      start() {
        show(auth.approval || 'APPROVED', auth.rejection);
        return new Promise((answered) => {
          ctx.poll(async () => {
            try {
              const me = await api('GET', '/api/auth/me', { quiet: true });
              if (!ctx.alive || !auth) return;
              auth.approval = me.approval_status || 'APPROVED';
              auth.rejection = me.rejection_reason || null;
              sessionStorage.setItem('tl_auth', JSON.stringify(auth));
              show(auth.approval, auth.rejection);
            } finally {
              answered();
            }
          }, APPROVAL_POLL_MS);
        });
      },
    };
  }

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

  /**
   * Helpers for a pair of latitude and longitude inputs: "Use my current location" fills them from the
   * browser, and "Pick on map" opens a small map where a click or a pin drag fills them. Typing in the
   * inputs moves the pin. The map is built on first open, so a hidden form never sizes a map it cannot see.
   */
  function locationPicker(ctx, latIn, lngIn, prefix) {
    const status = h('small', { class: 'muted', 'aria-live': 'polite' });
    const mapEl = h('div', { class: 'map map-pick', id: prefix + '-map', hidden: true });
    let map = null;
    let pin = null;
    const current = () => {
      const lat = Number(latIn.value);
      const lng = Number(lngIn.value);
      return latIn.value !== '' && lngIn.value !== '' && Math.abs(lat) <= 85 && Math.abs(lng) <= 180 ? [lat, lng] : null;
    };
    const showPin = (pos, pan) => {
      if (!map || !pos) return;
      if (!pin) {
        pin = dot(map, pos, '#cf2e22', 'Selected location', 8, 'home');
        pin.dragging.enable();
        pin.on('dragend', () => {
          const p = pin.getLatLng();
          set(p.lat, p.lng, false);
        });
      } else pin.setLatLng(pos);
      if (pan) map.panTo(pos);
    };
    const set = (lat, lng, pan) => {
      latIn.value = lat.toFixed(6);
      lngIn.value = lng.toFixed(6);
      status.textContent = 'Selected: ' + latIn.value + ', ' + lngIn.value;
      showPin([lat, lng], pan);
    };
    for (const input of [latIn, lngIn]) {
      input.addEventListener('change', () => {
        const pos = current();
        if (pos) status.textContent = 'Selected: ' + latIn.value + ', ' + lngIn.value;
        showPin(pos, true);
      });
    }

    const mapBtn = h('button', { type: 'button', class: 'sm', id: prefix + '-pick', 'aria-expanded': 'false' }, icon('pin'), 'Pick on map');
    mapBtn.addEventListener('click', () => {
      const open = mapEl.hidden;
      mapEl.hidden = !open;
      mapBtn.setAttribute('aria-expanded', String(open));
      if (!open) return;
      if (!map) {
        map = makeMap(ctx, mapEl, current() || [START_POS.lat, START_POS.lng]);
        if (!map) return;
        map.on('click', (e) => set(e.latlng.lat, e.latlng.lng, false));
      }
      map.invalidateSize();
      showPin(current(), true);
      status.textContent = 'Click the map or drag the pin to set the location.';
    });

    const gpsBtn = h('button', { type: 'button', class: 'sm', id: prefix + '-locate' }, icon('pin'), 'Use my current location');
    if (!navigator.geolocation) gpsBtn.hidden = true;
    gpsBtn.addEventListener('click', () => {
      gpsBtn.disabled = true;
      status.textContent = 'Getting your location...';
      navigator.geolocation.getCurrentPosition(
        (p) => {
          gpsBtn.disabled = false;
          if (!ctx.alive) return;
          set(p.coords.latitude, p.coords.longitude, true);
          status.textContent += ' (accuracy about ' + Math.round(p.coords.accuracy) + ' m)';
        },
        (e) => {
          gpsBtn.disabled = false;
          if (!ctx.alive) return;
          status.textContent = e.code === 1
            ? 'Location permission was denied. Use "Pick on map" or type the numbers.'
            : 'Could not get your location. Use "Pick on map" or type the numbers.';
        },
        { enableHighAccuracy: true, timeout: 15000, maximumAge: 30000 },
      );
    });
    return h('div', { class: 'stack loc-pick' }, h('div', { class: 'row' }, gpsBtn, mapBtn), status, mapEl);
  }

  // ---- profile: your own, and the admin editing an account ------------------------------------
  let closeDialog = null;

  /**
   * A modal outside the view, so background refreshes never touch what is typed. build(ctx, close) gets its own
   * context for the location picker; the dialog is discarded when closed or when the route changes.
   */
  function showDialog(id, iconName, title, build) {
    if (closeDialog) closeDialog();
    const ctx = makeCtx();
    const dialog = h('dialog', { class: 'modal', id, 'aria-labelledby': id + '-title' });
    // Also run directly: the close event is queued, and the view may be gone by the time it fires.
    const discard = () => {
      if (!ctx.alive) return;
      ctx.stop();
      dialog.remove();
      closeDialog = null;
    };
    const close = () => {
      dialog.close();
      discard();
    };
    dialog.addEventListener('close', discard);
    add(dialog, [
      h('div', { class: 'modal-head' },
        h('h2', { id: id + '-title' }, icon(iconName), title),
        h('button', { class: 'sm', type: 'button', 'aria-label': 'Close', onclick: close }, icon('x'))),
      build(ctx, close),
    ]);
    document.body.append(dialog);
    closeDialog = close;
    dialog.showModal();
  }

  const labelled = (label, input, hint) =>
    h('div', { class: 'field' }, h('label', { for: input.id }, label), input, hint ? h('small', { class: 'muted' }, hint) : null);

  /** A form whose submit shows errors inside the dialog; send() returns false if there was nothing to send. */
  function dialogForm(buttonText, send, ...content) {
    const error = errorLine();
    const button = h('button', { class: 'primary', type: 'submit' }, buttonText);
    return h('form', {
      class: 'stack',
      onsubmit: async (ev) => {
        ev.preventDefault();
        error.say();
        button.disabled = true;
        try {
          if ((await send()) === false) error.say('Nothing has changed.');
        } catch (e) {
          error.say(e.message); // the form keeps its values
        } finally {
          button.disabled = false;
        }
      },
    }, content, h('div', { class: 'row' }, button), error);
  }

  /**
   * Inputs for the editable fields of user's role (the field names of the profile and admin list answers).
   * changes() gives only what differs, so an untouched value is never written back.
   */
  function profileEditor(ctx, user, prefix) {
    const name = h('input', { id: prefix + '-name', value: user.name || '', maxLength: 100, required: true, autocomplete: 'off' });
    const nodes = [labelled(user.role === 'RESTAURANT' ? 'Restaurant name' : 'Name', name)];
    let phone = null;
    if (user.role === 'RIDER') {
      phone = h('input', { id: prefix + '-phone', type: 'tel', value: user.phone || '', pattern: PHONE_PATTERN, title: PHONE_HINT, autocomplete: 'off' });
      nodes.push(labelled('Phone (optional)', phone, PHONE_HINT));
    }
    const keys = { CUSTOMER: ['home_lat', 'home_lng'], RESTAURANT: ['lat', 'lng'] }[user.role];
    let lat = null;
    let lng = null;
    if (keys) {
      const restaurant = user.role === 'RESTAURANT';
      const limit = restaurant ? 85.05 : 90;
      const text = (v) => (v == null ? '' : String(v));
      lat = h('input', { id: prefix + '-lat', type: 'number', step: 'any', min: -limit, max: limit, value: text(user[keys[0]]), required: restaurant });
      lng = h('input', { id: prefix + '-lng', type: 'number', step: 'any', min: -180, max: 180, value: text(user[keys[1]]), required: restaurant });
      nodes.push(
        h('div', { class: 'row2' },
          labelled(restaurant ? 'Restaurant latitude' : 'Delivery latitude', lat),
          labelled(restaurant ? 'Restaurant longitude' : 'Delivery longitude', lng)),
        locationPicker(ctx, lat, lng, prefix + '-loc'),
        h('small', { class: 'muted' }, 'A new location applies to new orders only.'),
      );
    }
    function changes() {
      const body = {};
      if (name.value.trim() !== (user.name || '')) body.name = name.value.trim();
      if (phone && phone.value.trim() !== (user.phone || '')) body.phone = phone.value.trim();
      if (lat) {
        const now = [optNum(lat), optNum(lng)];
        if (now[0] !== (user[keys[0]] ?? undefined) || now[1] !== (user[keys[1]] ?? undefined)) {
          if (now[0] === undefined || now[1] === undefined) throw new Error('Give both latitude and longitude.');
          body[keys[0]] = now[0];
          body[keys[1]] = now[1];
        }
      }
      return body;
    }
    return { nodes, changes };
  }

  async function openProfile(button) {
    const view0 = current;
    button.disabled = true;
    let me;
    try {
      me = await api('GET', '/api/me/profile');
    } finally {
      button.disabled = false;
    }
    if (current !== view0 || !auth) return; // the user moved on while it loaded
    showDialog('profile-dialog', 'user', 'Your profile', (ctx, close) => {
      const editor = profileEditor(ctx, me, 'profile');
      const oldPass = h('input', { id: 'profile-current-password', type: 'password', required: true, maxLength: 72, autocomplete: 'current-password' });
      const newPass = h('input', { id: 'profile-new-password', type: 'password', required: true, minLength: 8, maxLength: 72, autocomplete: 'new-password' });
      return [
        h('p', { class: 'muted profile-id' }, (me.email || '') + ' (' + me.role.toLowerCase() + ')'),
        dialogForm('Save profile', async () => {
          const body = editor.changes();
          if (!Object.keys(body).length) return false;
          await api('PATCH', '/api/me/profile', { body, quiet: true });
          close();
          toast('Profile saved.');
          // a new home location changes which restaurants are in range and their distances
          window.dispatchEvent(new CustomEvent('tl:profile-saved'));
        }, editor.nodes),
        h('h3', {}, 'Change password'),
        dialogForm('Change password', async () => {
          await api('POST', '/api/me/password', { body: { current_password: oldPass.value, new_password: newPass.value }, quiet: true });
          close();
          toast('Password changed.');
        },
        labelled('Current password', oldPass),
        labelled('New password', newPass, '8 to 72 characters, with a letter and a digit.')),
      ];
    });
  }

  /** The admin's edit dialog for one row of an account list; done(id) reloads the list. */
  function editUser(user, done) {
    showDialog('edit-user-dialog', 'user', 'Edit account', (ctx, close) => {
      const editor = profileEditor(ctx, user, 'edit');
      return [
        h('p', { class: 'muted profile-id' }, (user.email || 'no email') + ' (' + user.role.toLowerCase() + ')'),
        dialogForm('Save changes', async () => {
          const body = editor.changes();
          if (!Object.keys(body).length) return false;
          await api('PATCH', '/api/admin/users/' + encodeURIComponent(user.id), { body, quiet: true });
          close();
          toast('Account saved.');
          done(user.id);
        }, editor.nodes),
      ];
    });
  }

  // ---- router ----------------------------------------------------------------------------------
  function route() {
    if (current) current.stop();
    if (closeDialog) closeDialog();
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
    document.getElementById('profile-open').hidden = !auth;
  }

  document.getElementById('logout').addEventListener('click', () => logout(false));
  document.getElementById('profile-open').addEventListener('click', (ev) => openProfile(ev.currentTarget).catch(() => {}));
  window.addEventListener('hashchange', route);

  // ---- login -----------------------------------------------------------------------------------
  function loginView(ctx) {
    const email = h('input', { type: 'email', placeholder: 'you@example.com', id: 'login-email', autocomplete: 'username' });
    const password = h('input', { type: 'password', placeholder: 'password', id: 'login-password', autocomplete: 'current-password' });

    function signIn(res, e, approval) {
      auth = { token: res.access_token, role: res.role, actorId: res.actor_id, email: e, approval };
      sessionStorage.setItem('tl_auth', JSON.stringify(auth));
      location.hash = '#/' + auth.role.toLowerCase();
      route();
    }

    async function login(e, p) {
      signIn(await api('POST', '/api/auth/login', { body: { email: e, password: p } }), e);
    }

    // -- sign-up (customer, restaurant owner, rider): same token handling as login
    const rName = h('input', { id: 'reg-name', autocomplete: 'name', maxLength: 100, required: true });
    const rEmail = h('input', { id: 'reg-email', type: 'email', autocomplete: 'email', placeholder: 'you@example.com', maxLength: 254, required: true });
    const rPass = h('input', { id: 'reg-password', type: 'password', autocomplete: 'new-password', minLength: 8, maxLength: 72, required: true });
    // A delivery location is needed to order (the UI sends no drop-off), so it is required here and
    // prefilled with a point near the demo restaurants (BUG-012).
    const rLat = h('input', { id: 'reg-lat', type: 'number', step: 'any', min: -90, max: 90, value: '12.9616', required: true });
    const rLng = h('input', { id: 'reg-lng', type: 'number', step: 'any', min: -180, max: 180, value: '77.6000', required: true });
    // Restaurant and rider fields. A hidden fieldset is also disabled, so its rules do not block submit.
    const oLat = h('input', { id: 'reg-rest-lat', type: 'number', step: 'any', min: -85.05, max: 85.05, value: '12.9716', required: true });
    const oLng = h('input', { id: 'reg-rest-lng', type: 'number', step: 'any', min: -180, max: 180, value: '77.5946', required: true });
    const oPrep = h('input', { id: 'reg-rest-prep', type: 'number', min: 1, max: 120, step: 1, placeholder: 'default' });
    const dPhone = h('input', { id: 'reg-phone', type: 'tel', autocomplete: 'tel', pattern: PHONE_PATTERN, title: PHONE_HINT });
    const field = (label, input, hint) =>
      h('div', { class: 'field' }, h('label', { for: input.id }, label), input, hint ? h('small', { class: 'muted' }, hint) : null);
    const roleFields = {
      customer: h('fieldset', { class: 'plain stack' },
        h('div', { class: 'row2' }, field('Delivery latitude', rLat), field('Delivery longitude', rLng)),
        locationPicker(ctx, rLat, rLng, 'reg-loc'),
        h('small', { class: 'muted' }, 'Orders are delivered here. The default is near the demo restaurants.'),
      ),
      restaurant: h('fieldset', { class: 'plain stack' },
        h('div', { class: 'row2' }, field('Restaurant latitude', oLat), field('Restaurant longitude', oLng)),
        locationPicker(ctx, oLat, oLng, 'reg-rest-loc'),
        field('Prep minutes (optional)', oPrep, '1 to 120.'),
        h('small', { class: 'muted' }, 'Customers see your restaurant after an admin approves it.'),
      ),
      rider: h('fieldset', { class: 'plain stack' },
        field('Phone (optional)', dPhone, PHONE_HINT),
        h('small', { class: 'muted' }, 'You can take deliveries after an admin approves your account.'),
      ),
    };
    const nameLabel = h('label', { for: 'reg-name' });
    const regBtn = h('button', { class: 'primary block', type: 'submit' }, 'Create account');
    let signupRole = 'customer';
    function pickRole(role) {
      signupRole = role;
      for (const [k, set] of Object.entries(roleFields)) set.hidden = set.disabled = k !== role;
      nameLabel.textContent = role === 'restaurant' ? 'Restaurant name' : 'Name';
      rName.autocomplete = role === 'restaurant' ? 'organization' : 'name';
    }
    const roleChoice = h('fieldset', { class: 'plain' },
      h('legend', {}, 'I am a'),
      h('div', { class: 'segmented' },
        [['customer', 'Customer'], ['restaurant', 'Restaurant owner'], ['rider', 'Rider']].map(([value, label]) =>
          h('label', {}, h('input', { type: 'radio', name: 'reg-role', value, checked: value === 'customer', onchange: () => pickRole(value) }), h('span', {}, label)),
        ),
      ),
    );
    pickRole('customer');

    /** Returns [path, body] for the chosen role, or null after telling the user what is missing. */
    function signupRequest() {
      const body = { email: rEmail.value.trim(), password: rPass.value, name: rName.value.trim() };
      if (!body.name) return toast('Give a name.', true), null;
      if (signupRole === 'rider') {
        if (dPhone.value.trim()) body.phone = dPhone.value.trim();
        return ['/api/auth/register/rider', body];
      }
      const restaurant = signupRole === 'restaurant';
      const lat = optNum(restaurant ? oLat : rLat);
      const lng = optNum(restaurant ? oLng : rLng);
      if (lat === undefined || lng === undefined) return toast('Give your latitude and longitude.', true), null;
      if (!restaurant) return ['/api/auth/register', { ...body, home_lat: lat, home_lng: lng }];
      const prep = optNum(oPrep);
      return ['/api/auth/register/restaurant', { ...body, lat, lng, ...(prep === undefined ? {} : { default_prep_minutes: prep }) }];
    }

    const regForm = h(
      'form',
      {
        id: 'register-panel',
        role: 'tabpanel',
        'aria-labelledby': 'tab-register',
        hidden: true,
        onsubmit: async (ev) => {
          ev.preventDefault();
          const request = signupRequest();
          if (!request) return;
          const [path, body] = request;
          const approval = signupRole === 'customer' ? undefined : 'PENDING'; // the account starts pending
          regBtn.disabled = true;
          try {
            signIn(await api('POST', path, { body }), body.email, approval);
          } catch {
            /* reported by api() */
          } finally {
            regBtn.disabled = false;
          }
        },
      },
      h('div', { class: 'stack' },
        roleChoice,
        h('div', { class: 'field' }, nameLabel, rName),
        field('Email', rEmail),
        field('Password', rPass, '8 to 72 characters, with a letter and a digit.'),
        Object.values(roleFields),
        regBtn,
      ),
    );

    const tabLogin = h('button', { type: 'button', role: 'tab', id: 'tab-login', 'aria-selected': 'true', 'aria-controls': 'login-panel' }, 'Log in');
    const tabReg = h('button', { type: 'button', role: 'tab', id: 'tab-register', 'aria-selected': 'false', 'aria-controls': 'register-panel', tabIndex: -1 }, 'Create an account');
    function showTab(register) {
      tabLogin.setAttribute('aria-selected', String(!register));
      tabReg.setAttribute('aria-selected', String(register));
      tabLogin.tabIndex = register ? -1 : 0;
      tabReg.tabIndex = register ? 0 : -1;
      loginForm.hidden = register;
      regForm.hidden = !register;
    }
    tabLogin.addEventListener('click', () => showTab(false));
    tabReg.addEventListener('click', () => showTab(true));
    tabKeys([tabLogin, tabReg], (i) => showTab(i === 1));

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
    const onProfileSaved = () => loadRestaurants().catch(() => {});
    window.addEventListener('tl:profile-saved', onProfileSaved);
    ctx.onLeave(() => window.removeEventListener('tl:profile-saved', onProfileSaved));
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
      const blocked = approval.blocked();
      const active = items.filter((o) => o.status !== 'DELIVERED' && o.status !== 'CANCELLED').length;
      tabOrders.textContent = 'Orders' + (active ? ' (' + active + ' active)' : '');
      paint([blocked, items], () => {
        if (items.length) return h('div', { class: 'order-list' }, items.map(orderRow));
        return blocked
          ? empty('clock', 'No orders yet', 'Orders can arrive only after an admin approves your restaurant.')
          : empty('inbox', 'No orders yet', 'New orders appear here as customers place and pay them.');
      });
    }

    const approval = approvalWatch(ctx, 'You can manage your menu meanwhile. Customers cannot see your restaurant yet.', () => load().catch(() => {}));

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
      approval.banner,
      h('div', { class: 'tabs rest-tabs', role: 'tablist', 'aria-label': 'Restaurant sections' }, tabOrders, tabMenu),
      ordersPanel,
      menuPanel,
    );
    selectTab(sessionStorage.getItem('tl_rest_tab') || 'orders');
    approval.start();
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
    const addError = errorLine();
    const addForm = h(
      'form',
      {
        class: 'add-form',
        onsubmit: async (ev) => {
          ev.preventDefault();
          addBtn.disabled = true;
          addError.say();
          try {
            await api('POST', base, { body: { name: newName.value.trim(), price: Number(newPrice.value) }, quiet: true });
            toast('Item added.');
            newName.value = '';
            newPrice.value = '';
            addDialog.close();
            await load();
          } catch (e) {
            addError.say(e.message);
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
      addError,
    );
    addDialog.addEventListener('close', () => addError.say());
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
    const locateBtn = h('button', { type: 'button', class: 'sm', id: 'rider-locate' }, icon('pin'), 'Use my location');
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

    const approval = approvalWatch(ctx, 'You cannot go online until then. This page updates on its own, so check back later.', () => applyGate());

    /** Not approved blocks going online. Orders already assigned keep their tracking until they are done. */
    function applyGate() {
      const blocked = approval.blocked();
      if (blocked && rs.online && !rs.orders.length) setOnline(false);
      onlineBtn.disabled = blocked;
      if (blocked) onlineBtn.setAttribute('aria-describedby', 'approval-banner');
      else onlineBtn.removeAttribute('aria-describedby');
    }

    view.append(
      approval.banner,
      h(
        'div',
        { class: 'grid2' },
        h(
          'div',
          {},
          h('div', { class: 'card' }, h('h2', {}, icon('scooter'), 'Rider'), h('div', { class: 'row' }, onlineBtn, h('span', { class: 'small muted' }, 'Position: ', posText)), h('div', { class: 'row', style: 'margin-top:8px' }, locateBtn, driveText, stopBtn), h('p', { class: 'muted small', style: 'margin-top:8px' }, 'Online means a location ping every 10 s (the server marks a silent rider offline after 60 s). Click the map to move the rider, or use your device location (a phone is accurate; a laptop can be off by a few km).')),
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
        if (!approval.blocked() || rs.orders.length) ping().catch(() => {});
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

    // Optional: move the rider to the device's real position. The demo start point stays the default so the
    // seeded demo data keeps working; nothing is asked until the rider presses the button.
    if (!navigator.geolocation) locateBtn.hidden = true;
    locateBtn.addEventListener('click', () => {
      if (drive) return toast('Stop driving first.', true);
      locateBtn.disabled = true;
      navigator.geolocation.getCurrentPosition(
        (p) => {
          locateBtn.disabled = false;
          if (!ctx.alive) return;
          setPos(p.coords.latitude, p.coords.longitude);
          if (map) map.setView([rs.lat, rs.lng], Math.max(map.getZoom(), 14));
          if (rs.online) ping().catch(() => {});
          toast('Moved to your location (accuracy about ' + Math.round(p.coords.accuracy) + ' m).');
        },
        (e) => {
          locateBtn.disabled = false;
          if (!ctx.alive) return;
          toast(e.code === 1 ? 'Location permission was denied. Click the map to move the rider instead.'
            : 'Could not get your location. Click the map to move the rider instead.', true);
        },
        { enableHighAccuracy: true, timeout: 15000, maximumAge: 30000 },
      );
    });

    function showOnline(on) {
      onlineBtn.textContent = on ? 'Online (click to go offline)' : 'Go online';
      onlineBtn.className = on ? 'primary' : '';
      onlineBtn.setAttribute('aria-pressed', String(on));
    }

    function setOnline(on) {
      rs.online = on;
      save();
      showOnline(on);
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
    showOnline(rs.online);
    // A saved "online" resumes pinging only once the approval state is known.
    approval.start().then(() => {
      if (!ctx.alive) return;
      applyGate();
      if (rs.online) setOnline(true);
    });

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
      if (approval.blocked()) {
        countdowns = [];
        paintOffers('blocked', () => empty('bell', 'No offers yet', 'Offers arrive after an admin approves your account.'));
        return;
      }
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
                // Steps in order. Each button works only at its step: the drive buttons only move the dot on the
                // map (demo GPS, no status change); Picked up and Delivered change the status, and the server
                // also refuses any skip or backward move.
                h('div', { class: 'row', style: 'margin-top:8px' },
                  h('button', { type: 'button', disabled: o.status !== 'READY', 'data-key': 'topickup:' + o.id, onclick: () => driveTo(p, 'to pickup') }, 'Drive to pickup'),
                  h('button', { class: 'primary', type: 'button', disabled: o.status !== 'READY', 'data-key': 'picked:' + o.id, onclick: () => move(o, 'PICKED_UP') }, 'Picked up'),
                  h('button', { type: 'button', disabled: o.status !== 'PICKED_UP', 'data-key': 'todrop:' + o.id, onclick: () => driveTo(d, 'to customer') }, 'Drive to customer'),
                  h('button', { class: 'primary', type: 'button', disabled: o.status !== 'PICKED_UP', 'data-key': 'delivered:' + o.id, onclick: () => move(o, 'DELIVERED') }, 'Delivered'),
                ),
                h('small', { class: 'muted' }, o.status === 'READY'
                  ? 'Next: drive to the restaurant, then press Picked up. Drive buttons only move your dot on the map (demo GPS).'
                  : o.status === 'PICKED_UP'
                    ? 'Next: drive to the customer, then press Delivered. Drive buttons only move your dot on the map (demo GPS).'
                    : ''),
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
      if (!ctx.alive) return;
      renderOrders();
      applyGate(); // a suspended rider goes offline after the last assigned order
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
    const restError = errorLine();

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
          restError.say();
          const menu_items = [];
          for (const row of starterBox.children) {
            const it = row._read();
            if (!it.name && it.price === '') continue; // an untouched row is ignored
            if (!it.name || it.price === '') return restError.say('A starter item needs both a name and a price.');
            menu_items.push({ name: it.name, price: Number(it.price) });
          }
          const body = { email: f.email.value.trim(), password: f.password.value, name: f.name.value.trim(), lat: Number(f.lat.value), lng: Number(f.lng.value) };
          const prep = optNum(f.prep);
          if (prep !== undefined) body.default_prep_minutes = prep;
          if (menu_items.length) body.menu_items = menu_items;
          addRestBtn.disabled = true;
          try {
            const res = await api('POST', '/api/admin/restaurants', { body, quiet: true });
            toast('Restaurant "' + res.name + '" added.');
            fill(resultBox, h('p', { class: 'ok-note' }, icon('check'), 'Created ', h('strong', {}, res.name), ' (', res.email, '). Restaurant id: ', h('code', {}, res.id)));
            restForm.reset();
            starterBox.replaceChildren();
            refreshList('restaurants');
          } catch (e) {
            restError.say(e.message); // the form keeps its values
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
      locationPicker(ctx, f.lat, f.lng, 'ar-loc'),
      h('h3', { style: 'margin-top:16px' }, 'Starter menu items (optional)'),
      starterBox,
      h('div', { class: 'row', style: 'margin-top:8px' }, h('button', { class: 'sm', type: 'button', onclick: addStarterRow }, '+ Add starter item'), addRestBtn),
      restError,
      resultBox,
    );

    // The form lives in a modal dialog opened from the Restaurants tab, next to the list it adds to.
    const restDialog = h(
      'dialog',
      { class: 'modal', 'aria-labelledby': 'ar-title' },
      h('div', { class: 'modal-head' },
        h('h2', { id: 'ar-title' }, icon('store'), 'Add restaurant'),
        h('button', { class: 'sm', type: 'button', 'aria-label': 'Close', onclick: () => restDialog.close() }, icon('x'))),
      h('p', { class: 'muted' }, 'Creates the restaurant login and, optionally, its first menu items.'),
      restForm,
    );
    restDialog.addEventListener('close', () => {
      resultBox.replaceChildren();
      restError.say();
    });
    const addRestButton = () =>
      h('button', {
        class: 'primary', type: 'button', 'aria-haspopup': 'dialog',
        onclick: () => { restDialog.showModal(); f.name.focus(); },
      }, '+ Add restaurant');

    // -- add rider (the account is approved at creation)
    const d = {
      name: h('input', { id: 'ad-name', maxLength: 100, required: true, autocomplete: 'off' }),
      email: h('input', { id: 'ad-email', type: 'email', maxLength: 254, required: true, autocomplete: 'off' }),
      password: h('input', { id: 'ad-password', type: 'password', required: true, minLength: 8, maxLength: 72, autocomplete: 'new-password' }),
      phone: h('input', { id: 'ad-phone', type: 'tel', pattern: PHONE_PATTERN, title: PHONE_HINT, autocomplete: 'off' }),
    };
    const riderResult = h('div', { 'aria-live': 'polite' });
    const addRiderBtn = h('button', { class: 'primary', type: 'submit' }, 'Add rider');
    const riderError = errorLine();
    const riderForm = h(
      'form',
      {
        onsubmit: async (ev) => {
          ev.preventDefault();
          const body = { email: d.email.value.trim(), password: d.password.value, name: d.name.value.trim() };
          if (d.phone.value.trim()) body.phone = d.phone.value.trim();
          addRiderBtn.disabled = true;
          riderError.say();
          try {
            const res = await api('POST', '/api/admin/riders', { body, quiet: true });
            toast('Rider "' + res.name + '" added.');
            fill(riderResult, h('p', { class: 'ok-note' }, icon('check'), 'Created ', h('strong', {}, res.name), ' (', res.email, ').'));
            riderForm.reset();
            refreshList('riders');
          } catch (e) {
            riderError.say(e.message); // the form keeps its values
          } finally {
            addRiderBtn.disabled = false;
          }
        },
      },
      h('div', { class: 'form-grid' },
        h('div', { class: 'field' }, h('label', { for: 'ad-name' }, 'Rider name'), d.name),
        h('div', { class: 'field' }, h('label', { for: 'ad-email' }, 'Login email'), d.email),
        h('div', { class: 'field' }, h('label', { for: 'ad-password' }, 'Password'), d.password, h('small', { class: 'muted' }, '8 to 72 characters, with a letter and a digit.')),
        h('div', { class: 'field' }, h('label', { for: 'ad-phone' }, 'Phone (optional)'), d.phone, h('small', { class: 'muted' }, PHONE_HINT)),
      ),
      h('div', { class: 'row', style: 'margin-top:16px' }, addRiderBtn),
      riderError,
      riderResult,
    );
    const riderDialog = h(
      'dialog',
      { class: 'modal', 'aria-labelledby': 'ad-title' },
      h('div', { class: 'modal-head' },
        h('h2', { id: 'ad-title' }, icon('bike'), 'Add rider'),
        h('button', { class: 'sm', type: 'button', 'aria-label': 'Close', onclick: () => riderDialog.close() }, icon('x'))),
      h('p', { class: 'muted' }, 'Creates an approved rider login.'),
      riderForm,
    );
    riderDialog.addEventListener('close', () => {
      riderResult.replaceChildren();
      riderError.say();
    });
    const addRiderButton = h('button', {
      class: 'primary', type: 'button', 'aria-haspopup': 'dialog',
      onclick: () => { riderDialog.showModal(); d.name.focus(); },
    }, '+ Add rider');

    // -- reject with a reason: one dialog for every list
    let rejecting = null; // { item, done }
    const reason = h('textarea', { id: 'rj-reason', maxLength: 200, rows: 3, required: true });
    const rejectWho = h('p', { class: 'muted' });
    const rejectBtn = h('button', { class: 'danger', type: 'submit' }, 'Reject account');
    const rejectError = errorLine();
    const rejectForm = h(
      'form',
      {
        onsubmit: async (ev) => {
          ev.preventDefault();
          const text = reason.value.trim();
          rejectError.say();
          if (!text) return rejectError.say('Give a reason for the rejection.');
          const { item, done } = rejecting;
          rejectBtn.disabled = true;
          try {
            await api('POST', '/api/admin/approvals/' + encodeURIComponent(item.id) + '/reject', { body: { reason: text }, quiet: true });
            toast(item.name + ' rejected.');
            rejectDialog.close();
            done(item.id);
          } catch (e) {
            rejectError.say(e.message); // the typed reason stays
          } finally {
            rejectBtn.disabled = false;
          }
        },
      },
      rejectWho,
      rejectError,
      h('div', { class: 'field' }, h('label', { for: 'rj-reason' }, 'Reason (shown to the account owner, up to 200 characters)'), reason),
      h('div', { class: 'row', style: 'margin-top:12px' }, rejectBtn, h('button', { type: 'button', onclick: () => rejectDialog.close() }, 'Cancel')),
    );
    const rejectDialog = h(
      'dialog',
      { class: 'modal', 'aria-labelledby': 'rj-title' },
      h('div', { class: 'modal-head' },
        h('h2', { id: 'rj-title' }, icon('x'), 'Reject account'),
        h('button', { class: 'sm', type: 'button', 'aria-label': 'Close', onclick: () => rejectDialog.close() }, icon('x'))),
      rejectForm,
    );
    function askReason(item, done) {
      rejecting = { item, done };
      reason.value = '';
      rejectError.say();
      rejectWho.textContent = item.name + ' (' + item.email + ')';
      rejectDialog.showModal();
      reason.focus();
    }

    // -- tabs: Operations plus one list per role
    const lists = {
      customers: userList('CUSTOMER', 'Customers', {}),
      riders: userList('RIDER', 'Riders', { approvable: true, action: addRiderButton, onPending: (n) => showPending('riders', n), askReason }),
      restaurants: userList('RESTAURANT', 'Restaurants', { approvable: true, action: addRestButton(), onPending: (n) => showPending('restaurants', n), askReason }),
    };
    // A wrapper keeps the card margins: the tab panel rule zeroes the margin of a direct child card.
    const opsContent = h('div', {},
      h('p', { class: 'muted' }, 'Dispatch health, surge, delays and payments. Refreshes every 3 s.'),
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
    const tabs = [
      { key: 'ops', label: 'Operations', content: opsContent },
      { key: 'customers', label: 'Customers', content: lists.customers.el },
      { key: 'riders', label: 'Riders', content: lists.riders.el },
      { key: 'restaurants', label: 'Restaurants', content: lists.restaurants.el },
    ];
    for (const t of tabs) {
      t.button = h('button', { type: 'button', role: 'tab', id: 'tab-admin-' + t.key, 'aria-controls': 'admin-' + t.key + '-panel', onclick: () => selectTab(t.key) }, t.label);
      t.panel = h('div', { role: 'tabpanel', id: 'admin-' + t.key + '-panel', 'aria-labelledby': 'tab-admin-' + t.key }, t.content);
    }
    tabKeys(tabs.map((t) => t.button), (i) => selectTab(tabs[i].key));
    let tab = null;
    Object.values(lists).forEach((list) => ctx.onLeave(list.stop));

    function showPending(key, n) {
      const t = tabs.find((x) => x.key === key);
      t.button.textContent = t.label + (n == null ? '' : ' (' + n + ' pending)');
    }

    const loadOps = () => Promise.allSettled([loadStats(), loadSurge(), loadDelays(), loadOrders()]);

    function selectTab(key) {
      tab = tabs.some((t) => t.key === key) ? key : 'ops';
      for (const t of tabs) {
        const on = t.key === tab;
        t.button.setAttribute('aria-selected', String(on));
        t.button.tabIndex = on ? 0 : -1;
        t.panel.hidden = !on;
      }
      sessionStorage.setItem('tl_admin_tab', tab);
      if (tab === 'ops') loadOps();
      else lists[tab].load();
    }

    /** After something changed an account: the open list reloads, otherwise only its pending count. */
    function refreshList(key) {
      if (tab === key) lists[key].load();
      else lists[key].loadPending().catch(() => {});
    }

    view.append(
      h('div', { class: 'page-head' }, h('h1', {}, 'Admin')),
      restDialog,
      riderDialog,
      rejectDialog,
      h('div', { class: 'tabs admin-tabs', role: 'tablist', 'aria-label': 'Admin sections' }, tabs.map((t) => t.button)),
      ...tabs.map((t) => t.panel),
    );
    loadSteps().catch(() => {
      stepsNow.textContent = 'Could not load the current steps.';
    });
    loadRadius().catch(() => {
      radiusNow.textContent = 'Could not load the current radius.';
    });
    selectTab(sessionStorage.getItem('tl_admin_tab') || 'ops');
    ctx.poll(() => (tab === 'ops' ? loadOps() : null), 3000);
    ctx.poll(() => Promise.allSettled(['customers', 'riders', 'restaurants'].map((key) => {
      if (key === tab) return lists[key].load();
      return lists[key].loadPending();
    })), 10000);
  }

  // ---- admin: account lists (CR-003) -----------------------------------------------------------
  const PAGE_SIZE = 20;

  /** Search, status filter and a paged table of one role. opt: { approvable, action, onPending, askReason } */
  function userList(role, title, opt) {
    const noun = title.toLowerCase();
    const state = { q: '', status: '', page: 0 };
    const box = h('div', {}, skeleton());
    const paint = painter(box);
    let request = 0; // only the newest answer may render
    let debounce = null;
    let shown = null; // the query whose rows are on screen
    let focusNext = null; // data-keys to try after the next paint; the search box if none is there
    const stale = h('p', { class: 'stale-note', role: 'status' });

    function restoreFocus() {
      if (!focusNext) return;
      const keys = focusNext;
      focusNext = null;
      const active = document.activeElement;
      if (active && active !== document.body && !box.contains(active)) return; // the user moved on
      const target = keys.map((k) => box.querySelector('[data-key="' + CSS.escape(k) + '"]:not(:disabled)')).find(Boolean);
      (target || search).focus({ preventScroll: true });
    }

    const reset = () => {
      state.page = 0;
      load();
    };
    const search = h('input', {
      type: 'search', id: 'q-' + noun, class: 'wide', placeholder: 'Name or email', maxLength: 100, autocomplete: 'off',
      oninput: () => {
        clearTimeout(debounce);
        debounce = setTimeout(() => {
          state.q = search.value.trim();
          reset();
        }, 300);
      },
    });
    const status = opt.approvable
      ? h('select', { id: 'status-' + noun, onchange: () => { state.status = status.value; reset(); } },
          [['', 'All'], ['PENDING', 'Pending'], ['APPROVED', 'Approved'], ['REJECTED', 'Rejected']].map(([value, label]) => h('option', { value }, label)))
      : null;

    const params = (size, page) => new URLSearchParams({ role, page, size });

    async function fetchPage() {
      const p = params(PAGE_SIZE, state.page);
      if (state.q) p.set('q', state.q);
      if (state.status) p.set('status', state.status);
      return api('GET', '/api/admin/users?' + p, { quiet: true });
    }

    async function load() {
      const seq = ++request;
      const query = JSON.stringify(state);
      let res;
      try {
        res = await fetchPage();
      } catch (e) {
        if (seq !== request) return;
        if (query === shown) { // a failed refresh keeps the rows already loaded
          stale.textContent = 'Could not refresh, showing the last loaded list. ' + e.message;
        } else {
          shown = null;
          stale.textContent = '';
          paint(['error', e.message], () => empty('alert', 'Could not load ' + noun, e.message));
        }
        return;
      }
      if (seq !== request) return;
      const items = res.items || [];
      const total = res.total || 0;
      if (!items.length && state.page > 0) { // the last row of the last page left the filter
        state.page = Math.max(0, Math.ceil(total / PAGE_SIZE) - 1);
        return load();
      }
      if (opt.onPending) opt.onPending(res.pending);
      shown = query;
      stale.textContent = '';
      paint([state.page, total, items], () => render(items, total));
      restoreFocus();
    }

    /** Keeps the pending count on the tab current while the list itself is not shown. */
    async function loadPending() {
      if (!opt.onPending) return;
      const res = await api('GET', '/api/admin/users?' + params(1, 0), { quiet: true });
      opt.onPending(res.pending);
    }

    /** After approve or reject: focus the row's remaining button, else the search box. */
    function changed(id) {
      focusNext = ['approve:' + id, 'reject:' + id, 'edit:' + id];
      paint.reset();
      load();
    }

    function edited(id) {
      focusNext = ['edit:' + id];
      paint.reset();
      load();
    }

    async function approve(item, button) {
      button.disabled = true;
      try {
        await api('POST', '/api/admin/approvals/' + encodeURIComponent(item.id) + '/approve');
        toast(item.name + ' approved.');
        changed(item.id);
      } catch {
        button.disabled = false;
      }
    }

    const who = (u) => h('div', { class: 'who' }, h('strong', {}, u.name), h('span', { class: 'muted small' }, u.email));
    const joined = (u) => (u.created_at ? new Date(u.created_at).toLocaleDateString() : '');
    const place = (lat, lng) => (lat == null || lng == null ? 'not set' : Number(lat).toFixed(4) + ', ' + Number(lng).toFixed(4));
    const approvalCell = (u) =>
      h('div', {}, badge(u.approval_status || ''), u.approval_status === 'REJECTED' && u.rejection_reason ? h('div', { class: 'small muted reason' }, u.rejection_reason) : null);
    const editButton = (u) =>
      h('button', { class: 'sm', type: 'button', 'data-key': 'edit:' + u.id, 'aria-label': 'Edit ' + u.name, 'aria-haspopup': 'dialog', onclick: () => editUser(u, edited) }, 'Edit');
    const actions = (u) =>
      h('span', { class: 'row' },
        editButton(u),
        u.approval_status !== 'APPROVED'
          ? h('button', { class: 'primary sm', type: 'button', 'data-key': 'approve:' + u.id, 'aria-label': 'Approve ' + u.name, onclick: (ev) => approve(u, ev.currentTarget) }, 'Approve')
          : null,
        u.approval_status !== 'REJECTED'
          ? h('button', { class: 'danger sm', type: 'button', 'data-key': 'reject:' + u.id, 'aria-label': 'Reject ' + u.name, onclick: () => opt.askReason(u, changed) }, 'Reject')
          : null,
      );

    const COLUMNS = {
      CUSTOMER: [['Customer', who], ['Home location', (u) => place(u.home_lat, u.home_lng)], ['Joined', joined], ['Actions', editButton]],
      RIDER: [
        ['Rider', who],
        ['Phone', (u) => u.phone || ''],
        ['Status', approvalCell],
        ['Online', (u) => h('span', { class: u.online ? 'good' : 'muted' }, u.online ? 'Online' : 'Offline')],
        ['Load', (u) => u.active_load + ' / ' + u.capacity],
        ['Joined', joined],
        ['Actions', actions],
      ],
      RESTAURANT: [
        ['Restaurant', who],
        ['Status', approvalCell],
        ['Menu items', (u) => u.menu_items],
        ['Prep (min)', (u) => u.default_prep_minutes],
        ['Location', (u) => place(u.lat, u.lng)],
        ['Joined', joined],
        ['Actions', actions],
      ],
    }[role];

    function render(items, total) {
      const go = (by) => () => {
        box.querySelectorAll('.pager button').forEach((b) => (b.disabled = true)); // no double skip
        focusNext = by > 0 ? ['next', 'prev'] : ['prev', 'next'];
        state.page += by;
        paint.reset();
        load();
      };
      const first = state.page * PAGE_SIZE;
      return [
        items.length
          ? table(COLUMNS.map((c) => c[0]), items.map((u) => COLUMNS.map((c) => c[1](u))))
          : empty('user', 'No ' + noun + ' found', state.q || state.status ? 'Try another search or status.' : 'Accounts appear here once they exist.'),
        items.length
          ? h('div', { class: 'pager' },
              h('button', { class: 'sm', type: 'button', 'data-key': 'prev', disabled: state.page === 0, onclick: go(-1) }, 'Prev'),
              h('span', { class: 'muted small' }, first + 1 + '–' + (first + items.length) + ' of ' + total),
              h('button', { class: 'sm', type: 'button', 'data-key': 'next', disabled: first + items.length >= total, onclick: go(1) }, 'Next'))
          : null,
      ];
    }

    const el = h('div', { class: 'card' },
      h('div', { class: 'card-head' }, h('h2', {}, icon(role === 'RIDER' ? 'bike' : role === 'RESTAURANT' ? 'store' : 'user'), title), opt.action || null),
      h('div', { class: 'filters' },
        h('div', { class: 'field' }, h('label', { for: 'q-' + noun }, 'Search ' + noun), search),
        status ? h('div', { class: 'field status-field' }, h('label', { for: 'status-' + noun }, 'Status'), status) : null),
      stale,
      box);
    return { el, load, loadPending, stop: () => clearTimeout(debounce) };
  }

  route();
})();
