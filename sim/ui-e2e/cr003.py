"""CR-003 QA (T-037): owner and rider sign-up, approval states, admin user tabs, add rider.

Usage:  python sim/ui-e2e/cr003.py --out <screenshot dir> [--base http://localhost:8081]

Local app only: it registers accounts and creates riders that stay in the database.

Checks tagged [ui] need only the static files. Checks tagged [api] need the CR-003 backend (T-036)
and are reported as SKIP when GET /api/admin/users does not exist.
"""
import argparse, json, re, sys, time, urllib.error, urllib.request
from pathlib import Path
from playwright.sync_api import sync_playwright, expect

ap = argparse.ArgumentParser()
ap.add_argument('--base', default='http://localhost:8081')
ap.add_argument('--out', required=True)
args = ap.parse_args()
BASE = args.base.rstrip('/')
if not re.match(r'https?://(localhost|127\.0\.0\.1)(:\d+)?$', BASE):
    sys.exit('cr003.py creates accounts: run it against a local app only.')
OUT = Path(args.out); OUT.mkdir(parents=True, exist_ok=True)
PW = 'Demo@12345'
STAMP = str(int(time.time()))
REST_NAME, REST_EMAIL = f'QA Kitchen {STAMP}', f'qa-rest-{STAMP}@tomato.test'
RIDER_NAME, RIDER_EMAIL = f'QA Rider {STAMP}', f'qa-rider-{STAMP}@tomato.test'
APPROVAL_WAIT = 25000  # the app re-reads the approval status every 15 s
RESULTS, PAGE_ERRORS = [], []


def call(method, path, token=None, body=None):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(BASE + path, method=method, headers=headers, data=data)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            status, content = r.status, r.read()
    except urllib.error.HTTPError as e:
        status, content = e.code, e.read()
    try:
        return status, json.loads(content) if content else None
    except ValueError:
        return status, None


def login(email):
    s, j = call('POST', '/api/auth/login', body={'email': email, 'password': PW})
    assert s == 200, (email, s, j)
    return j['access_token']


def check(tag, name, fn):
    try:
        fn()
        RESULTS.append(('PASS', tag, name, ''))
    except Exception as e:  # keep going: report every check
        RESULTS.append(('FAIL', tag, name, str(e).strip().split('\n')[0][:300]))
    print(*RESULTS[-1], flush=True)


def skip(name):
    RESULTS.append(('SKIP', '[api]', name, 'CR-003 backend not running'))
    print(*RESULTS[-1], flush=True)


def new_page(browser, label, width=1280):
    page = browser.new_context(viewport={'width': width, 'height': 900}).new_page()
    page.set_default_timeout(8000)
    page.on('pageerror', lambda e: PAGE_ERRORS.append(f'{label}: {e}'))
    return page


def shot(page, name):
    page.screenshot(path=str(OUT / f'cr003-{name}.png'), full_page=True)


def open_login(page):
    page.goto(BASE + '/#/login')
    page.evaluate('sessionStorage.clear()')
    page.reload()


def ui_login(page, email):
    open_login(page)
    page.locator('#login-email').fill(email)
    page.locator('#login-password').fill(PW)
    page.locator('#login-panel button[type=submit]').click()
    expect(page.locator('#who')).to_contain_text(email)


def open_signup(page, role_label):
    open_login(page)
    page.get_by_role('tab', name='Create an account').click()
    page.locator('.segmented label', has_text=role_label).click()


def submit_signup(page):
    page.locator('#register-panel button[type=submit]').click()


def fill_signup(page, name, email, password=PW):
    page.locator('#reg-name').fill(name)
    page.locator('#reg-email').fill(email)
    page.locator('#reg-password').fill(password)


def invalid(page, ids):
    return page.evaluate('ids => ids.filter(i => !document.getElementById(i).validity.valid)', ids)


def no_unlabelled(page):
    bad = page.evaluate("""() => [...document.querySelectorAll('input,select,textarea')]
        .filter(i => !i.labels.length && !i.getAttribute('aria-label')).map(i => i.id || i.outerHTML)""")
    assert not bad, f'unlabelled: {bad}'


def fits(page):
    over = page.evaluate('document.documentElement.scrollWidth - document.documentElement.clientWidth')
    assert over <= 1, f'page scrolls sideways by {over}px'


def admin_tab(page, name):
    page.get_by_role('tab', name=re.compile('^' + name)).click()


def row(page, panel, text):
    return page.locator(f'#admin-{panel}-panel tbody tr', has_text=text)


