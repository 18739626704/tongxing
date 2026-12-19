"""Offline Chromium checks. Only exercise the disposable local database started here."""
from pathlib import Path
import os
import secrets
import socket
import subprocess
import time
import urllib.request

from playwright.sync_api import sync_playwright


def exercise(browser, url, initial):
    errors = []
    password = secrets.token_hex(16)
    def make(w=390, h=815, admin=False, lat=1.0):
        page = browser.new_page(viewport={'width': w, 'height': h}, permissions=['geolocation'],
                                geolocation={'latitude': lat, 'longitude': 1, 'accuracy': 8})
        page.set_default_timeout(9000)
        page.on('pageerror', lambda e: errors.append(str(e)))
        page.route('https://tile.openstreetmap.org/**', lambda r: r.abort())
        page.goto(url + ('/admin/' if admin else '/app/'))
        return page

    def check_width(page):
        assert page.evaluate('document.documentElement.scrollWidth <= innerWidth')

    def sign(page, user):
        page.click('#toggle')
        page.fill('[name=username]', user)
        page.fill('#login [name=password]', password)
        page.check('#agree')
        page.click('#enter')
        page.wait_for_selector('#hub')

    def click(page, label):
        page.get_by_text(label, exact=True).first.click()

    p = make()
    q = make(360, 720, lat=1.008)
    sign(p, 'test_a')
    click(p, '生成邀请码')
    code = p.locator('#content h2').last.inner_text()
    sign(q, 'test_b')
    click(q, '输入邀请码')
    q.fill('#content input', code)
    click(q, '确认绑定')
    q.wait_for_selector('.person')
    p.click('#close')
    p.click('#sync')
    for page in (p, q):
        click(page, '共享我的位置')
        page.locator('#gps').filter(has_text='网页定位中').wait_for()
    p.click('#sync')
    p.wait_for_selector('.pin.other')
    p.wait_for_selector('#tiles')
    check_width(p)
    assert p.evaluate("async()=>!!(await navigator.serviceWorker.getRegistration('/app/'))")
    # Choose a date explicitly to work around midnight in Asia/Shanghai.
    date = p.evaluate("""async()=>{
        const key=(await api('/sharing')).shareKey;
        const start=Date.now()-1800000;
        const base=dateString(start)===dateString(start+530000)?start:start-600000;
        for(const offset of [0,10,20,500,510,520,530]) {
            await api('/positions','POST',{id:crypto.randomUUID(),shareKey:key,
                latitude:1+offset/40000,longitude:1,accuracy:8,battery:-1,charging:false,
                recordedAt:base+offset*1000});
        }
        return dateString(base);
    }""")
    p.click('[data-page=chat]')
    p.fill('#send input', '你好 <b>同行</b>')
    p.click('#send button')
    p.wait_for_selector('.bubble')
    q.click('#sync')
    q.click('[data-page=chat]')
    q.wait_for_selector('.bubble')
    assert q.locator('.bubble b').count() == 0
    q.click('[data-page=activity]')
    q.click('[data-action=places]')
    q.fill('#content input', '家')
    click(q, '保存地点')
    click(q, '到达时提醒我')
    q.locator('#content .entry').filter(has_text='取消提醒').wait_for()
    q.click('#close')
    q.click('[data-page=route]')
    q.click('[data-action=partner]')
    q.fill('#date', date)
    q.wait_for_selector('.segment.gap')
    q.click('[data-action=play]')
    q.wait_for_timeout(500)
    assert int(q.input_value('#seek')) > 0
    check_width(q)
    q.click('[data-page=chat]')
    q.click('#chat [data-action=sos]')
    click(q, '确认发送求助')
    q.wait_for_selector('.sos')
    p.click('#sync')
    p.click('[data-page=activity]')
    click(p, '告诉对方我已看到')
    p.locator('.sos').filter(has_text='已查看').first.wait_for()
    q.click('#sync')
    q.locator('.sos').filter(has_text='已查看').first.wait_for()
    p.click('[data-page=me]')
    p.fill('#profile input', '<hello>')
    p.click('#profile button')
    p.locator('#account h2').filter(has_text='<hello>').wait_for()
    p.click('[data-action=logout]')
    p.wait_for_selector('#login')

    admin = make(1260, 840, True)
    for pw in (initial, password):
        admin.fill('#login [name=username]', 'admin')
        admin.fill('#login [name=password]', pw)
        admin.click('#login button')
        if pw == initial:
            admin.fill('[name=currentPassword]', initial)
            admin.fill('[name=newPassword]', password)
            admin.fill('[name=confirmation]', password)
            admin.click('#password-form button')
    admin.wait_for_selector('#metrics button')
    assert admin.locator('#hours button').count() == 24
    admin.click('#accounts button')
    admin.click('#jump-partner')
    admin.locator('#person-name').filter(has_text='test_b').wait_for()
    admin.click('#jump-partner')
    admin.locator('#person-name').filter(has_text='test_a').wait_for()
    admin.click('[data-detail-tab=route]')
    admin.fill('#route-date', date)
    admin.click('#gaps')
    assert admin.locator('#timeline-items li:visible:not([data-kind=gap])').count() == 0
    admin.set_viewport_size({'width': 360, 'height': 740})
    check_width(admin)
    admin.click('#return-summary')
    admin.click('[data-filter=DELAYED]')
    admin.locator('#list-status').filter(has_text='没有符合条件').wait_for()
    admin.click('#nav-audit')
    admin.wait_for_selector('#audit tr')
    assert admin.locator('#audit tr').filter(has_text='查看足迹').count() in (1, 2)
    assert not errors, errors


if __name__ == '__main__':
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        port = sock.getsockname()[1]
    jar, = Path('target').glob('tongxing-server-*.jar')
    h2 = next(Path.home().glob('.m2/repository/com/h2database/h2/*/h2-[0-9]*.jar'))
    url = 'http://127.0.0.1:' + str(port)
    initial = secrets.token_hex(16)
    server = subprocess.Popen([
        'java', '-Dloader.path=' + str(h2), '-cp', str(jar),
        'org.springframework.boot.loader.launch.PropertiesLauncher',
        '--server.port=' + str(port), '--server.address=127.0.0.1'],
        env={'PATH': os.environ['PATH'], 'SECURE_COOKIE': 'false',
             'DB_URL': 'jdbc:h2:mem:browser;MODE=MySQL;DB_CLOSE_DELAY=-1',
             'DB_USER': 'sa', 'DB_PASSWORD': '', 'ADMIN_INITIAL_PASSWORD': initial})
    try:
        local = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        for _ in range(150):
            if server.poll() is not None:
                raise RuntimeError('test server stopped')
            try:
                with local.open(url + '/api/health', timeout=2):
                    break
            except OSError:
                time.sleep(.2)
        else:
            raise RuntimeError('test server timeout')
        with sync_playwright() as t:
            chromium = t.chromium.launch(executable_path=os.environ.get('TEST_CHROMIUM'))
            exercise(chromium, url, initial)
            chromium.close()
        print('Web and admin browser checks passed')
    finally:
        server.terminate()
        server.wait(timeout=15)
