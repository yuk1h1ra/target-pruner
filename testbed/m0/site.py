from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PAGE = b"""<!doctype html><meta charset="utf-8"><title>Target Pruner M0 fixture</title>
<h1>Target Pruner M0 fixture</h1>
<p><a href="/shop/link">Open link</a> | <a target="_blank" href="/shop/new">Open new tab</a></p>
<button id="methods">Send request bodies</button>
<button>Measure alarm</button>
<form action="/shop/form" method="post">
  <label>Search <input aria-label="Search" name="q" value="fixture"></label>
</form>
<iframe src="/shop/frame" title="Test frame"></iframe>
<script>
document.querySelector('#methods').onclick = async () => {
  for (const method of ['POST', 'PUT', 'PATCH', 'DELETE']) {
    await fetch('/shop/body/' + method, {
      method, body: JSON.stringify({method}), headers: {'Content-Type': 'application/json'}
    });
  }
};
</script>"""


class Site(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path in ("/", "/shop/"):
            content = PAGE
        else:
            content = ("<!doctype html><title>M0</title><p>" + self.path + "</p>").encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/html")
        self.send_header("Content-Length", str(len(content)))
        self.end_headers()
        self.wfile.write(content)

    def update(self):
        self.rfile.read(int(self.headers.get("Content-Length", "0")))
        self.send_response(204 if self.path != "/shop/form" else 303)
        if self.path == "/shop/form":
            self.send_header("Location", "/shop/submitted")
        self.end_headers()

    do_POST = do_PUT = do_PATCH = do_DELETE = update


ThreadingHTTPServer(("127.0.0.1", 8090), Site).serve_forever()
