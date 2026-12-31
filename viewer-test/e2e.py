"""End-to-end: seeds the LIVE Supabase with a throwaway code, drives the viewer in headless Chromium, cleans up.
   python3 viewer-test/e2e.py   (screenshots -> viewer-test/shots/)"""
import json, os, urllib.error, random, secrets, subprocess, sys, time, urllib.request, uuid
from playwright.sync_api import sync_playwright
HERE = os.path.dirname(os.path.abspath(__file__)); ROOT = os.path.dirname(HERE)
URL = 'https://ysybxhlsmilfhhdjgtbo.supabase.co/rest/v1/rpc/'; KEY = 'sb_publishable_egyZtdlzZmDFADY34ob0qw_giJ7cjFC'
EXE = '/workspace/work/pw-browsers/chromium_headless_shell-1259/chrome-headless-shell-linux-arm64/chrome-headless-shell'
A = '23456789ABCDEFGHJKMNPQRSTUVWXYZ'
CODE = ''.join(secrets.choice(A) for _ in range(12)); FMT = '-'.join(CODE[i:i+4] for i in range(0, 12, 4))
def rpc(fn, body):
    r = urllib.request.Request(URL + fn, json.dumps(body).encode(), {'apikey': KEY, 'Authorization': 'Bearer ' + KEY, 'Content-Type': 'application/json'})
    return json.loads(urllib.request.urlopen(r, timeout=60).read() or 'null')
random.seed(3)
TAGS = [('ActivityManager', 1201), ('RelayLink', 4321), ('WearableService', 888), ('chatty', 99), ('SnooplogDemo', 2034)]
def line(i, lv=None, tag=None, msg=None):
    t, pid = tag or random.choice(TAGS)
    lv = lv or random.choice('VDDIIIIW')
    return f'12-30 18:{50 + i // 6000:02d}:{(i // 100) % 60:02d}.{i % 1000:03d}  {pid:>4}  {pid + 3:>4} {lv} {t}: {msg or "message number %d with some detail" % i}'
big = [line(i) for i in range(12000)]
big[11990] = line(11990, 'E', ('AndroidRuntime', 4321), 'FATAL EXCEPTION: main')
big[11991] = line(11991, 'E', ('AndroidRuntime', 4321), 'java.lang.IllegalStateException: Service not started yet, called from onStartCommand in RelayService.kt:212 and this line is long enough to need wrapping on a phone screen')
text = '\n'.join(big) + '\n'
chunks, cur = [], ''
for l in text.splitlines(True):
    if len((cur + l).encode()) > 192 * 1024: chunks.append(cur); cur = ''
    cur += l
chunks.append(cur)
s1 = str(uuid.uuid4()); s2 = str(uuid.uuid4())
rpc('snooplog_save_session', {'p_code': CODE, 'p_id': s1, 'p_title': 'Live \u00b7 Dec 30, 18:50', 'p_device': 'Samsung SM-R870', 'p_kind': 'live',
    'p_filters': 'All levels', 'p_line_count': len(big), 'p_chunk_count': len(chunks), 'p_complete': True})
for i, c in enumerate(chunks): rpc('snooplog_put_chunk', {'p_code': CODE, 'p_id': s1, 'p_seq': i, 'p_body': c})
small = '\n'.join(line(i, tag=TAGS[1]) for i in range(40)) + '\n'
rpc('snooplog_save_session', {'p_code': CODE, 'p_id': s2, 'p_title': 'Grab 500 \u00b7 Dec 30, 17:10', 'p_device': 'Samsung SM-R870', 'p_kind': 'snapshot',
    'p_filters': 'I+ \u00b7 app com.greywolf.relay', 'p_started_at': '2026-12-30T23:10:00Z', 'p_line_count': 40, 'p_chunk_count': 1, 'p_complete': True})
rpc('snooplog_put_chunk', {'p_code': CODE, 'p_id': s2, 'p_seq': 0, 'p_body': small})
print('seeded', FMT, len(chunks), 'chunks')

