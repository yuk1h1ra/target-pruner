import base64
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit

SSO = '--sso' in sys.argv
M7 = '--m7' in sys.argv
M5 = '--m5' in sys.argv or M7
PIXEL = base64.b64decode('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/X2cAAAAASUVORK5CYII=')
HOME = '''<!doctype html><html lang="ja"><meta charset="utf-8"><title>Mock Shop</title>
<h1>模擬ショップ</h1>
<form action="/shop/search"><label>検索語 <input name="q"></label><button>検索</button></form>
<ul><li>注文 41 <a href="/shop/orders/41">詳細</a> <button class="cancel" data-id="41">キャンセル</button>
<li>注文 42 <a href="/shop/orders/42">詳細</a> <button class="cancel" data-id="42">キャンセル</button></ul>
<button id="product">商品詳細（API 3 本）</button>
<button id="spa">カートへ</button>
<output id="cart"></output>
<a href="http://sso.mock:8091/signin" target="_blank" rel="noopener">SSO</a>
<script>
document.querySelectorAll('.cancel').forEach(button => button.onclick = () =>
  fetch('/shop/orders/' + button.dataset.id, {method:'DELETE'}));
product.onclick = () => Promise.all(['/shop/products/41','/shop/delay/2','/shop/delay/8'].map(url => fetch(url)));
spa.onclick = () => { history.pushState({}, '', '/shop/#cart'); };
setInterval(async () => { cart.value = await (await fetch('/shop/cart/count')).text(); }, 5000);
</script>'''.encode('utf-8')

M5_HOME = '''<!doctype html><html lang="en"><meta charset="utf-8"><title>M5 Mock Shop</title>
<h1>M5 Mock Shop</h1>
<p><button id="product">Product APIs</button> <button id="twins">Parallel twins</button></p>
<p><a href="/shop/account" target="_blank" rel="opener">Account tab</a></p>
<p><a href="/shop/orders/41">Orders</a> <button id="spa">Cart view</button></p>
<form action="/shop/search"><label for="keyword">Keyword</label> <input id="keyword" name="q">
<button class="search" type="submit"><svg width="16" height="16" aria-hidden="true"><circle cx="7" cy="7" r="5"
fill="none" stroke="black"/><path d="M11 11l4 4" stroke="black"/></svg></button></form>
<p><button id="direct">Direct API</button></p>
<script>
product.onclick = () => ['/shop/products/41','/shop/delay/2','/shop/delay/8'].forEach(url => fetch(url));
twins.onclick = () => { fetch('/shop/twin?id=1'); fetch('/shop/twin?id=1'); };
spa.onclick = () => { history.pushState({}, '', '/shop/#/cart'); fetch('/shop/cart/view'); };
direct.onclick = () => fetch('http://127.0.0.1:8090/shop/direct?id=1');
setInterval(() => fetch('/shop/cart/count'), 15000);
</script>'''.encode('utf-8')


def m5_page(path):
    if path == '/shop/':
        if M7:
            return M5_HOME.replace(b'<p><button id="direct">', b'''<p>
<a href="http://sso.mock:8091/signin?app=shop" target="_blank" rel="opener">SSO tab</a>
<button onclick="fetch('/shop/reconnect?resume=1')">Reconnect API</button>
<button onclick="setTimeout(() => fetch('/shop/late?from=timer'), 1200)">Delayed API</button>
<button onclick="fetch('/shop/now?from=button')">Immediate API</button></p>
<p><button id="direct">''').replace(
                b'<button id="direct">Direct API</button>',
                b'<a id="direct" href="http://127.0.0.1:8090/shop/direct?id=1" target="_blank" rel="opener">Direct API</a>').replace(
                b"direct.onclick = () => fetch('http://127.0.0.1:8090/shop/direct?id=1');", b'').replace(
                b"fetch('/shop/cart/view');", b"""fetch('/shop/cart/view');
  let count = 0;
  const timer = setInterval(() => {
    fetch('/shop/cart/count?poll=' + ++count);
    if (count === 3) clearInterval(timer);
  }, 1000);""").replace(b"setInterval(() => fetch('/shop/cart/count'), 15000);", b'')
        return M5_HOME
    if path == '/shop/account':
        return b'<h1>Account</h1><button onclick="fetch(\'/shop/account/data\')">Account data</button>'
    if path == '/shop/orders/41':
        return b'<h1>Orders</h1><button onclick="history.back()">Back</button>'
    if path == '/shop/search':
        return b'<h1>Search results</h1><a href="/shop/">Shop home</a>'


class Shop(BaseHTTPRequestHandler):
    def handle_request(self):
        self.rfile.read(int(self.headers.get('Content-Length', 0)))
        path = urlsplit(self.path).path
        if path in ('/shop/delay/2', '/shop/delay/8'):
            time.sleep(int(path.rsplit('/', 1)[-1]))
        if M5 and (page := m5_page(path)) is not None:
            mime, body = 'text/html; charset=utf-8', page
        elif path == '/shop/' and not SSO:
            mime, body = 'text/html; charset=utf-8', HOME
        elif path == '/shop/download' and not SSO:
            mime, body = 'application/octet-stream', bytes(range(256)) * 12288
        elif path.startswith('/shop/image/') or path.endswith('.png'):
            mime, body = 'image/png', PIXEL
        elif SSO:
            mime, body = 'text/html; charset=utf-8', b'<h1>Mock SSO</h1>'
            if M7 and path == '/signin':
                body += b"""<button onclick="fetch('/session?app=shop')">SSO session</button>"""
        else:
            mime, body = 'application/json', b'{"ok":true}'
        self.send_response(200)
        self.send_header('Content-Type', mime)
        self.send_header('Content-Length', str(len(body)))
        self.send_header('Cache-Control', 'no-store')
        if M5 and path == '/shop/direct':
            self.send_header('Access-Control-Allow-Origin', 'http://shop.mock:8090')
        self.end_headers()
        if self.command != 'HEAD':
            self.wfile.write(body)

    do_GET = do_POST = do_PUT = do_PATCH = do_DELETE = do_HEAD = do_OPTIONS = handle_request


if __name__ == '__main__':
    ThreadingHTTPServer(('0.0.0.0', 8091 if SSO else 8090), Shop).serve_forever()
