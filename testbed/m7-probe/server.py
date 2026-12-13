from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread
import json

class Echo(BaseHTTPRequestHandler):
    def do_POST(self):
        data = self.rfile.read(int(self.headers['Content-Length']))
        if self.server.server_port == 17322:
            print(self.headers.get('Origin'), data.decode(), flush=True)
        self.send_response(200)
        self.end_headers()

    def do_GET(self):
        body = b"""<script>
        history.pushState({}, "", "/probe");
        fetch("/form", {method:"POST",body:new URLSearchParams({id:"0007"})});
        fetch("/json", {method:"POST",body:JSON.stringify({id:7})});
        </script>"""
        self.send_response(200)
        self.send_header('Content-Type', 'text/html')
        self.end_headers()
        self.wfile.write(body)

Thread(target=ThreadingHTTPServer(('127.0.0.1', 18090), Echo).serve_forever, daemon=True).start()
ThreadingHTTPServer(('127.0.0.1', 17322), Echo).serve_forever()
