"""Location helpers on the sign-up forms and the admin "Add restaurant" form:
"Use my current location" (granted and denied) and "Pick on map" (click, drag, typing moves the pin).

Usage:  python sim/ui-e2e/locpick.py --out <screenshot dir> [--base http://localhost:8081] [--submit]
Without --submit no account is created (safe on the live site). With --submit one customer is
registered and the sent home location is checked. The admin password is read from ADMIN_PASSWORD,
else Demo@12345 on localhost, else DEMO_ADMIN_PASSWORD in .env. It is never printed.
"""
import argparse, json, os, pathlib, re, sys, time

from playwright.sync_api import sync_playwright, expect

ap = argparse.ArgumentParser()
ap.add_argument('--base', default='http://localhost:8081')
ap.add_argument('--out', required=True)
ap.add_argument('--submit', action='store_true')
args = ap.parse_args()
BASE = args.base.rstrip('/')
OUT = pathlib.Path(args.out)
OUT.mkdir(parents=True, exist_ok=True)
ROOT = pathlib.Path(__file__).resolve().parents[2]
FAKE = {'latitude': 23.0225, 'longitude': 72.5714}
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


def open_signup(page, role_label):
    page.goto(BASE + '/#/login')
    page.evaluate('sessionStorage.clear()')
    page.reload()
    page.get_by_role('tab', name='Create an account').click()
    page.locator('.segmented label', has_text=role_label).click()


def val(page, sel):
    return float(page.locator(sel).input_value())


def fits(page):
    over = page.evaluate('document.documentElement.scrollWidth - document.documentElement.clientWidth')
    assert over <= 1, f'page scrolls sideways by {over}px'


