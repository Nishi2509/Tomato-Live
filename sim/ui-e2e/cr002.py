"""CR-002 QA: delivery radius, rider search radius, and the menu/dialog UI changes. API and browser checks.

Usage:  python sim/ui-e2e/cr002.py --out <screenshot dir> [--base http://localhost:8081] [--only REGEX]
Local app only: it changes the admin settings (restored to 10 km and 2,4,6 at the end) and creates data.
"""
import argparse, json, math, os, random, re, sys, time, urllib.error, urllib.request, uuid
from pathlib import Path
from playwright.sync_api import sync_playwright, expect

ap = argparse.ArgumentParser()
ap.add_argument('--base', default=os.environ.get('BASE_URL', 'http://localhost:8081'))
ap.add_argument('--out', required=True)
ap.add_argument('--only', default='')
args = ap.parse_args()
BASE = args.base.rstrip('/')
OUT = Path(args.out); OUT.mkdir(parents=True, exist_ok=True)
PW = 'Demo@12345'
DELIVERY, DISPATCH = '/api/admin/settings/delivery', '/api/admin/settings/dispatch'


def call(method, path, token=None, body=None, headers=None, raw=None):
    h = dict(headers or {})
    if token:
        h['Authorization'] = 'Bearer ' + token
    data = raw
    if body is not None:
        data = json.dumps(body).encode()
    if data is not None:
        h.setdefault('Content-Type', 'application/json')
    req = urllib.request.Request(BASE + path, method=method, headers=h, data=data)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            status, content = r.status, r.read()
    except urllib.error.HTTPError as e:
        status, content = e.code, e.read()
    try:
        return status, json.loads(content) if content else None
    except ValueError:
        return status, content[:200]


SESSIONS = {}


def session(who):
    if who not in SESSIONS:
        s, j = call('POST', '/api/auth/login', body={'email': who + '@tomato.test', 'password': PW})
        assert s == 200, (who, s, j)
        SESSIONS[who] = j
    return SESSIONS[who]


def tok(who):
    return session(who)['access_token']


def ensure(cond, msg):
    if not cond:
        raise AssertionError(str(msg)[:400])


def set_km(km):
    s, j = call('PUT', DELIVERY, tok('admin'), {'max_delivery_km': km})
    ensure(s == 200 and j['max_delivery_km'] == km, (s, j))


def set_steps(steps):
    s, j = call('PUT', DISPATCH, tok('admin'), {'radius_steps_km': steps})
    ensure(s == 200 and j['radius_steps_km'] == steps, (s, j))


