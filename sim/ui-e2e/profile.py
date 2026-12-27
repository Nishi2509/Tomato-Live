"""Edit profile (T-039): own profile and password for a customer and a rider, and the admin editing a customer.

Usage:  python sim/ui-e2e/profile.py --out <screenshot dir> [--base http://localhost:8081]
It registers its own accounts (unique emails) and leaves the demo accounts untouched, apart from signing in as the
admin. The admin password is read from ADMIN_PASSWORD, else Demo@12345 on localhost, else DEMO_ADMIN_PASSWORD in
.env. It is never printed.
"""
import argparse, json, os, pathlib, re, sys, time, urllib.request

from playwright.sync_api import sync_playwright, expect

ap = argparse.ArgumentParser()
ap.add_argument('--base', default='http://localhost:8081')
ap.add_argument('--out', required=True)
args = ap.parse_args()
BASE = args.base.rstrip('/')
OUT = pathlib.Path(args.out)
OUT.mkdir(parents=True, exist_ok=True)
ROOT = pathlib.Path(__file__).resolve().parents[2]
FAKE = {'latitude': 23.0225, 'longitude': 72.5714}
STAMP = time.strftime('%m%d%H%M%S')
OLD, NEW = 'Qa1-' + STAMP + '-old', 'Qa1-' + STAMP + '-new'
results = []


def admin_password():
    if os.environ.get('ADMIN_PASSWORD'):
        return os.environ['ADMIN_PASSWORD']
    if re.match(r'https?://(localhost|127\.0\.0\.1)(:|$)', BASE):
        return 'Demo@12345'
    for line in (ROOT / '.env').read_text(encoding='utf-8').splitlines():
        if line.startswith('DEMO_ADMIN_PASSWORD='):
            return line.split('=', 1)[1].strip().strip('"').strip("'")
    raise SystemExit('Set ADMIN_PASSWORD for ' + BASE)


def register(path, email, **extra):
    body = json.dumps({'email': email, 'password': OLD, **extra}).encode()
    req = urllib.request.Request(BASE + path, body, {'Content-Type': 'application/json'})
    with urllib.request.urlopen(req, timeout=20) as res:
        assert res.status == 201, res.status


def check(name, fn):
    try:
        note = fn() or ''
        results.append((True, name, note))
        print('PASS', name, note)
    except Exception as e:  # noqa: BLE001 - report and continue
        results.append((False, name, str(e)[:300]))
        print('FAIL', name, str(e)[:300])


def new_page(browser, width=1280, **ctx):
    page = browser.new_context(viewport={'width': width, 'height': 900}, **ctx).new_page()
    page.set_default_timeout(15000)
    page.errors = []
    page.on('pageerror', lambda e: page.errors.append(str(e)))
    return page


def login(page, email, password):
    page.goto(BASE + '/#/login')
    page.evaluate('sessionStorage.clear()')
    page.reload()
    page.locator('#login-email').fill(email)
    page.locator('#login-password').fill(password)
    page.locator('#login-panel button[type=submit]').click()
    expect(page.locator('#who')).to_contain_text(email)


def open_profile(page):
    page.locator('#profile-open').click()
    expect(page.locator('#profile-dialog')).to_be_visible()


def fits(page):
    over = page.evaluate('document.documentElement.scrollWidth - document.documentElement.clientWidth')
    assert over <= 1, f'page scrolls sideways by {over}px'
    inner = page.evaluate("(() => { const d = document.querySelector('dialog[open]');"
                          ' return d ? d.scrollWidth - d.clientWidth : 0; })()')
    assert inner <= 1, f'dialog scrolls sideways by {inner}px'


def done(page):
    assert not page.errors, page.errors
    page.context.close()


CUSTOMER = f'qa-prof-c-{STAMP}@tomato.test'
RIDER = f'qa-prof-r-{STAMP}@tomato.test'