# ---------------------------------------------------------------------------- [ui] checks
def ui_checks(browser):
    anon = new_page(browser, 'anon')

    def signup_roles():
        open_signup(anon, 'Customer')
        expect(anon.locator('#reg-lat')).to_have_value('12.9616')
        expect(anon.locator('#reg-rest-lat')).to_be_hidden()
        anon.locator('.segmented label', has_text='Restaurant owner').click()
        expect(anon.locator('label[for=reg-name]')).to_have_text('Restaurant name')
        expect(anon.locator('#reg-rest-lat')).to_have_value('12.9716')
        expect(anon.locator('#reg-lat')).to_be_hidden()
        shot(anon, '01-signup-restaurant')
        anon.locator('.segmented label', has_text='Rider').click()
        expect(anon.locator('#reg-phone')).to_be_visible()
        expect(anon.locator('#reg-rest-lat')).to_be_hidden()
        shot(anon, '02-signup-rider')
        no_unlabelled(anon)
    check('[ui]', 'sign-up offers three roles with their own fields', signup_roles)

    def signup_validation():
        sent = []
        anon.on('request', lambda r: sent.append(r.url) if '/api/auth/register' in r.url else None)
        open_signup(anon, 'Restaurant owner')
        fill_signup(anon, 'x', 'not-an-email', 'short1')
        anon.locator('#reg-rest-lat').fill('86')
        anon.locator('#reg-rest-prep').fill('121')
        submit_signup(anon)
        got = invalid(anon, ['reg-email', 'reg-password', 'reg-rest-lat', 'reg-rest-prep'])
        assert len(got) == 4, got
        anon.locator('.segmented label', has_text='Rider').click()
        fill_signup(anon, 'x', 'a@b.co')
        anon.locator('#reg-phone').fill('12ab')
        submit_signup(anon)
        assert invalid(anon, ['reg-phone']) == ['reg-phone']
        anon.wait_for_timeout(500)
        assert not sent, sent
    check('[ui]', 'sign-up limits are enforced in the browser', signup_validation)

    def login_tab_keys():
        open_login(anon)
        anon.locator('#tab-login').focus()
        anon.keyboard.press('ArrowRight')
        expect(anon.locator('#tab-register')).to_be_focused()
        expect(anon.locator('#register-panel')).to_be_visible()
        anon.keyboard.press('ArrowLeft')
        expect(anon.locator('#login-panel')).to_be_visible()
    check('[ui]', 'login tabs move with the arrow keys', login_tab_keys)

    adm = new_page(browser, 'admin')

    def tabs():
        ui_login(adm, 'admin@tomato.test')
        expect(adm.get_by_role('tab', name='Operations')).to_have_attribute('aria-selected', 'true')
        expect(adm.locator('#dr-km')).to_be_visible()
        shot(adm, '03-admin-operations')
        adm.locator('#tab-admin-ops').focus()
        adm.keyboard.press('ArrowRight')
        expect(adm.locator('#tab-admin-customers')).to_be_focused()
        expect(adm.locator('#admin-customers-panel')).to_be_visible()
        expect(adm.locator('#admin-ops-panel')).to_be_hidden()
        adm.keyboard.press('End')
        expect(adm.locator('#admin-restaurants-panel')).to_be_visible()
        adm.reload()
        expect(adm.locator('#admin-restaurants-panel')).to_be_visible()
        no_unlabelled(adm)
        shot(adm, '04-admin-restaurants')
    check('[ui]', 'admin tabs: selection, arrow keys, remembered after reload', tabs)

    def dialogs():
        admin_tab(adm, 'Riders')
        adm.locator('#admin-riders-panel').get_by_role('button', name='+ Add rider').click()
        expect(adm.locator('#ad-name')).to_be_focused()
        adm.locator('#ad-phone').fill('abc')
        adm.get_by_role('button', name='Add rider', exact=True).click()
        assert set(invalid(adm, ['ad-name', 'ad-email', 'ad-password', 'ad-phone'])) == {'ad-name', 'ad-email', 'ad-password', 'ad-phone'}
        shot(adm, '05-add-rider-dialog')
        adm.keyboard.press('Escape')
        admin_tab(adm, 'Restaurants')
        adm.locator('#admin-restaurants-panel').get_by_role('button', name='+ Add restaurant').click()
        expect(adm.locator('#ar-name')).to_be_focused()
        adm.keyboard.press('Escape')
        expect(adm.locator('.page-head').get_by_role('button', name='+ Add restaurant')).to_have_count(0)
    check('[ui]', 'add rider and add restaurant dialogs open and focus the first field', dialogs)

    def search_keeps_focus():
        admin_tab(adm, 'Riders')
        box = adm.locator('#q-riders')
        box.click()
        box.press_sequentially('rider', delay=50)
        adm.wait_for_timeout(11000)  # one background poll
        expect(box).to_be_focused()
        expect(box).to_have_value('rider')
        box.fill('')
    check('[ui]', 'typing and focus survive the list poll', search_keeps_focus)

    def mobile():
        mob = new_page(browser, 'mobile', 375)
        open_signup(mob, 'Restaurant owner')
        fits(mob)
        shot(mob, '06-mobile-signup')
        ui_login(mob, 'admin@tomato.test')
        for name in ('Operations', 'Customers', 'Riders', 'Restaurants'):
            admin_tab(mob, name)
            mob.wait_for_timeout(500)
            fits(mob)
        shot(mob, '07-mobile-admin')
    check('[ui]', 'no sideways scroll at 375 px', mobile)


