"""Local-only mock shop and independent response-ID ledger for the M5 measurement."""
import argparse
import itertools
import json
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

BASE = '/shop/measure/'
ORIGIN = 'http://shop.mock:8090'
LEDGER = 'http://127.0.0.1:8092/'
lock = threading.Lock()
ids = itertools.count(1)


def record(row):
    with lock, logfile.open('a', encoding='utf-8') as stream:
        print(json.dumps(row, ensure_ascii=False), file=stream)


def listing():
    links = ''.join(f'<p><a id="item{i}" href="{BASE}item/{i}">Order {i}</a></p>'
                    for i in range(1, 7))
    return f'''<h1>Orders</h1>{links}
    <p><a id="next" href="{BASE}page/2">Next page</a></p>
    <form action="{BASE}search"><label for="keyword">Keyword</label>
    <input id="keyword" name="q"><button id="search">Search</button></form>
    <p><a id="account" href="{BASE}account" target="_blank" rel="opener">Account tab</a>
    <button id="cart">Cart view</button></p>
    <script>
    document.querySelector('#cart').onclick = () => {{
      history.pushState({{}}, '', '#/cart');
      document.querySelector('h1').textContent = 'Cart';
      const route = 'TOP > Sign in > Cart view';
      call('cart/view', route);
      let ticks = 0;
      const timer = setInterval(() => {{
        call('cart/count', route);
        if (++ticks === 4) clearInterval(timer);
      }}, 1700);
    }};
    </script>'''


def item(number):
    return f'''<h1>Order {number}</h1>
    <p><button id="bundle">Load details</button>
    <button id="put">Replace order</button>
    <button id="patch">Edit status</button>
    <button id="delete">Remove order</button></p>
    <p><button id="twins">Parallel twins</button>
    <button id="late">Refresh later</button>
    <button id="quick">Quick check</button></p>
    <output id="status"></output>
    <script>
    const root = 'TOP > Sign in > Order {number} > ';
    const item = 'orders/{number}/';
    const bind = (id, action) => document.getElementById(id).onclick =
      event => action(root + event.currentTarget.textContent);
    bind('bundle', route => ['summary', 'prices', 'stock'].forEach(api => call(item + api, route)));
    bind('put', route => call(item + 'state', route, 'PUT', {{quantity: 2}}));
    bind('patch', route => call(item + 'state', route, 'PATCH', {{status: 'ready'}}));
    bind('delete', route => call(item + 'state', route, 'DELETE'));
    bind('twins', route => {{ call(item + 'twin', route); call(item + 'twin', route); }});
    bind('late', route => setTimeout(() => call(item + 'refresh', route), 850));
    bind('quick', route => call(item + 'check', route));
    </script>'''


def page(content):
    return f'''<!doctype html><html lang="en"><meta charset="utf-8">
    <title>M5 Measurement Shop</title>
    <link rel="icon" href="data:,">
    <style>body{{font: 20px sans-serif; margin: 3em}} button,input{{font: inherit}} a,button{{margin-right: .5em}}</style>
    <script>
    async function call(path, route, method = 'GET', body) {{
      const options = {{method, cache: 'no-store'}};
      if (body) {{
        options.headers = {{'Content-Type': 'application/json'}};
        options.body = JSON.stringify(body);
      }}
      const response = await fetch('{BASE}api/' + path, options);
      await response.text();
      if (!response.ok) throw new Error('shop: ' + response.status);
      await fetch('{LEDGER}', {{
        method: 'POST', body: JSON.stringify({{kind: 'origin',
          id: Number(response.headers.get('X-Mock-Response-Id')), route}})
      }});
      const output = document.getElementById('status');
      if (output) output.value = method + ' ' + path + ' — ' + response.status;
    }}
    </script>{content}'''.encode()


class Shop(BaseHTTPRequestHandler):
    def handle_request(self):
        request = urlsplit(self.path)
        path = request.path.removeprefix(BASE)
        body = self.rfile.read(int(self.headers.get('Content-Length', 0)))
        cookies = self.headers.get('Cookie', '')
        mime = 'text/html; charset=utf-8'
        cookie = False
        redirect = False
        if self.command == 'GET' and path == '':
            content = page(f'''<h1>Mock Shop Sign In</h1><form method="post" action="{BASE}orders">
            <input aria-label="User" name="user" value="demo" required><button id="login">Sign in</button></form>''')
        elif self.command == 'POST' and path == 'orders' and parse_qs(body.decode()).get('user') == ['demo']:
            content, cookie, redirect = b'', True, True
        elif 'measure=demo' not in cookies or not request.path.startswith(BASE):
            self.send_error(404)
            return
        elif path == 'orders':
            content = page(listing())
        elif path in {f'item/{i}' for i in range(1, 7)}:
            content = page(item(int(path.split('/')[-1])))
        elif path == 'page/2':
            content = page('<h1>Page 2</h1><p>More orders</p>')
        elif path == 'search':
            content = page('<h1>Search results</h1><p>Matching orders</p>')
        elif path == 'account':
            content = page('''<h1>Account</h1><button id="account-data"
            onclick="call('account/profile', 'TOP > Sign in > Account tab > Account details')">
            Account details</button><output id="status"></output>''')
        elif path.startswith('api/'):
            mime = 'application/json'
            content = b'{"ok":true}'
        else:
            self.send_error(404)
            return
        response_id = next(ids)
        record({'kind': 'server', 'id': response_id, 'method': self.command,
                'url': ORIGIN + self.path, 'referer': self.headers.get('Referer', ''),
                'time': time.time_ns() // 1_000_000})
        if path.endswith('/twin'):
            time.sleep(0.25)
        self.send_response(303 if redirect else 200)
        if redirect:
            self.send_header('Location', BASE + 'orders')
        self.send_header('Content-Type', mime)
        self.send_header('Content-Length', str(len(content)))
        self.send_header('Cache-Control', 'private, max-age=600' if path == 'orders' and not redirect else 'no-store')
        self.send_header('X-Mock-Response-Id', str(response_id))
        if cookie:
            self.send_header('Set-Cookie', f'measure=demo; Path={BASE}; SameSite=Lax')
        self.end_headers()
        self.wfile.write(content)

    do_GET = do_POST = do_PUT = do_PATCH = do_DELETE = handle_request


class Ledger(BaseHTTPRequestHandler):
    def do_POST(self):
        record(json.loads(self.rfile.read(int(self.headers['Content-Length']))))
        self.send_response(204)
        self.send_header('Access-Control-Allow-Origin', ORIGIN)
        self.end_headers()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('ledger', type=Path)
    args = parser.parse_args()
    logfile = args.ledger
    logfile.touch(exist_ok=False)
    threading.Thread(target=ThreadingHTTPServer(('127.0.0.1', 8092), Ledger).serve_forever,
                     daemon=True).start()
    ThreadingHTTPServer(('127.0.0.1', 8090), Shop).serve_forever()