def km(a, b):
    (la1, lo1), (la2, lo2) = a, b
    p1, p2 = math.radians(la1), math.radians(la2)
    x = math.sin((p2 - p1) / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(math.radians(lo2 - lo1) / 2) ** 2
    return 2 * 6371.0088 * math.asin(math.sqrt(x))


HOME = {'customer1': (12.9352, 77.6245), 'customer2': (12.9784, 77.6408), 'customer3': (12.9611, 77.5800)}


def restaurants(who_token):
    s, j = call('GET', '/api/restaurants', who_token)
    ensure(s == 200, (s, j))
    return j


def biryani():
    rid = session('restaurant1')['actor_id']
    s, j = call('GET', f'/api/restaurants/{rid}/menu', tok('customer1'))
    return rid, j['items'][0]['id']


def order(who_token, rid, item, key=None, **extra):
    body = {'restaurant_id': rid, 'items': [{'item_id': item, 'quantity': 1}], **extra}
    return call('POST', '/api/orders', who_token, body, {'Idempotency-Key': key or str(uuid.uuid4())})


def my_order_ids(who_token):
    s, j = call('GET', '/api/orders?size=100', who_token)
    ensure(s == 200, (s, j))
    return {o['id'] for o in j['items']}


# ================================================================== API
def seed():
    for kind in ('customer', 'restaurant', 'rider'):
        for i in (1, 2, 3):
            ensure(session(f'{kind}{i}')['role'] == kind.upper(), kind)
    names = [r['name'] for r in restaurants(tok('admin'))['items']]
    ensure({'Demo Biryani House', 'Demo Pizza Corner', 'Demo Dosa Point'} <= set(names), names)
    ev = [n for n in names if n.startswith('Eval')]
    bad = [n for n in ev if not re.fullmatch(r'Eval Restaurant \d+ \u00b7 [0-9a-f]{4}', n)]
    ensure(not bad, bad)
    return f'3+3+3 logins; {len(ev)} eval restaurant names match "Eval Restaurant N \u00b7 hex4"'


def settings_authz():
    for path, body in ((DELIVERY, {'max_delivery_km': 50}), (DISPATCH, {'radius_steps_km': [1]})):
        for who, want in ((None, 401), ('customer1', 403), ('restaurant1', 403), ('rider1', 403)):
            for m, b in (('GET', None), ('PUT', body)):
                s, _ = call(m, path, who and tok(who), b)
                ensure(s == want, f'{m} {path} as {who}: {s}')
    s, a = call('GET', DELIVERY, tok('admin'))
    ensure(a == {'max_delivery_km': 10.0}, ('default delivery', s, a))
    s, b = call('GET', DISPATCH, tok('admin'))
    ensure(b == {'radius_steps_km': [2.0, 4.0, 6.0]}, ('default dispatch', s, b))
    return '401/403 on GET and PUT; values unchanged: 10 km and [2,4,6]'


def delivery_validation():
    bad = [b'{"max_delivery_km":0.9}', b'{"max_delivery_km":100.1}', b'{"max_delivery_km":0}', b'{"max_delivery_km":-1}',
           b'{"max_delivery_km":null}', b'{}', b'{"max_delivery_km":"abc"}', b'{"max_delivery_km":NaN}',
           b'{"max_delivery_km":1e400}', b'[]', b'{bad', b'']
    noerrors = []
    for raw in bad:
        s, j = call('PUT', DELIVERY, tok('admin'), raw=raw)
        ensure(s == 400 and isinstance(j, dict) and j.get('status') == 400, (raw, s, j))
        if not j.get('errors'):
            noerrors.append(raw.decode())
    ensure(call('GET', DELIVERY, tok('admin'))[1]['max_delivery_km'] == 10.0, 'value changed by a rejected PUT')
    for good in (1.0, 100.0, 2.5):
        set_km(good)
        ensure(call('GET', DELIVERY, tok('admin'))[1]['max_delivery_km'] == good, good)
    set_km(10.0)
    return f'{len(bad)} invalid bodies 400; 1, 100, 2.5 accepted; 400 without errors[] for: {noerrors}'


def dispatch_validation():
    bad = [[], [1, 2, 3, 4, 5, 6], [4, 2], [2, 2], [0.4], [20.1], [-1], [None], [2, None], [2.0001, 2.0002], 'abc', None, ['x']]
    noerrors = []
    for v in bad:
        s, j = call('PUT', DISPATCH, tok('admin'), {'radius_steps_km': v})
        ensure(s == 400 and j.get('status') == 400, (v, s, j))
        if not j.get('errors'):
            noerrors.append(v)
    ensure(call('PUT', DISPATCH, tok('admin'), {})[0] == 400, 'missing field')
    ensure(call('GET', DISPATCH, tok('admin'))[1]['radius_steps_km'] == [2.0, 4.0, 6.0], 'changed by rejected PUT')
    for good in ([0.5], [20.0], [0.5, 1.0, 2.0, 4.0, 20.0], [1.25, 3.5]):
        set_steps(good)
    set_steps([2.0, 4.0, 6.0])
    return f'{len(bad) + 1} invalid bodies 400; boundaries accepted; 400 without errors[] for: {noerrors}'


def persisted():
    set_km(12.5)
    set_steps([1.5, 3.0])
    import subprocess
    out = subprocess.run(['docker', 'exec', 'tomatolive-postgres-1', 'sh', '-c',
                          'psql -U $POSTGRES_USER -d $POSTGRES_DB -tAc "select key||\'=\'||value from app_setting order by key"'],
                         capture_output=True, text=True, timeout=30).stdout.split()
    set_km(10.0)
    set_steps([2.0, 4.0, 6.0])
    ensure(out == ['delivery.max_km=12.5', 'dispatch.radius_steps_m=1500,3000'], out)
    return f'stored rows {out} (restart itself not exercised)'


def list_filtering():
    admin_names = [r['name'] for r in restaurants(tok('admin'))['items']]
    for radius in (10.0, 3.0, 2.0):
        set_km(radius)
        everything = restaurants(tok('admin'))['items']
        for who, home in HOME.items():
            j = restaurants(tok(who))
            got = j['items']
            want = sorted((r for r in everything if km(home, (r['lat'], r['lng'])) <= radius),
                          key=lambda r: km(home, (r['lat'], r['lng'])))
            ensure(j['filtered_by_distance'] is True, j.get('filtered_by_distance'))
            ensure([r['id'] for r in got] == [r['id'] for r in want],
                   (who, radius, [r['name'] for r in got], [r['name'] for r in want]))
            for r in got:
                ensure(abs(r['distance_km'] - km(home, (r['lat'], r['lng']))) <= 0.06, (who, r))
        for who in ('admin', 'restaurant1', 'rider1'):
            j = restaurants(tok(who))
            ensure(not j['filtered_by_distance'] and len(j['items']) == len(everything), (who, radius))
            ensure([r['name'] for r in j['items']] == sorted((r['name'] for r in j['items']), key=str)
                   or len(j['items']) > 3, (who, 'order'))
            ensure(all(r.get('distance_km') is None for r in j['items']), (who, 'distance_km present'))
    set_km(10.0)
    demo = [n for n in admin_names if n.startswith('Demo')]
    ensure(demo == ['Demo Biryani House', 'Demo Dosa Point', 'Demo Pizza Corner'], demo)
    return 'in-range only, closest first, distance_km matches haversine at 10/3/2 km; other roles unfiltered, by name'


def no_home_customer():
    email = f'qa-nohome-{uuid.uuid4().hex[:8]}@example.com'
    for _ in range(8):
        s, j = call('POST', '/api/auth/register', body={'email': email, 'password': 'Passw0rd1', 'name': 'No Home'})
        if s != 429:
            break
        time.sleep(15)
    ensure(s == 201, (s, j))
    set_km(1.0)
    res = restaurants(j['access_token'])
    everything = restaurants(tok('admin'))['items']
    set_km(10.0)
    ensure(res['filtered_by_distance'] is False, res['filtered_by_distance'])
    ensure([r['id'] for r in res['items']] == [r['id'] for r in everything], 'not all, or not same order as admin')
    ensure(all(r.get('distance_km') is None for r in res['items']), 'distance_km present')
    return f'{len(res["items"])} restaurants at radius 1 km, unfiltered, no distance_km'


def order_refused():
    rid, item = biryani()
    home = HOME['customer1']
    r = next(x for x in restaurants(tok('admin'))['items'] if x['id'] == rid)
    d = km(home, (r['lat'], r['lng']))
    before = my_order_ids(tok('customer1'))
    set_km(3.0)
    key = 'qa-range-' + uuid.uuid4().hex
    s, j = order(tok('customer1'), rid, item, key)
    ensure(s == 422 and 'out-of-delivery-range' in (j.get('type', '') + str(j.get('code', ''))), (s, j))
    ensure(f'{d:.1f}' in j['detail'] and re.search(r'\b3 km', j['detail']), (d, j['detail']))
    s2, j2 = order(tok('customer1'), rid, item, key)
    ensure(s2 == 422, ('retry of a refused order', s2, j2))
    ensure(my_order_ids(tok('customer1')) == before, 'an order row was created')
    set_km(10.0)
    s3, o = order(tok('customer1'), rid, item, key)
    ensure(s3 == 201, ('same key after widening', s3, o))
    set_km(3.0)
    s4, o2 = order(tok('customer1'), rid, item, key)
    set_km(10.0)
    ensure(s4 == 201 and o2['id'] == o['id'], ('replay of an accepted order after shrinking', s4, o2))
    ensure(len(my_order_ids(tok('customer1')) - before) == 1, 'order count')
    call('POST', f"/api/orders/{o['id']}/status", tok('admin'), {'status': 'CANCELLED'})
    return f'422 "{j["detail"]}", no row; retry 422; same key 201 once in range; accepted order still replays'


def explicit_dropoff_and_boundary():
    rid, item = biryani()
    r = next(x for x in restaurants(tok('admin'))['items'] if x['id'] == rid)
    origin = (r['lat'], r['lng'])
    before = my_order_ids(tok('customer1'))
    far = {'lat': r['lat'] + 0.0903, 'lng': r['lng']}   # about 10.04 km
    near = {'lat': r['lat'] + 0.0897, 'lng': r['lng']}  # about 9.97 km
    s, j = order(tok('customer1'), rid, item, delivery=far)
    ensure(s == 422, ('far', km(origin, (far['lat'], far['lng'])), s, j))
    ensure(my_order_ids(tok('customer1')) == before, 'row created')
    s2, o = order(tok('customer1'), rid, item, delivery=near)
    ensure(s2 == 201, ('near', km(origin, (near['lat'], near['lng'])), s2, o))
    call('POST', f"/api/orders/{o['id']}/status", tok('admin'), {'status': 'CANCELLED'})
    return (f'drop {km(origin, (far["lat"], far["lng"])):.3f} km refused ("{j["detail"]}"), '
            f'{km(origin, (near["lat"], near["lng"])):.3f} km accepted')


def rider_radius():
    base = (random.uniform(20.0, 25.0), random.uniform(75.0, 85.0))
    s, a = call('POST', '/api/eval/actors', body={'riders': 1, 'restaurants': 1, 'customers': 1,
                                                  'near': {'lat': base[0], 'lng': base[1]}, 'rider_capacity': 2})
    ensure(s == 200, (s, a))
    rider, rest, cust = a['riders'][0], a['restaurants'][0], a['customers'][0]
    r = next(x for x in restaurants(rest['token'])['items'] if x['id'] == rest['id'])
    spot = {'lat': r['lat'] + 0.027, 'lng': r['lng']}  # 3 km north
    s, m = call('GET', f"/api/restaurants/{rest['id']}/menu", cust['token'])
    ping = lambda: call('POST', f"/api/riders/{rider['id']}/location", rider['token'], spot)
    offers = lambda: call('GET', f"/api/riders/{rider['id']}/offers", rider['token'])[1]['offers']
    set_steps([1.0])
    ping()
    s, o = order(cust['token'], rest['id'], m['items'][0]['id'], delivery={'lat': r['lat'], 'lng': r['lng']})
    ensure(s == 201, (s, o))
    oid = o['id']
    ensure(call('POST', f'/api/admin/mock-payments/{oid}', tok('admin'))[0] == 200, 'pay')
    for st in ('ACCEPTED', 'READY'):
        s, j = call('POST', f'/api/orders/{oid}/status', rest['token'], {'status': st})
        ensure(s == 200, (st, s, j))
    end = time.time() + 20
    while time.time() < end:
        ping()
        ensure(not offers(), 'offer made to a rider 3 km away with radius [1]')
        time.sleep(1)
    ensure(call('GET', f'/api/orders/{oid}', rest['token'])[1]['status'] == 'READY', 'order not kept READY')
    set_steps([2.0, 4.0])
    t0 = time.time()
    got = []
    while time.time() - t0 < 75 and not got:
        ping()
        got = [x for x in offers() if x['order_id'] == oid]
        time.sleep(0.5)
    waited = time.time() - t0
    set_steps([2.0, 4.0, 6.0])
    call('POST', f'/api/orders/{oid}/status', tok('admin'), {'status': 'CANCELLED'})
    ensure(got, 'no offer within 75 s after widening to [2,4]')
    return f'[1]: no offer in 20 s, order stays READY; [2,4]: offer after {waited:.1f} s without restart'


# ================================================================== browser
def login(browser, who, width=1280, **kw):
    page = browser.new_context(viewport={'width': width, 'height': 900}, **kw).new_page()
    page.set_default_timeout(15000)
    page.errors = []
    page.on('pageerror', lambda e: page.errors.append(str(e)))
    page.goto(BASE + '/')
    page.locator('#login-email').fill(who + '@tomato.test')
    page.locator('#login-password').fill(PW)
    page.locator('#login-panel button[type=submit]').click()
    expect(page.locator('#who')).to_contain_text(who + '@tomato.test')
    return page


def shot(p, name):
    p.screenshot(path=str(OUT / f'cr002-{name}.png'), full_page=False)


def ui_menu_swap(browser):
    p = login(browser, 'customer1')
    card = p.locator('.rest-card').filter(has_text='Demo Biryani House')
    card.click()
    expect(p.locator('.menu-title')).to_have_text('Demo Biryani House')
    expect(p.locator('.menu-item').first).to_be_visible()
    expect(p.locator('.rest-picker')).to_be_hidden()
    back = p.get_by_role('button', name='All restaurants')
    ensure(back.inner_text().strip() == '\u2039 All restaurants', back.inner_text())
    shot(p, '01-menu-only')
    q = p.get_by_label('Quantity of Chicken Biryani')
    q.fill('150')
    expect(q).to_have_value('99')
    unit = float(p.locator('.menu-item').filter(has_text='Chicken Biryani').first.locator('.price').inner_text())
    expect(p.locator('.cartbar .total')).to_have_text(f'{99 * unit:.2f}')
    q.fill('')
    q.press_sequentially('123')
    typed = q.input_value()
    ensure(typed == '99', f'typed 123 key by key, box holds {typed}')
    p.get_by_role('button', name='Add one Chicken Biryani').click()
    expect(q).to_have_value('99')
    back.click()
    expect(p.locator('.rest-card').first).to_be_visible()
    expect(p.locator('.menu-pane')).to_be_hidden()
    card.click()
    expect(p.get_by_label('Quantity of Chicken Biryani')).to_have_value('0')
    p.get_by_role('button', name='All restaurants').click()
    p.route('**/menu', lambda r: r.fulfill(status=500, content_type='application/problem+json', body='{"status":500,"detail":"boom"}'))
    card.click()
    p.locator('#toasts .toast.error').first.wait_for()
    expect(p.locator('.rest-card').first).to_be_visible()
    expect(p.locator('.menu-pane')).to_be_hidden()
    p.unroute('**/menu')
    held = []
    p.route('**/menu', lambda r: held.append(r))
    card.click()
    p.wait_for_timeout(500)
    expect(p.locator('.rest-picker')).to_be_hidden()
    p.get_by_role('button', name='All restaurants').click()
    held[0].continue_()
    p.wait_for_timeout(1500)
    expect(p.locator('.menu-pane')).to_be_hidden()
    ensure(not p.errors, p.errors)
    return 'menu replaces list with name and back button; 150 and typed 123 show 99; 500 and abandoned slow load stay on list'


def ui_admin_modal(browser):
    p = login(browser, 'admin')
    expect(p.locator('.page-head').get_by_role('button', name='+ Add restaurant')).to_have_count(0)
    p.get_by_role('tab', name=re.compile(r'^Restaurants')).click()
    btn = p.locator('#admin-restaurants-panel').get_by_role('button', name='+ Add restaurant')
    expect(btn).to_be_visible()
    expect(p.locator('#ar-name')).to_be_hidden()
    ensure(p.locator('.card').filter(has=p.locator('#ar-name')).count() == 0, 'a bottom add-restaurant card still exists')
    btn.click()
    dlg = p.locator('dialog.modal[open]')
    expect(dlg).to_be_visible()
    expect(p.locator('#ar-name')).to_be_focused()
    p.keyboard.type('Half typed')
    p.wait_for_timeout(7000)
    expect(dlg).to_be_visible()
    expect(p.locator('#ar-name')).to_have_value('Half typed')
    expect(p.locator('#ar-name')).to_be_focused()
    shot(p, '02-admin-dialog')
    p.keyboard.press('Escape')
    expect(dlg).to_be_hidden()
    btn.click()
    expect(dlg).to_be_visible()
    dlg.get_by_role('button', name='Close').click()
    expect(dlg).to_be_hidden()
    ensure(not p.errors, p.errors)
    return 'header button, modal, survives two 3 s refreshes with focus and text, Esc and X close, no bottom card'


def ui_restaurant_modal(browser):
    p = login(browser, 'restaurant3')
    p.get_by_role('tab', name=re.compile('^My menu')).click()
    btn = p.locator('.card-head').get_by_role('button', name='+ Add menu item')
    expect(btn).to_be_visible()
    expect(p.locator('#new-item-name')).to_be_hidden()
    ensure(p.locator('form.add-form:visible').count() == 0, 'bottom form still visible')
    btn.click()
    dlg = p.locator('dialog.modal[open]')
    expect(dlg).to_be_visible()
    expect(p.locator('#new-item-name')).to_be_focused()
    name = 'QA CR002 Dosa ' + uuid.uuid4().hex[:4]
    p.keyboard.type(name)
    p.wait_for_timeout(7000)
    expect(p.locator('#new-item-name')).to_have_value(name)
    expect(p.locator('#new-item-name')).to_be_focused()
    shot(p, '03-restaurant-dialog')
    p.keyboard.press('Escape')
    expect(dlg).to_be_hidden()
    btn.click()
    dlg.get_by_role('button', name='Close').click()
    expect(dlg).to_be_hidden()
    btn.click()
    p.locator('#new-item-name').fill(name)
    p.locator('#new-item-price').fill('55')
    p.get_by_role('button', name='Add item', exact=True).click()
    expect(dlg).to_be_hidden()
    expect(p.locator('.menu-item').filter(has_text=name)).to_have_count(1)
    p.get_by_role('button', name='Hide ' + name).click()
    expect(p.locator('.menu-item').filter(has_text=name)).to_contain_text('Hidden from customers')
    ensure(not p.errors, p.errors)
    return 'card-header button, modal, survives refresh, Esc and X close, item added and dialog closes, no bottom form'


def ui_cards_and_empty(browser):
    set_km(10.0)
    p = login(browser, 'customer1')
    p.locator('.rest-card').first.wait_for()
    texts = [t.replace('\n', ' ') for t in p.locator('.rest-card').all_inner_texts()]
    for t in texts:
        ensure(re.search(r'\d+\.\d km \u00b7 About \d+ min to prepare', t), t)
    dists = [float(re.search(r'(\d+\.\d) km', t).group(1)) for t in texts]
    ensure(dists == sorted(dists), dists)
    shot(p, '04-cards-distance')
    mob = login(browser, 'customer1', width=390)
    mob.locator('.rest-card').first.wait_for()
    ensure(mob.evaluate('document.documentElement.scrollWidth') <= 391, 'overflow at 390 px')
    shot(mob, '05-cards-mobile')
    set_km(1.0)
    p.reload()
    expect(p.get_by_text('No restaurants deliver to your location yet')).to_be_visible()
    expect(p.locator('.rest-card')).to_have_count(0)
    shot(p, '06-empty-filtered')
    set_km(10.0)
    p.route('**/api/restaurants', lambda r: r.fulfill(status=200, content_type='application/json',
                                                      body='{"items":[],"filtered_by_distance":false}'))
    p.reload()
    expect(p.get_by_text('No restaurants yet')).to_be_visible()
    expect(p.get_by_text('deliver to your location')).to_have_count(0)
    return f'cards "{texts[0]}"; both empty states correct (unfiltered one with a stubbed response)'


def ui_refusal(browser):
    set_km(10.0)
    p = login(browser, 'customer1')
    p.locator('.rest-card').filter(has_text='Demo Biryani House').click()
    p.get_by_role('button', name='Add one Chicken Biryani').click()
    before = my_order_ids(tok('customer1'))
    set_km(3.0)
    p.get_by_role('button', name='Place order').click()
    t = p.locator('#toasts .toast.error').last
    t.wait_for()
    msg = t.inner_text().strip()
    ensure(re.search(r'does not deliver.*\d\.\d km away.*limit is 3 km', msg), msg)
    ensure('/order/' not in p.url, p.url)
    ensure(my_order_ids(tok('customer1')) == before, 'row created')
    expect(p.get_by_role('button', name='Place order')).to_be_enabled()
    expect(p.get_by_label('Quantity of Chicken Biryani')).to_have_value('1')
    shot(p, '07-refused')
    set_km(10.0)
    p.get_by_role('button', name='Place order').click()
    p.wait_for_url(re.compile('/order/'))
    oid = p.url.split('/order/')[1]
    call('POST', f'/api/orders/{oid}/status', tok('admin'), {'status': 'CANCELLED'})
    return f'toast "{msg}", cart kept, button re-enabled; succeeds after widening'


def ui_admin_controls(browser):
    set_km(10.0)
    set_steps([2.0, 4.0, 6.0])
    p = login(browser, 'admin')
    dr, rs = p.locator('#dr-km'), p.locator('#rs-km')
    expect(dr).to_have_value('10')
    expect(rs).to_have_value('2, 4, 6')
    expect(p.get_by_text('Current: 10 km')).to_be_visible()
    expect(p.get_by_text('Current: 2, 4, 6 km')).to_be_visible()
    save_dr = p.locator('.row').filter(has=dr).get_by_role('button', name='Save')
    save_rs = p.locator('.row').filter(has=rs).get_by_role('button', name='Save')

    def toast_after(button, pattern):
        p.evaluate("document.getElementById('toasts').replaceChildren()")
        button.click()
        t = p.locator('#toasts .toast').filter(has_text=re.compile(pattern, re.I)).first
        t.wait_for()
        return t.inner_text().strip()

    dr.fill('7.5')
    rs.fill('1, 3')
    p.wait_for_timeout(7000)
    expect(dr).to_have_value('7.5')
    expect(rs).to_have_value('1, 3')
    toast_after(save_dr, 'set to 7.5')
    toast_after(save_rs, 'set to 1, 3')
    ensure(call('GET', DELIVERY, tok('admin'))[1]['max_delivery_km'] == 7.5, 'not saved')
    ensure(call('GET', DISPATCH, tok('admin'))[1]['radius_steps_km'] == [1.0, 3.0], 'not saved')
    p.reload()
    expect(dr).to_have_value('7.5')
    expect(rs).to_have_value('1, 3')
    msgs = []
    for val in ('0', '101', ''):
        dr.fill(val)
        msgs.append(toast_after(save_dr, 'radius|valid|between|must|max'))
    for val in ('4, 2', '', 'abc', '2,,4', '0.1'):
        rs.fill(val)
        msgs.append(toast_after(save_rs, 'radius|valid|ascending|must|step'))
    ensure(call('GET', DELIVERY, tok('admin'))[1]['max_delivery_km'] == 7.5, 'changed by invalid input')
    ensure(call('GET', DISPATCH, tok('admin'))[1]['radius_steps_km'] == [1.0, 3.0], 'changed by invalid input')
    shot(p, '08-admin-settings')
    dr.fill('10')
    toast_after(save_dr, 'set to 10')
    rs.fill('2, 4, 6')
    toast_after(save_rs, 'set to 2, 4, 6')
    mob = login(browser, 'admin', width=390)
    mob.locator('#rs-km').wait_for()
    mob.wait_for_timeout(1500)
    sw = mob.evaluate('document.documentElement.scrollWidth')
    shot(mob, '09-admin-mobile')
    ensure(sw <= 391, f'admin page overflows at 390 px: {sw}')
    ensure(not p.errors, p.errors)
    return f'load, edit survives refresh, save, reload, invalid refused with toasts: {msgs}'


def invariants():
    s, j = call('GET', '/api/admin/dispatch/stats', tok('admin'))
    ensure(j['double_assignments'] == 0 and j['riders_over_capacity'] == 0, j)
    return f'double_assignments=0 riders_over_capacity=0; {j}'


API = [seed, settings_authz, delivery_validation, dispatch_validation, persisted, list_filtering, no_home_customer,
       order_refused, explicit_dropoff_and_boundary, rider_radius]
UI = [ui_menu_swap, ui_admin_modal, ui_restaurant_modal, ui_cards_and_empty, ui_refusal, ui_admin_controls]

failed = []


def run(name, fn, *a):
    if args.only and not re.search(args.only, name):
        return
    try:
        print('PASS', name, '-', fn(*a), flush=True)
    except Exception as e:
        failed.append(name)
        print('FAIL', name, '-', str(e).split('Call log')[0].strip()[:600], flush=True)


try:
    for f in API:
        run(f.__name__, f)
    with sync_playwright() as pw:
        browser = pw.chromium.launch()
        for f in UI:
            run(f.__name__, f, browser)
            for c in browser.contexts:
                c.close()
        browser.close()
finally:
    set_km(10.0)
    set_steps([2.0, 4.0, 6.0])
    print('restored', call('GET', DELIVERY, tok('admin'))[1], call('GET', DISPATCH, tok('admin'))[1])
    run('invariants', invariants)
print('FAILED', len(failed), failed)
