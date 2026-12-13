# M7 Chromium と Firefox の総合検証

[M2 の Docker 環境](m2/README.md) を使い、`shop.mock` と `sso.mock` をループバックに割り当てる。Firefox と Burp には前回の同意済み環境を複製する。Chromium は `mcr.microsoft.com/playwright:v1.49.1-noble` の `/ms-playwright/chromium-1148/chrome-linux/chrome` を使った。Burp と同じネットワーク名前空間に参加させ、テスト用のユーザーデータディレクトリを指定し、`--proxy-server=http://127.0.0.1:8080` で起動する。規約への同意を求められたら、その画面で停止する。

```sh
docker exec -d target-pruner-m7 python3 /work/testbed/mock-shop/shop.py --m7
docker exec -d target-pruner-m7 python3 /work/testbed/mock-shop/shop.py --m7 --sso
```

Burp の Target scope に `http://shop.mock:8090/shop/`、`http://sso.mock:8091/`、`http://127.0.0.1:8090/shop/` を加え、Intercept を Off にする。TOP を `http://shop.mock:8090/shop/` とする別々の案件を作り、[README](../README.md) に従って各ブラウザーをペアリングする。

1. TOP の URL を開く。
2. Product APIs を押す。3 本の API が並行に始まり、応答は即時・2 秒後・8 秒後に届く。
3. Parallel twins を押す。同じ URL を 2 回並行に要求する。
4. SSO tab を開く。
5. 新しい `sso.mock` タブで SSO session を押し、タブを閉じる。
6. Cart view を押し、4 秒待つ。SPA 画面切り替え時の API に続き、3 回のポーリングが始まる。
7. Direct API を押し、`127.0.0.1:8090` の直通応答を新しいタブで開き、閉じる。
8. Delayed API を押し、約 0.2 秒後に Immediate API を押す。Delayed API はクリックから 1.2 秒後に要求を発行する。
9. コンテナ内の curl から Burp だけを通して下記の要求を送る。
10. 案件を再開して同じブラウザーが連携できることを確かめる。Burp の再起動後は Target scope を設定し直す。ブラウザー拡張を再読み込みした場合はショップも再読み込みし、Cart view を開く。「接続中」の表示を待ち、Reconnect API を押す。

手順 8 以外のクリックの間隔は 3 秒以上にする。最後の操作から 15 秒以上待ち、手動編集前に採点する。重複の採点は [M3 の正解表](answers/same-request.csv) と手順を使用する。

```sh
docker exec target-pruner-m7 curl -fsS --proxy http://127.0.0.1:8080 \
  'http://shop.mock:8090/shop/burp-only?q=1'
docker exec target-pruner-m7 python3 /work/testbed/score/m5.py \
  /work/target/m7/chromium.tpcase --answers /work/testbed/answers/m7-click-origin.csv
```

手動修正の計時は、経路ツリーの「URL・備考」フィルターに `/shop/late` を入力する直前から始める。該当行を選び「経路を手で直す」で `TOP > Cart view > Delayed API` に更新し、OK で止める。フィルターを解除し、Product APIs 内で `/shop/delay/2` を通信の先頭にドラッグする。既定の 6 列で CSV を保存し、[出力の正解表](answers/m7-export.csv) と比較する。

```sh
docker exec target-pruner-m7 python3 /work/testbed/score/m7-export.py \
  /work/target/m7/chromium-actual.csv
```