with sync_playwright() as pw:
    browser = pw.chromium.launch()

    def customer_gps():
        p = new_page(browser, permissions=['geolocation'], geolocation=FAKE)
        open_signup(p, 'Customer')
        p.locator('#reg-loc-locate').click()
        expect(p.locator('#reg-lat')).to_have_value('23.022500')
        expect(p.locator('#reg-lng')).to_have_value('72.571400')
        expect(p.locator('#register-panel')).to_contain_text('Selected: 23.022500, 72.571400')
        note = 'fields filled from the device'
        if args.submit:
            sent = []
            p.on('request', lambda r: sent.append(json.loads(r.post_data or '{}'))
                 if r.method == 'POST' and r.url.endswith('/api/auth/register') else None)
            stamp = time.strftime('%m%d%H%M%S')
            p.locator('#reg-name').fill('QA Loc ' + stamp)
            p.locator('#reg-email').fill(f'qa-loc-{stamp}@tomato.test')
            p.locator('#reg-password').fill('Qa1-' + stamp + '-pick')
            p.locator('#register-panel button[type=submit]').click()
            expect(p.locator('#who')).to_contain_text(f'qa-loc-{stamp}@tomato.test')
            assert sent and abs(sent[0]['home_lat'] - 23.0225) < 1e-6 and abs(sent[0]['home_lng'] - 72.5714) < 1e-6, sent
            note += ', account created with that home location'
        p.screenshot(path=str(OUT / 'locpick-customer-gps.png'), full_page=True)
        assert not p.errors, p.errors
        p.context.close()
        return note
    check('customer sign-up: Use my current location fills lat/lng', customer_gps)

    def restaurant_map():
        p = new_page(browser)
        open_signup(p, 'Restaurant owner')
        expect(p.locator('#reg-rest-loc-map')).to_be_hidden()
        p.locator('#reg-rest-loc-pick').click()
        expect(p.locator('#reg-rest-loc-map')).to_be_visible()
        expect(p.locator('#reg-rest-loc-pick')).to_have_attribute('aria-expanded', 'true')
        expect(p.locator('#reg-rest-loc-map .leaflet-tile-loaded').first).to_be_visible()
        lat0, lng0 = val(p, '#reg-rest-lat'), val(p, '#reg-rest-lng')
        box = p.locator('#reg-rest-loc-map').bounding_box()
        p.mouse.click(box['x'] + box['width'] * 0.25, box['y'] + box['height'] * 0.3)
        p.wait_for_timeout(300)
        lat1, lng1 = val(p, '#reg-rest-lat'), val(p, '#reg-rest-lng')
        assert (lat1, lng1) != (lat0, lng0), (lat0, lng0, lat1, lng1)
        assert lat1 > lat0 and lng1 < lng0, 'click up-left should raise lat and lower lng'
        # drag the pin
        pin = p.locator('#reg-rest-loc-map .leaflet-marker-icon')
        expect(pin).to_have_count(1)
        pb = pin.bounding_box()
        p.mouse.move(pb['x'] + pb['width'] / 2, pb['y'] + pb['height'] * 0.4)
        p.mouse.down()
        p.mouse.move(pb['x'] + 120, pb['y'] + 60, steps=8)
        p.mouse.up()
        p.wait_for_timeout(300)
        lat2, lng2 = val(p, '#reg-rest-lat'), val(p, '#reg-rest-lng')
        assert lng2 > lng1 and lat2 < lat1, ('drag right-down', lat1, lng1, lat2, lng2)
        # typing moves the pin
        before = pin.bounding_box()
        p.locator('#reg-rest-lat').fill('12.9800')
        p.locator('#reg-rest-lat').dispatch_event('change')
        p.wait_for_timeout(600)
        after = pin.bounding_box()
        assert abs(after['y'] - before['y']) > 5 or abs(after['x'] - before['x']) > 5, (before, after)
        p.screenshot(path=str(OUT / 'locpick-restaurant-map.png'), full_page=True)
        p.locator('#reg-rest-loc-pick').click()
        expect(p.locator('#reg-rest-loc-map')).to_be_hidden()
        assert not p.errors, p.errors
        p.context.close()
        return 'map opens, click and drag fill lat/lng, typing moves the pin, map closes'
    check('restaurant sign-up: Pick on map', restaurant_map)

    def denied():
        p = new_page(browser)  # no permission -> denied
        open_signup(p, 'Restaurant owner')
        lat0 = p.locator('#reg-rest-lat').input_value()
        p.locator('#reg-rest-loc-locate').click()
        expect(p.locator('#register-panel')).to_contain_text('Use "Pick on map" or type the numbers.')
        expect(p.locator('#reg-rest-loc-locate')).to_be_enabled()
        assert p.locator('#reg-rest-lat').input_value() == lat0
        assert not p.errors, p.errors
        p.context.close()
        return 'clear message, values unchanged, button usable again'
    check('sign-up: location permission denied', denied)

    def mobile():
        p = new_page(browser, width=390)
        open_signup(p, 'Customer')
        p.locator('#reg-loc-pick').click()
        expect(p.locator('#reg-loc-map')).to_be_visible()
        fits(p)
        p.screenshot(path=str(OUT / 'locpick-mobile.png'), full_page=True)
        assert not p.errors, p.errors
        p.context.close()
        return 'no sideways scroll at 390 px'
    check('phone width: map fits', mobile)

    def admin_dialog():
        p = new_page(browser, permissions=['geolocation'], geolocation=FAKE)
        p.goto(BASE + '/#/login')
        p.evaluate('sessionStorage.clear()')
        p.reload()
        p.locator('#login-email').fill('admin@tomato.test')
        p.locator('#login-password').fill(admin_password())
        p.locator('#login-panel button[type=submit]').click()
        expect(p.locator('#who')).to_contain_text('admin@tomato.test')
        p.get_by_role('tab', name=re.compile('^Restaurants')).click()
        p.locator('#admin-restaurants-panel').get_by_role('button', name='+ Add restaurant').click()
        p.locator('#ar-loc-locate').click()
        expect(p.locator('#ar-lat')).to_have_value('23.022500')
        expect(p.locator('#ar-lng')).to_have_value('72.571400')
        p.locator('#ar-loc-pick').click()
        expect(p.locator('#ar-loc-map')).to_be_visible()
        expect(p.locator('#ar-loc-map .leaflet-marker-icon')).to_have_count(1)
        p.screenshot(path=str(OUT / 'locpick-admin.png'))
        assert not p.errors, p.errors
        p.context.close()
        return 'GPS fills the admin form, map opens with the pin there (nothing submitted)'
    check('admin Add restaurant: location helpers', admin_dialog)

    browser.close()

fails = [r for r in results if not r[0]]
print({'PASS': len(results) - len(fails), 'FAIL': len(fails)})
sys.exit(1 if fails else 0)