BASE = os.environ.get('BASE', 'http://127.0.0.1:8771/')   # BASE=https://ctrlaltdelete1244.github.io/snooplog/ tests the live site
srv = subprocess.Popen([sys.executable, '-m', 'http.server', '8771', '--bind', '127.0.0.1'], cwd=os.path.join(ROOT, 'viewer'), stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
time.sleep(1)
shots = os.path.join(HERE, 'shots'); os.makedirs(shots, exist_ok=True)
errors = []
try:
    with sync_playwright() as p:
        import urllib.parse as up
        px = os.environ.get('HTTPS_PROXY') or os.environ.get('https_proxy')
        proxy = None
        if px:
            u = up.urlparse(px)
            proxy = {'server': f'{u.scheme}://{u.hostname}:{u.port}', 'bypass': '127.0.0.1,localhost',
                     'username': up.unquote(u.username or ''), 'password': up.unquote(u.password or '')}
        b = p.chromium.launch(executable_path=EXE, args=['--no-sandbox'])
        # The sandbox's outbound proxy breaks Chromium's CORS preflights, so Supabase calls are relayed through
        # Python here (same request, same public key); the real browser talks to Supabase directly.
        CORS = {'access-control-allow-origin': '*', 'access-control-allow-headers': 'apikey,authorization,content-type',
                'access-control-allow-methods': 'POST,OPTIONS'}
        def relay(route, req):
            if req.method == 'OPTIONS': return route.fulfill(status=200, headers=CORS, body='')
            r = urllib.request.Request(req.url, req.post_data_buffer, {k: v for k, v in req.headers.items() if k.lower() in ('apikey', 'authorization', 'content-type')})
            try: resp = urllib.request.urlopen(r, timeout=60); code, body = resp.status, resp.read()
            except urllib.error.HTTPError as e: code, body = e.code, e.read()
            route.fulfill(status=code, headers=dict(CORS, **{'content-type': 'application/json'}), body=body)
        def relay_get(route, req):   # the live site's own files (GitHub Pages), same reason
            try:
                resp = urllib.request.urlopen(urllib.request.Request(req.url, headers={'User-Agent': 'Mozilla/5.0'}), timeout=60)
                route.fulfill(status=resp.status, headers={'content-type': resp.headers.get('content-type', 'text/plain')}, body=resp.read())
            except urllib.error.HTTPError as e: route.fulfill(status=e.code, body=e.read())
        ctx = b.new_context(viewport={'width': 1280, 'height': 800}, permissions=['clipboard-read', 'clipboard-write'])
        ctx.route('https://ysybxhlsmilfhhdjgtbo.supabase.co/**', relay)
        if BASE.startswith('https://'): ctx.route('https://ctrlaltdelete1244.github.io/**', relay_get)
        pg = ctx.new_page(); pg.on('pageerror', lambda e: errors.append(str(e))); pg.on('console', lambda m: m.type == 'error' and errors.append(m.text))
        pg.goto(BASE); pg.wait_for_selector('#codeInput')
        pg.screenshot(path=f'{shots}/01_enter.png')
        pg.fill('#codeInput', 'nope'); pg.click('#codeForm button'); assert 'isn' in pg.inner_text('#codeErr')
        pg.fill('#codeInput', CODE.lower()); pg.click('#codeForm button')
        pg.wait_for_selector('.session.active'); pg.wait_for_function('document.querySelectorAll(".row").length > 20', timeout=60000)
        assert pg.locator('.session').count() == 2
        assert pg.evaluate('localStorage.getItem("snooplog.code")') == CODE
        pg.wait_for_timeout(500); pg.screenshot(path=f'{shots}/02_desktop_session.png')
        # last line visible (scrolled to end) and virtualised (few DOM rows)
        assert pg.locator('.row').count() < 200, pg.locator('.row').count()
        assert 'RelayService.kt:212' in pg.inner_text('#logRows')
        # copy all
        pg.click('#copyAll'); clip = pg.evaluate('navigator.clipboard.readText()')
        assert clip == text, (len(clip), len(text))
        # level filter E+
        pg.click('.lv-E'); pg.wait_for_timeout(300)
        assert pg.inner_text('#copyAll').startswith('Copy 2 shown'), pg.inner_text('#copyAll')
        pg.screenshot(path=f'{shots}/03_errors_only.png')
        pg.click('.lv-V')
        # search + select two lines + copy selected
        pg.fill('#search', '/message number 1123\\d\\b/'); pg.wait_for_timeout(400)
        rows = pg.locator('.row'); assert rows.count() == 10, rows.count()
        rows.nth(0).click(); rows.nth(2).click(modifiers=['Shift'])
        assert pg.inner_text('#copySel') == 'Copy 3 selected'
        pg.click('#copySel'); clip = pg.evaluate('navigator.clipboard.readText()')
        assert clip.count('\n') == 3 and 'message number 11230' in clip and 'message number 11232' in clip, clip
        pg.screenshot(path=f'{shots}/04_search_selected.png')
        # download
        with pg.expect_download() as d: pg.click('#download')
        assert d.value.suggested_filename.startswith('snooplog-live-'), d.value.suggested_filename
        pg.fill('#search', '')
        # wrap
        pg.check('#wrapChk'); pg.wait_for_timeout(300); pg.screenshot(path=f'{shots}/05_wrap.png'); pg.uncheck('#wrapChk')
        # phone layout, opened from the watch QR link
        m = b.new_context(viewport={'width': 390, 'height': 844}, device_scale_factor=2, is_mobile=True, has_touch=True)
        m.route('https://ysybxhlsmilfhhdjgtbo.supabase.co/**', relay)
        if BASE.startswith('https://'): m.route('https://ctrlaltdelete1244.github.io/**', relay_get)
        mp = m.new_page(); mp.on('pageerror', lambda e: errors.append(str(e)))
        mp.goto(f'{BASE}#code={FMT}'); mp.wait_for_selector('.session')
        assert '#code' not in mp.url, mp.url
        mp.screenshot(path=f'{shots}/06_phone_list.png')
        mp.locator('.session').nth(1).click(); mp.wait_for_function('document.querySelectorAll(".row").length >= 40')
        mp.wait_for_timeout(300); mp.screenshot(path=f'{shots}/07_phone_session.png')
        mp.click('#backBtn'); assert mp.locator('.session').first.is_visible()
        # delete a session in the viewer
        pg.locator('.session').nth(1).click(); pg.wait_for_timeout(500)
        pg.once('dialog', lambda dl: dl.accept()); pg.click('#deleteSession'); pg.wait_for_timeout(1500)
        assert pg.locator('.session').count() == 1
        b.close()
    assert not errors, errors
    print('VIEWER E2E OK')
except Exception:
    print('page errors:', errors); raise
finally:
    srv.terminate()
    print('cleanup deleted', rpc('snooplog_delete_all', {'p_code': CODE}), 'sessions')