# ---------------------------------------------------------------------------- [api] checks
def api_checks(browser):
    owner, rider, adm, cust = (new_page(browser, n) for n in ('owner', 'rider', 'admin', 'customer'))
    admin_token = login('admin@tomato.test')

    def register_restaurant():
        open_signup(owner, 'Restaurant owner')
        fill_signup(owner, REST_NAME, REST_EMAIL)
        submit_signup(owner)
        expect(owner.locator('#who')).to_contain_text('(restaurant)')
        expect(owner.locator('.approval')).to_contain_text('Waiting for admin approval')
        owner.get_by_role('tab', name=re.compile('^My menu')).click()
        owner.get_by_role('button', name='+ Add menu item').click()
        owner.locator('#new-item-name').fill('QA Dosa')
        owner.locator('#new-item-price').fill('90')
        owner.get_by_role('button', name='Add item', exact=True).click()
        expect(owner.locator('.menu-item', has_text='QA Dosa')).to_be_visible()
        shot(owner, '10-restaurant-pending')
    check('[api]', 'restaurant sign-up: pending banner, menu can be managed', register_restaurant)

    def register_rider():
        open_signup(rider, 'Rider')
        fill_signup(rider, RIDER_NAME, RIDER_EMAIL)
        rider.locator('#reg-phone').fill('+919876543210')
        submit_signup(rider)
        expect(rider.locator('#who')).to_contain_text('(rider)')
        expect(rider.locator('.approval')).to_contain_text('Waiting for admin approval')
        expect(rider.get_by_role('button', name='Go online')).to_be_disabled()
        shot(rider, '11-rider-pending')
    check('[api]', 'rider sign-up: pending banner, cannot go online', register_rider)

    home = {'email': f'qa-cust-{STAMP}@tomato.test', 'password': PW, 'name': 'QA Cust', 'home_lat': 12.9716, 'home_lng': 77.5946}

    def hidden_from_customers():
        s, j = call('POST', '/api/auth/register', body=home)
        assert s == 201, (s, j)
        ui_login(cust, home['email'])
        cust.locator('.rest-card').first.wait_for()
        expect(cust.locator('.rest-card', has_text=REST_NAME)).to_have_count(0)
    check('[api]', 'pending restaurant is not listed to customers', hidden_from_customers)

    def admin_lists():
        ui_login(adm, 'admin@tomato.test')
        expect(adm.get_by_role('tab', name=re.compile(r'^Riders \(\d+ pending\)'))).to_be_visible()
        expect(adm.get_by_role('tab', name=re.compile(r'^Restaurants \(\d+ pending\)'))).to_be_visible()
        admin_tab(adm, 'Customers')
        adm.locator('#q-customers').fill(home['email'].upper())
        expect(row(adm, 'customers', home['email'])).to_have_count(1)
        expect(adm.locator('#admin-customers-panel tbody tr')).to_have_count(1)
        admin_tab(adm, 'Restaurants')
        adm.locator('#status-restaurants').select_option('PENDING')
        adm.locator('#q-restaurants').fill(REST_NAME)
        r = row(adm, 'restaurants', REST_NAME)
        expect(r).to_contain_text('PENDING')
        expect(r.locator('td[data-label="Menu items"]')).to_have_text('1')
        shot(adm, '12-admin-pending-restaurant')
    check('[api]', 'admin: pending counts, search, status filter, restaurant row', admin_lists)

    def reject_then_approve():
        admin_tab(adm, 'Riders')
        adm.locator('#q-riders').fill(RIDER_EMAIL)
        adm.get_by_role('button', name=f'Reject {RIDER_NAME}').click()
        expect(adm.locator('#rj-reason')).to_be_focused()
        adm.get_by_role('button', name='Reject account').click()
        assert invalid(adm, ['rj-reason']) == ['rj-reason'], 'empty reason accepted'
        adm.locator('#rj-reason').fill('QA: licence photo missing')
        shot(adm, '13-reject-dialog')
        adm.get_by_role('button', name='Reject account').click()
        expect(row(adm, 'riders', RIDER_NAME)).to_contain_text('REJECTED')
        expect(rider.locator('.approval')).to_contain_text('QA: licence photo missing', timeout=APPROVAL_WAIT)
        expect(rider.get_by_role('button', name='Go online')).to_be_disabled()
        shot(rider, '14-rider-rejected')
        adm.get_by_role('button', name=f'Approve {RIDER_NAME}').click()
        expect(row(adm, 'riders', RIDER_NAME)).to_contain_text('APPROVED')
    check('[api]', 'reject needs a reason, the rider sees it, re-approval works', reject_then_approve)

    def rider_goes_online():
        expect(rider.locator('.approval')).to_be_hidden(timeout=APPROVAL_WAIT)
        rider.get_by_role('button', name='Go online').click()
        expect(rider.get_by_role('button', name=re.compile('^Online'))).to_be_visible()
        admin_tab(adm, 'Riders')
        expect(row(adm, 'riders', RIDER_NAME)).to_contain_text('Online', timeout=15000)
        shot(adm, '15-admin-rider-online')
        rider.get_by_role('button', name=re.compile('^Online')).click()
    check('[api]', 'approved rider can go online without logging in again', rider_goes_online)

    def approve_restaurant():
        admin_tab(adm, 'Restaurants')
        adm.locator('#status-restaurants').select_option('')
        adm.locator('#q-restaurants').fill(REST_NAME)
        adm.get_by_role('button', name=f'Approve {REST_NAME}').click()
        expect(row(adm, 'restaurants', REST_NAME)).to_contain_text('APPROVED')
        expect(owner.locator('.approval')).to_be_hidden(timeout=APPROVAL_WAIT)
        cust.reload()
        expect(cust.locator('.rest-card', has_text=REST_NAME)).to_be_visible()
        shot(cust, '16-customer-sees-restaurant')
    check('[api]', 'approved restaurant appears to customers', approve_restaurant)

    def add_rider():
        admin_tab(adm, 'Riders')
        adm.locator('#q-riders').fill('')
        adm.get_by_role('button', name='+ Add rider').click()
        adm.locator('#ad-name').fill(f'QA Added {STAMP}')
        adm.locator('#ad-email').fill(f'qa-added-{STAMP}@tomato.test')
        adm.locator('#ad-password').fill(PW)
        adm.get_by_role('button', name='Add rider', exact=True).click()
        expect(adm.locator('.ok-note', has_text=f'QA Added {STAMP}')).to_be_visible()
        adm.keyboard.press('Escape')
        expect(row(adm, 'riders', f'QA Added {STAMP}')).to_contain_text('APPROVED')
    check('[api]', 'admin adds an approved rider', add_rider)

    def paging():
        s, j = call('GET', '/api/admin/users?role=RIDER&size=1', admin_token)
        assert s == 200, (s, j)
        for i in range(max(0, 21 - j['total'])):
            s, x = call('POST', '/api/admin/riders', admin_token,
                        {'email': f'qa-page-{STAMP}-{i}@tomato.test', 'password': PW, 'name': f'QA Page {i}'})
            assert s == 201, (s, x)
        ui_login(adm, 'admin@tomato.test')
        admin_tab(adm, 'Riders')
        pager = adm.locator('#admin-riders-panel .pager')
        expect(pager).to_contain_text(re.compile(r'^Prev1–20 of \d+'))
        expect(pager.get_by_role('button', name='Prev')).to_be_disabled()
        pager.get_by_role('button', name='Next').click()
        expect(pager).to_contain_text(re.compile(r'21–\d+ of \d+'))
        shot(adm, '17-admin-riders-page2')
        pager.get_by_role('button', name='Prev').click()
        expect(pager).to_contain_text('1–20 of')
    check('[api]', 'rider list pages with Prev and Next', paging)


