"""Regression checks for BUG-013 to BUG-016 in the demo UI. One or more checks per bug.

Usage:  python sim/ui-e2e/bugs_013_016.py --out <screenshot dir> [--base http://host]
The base URL also comes from BASE_URL (default http://localhost:8081). ADMIN_PASSWORD overrides the
demo admin password. It creates real orders, so point it at a local app.
"""
import argparse, json, os, re, sys, time, urllib.error, urllib.request, uuid
from pathlib import Path
from playwright.sync_api import sync_playwright, expect

ap = argparse.ArgumentParser()
ap.add_argument('--base', default=os.environ.get('BASE_URL', 'http://localhost:8081'))
ap.add_argument('--out', required=True)
ap.add_argument('--only', default='', help='regex on the check name')
args = ap.parse_args()
BASE = args.base.rstrip('/')
OUT = Path(args.out); OUT.mkdir(parents=True, exist_ok=True)
DEMO_PW = 'Demo@12345'
ADMIN_PW = os.environ.get('ADMIN_PASSWORD', DEMO_PW)


def call(method, path, token=None, body=None, headers=None):
    h = dict(headers or {})
    if token:
        h['Authorization'] = 'Bearer ' + token
    if body is not None:
        h['Content-Type'] = 'application/json'
    req = urllib.request.Request(BASE + path, method=method, headers=h,
                                 data=None if body is None else json.dumps(body).encode())
    with urllib.request.urlopen(req, timeout=20) as r:
        raw = r.read()
        return json.loads(raw) if raw else None


SESSIONS = {}


def session(who):
    if who not in SESSIONS:
        pw = ADMIN_PW if who == 'admin' else DEMO_PW
        SESSIONS[who] = call('POST', '/api/auth/login', body={'email': who + '@tomato.test', 'password': pw})
    return SESSIONS[who]


def tok(who):
    return session(who)['access_token']


def new_order():
    rid = session('restaurant1')['actor_id']
    item = call('GET', f'/api/restaurants/{rid}/menu', tok('customer1'))['items'][0]
    return call('POST', '/api/orders', tok('customer1'),
                {'restaurant_id': rid, 'items': [{'item_id': item['id'], 'quantity': 1}]},
                {'Idempotency-Key': str(uuid.uuid4())})


def pay(oid):
    call('POST', f'/api/orders/{oid}/pay', tok('customer1'))


def status(who, oid, to):
    call('POST', f'/api/orders/{oid}/status', tok(who), {'status': to})


def cancel_quietly(oid):
    try:
        status('admin', oid, 'CANCELLED')
    except urllib.error.HTTPError:
        pass  # already finished


def ready_with_offer():
    """A paid READY order plus (rider name, offer) for whichever demo rider receives it."""
    order = new_order()
    oid = order['id']
    pay(oid)
    status('restaurant1', oid, 'ACCEPTED')
    pickup = order['pickup']
    rider = 'rider1'
    ping = lambda: call('POST', f"/api/riders/{session(rider)['actor_id']}/location", tok(rider),
                        {'lat': pickup['lat'], 'lng': pickup['lng']})
    ping()
    status('restaurant1', oid, 'READY')
    end = time.time() + 45
    while time.time() < end:
        for rider in ('rider1', 'rider2', 'rider3'):
            offers = call('GET', f"/api/riders/{session(rider)['actor_id']}/offers", tok(rider))['offers']
            for o in offers:
                if o['order_id'] == oid:
                    return oid, rider, o
        rider = 'rider1'
        ping()
        time.sleep(1)
    cancel_quietly(oid)
    raise AssertionError('no rider got an offer')


def login(browser, who, **kw):
    page = browser.new_context(viewport={'width': 1280, 'height': 900}, **kw).new_page()
    page.set_default_timeout(15000)
    page.errors = []
    page.on('pageerror', lambda e: page.errors.append(str(e)))
    page.goto(BASE + '/')
    page.locator('#login-email').fill(who + '@tomato.test')
    page.locator('#login-password').fill(ADMIN_PW if who == 'admin' else DEMO_PW)
    page.locator('#login-panel button[type=submit]').click()
    expect(page.locator('#who')).to_contain_text(who + '@tomato.test')
    return page


def ensure(cond, msg):
    if not cond:
        raise AssertionError(msg)


def focused(page):
    return page.evaluate("""() => { const e = document.activeElement; const row = e.closest('tr, .order-row, .offer, .flat');
      return { tag: e.tagName, text: e.innerText || '', label: e.getAttribute('aria-label') || '', value: e.value || '',
               row: row ? row.innerText : '' }; }""")


def no_eta(page):
    text = page.locator('.eta').inner_text().strip()
    ensure(not re.search(r'ETA', text), f'tracking page still says "{text}"')
    return text


