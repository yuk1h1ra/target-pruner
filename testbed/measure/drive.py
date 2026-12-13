"""Drive trusted clicks, Enter, tabs and Back in the Docker Firefox via Marionette."""
import argparse
import json
import socket
import time
from pathlib import Path


class Firefox:
    def __init__(self):
        self.socket = socket.create_connection(('127.0.0.1', 2828), timeout=45)
        self.stream = self.socket.makefile('rb')
        self.serial = 0
        self.receive()
        self.command('WebDriver:NewSession', capabilities={'alwaysMatch': {'pageLoadStrategy': 'normal'}})

    def receive(self):
        length = bytearray()
        while (char := self.stream.read(1)) != b':':
            if not char:
                raise EOFError('Marionette disconnected')
            length.extend(char)
        return json.loads(self.stream.read(int(length)))

    def command(self, name, **arguments):
        self.serial += 1
        body = json.dumps([0, self.serial, name, arguments]).encode()
        self.socket.sendall(str(len(body)).encode() + b':' + body)
        _, serial, error, result = self.receive()
        if serial != self.serial or error:
            raise RuntimeError((name, serial, error))
        return result.get('value', result) if isinstance(result, dict) else result

    def element(self, css):
        return self.command('WebDriver:FindElement', using='css selector', value=css)[
            'element-6066-11e4-a52e-4f735466cecf']

    def click(self, css):
        self.command('WebDriver:ElementClick', id=self.element(css))

    def keys(self, css, text):
        self.command('WebDriver:ElementSendKeys', id=self.element(css), text=text, value=list(text))

    def navigate(self, url):
        self.command('WebDriver:Navigate', url=url)

    def back(self):
        self.command('WebDriver:Back')



def measure(browser):
    def step(name, action, wait=3.2):
        print(f'{time.time_ns() // 1_000_000} {name}', flush=True)
        action()
        time.sleep(wait)

    step('TOP from address', lambda: browser.navigate('http://shop.mock:8090/shop/measure/'))
    step('Sign in', lambda: browser.click('#login'))
    for i in range(1, 7):
        step(f'Order {i}', lambda: browser.click(f'#item{i}'))
        for button in ['bundle', 'put', 'patch', 'delete', 'twins']:
            step(f'Order {i} {button}', lambda: browser.click('#' + button))
        step(f'Order {i} late', lambda: browser.click('#late'), 0.3)
        step(f'Order {i} quick', lambda: browser.click('#quick'))
        step('Back to orders', browser.back)
    step('Next page', lambda: browser.click('#next'))
    step('Back from page 2', browser.back)
    step('Search by Enter', lambda: browser.keys('#keyword', 'boots\ue007'))
    step('Back from search', browser.back)
    step('Open account tab', lambda: browser.click('#account'))
    handles = browser.command('WebDriver:GetWindowHandles')
    original = browser.command('WebDriver:GetWindowHandle')
    account, = [handle for handle in handles if handle != original]
    browser.command('WebDriver:SwitchToWindow', handle=account)
    step('Account details', lambda: browser.click('#account-data'))
    browser.command('WebDriver:CloseWindow')
    browser.command('WebDriver:SwitchToWindow', handle=original)
    step('Cart SPA and four polls', lambda: browser.click('#cart'), 8)
    print(f'{time.time_ns() // 1_000_000} Finished', flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--install-observer', type=Path)
    args = parser.parse_args()
    browser = Firefox()
    try:
        if args.install_observer:
            browser.command('Addon:Install', path=str(args.install_observer), temporary=True)
        else:
            measure(browser)
    finally:
        browser.command('WebDriver:DeleteSession')