with sync_playwright() as p:
    browser = p.chromium.launch()
    ui_checks(browser)
    status, _ = call('GET', '/api/admin/users?role=RIDER&size=1', login('admin@tomato.test'))
    if status == 200:
        api_checks(browser)
    else:
        for name in ('restaurant and rider sign-up, pending state', 'reject with reason, approve, go online',
                     'restaurant visible to customers', 'admin lists, search, filter, paging, add rider'):
            skip(name)
        adm = new_page(browser, 'admin-old')

        def defensive():
            ui_login(adm, 'admin@tomato.test')
            admin_tab(adm, 'Riders')
            expect(adm.locator('#admin-riders-panel')).to_contain_text('Could not load riders')
            shot(adm, '20-riders-without-backend')
            ui_login(adm, 'rider1@tomato.test')
            expect(adm.get_by_role('button', name=re.compile('online', re.I))).to_be_enabled()
            expect(adm.locator('.approval')).to_be_hidden()
        check('[ui]', 'old backend: lists show an error, demo rider is not gated', defensive)
    browser.close()

check('[ui]', 'no uncaught page errors', lambda: None if not PAGE_ERRORS else (_ for _ in ()).throw(AssertionError(PAGE_ERRORS)))
counts = {k: sum(1 for r in RESULTS if r[0] == k) for k in ('PASS', 'FAIL', 'SKIP')}
print(counts)
sys.exit(1 if counts['FAIL'] else 0)
