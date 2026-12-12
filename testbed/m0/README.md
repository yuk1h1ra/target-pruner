# M0 検証環境

Linux x86_64 用。Burp と Firefox、模擬サイト、JAR と XPI のビルドを同じ Docker コンテナで動かす。結果と当日の証跡は [M0 技術検証結果](../../docs/m0-results.md) を参照。

## 起動

```sh
export M0_UID="$(id -u)" M0_GID="$(id -g)"
export M0_EVIDENCE_DIR="$(mktemp -d)"
docker compose -f testbed/m0/compose.yml -p target-pruner-m0 up -d --build
docker compose -f testbed/m0/compose.yml -p target-pruner-m0 exec -d m0 sh /work/start-firefox.sh
```

起動時に `/tmp/m0-probe.jar` と `/tmp/m0-firefox.xpi` ができる。Xvfb 上の画面は `docker compose -f testbed/m0/compose.yml -p target-pruner-m0 exec m0 import -window root /evidence/screen.png` で保存し、同じ `exec m0` に続けて `xdotool` で操作できる。

1. Burp で Community Edition の Temporary project を開く。Extensions → Installed → ＋ → Select files で `/tmp/m0-probe.jar` を選んで Load。Target → Scope の Include in scope に `http://m0.test:8090/shop/` を追加する。範囲外の Proxy 履歴を停止する質問には No を選び、Proxy → Intercept は Off にする。 [PortSwigger の手順](https://portswigger.net/burp/documentation/desktop/extend-burp/extensions/creating/loading-in-burp)
2. Firefox の初回設定後、`about:addons` の歯車 → Install Add-on From File… で `/tmp/m0-firefox.xpi` を指定して Add。署名とプロキシーの検証設定は専用プロファイルの `firefox/user.js` から読み込む。 [Mozilla の手順](https://extensionworkshop.com/documentation/develop/test-permission-requests/)
3. Firefox で `http://m0.test:8090/shop/` を開く。Measure alarm、Send request bodies、Open link、戻ると進む、Open new tab を操作し、Search 欄で Enter を押す。別のタブで `http://m0.test:8090/outside` を開く。
4. Burp の Target Pruner M0 タブで Record scope and history を押す。`/evidence/burp.log` の要求、応答、履歴、ブラウザーイベントを照合する。Proxy 履歴の模擬サイトと、受信側ログのポート 18790 を比較する。
5. Firefox を完全終了して同じプロファイルで起動し、アドオンが残ることを確認する。ID なしの対照試験では XPI の `manifest.json` から `browser_specific_settings` を削除して別の XPI を作り、同じ UI で導入を試す。

ローカル受信口の対照試験はコンテナ内で次の POST を送り、HTTP 204 を確認する。各ヘッダーの値を一つずつ変えた場合と Origin を外した場合は 403 になる。

```sh
curl -sS -o /dev/null -w '%{http_code}\n' http://127.0.0.1:18790/event \
  -H 'Host: 127.0.0.1:18790' \
  -H 'Authorization: Bearer m0-fixture' \
  -H 'Origin: moz-extension://7e759b71-da3b-47f3-b882-73db9775258e' \
  --data '{"event":"curl-control"}'
```

試作用の既知トークンと UUID はこの模擬環境専用。