with sync_playwright() as pw:
    browser = pw.chromium.launch()
    register('/api/auth/register', CUSTOMER, name='QA Profile ' + STAMP, home_lat=12.9616, home_lng=77.6)
    register('/api/auth/register/rider', RIDER, name='QA Rider ' + STAMP, phone='+919876543210')

    def customer_edit():
        p = new_page(browser, permissions=['geolocation'], geolocation=FAKE)
        login(p, CUSTOMER, OLD)
        open_profile(p)
        expect(p.locator('#profile-dialog')).to_contain_text(CUSTOMER + ' (customer)')
        p.locator('#profile-name').fill('QA Renamed ' + STAMP)
        p.locator('#profile-loc-locate').click()
        expect(p.locator('#profile-lat')).to_have_value('23.022500')
        p.screenshot(path=str(OUT / 'profile-customer.png'))
        p.get_by_role('button', name='Save profile').click()
        expect(p.locator('#toasts')).to_contain_text('Profile saved.')
        expect(p.locator('#profile-dialog')).to_have_count(0)
        p.reload()
        open_profile(p)
        expect(p.locator('#profile-name')).to_have_value('QA Renamed ' + STAMP)
        assert abs(float(p.locator('#profile-lat').input_value()) - FAKE['latitude']) < 1e-6
        assert abs(float(p.locator('#profile-lng').input_value()) - FAKE['longitude']) < 1e-6
        done(p)
        return 'name and location saved and shown after reload'
    check('customer: edit name and location', customer_edit)

    def customer_password():
        p = new_page(browser)
        login(p, CUSTOMER, OLD)
        open_profile(p)
        p.locator('#profile-current-password').fill('Wrong-pass-1')
        p.locator('#profile-new-password').fill(NEW)
        p.get_by_role('button', name='Change password').click()
        expect(p.locator('#profile-dialog')).to_contain_text('wrong-current-password')
        p.locator('#profile-current-password').fill(OLD)
        p.get_by_role('button', name='Change password').click()
        expect(p.locator('#toasts')).to_contain_text('Password changed.')
        login(p, CUSTOMER, NEW)
        done(p)
        return 'wrong password shown in the dialog; new password signs in'
    check('customer: change password', customer_password)

    def rider_phone():
        p = new_page(browser)
        login(p, RIDER, OLD)
        open_profile(p)
        expect(p.locator('#profile-phone')).to_have_value('+919876543210')
        p.locator('#profile-phone').fill('+441234567890')
        p.get_by_role('button', name='Save profile').click()
        expect(p.locator('#toasts')).to_contain_text('Profile saved.')
        p.reload()
        open_profile(p)
        expect(p.locator('#profile-phone')).to_have_value('+441234567890')
        done(p)
    check('rider: edit phone', rider_phone)

    def admin_edit():
        p = new_page(browser)
        login(p, 'admin@tomato.test', admin_password())
        p.get_by_role('tab', name=re.compile('^Customers')).click()
        p.locator('#q-customers').fill(CUSTOMER)
        panel = p.locator('#admin-customers-panel')
        expect(panel.locator('tbody tr')).to_have_count(1)
        panel.get_by_role('button', name=re.compile('^Edit ')).click()
        p.locator('#edit-name').fill('QA By Admin ' + STAMP)
        p.wait_for_timeout(11000)  # one background list refresh
        expect(p.locator('#edit-name')).to_have_value('QA By Admin ' + STAMP)
        p.screenshot(path=str(OUT / 'profile-admin-edit.png'))
        p.get_by_role('button', name='Save changes').click()
        expect(p.locator('#toasts')).to_contain_text('Account saved.')
        expect(panel).to_contain_text('QA By Admin ' + STAMP)
        done(p)
        return 'dialog survives the refresh; list shows the new name'
    check('admin: edit a customer from the Customers tab', admin_edit)

    def mobile():
        p = new_page(browser, width=390)
        login(p, CUSTOMER, NEW)
        fits(p)
        open_profile(p)
        p.locator('#profile-loc-pick').click()
        expect(p.locator('#profile-loc-map')).to_be_visible()
        fits(p)
        p.screenshot(path=str(OUT / 'profile-mobile.png'))
        done(p)
        return 'no sideways scroll at 390 px'
    check('phone width: profile dialog fits', mobile)

    browser.close()

fails = [r for r in results if not r[0]]
print({'PASS': len(results) - len(fails), 'FAIL': len(fails)})
sys.exit(1 if fails else 0)
