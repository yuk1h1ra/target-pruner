import csv
import http.client
import json
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path


def json_body(value):
    return 'application/json', json.dumps(value).encode()


def multipart(boundary, name, content):
    body = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{name}"\r\n'
            f'Content-Type: application/octet-stream\r\n\r\n{content}\r\n'
            f'--{boundary}\r\nContent-Disposition: form-data; name="title"\r\n\r\n{name}\r\n'
            f'--{boundary}--\r\n').encode()
    return f'multipart/form-data; boundary="{boundary}"', body


FORM = 'application/x-www-form-urlencoded'
XML = 'application/xml'
PAYLOADS = {
    '15': (FORM, b'action=add&id=41'), '16': (FORM, b'id=42&action=add'), '17': (FORM, b'action=remove&id=42'),
    '18': json_body({'items': [{'id': 1, 'name': 'shoe'}], 'action': 'add'}),
    '19': json_body({'action': 'add', 'items': [{'id': 2, 'name': 'bag'}, {'id': 3, 'name': 'hat'}]}),
    '20': json_body({'items': [{'id': 3, 'name': 'hat'}], 'action': 'remove'}),
    '21': json_body({'query': 'query Cart { cart }', 'variables': {'id': 1}}),
    '22': json_body({'query': '# comment\nquery Cart { cart }', 'operationName': 'Cart', 'variables': {'id': 2}}),
    '23': json_body({'query': '{ cart }'}),
    '24': json_body([{'query': 'query Cart { cart }'}, {'query': 'query Orders { orders }'}]),
    '25': json_body([{'query': 'query Orders { orders }'}, {'query': 'query Cart { cart }'}]),
    '28': multipart('fixture-A', 'a.txt', 'abc'), '29': multipart('fixture-B', 'b.txt', 'def'),
    '30': (XML, b'<cart>1</cart>'), '31': (XML, b'<cart>1</cart>'), '32': (XML, b'<cart>2</cart>'),
}


def send(row):
    proxy = http.client.HTTPConnection('127.0.0.1', 8080, timeout=20)
    step = row['step']
    headers = {'X-M3-Step': step}
    mime, body = PAYLOADS.get(step, (None, None))
    if mime:
        headers['Content-Type'] = mime
    try:
        proxy.request(row['method'], row['url'], body, headers)
        response = proxy.getresponse()
        response.read()
        print(step, row['method'], row['url'], response.status, flush=True)
        if response.status != 200:
            raise RuntimeError(f'Step {step}: HTTP {response.status}')
    finally:
        proxy.close()


if __name__ == '__main__':
    with (Path(__file__).parents[1] / 'answers' / 'same-request.csv').open(newline='') as source:
        rows = list(csv.DictReader(source))
    for row in rows[:32]:
        send(row)
    with ThreadPoolExecutor(max_workers=3) as pool:
        list(pool.map(send, rows[32:35]))
    send(rows[35])
    time.sleep(5)
    for row in rows[36:]:
        send(row)
