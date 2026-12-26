"""Rider "Use my location" button: granted, denied, and the map click still works.

Usage:  python sim/ui-e2e/locate.py --out <screenshot dir> [--base http://localhost:8081]
Uses the demo account rider3@tomato.test (password Demo@12345) and leaves it offline.
"""
import argparse, json, pathlib, sys

from playwright.sync_api import sync_playwright, expect

ap = argparse.ArgumentParser()
ap.add_argument('--base', default='http://localhost:8081')
ap.add_argument('--out', required=True)
args = ap.parse_args()
BASE = args.base.rstrip('/')
OUT = pathlib.Path(args.out)
OUT.mkdir(parents=True, exist_ok=True)
WHO, PW = 'rider3', 'Demo@12345'
FAKE = {'latitude': 23.0225, 'longitude': 72.5714}  # somewhere far from the demo start point
results = []


def check(name, fn):
    try:
        note = fn() or ''
        results.append((True, name, note))
        print('PASS', name, note)
    except Exception as e:  # noqa: BLE001 - report and continue
        results.append((False, name, str(e)[:300]))
        print('FAIL', name, str(e)[:300])


def login(browser, **ctx):
    page = browser.new_context(viewport={'width': 1280, 'height': 900}, **ctx).new_page()
    page.set_default_timeout(15000)
    page.errors = []
    page.on('pageerror', lambda e: page.errors.append(str(e)))
    page.goto(BASE + '/')
    page.locator('#login-email').fill(WHO + '@tomato.test')
    page.locator('#login-password').fill(PW)
    page.locator('#login-panel button[type=submit]').click()
    expect(page.locator('#who')).to_contain_text(WHO + '@tomato.test')
    expect(page.locator('#rider-locate')).to_be_visible()
    return page


def location_posts(page):
    sent = []
    page.on('request', lambda r: sent.append(json.loads(r.post_data or '{}'))
            if r.method == 'POST' and r.url.endswith('/location') else None)
    return sent


with sync_playwright() as pw:
    browser = pw.chromium.launch()

    def granted():
        p = login(browser, permissions=['geolocation'], geolocation=FAKE)
        sent = location_posts(p)
        p.get_by_role('button', name='Go online').click()
        expect(p.get_by_role('button', name='Online (click to go offline)')).to_be_visible()
        p.locator('#rider-locate').click()
        expect(p.locator('.toast').last).to_contain_text('Moved to your location')
        expect(p.get_by_text('23.0225, 72.5714')).to_be_visible()
        p.wait_for_timeout(1500)
        assert any(abs(b.get('lat', 0) - 23.0225) < 1e-4 and abs(b.get('lng', 0) - 72.5714) < 1e-4 for b in sent), sent
        p.screenshot(path=str(OUT / 'locate-granted.png'))
        p.reload()
        expect(p.get_by_text('23.0225, 72.5714')).to_be_visible()  # kept for the tab
        p.get_by_role('button', name='Online (click to go offline)').click()
        assert not p.errors, p.errors
        p.context.close()
        return 'position shown, pinged while online, kept after reload'
    check('granted: rider moves to the device position and it is sent', granted)

    def denied():
        p = login(browser)  # no permission granted -> the browser denies
        before = p.locator('#view').inner_text()
        sent = location_posts(p)
        p.locator('#rider-locate').click()
        expect(p.locator('.toast').last).to_contain_text('Click the map to move the rider instead')
        expect(p.locator('#rider-locate')).to_be_enabled()
        assert not sent, sent  # offline and denied: nothing sent
        assert '23.0225' not in p.locator('#view').inner_text() or '23.0225' in before
        p.screenshot(path=str(OUT / 'locate-denied.png'))
        assert not p.errors, p.errors
        p.context.close()
        return 'error toast, button usable again, nothing sent'
    check('denied: clear message, nothing changes', denied)

    def map_click():
        p = login(browser)
        pos = p.locator('#view').get_by_text('Position:')
        old = pos.inner_text()
        box = p.locator('.mapcard .map').bounding_box()
        p.mouse.click(box['x'] + box['width'] * 0.3, box['y'] + box['height'] * 0.3)
        p.wait_for_timeout(500)
        assert pos.inner_text() != old, (old, pos.inner_text())
        assert not p.errors, p.errors
        p.context.close()
        return 'map click still moves the rider'
    check('map click still works', map_click)

    browser.close()

fails = [r for r in results if not r[0]]
print({'PASS': len(results) - len(fails), 'FAIL': len(fails)})
sys.exit(1 if fails else 0)