# ---- BUG-013 --------------------------------------------------------------------------------------
def eta_cancelled(browser):
    oid = new_order()['id']
    p = login(browser, 'customer1')
    p.goto(f'{BASE}/#/customer/order/{oid}')
    expect(p.locator('.eta')).to_contain_text('about')
    p.get_by_role('button', name='Cancel order').click()
    expect(p.get_by_text('Live stream:')).to_contain_text('ended', timeout=40000)
    p.wait_for_timeout(1000)
    no_eta(p)
    p.reload()
    expect(p.locator('.cancel-banner')).to_be_visible()
    p.wait_for_timeout(2000)
    p.screenshot(path=str(OUT / 'bug013-cancelled.png'), full_page=True)
    return no_eta(p)


def eta_delivered(browser):
    oid, rider, offer = ready_with_offer()
    p = login(browser, 'customer1')
    p.goto(f'{BASE}/#/customer/order/{oid}')
    expect(p.get_by_text('Live stream:')).to_contain_text('live')
    call('POST', f"/api/riders/{session(rider)['actor_id']}/offers/{offer['offer_id']}/accept", tok(rider))
    status(rider, oid, 'PICKED_UP')
    status(rider, oid, 'DELIVERED')
    expect(p.get_by_text('Live stream:')).to_contain_text('ended (DELIVERED)')
    p.wait_for_timeout(1500)
    live = no_eta(p)
    p.reload()
    expect(p.locator('.stepper li').nth(4)).to_have_class(re.compile('done'))
    p.wait_for_timeout(2000)
    p.screenshot(path=str(OUT / 'bug013-delivered.png'), full_page=True)
    return f'live "{live}", after reload "{no_eta(p)}"'


# ---- BUG-014 --------------------------------------------------------------------------------------
def menu_failed_load(browser):
    p = login(browser, 'customer1')
    p.locator('.rest-card').filter(has_text='Demo Biryani House').first.click()
    p.get_by_role('button', name='Add one Chicken Biryani').click()
    p.get_by_role('button', name='All restaurants').click()
    p.get_by_text('Other restaurant (type an id)').click()
    p.get_by_label('Restaurant id').fill('not-a-uuid')
    p.get_by_role('button', name='Show menu').click()
    p.locator('#toasts .toast.error').first.wait_for()
    expect(p.locator('.rest-card').first).to_be_visible()
    expect(p.locator('.cartbar')).to_be_hidden()
    p.screenshot(path=str(OUT / 'bug014-failed-load.png'))
    return 'failed load returns to the list; no old menu or cart on screen'


def menu_slow_load(browser):
    p = login(browser, 'customer1')
    p.locator('.rest-card').filter(has_text='Demo Biryani House').first.click()
    p.get_by_role('button', name='Add one Chicken Biryani').click()
    p.get_by_role('button', name='All restaurants').click()
    held = []
    p.route('**/menu', lambda route: held.append(route))  # keep the next menu request pending
    p.locator('.rest-card').filter(has_text='Demo Biryani House').first.click()
    p.wait_for_timeout(500)
    ensure(p.locator('.menu-item').count() == 0, 'old menu is still clickable while loading')
    held[0].continue_()
    expect(p.get_by_label('Quantity of Chicken Biryani')).to_have_value('0')
    expect(p.locator('.cartbar .total')).to_have_text('0.00')
    return 'nothing clickable while loading; fresh menu and empty cart agree'


# ---- BUG-015 --------------------------------------------------------------------------------------
def focus_restaurant(browser):
    oid = new_order()['id']
    pay(oid)
    p = login(browser, 'restaurant1')
    box = p.locator('.order-row').filter(has_text=oid[:8]).get_by_label('Prep minutes')
    box.click()
    box.press_sequentially('1')
    p.wait_for_timeout(3500)
    p.keyboard.type('5')
    ensure(box.input_value() == '15', f'typed "1", waited, typed "5": field holds "{box.input_value()}"')
    p.keyboard.press('ArrowLeft')  # caret between 1 and 5
    other = new_order()['id']  # the list really changes
    expect(p.locator('.order-row').filter(has_text=other[:8])).to_be_visible()
    p.keyboard.type('3')
    now = focused(p)
    ensure(now['label'] == 'Prep minutes' and oid[:8] in now['row'], f'focus moved: {now}')
    ensure(box.input_value() == '135', f'caret or value lost: "{box.input_value()}"')
    p.screenshot(path=str(OUT / 'bug015-restaurant.png'))
    cancel_quietly(other)
    cancel_quietly(oid)
    return 'value and caret kept across an idle refresh and across a list change'


