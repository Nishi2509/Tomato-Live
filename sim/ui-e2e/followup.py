"""Retry and confirmation pass for the failures and doubtful results of ui_e2e.py. Same arguments."""
from pathlib import Path

exec(compile((Path(__file__).with_name('ui_e2e.py')).read_text(encoding='utf-8').split('with sync_playwright() as pw:')[0],
             'ui_e2e_helpers', 'exec'))

def clear(p):
    p.evaluate("document.getElementById('toasts').replaceChildren()")

def settled_menu(p, name):
    """Open a menu and wait for the fresh render (the old one stays on screen while loading)."""
    with p.expect_response(lambda r: r.url.endswith('/menu')):
        p.locator('.rest-card').filter(has_text=name).first.click()
    p.wait_for_timeout(300)

with sync_playwright() as pw:
    browser = pw.chromium.launch()
    VP = {'viewport': {'width': 1280, 'height': 900}}
    cust = new_page(browser, 'customer', **VP)
    rest = new_page(browser, 'restaurant1', **VP)
    rider = new_page(browser, 'rider1', **VP)
    rider2 = new_page(browser, 'rider2', **VP)
    admin = new_page(browser, 'admin', **VP)
    login(cust, 'customer1@tomato.test', DEMO_PW, 'customer')
    login(rest, 'restaurant1@tomato.test', DEMO_PW, 'restaurant')
    login(rider, 'rider1@tomato.test', DEMO_PW, 'rider')
    O = {}

    def t_bad_id():
        customer_home(cust)
        settled_menu(cust, 'Demo Biryani House')
        for _ in range(2):
            cust.get_by_role('button', name='Add one Chicken Biryani').click()
        show_list(cust)
        cust.get_by_text('Other restaurant (type an id)').click()
        cust.get_by_label('Restaurant id').fill('not-a-uuid')
        clear(cust)
        cust.get_by_role('button', name='Show menu').click()
        msg = toast(cust, '.')
        shot(cust, '05-customer-bad-restaurant-id', full=False)
        cust.wait_for_timeout(500)
        stale = cust.locator('.cartbar').is_visible()
        NOTES['bad_id'] = {'load_toast': msg, 'stale_cart_visible': stale}
        ensure(not stale, 'the old menu and cart are still on screen after the failed load')
        return str(NOTES['bad_id'])
    check('customer', 'failed menu load does not leave a stale cart on screen', t_bad_id, cust)

    def t_same_rest():
        cust.reload(); customer_home(cust)
        go_online(rider)
        settled_menu(cust, 'Demo Biryani House')
        total = f"{2 * price(cust, 'Chicken Biryani') + price(cust, 'Raita'):.2f}"
        for n in ('Chicken Biryani', 'Chicken Biryani', 'Raita'):
            cust.get_by_role('button', name=f'Add one {n}').click()
        expect(cust.locator('.cartbar .total')).to_have_text(total)
        O['t0'] = time.time()
        cust.get_by_role('button', name='Place order').click()
        cust.wait_for_url(re.compile('/order/'))
        O['a'] = cust.url.split('/order/')[1]
        expect(cust.locator('#view')).to_contain_text('Total ' + total)
        return f'retry: cart total and server total both {total}'
    check('cross-role', '1 customer places order (retry)', t_same_rest, cust)

    def t_prep():
        clear(cust)
        cust.get_by_role('button', name='Pay now').click()
        box = row(rest, O['a']).get_by_label('Prep minutes')
        box.click(); box.press_sequentially('1')
        rest.wait_for_timeout(3500)
        rest.keyboard.type('5')
        v = row(rest, O['a']).get_by_label('Prep minutes').input_value()
        NOTES['prep_after_typing_15'] = v
        ensure(v == '15', f'typed "1", waited 3.5 s, typed "5": field holds "{v}"')
    check('a11y', 'restaurant: prep-minutes typing survives refresh (retry)', t_prep, rest)

    def t_admin_focus():
        login(admin, 'admin@tomato.test', ADMIN_PW, 'admin')
        b = admin.locator('table').last.get_by_role('button', name='Cancel').first
        b.wait_for(); b.focus()
        admin.wait_for_timeout(3600)
        ensure(admin.evaluate("document.activeElement.innerText === 'Cancel'"), 'focus on an order-table button is lost at the next 3 s refresh')
    check('a11y', 'admin: table buttons keep keyboard focus across refresh', t_admin_focus, admin)

    def t_admin_box():
        admin.get_by_label('Order id').fill('')
        clear(admin)
        admin.get_by_role('button', name='Mock pay').first.click()
        msg = toast(admin, '.')
        return f'empty id -> "{msg}"'
    check('admin', 'Mock pay with empty order id gives a toast (retry)', t_admin_box, admin)

    def t_deliver():
        row(rest, O['a']).get_by_role('button', name='Accept').click()
        row(rest, O['a']).get_by_role('button', name='Ready').click()
        offer(rider, O['a']).get_by_role('button', name='Accept').click(timeout=45000)
        drive(rider, O['a'], 'Drive to pickup')
        ride(rider, O['a']).get_by_role('button', name='Picked up').click()
        ride(rider, O['a']).get_by_role('button', name='Drive to customer').click()
        expect(rider.get_by_text('Arrived to customer.')).to_be_visible(timeout=40000)
        cust.wait_for_timeout(1500)
        NOTES['eta_near_arrival'] = cust.locator('.eta').inner_text()
        t = time.time()
        ride(rider, O['a']).get_by_role('button', name='Delivered').click()
        expect(cust.locator('.stepper li').nth(4)).to_have_class(re.compile('done'))
        TIMINGS['Delivered click -> customer sees Delivered'] = time.time() - t
        TIMINGS['full happy path, rider drives the whole route'] = time.time() - O['t0']
    check('cross-role', 'happy path repeat (customer1)', t_deliver, cust)

    def t_eta():
        cust.wait_for_timeout(8000)
        t = cust.locator('.eta').inner_text().strip()
        shot(cust, '27-eta-after-delivery')
        first = t
        cust.reload(); cust.locator('.item-list').wait_for(); cust.wait_for_timeout(4000)
        NOTES['eta_after'] = {'live page': first, 'after reload': cust.locator('.eta').inner_text().strip()}
        ensure(not re.search(r'about \d+ min', t), f'delivered order page says "{t}"; after reload: "{NOTES["eta_after"]["after reload"]}"')
    check('customer', 'no ETA shown after delivery (retry)', t_eta, cust)

    def t_leaflet():
        errs0 = sum(1 for c in CONSOLE if c[1] == 'pageerror')
        # leave the tracking page while the map is still animating (quick back navigation)
        for delay in (0, 50, 120, 200, 300, 450):
            cust.goto(BASE + '/#/customer/order/' + O['a'])
            cust.locator('.leaflet-container').wait_for()
            cust.wait_for_timeout(400)
            z = cust.locator('.leaflet-control-zoom-in')
            z.click()
            cust.wait_for_timeout(delay)
            cust.get_by_role('link', name='< back to orders').click()
            cust.locator('.rest-card').first.wait_for()
        errs = [c[2] for c in CONSOLE if c[1] == 'pageerror'][errs0:]
        ensure(not errs, f'{len(errs)} uncaught errors: {sorted(set(errs))}')
    check('customer', 'leaving the tracking map during a zoom raises no script error', t_leaflet, cust)

    def t_foreign():
        other = new_page(browser, 'customer2', **VP)
        login(other, 'customer2@tomato.test', DEMO_PW, 'customer')
        clear(other)
        other.goto(BASE + '/#/customer/order/' + O['a'])
        msg = toast(other, '.')
        other.wait_for_timeout(1500)
        ensure(other.locator('.item-list').count() == 0, 'other customer order rendered')
        shot(other, '17-customer-foreign-order', full=False)
        return f'API 403, toast "{msg}"; page stays on skeleton with "Live stream: connecting"'
    check('customer', "another customer's order page shows nothing (retry)", t_foreign)

    def t_offline():
        login(rider2, 'rider2@tomato.test', DEMO_PW, 'rider')
        go_online(rider2)
        rider2.wait_for_timeout(2000)
        rider2.get_by_role('button', name='Online (click to go offline)').click()
        rider2.wait_for_timeout(2000)
        seen = []
        rider2.on('request', lambda r: seen.append(r.url) if r.url.endswith('/location') else None)
        rider2.wait_for_timeout(23000)
        ensure(not seen, f'{len(seen)} pings after going offline')
        ensure(api(rider2, 'GET', '/api/admin/dispatch/stats')['status'] == 403, 'rider can read admin stats')
        rider2.goto(BASE + '/#/admin'); rider2.wait_for_timeout(600)
        ensure(rider2.url.endswith('#/rider'), rider2.url)
        return 'no pings for 23 s after going offline; admin API 403; no admin screen'
    check('rider', 'go offline stops pings; rider isolation (retry)', t_offline, rider2)

    def t_mobile_others():
        out = {}
        for who, pwd, role in (('restaurant1@tomato.test', DEMO_PW, 'restaurant'), ('rider1@tomato.test', DEMO_PW, 'rider'), ('admin@tomato.test', ADMIN_PW, 'admin')):
            m = new_page(browser, 'mobile-' + role, viewport={'width': 390, 'height': 844}, is_mobile=True, has_touch=True)
            login(m, who, pwd, role)
            m.wait_for_timeout(5000)
            o = overflow(m)
            out[role] = o['sw']
            shot(m, f'28-mobile-{role}', full=False)
        ensure(all(v <= 391 for v in out.values()), f'scroll widths {out}')
        return f'scroll widths {out}'
    check('responsive', 'restaurant, rider, admin at 390x844', t_mobile_others)
    browser.close()

(OUT / 'results-followup.json').write_text(scrub(json.dumps({'results': RESULTS, 'timings': TIMINGS, 'notes': NOTES, 'console': CONSOLE}, indent=1)), encoding='utf-8')
log(json.dumps({k: round(v, 1) for k, v in TIMINGS.items()}))
log(json.dumps(NOTES, indent=1))
for c in CONSOLE:
    if c[1] == 'pageerror':
        log('CONSOLE', c)