def focus_rider(browser):
    oid, rider, _ = ready_with_offer()
    p = login(browser, rider)
    card = p.locator('.card.offer').filter(has_text=oid[:8])
    card.get_by_role('button', name='Accept').focus()
    p.wait_for_timeout(4500)
    now = focused(p)
    ensure(now['text'] == 'Accept' and oid[:8] in now['row'], f'focus lost on offer "Accept": {now["tag"]}')
    p.screenshot(path=str(OUT / 'bug015-rider.png'))
    p.keyboard.press('Enter')
    mine = p.locator('.card.flat').filter(has_text=oid[:8])
    mine.get_by_role('button', name='Drive to pickup').focus()
    p.wait_for_timeout(3500)
    now = focused(p)
    ensure(now['text'] == 'Drive to pickup', f'focus lost in rider "My orders": {now["tag"]}')
    cancel_quietly(oid)
    return 'offer "Accept" and "My orders" buttons keep focus; Enter accepts'


def focus_admin(browser):
    oid = new_order()['id']
    p = login(browser, 'admin')
    p.locator('tr').filter(has_text=oid).get_by_role('button', name='Cancel').focus()
    p.wait_for_timeout(3600)
    ensure(focused(p)['text'] == 'Cancel', 'focus lost on an idle refresh')
    other = new_order()['id']  # a new row is inserted above the focused one
    expect(p.locator('tr').filter(has_text=other)).to_be_visible()
    now = focused(p)
    ensure(now['text'] == 'Cancel' and oid in now['row'], f'focus not on the same order: {now}')
    p.screenshot(path=str(OUT / 'bug015-admin.png'))
    cancel_quietly(other)
    cancel_quietly(oid)
    return 'same order "Cancel" keeps focus across idle and changed refreshes'


def focus_customer(browser):
    oid = new_order()['id']
    p = login(browser, 'customer1')
    p.locator('.order-row').filter(has_text=oid[:8]).get_by_role('button', name='Cancel').focus()
    other = new_order()['id']
    expect(p.locator('.order-row').filter(has_text=other[:8])).to_be_visible()
    now = focused(p)
    ensure(now['text'] == 'Cancel' and oid[:8] in now['row'], f'order list focus lost: {now}')
    p.goto(f'{BASE}/#/customer/order/{oid}')
    p.get_by_role('button', name='Cancel order').focus()
    p.wait_for_timeout(4600)
    ensure(focused(p)['text'] == 'Cancel order', 'tracking page button focus lost')
    cancel_quietly(other)
    cancel_quietly(oid)
    return 'order list and tracking page buttons keep focus'


def failed_pay_reenables(browser):
    oid = new_order()['id']
    p = login(browser, 'customer1')
    p.route('**/pay', lambda r: r.fulfill(status=500, content_type='application/json', body='{}'))
    b = p.locator('.order-row').filter(has_text=oid[:8]).get_by_role('button', name='Pay now')
    b.click()
    p.locator('#toasts .toast.error').first.wait_for()
    expect(b).to_be_enabled()
    p.goto(f'{BASE}/#/customer/order/{oid}')
    b = p.get_by_role('button', name='Pay now')
    b.click()
    p.locator('#toasts .toast.error').last.wait_for()
    expect(b).to_be_enabled()
    cancel_quietly(oid)
    return 'a failed "Pay now" can be pressed again on both screens'


# ---- BUG-016 --------------------------------------------------------------------------------------
def leaflet_leave(browser):
    oid = new_order()['id']
    p = login(browser, 'customer1')
    runs = 0
    for _ in range(2):
        for delay in (0, 50, 120, 200, 300, 450):
            p.goto(f'{BASE}/#/customer/order/{oid}')
            p.locator('.leaflet-container').wait_for()
            p.wait_for_timeout(400)
            p.locator('.leaflet-control-zoom-in').click()
            p.wait_for_timeout(delay)
            p.get_by_role('link', name='< back to orders').click()
            p.locator('.rest-card').first.wait_for()
            p.wait_for_timeout(600)
            runs += 1
    cancel_quietly(oid)
    ensure(not p.errors, f'{len(p.errors)} uncaught errors in {runs} runs: {sorted(set(p.errors))}')
    return f'{runs} runs, no uncaught errors'


CHECKS = [
    ('BUG-013 cancelled', eta_cancelled),
    ('BUG-013 delivered', eta_delivered),
    ('BUG-014 failed load', menu_failed_load),
    ('BUG-014 slow load', menu_slow_load),
    ('BUG-015 restaurant', focus_restaurant),
    ('BUG-015 rider', focus_rider),
    ('BUG-015 admin', focus_admin),
    ('BUG-015 customer', focus_customer),
    ('BUG-015 failed pay', failed_pay_reenables),
    ('BUG-016 leaflet', leaflet_leave),
]

failed = 0
with sync_playwright() as pw:
    browser = pw.chromium.launch()
    for name, fn in CHECKS:
        if args.only and not re.search(args.only, name):
            continue
        try:
            print('PASS', name, '-', fn(browser), flush=True)
        except Exception as e:
            failed += 1
            print('FAIL', name, '-', str(e).split('Call log')[0].strip()[:300], flush=True)
        finally:
            for c in browser.contexts:
                c.close()
    browser.close()
print('FAILED', failed)
sys.exit(1 if failed else 0)
