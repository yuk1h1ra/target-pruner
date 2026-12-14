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

## Burp 側の試験

- 再起動: 閉じた案件を `python3` の `sqlite3` の `backup()` で別ファイルに複製し、Burp を終了・起動して Target scope を設定し直し、同じ案件を開いてから閉じる。`docker exec target-pruner-m7 python3 /work/testbed/score/m7-restart.py <複製> <案件>` で全行の ID・取得番号・原文・手動順・選定・備考・上書きを比べる。
- 遅い応答と編集: 一覧の「URL・備考」に `manual=` を入れておき、ショップのタブから `fetch('/shop/delay/8?manual=<名前>')` を実行する。行が出たら選び、「経路を手で直す」で `TOP > Manual delay` にする。編集直後と 8 秒後に `exchange` の `transitionOverride` と `respondedAt - requestedAt` を読む。
- 保存失敗: 開いている案件に `BEGIN EXCLUSIVE` で 25 秒間ロックをかけ、その間にショップのタブから `/shop/save-retry?q=<名前>` を要求する。赤い帯の未保存件数を確かめ、ロック解除後に行と応答が保存されたことを読む。
- 出力スナップショット: 「出力…」のプレビューを開いたまま、ショップのタブから選定対象の要求（例: `POST /shop/snapshot`）を送る。「CSV に保存…」の後に「最新にする」を押し、CSV とプレビューの件数を比べる。

ショップのタブでのスクリプト実行には、Firefox では Marionette（`testbed/measure/drive.py` の `Firefox`）の `WebDriver:ExecuteAsyncScript`、Chromium ではリモートデバッグポート 9223 の `Runtime.evaluate` を使った。

## ポーリングの判定の再処理

案件を `backup()` で複製し、同じ複製に判定の版の違う JAR を当てて、生イベントから経路と確度を作り直す。末尾の数値を付けると、操作の窓（ミリ秒）を変えて再処理する。`.csv` で終わるパスを付けると、再処理後の案件から既定の 6 列の CSV を保存する（`m7-export.py` で正解表と比べる）。

```sh
docker exec target-pruner-m7 javac -cp /work/target/target-pruner-0.1.jar -d /work/target/m7/replay/cls /work/testbed/score/M7Replay.java
docker exec target-pruner-m7 java -cp /work/target/m7/replay/cls:/work/target/target-pruner-0.1.jar \
  targetpruner.store.M7Replay /work/target/m7/replay/firefox.tpcase
docker exec target-pruner-m7 python3 /work/testbed/score/m5.py /work/target/m7/replay/firefox.tpcase \
  --answers /work/testbed/answers/m7-click-origin.csv
```

`attr.repeatGapMs` を選ぶときは、`docker exec target-pruner-m7 python3 /work/testbed/score/m7-gaps.py <案件>...` で、同じタブ・同じ区切りの中の同じ重複キーの通信の開始の差を一覧にする。

M5 の測定案件は [M5 の手順](procedure.md#m5-の操作数を増やした測定) の `Replay` で同じ JAR を使って再処理する。

再送を単独で確かめるときは、案件を閉じるか Burp 拡張をアンロードし、ブラウザーで `http://127.0.0.1:8090/shop/direct?id=restart` を開く。ブラウザー拡張を再読み込みして同じ案件を再開し、直通要求が届くことを確認する。受信待ちの確認には、設定画面の「待機中のイベント」と案件の `browser_event` にある要求の時刻・連番を使う。

## Chromium の休止と未接続の判断

`testbed/m7-suspend` の道具を使う。Chromium のリモートデバッグポート 9223 と、Burp で開いた Chrome 用の案件を前提にする。拡張の設定画面のタブは閉じておく（拡張のページとのメッセージで worker の休止が遅れないようにするため）。

```sh
# 無操作で 10 分: 受信の間隔と、worker の生成・破棄
docker exec --user 1000:1000 target-pruner-m7 python3 /work/testbed/m7-suspend/idle.py /work/target/m7/chromium-idle.tpcase 600 /work/target/m7/replay/idle.log
docker exec --user 1000:1000 target-pruner-m7-chromium node /work/testbed/m7-suspend/swwatch.mjs 600 /work/target/m7/replay/sw.log
# worker を止めてから操作する（クリック前に stopsw の出力で停止を確かめる）
docker exec --user 1000:1000 target-pruner-m7-chromium node /work/testbed/m7-suspend/stopsw.mjs shop.mock
docker exec --user 1000:1000 target-pruner-m7-chromium node /work/testbed/m7-suspend/cdpclick.mjs shop.mock "text=Immediate API"
# 届いたイベントと通信の対応
docker exec --user 1000:1000 target-pruner-m7 python3 /work/testbed/m7-suspend/suspended.py /work/target/m7/chromium-idle.tpcase <開始ミリ秒> /work/target/m7/replay/suspend-case.log
```

`cdpclick.mjs` はタブを前面にしてから `Input.dispatchMouseEvent` で押す。背面のタブにはクリックが届かない。

未接続の表示は、Chrome とペアリングした案件を Burp で開いて「接続中」になってから Chromium を終了し、最後の受信からの時間ごとに画面を撮って確かめる。

```sh
docker exec target-pruner-m7-chromium pkill -f chrome-linux/chrome
docker exec --user 1000:1000 -e DISPLAY=:98 target-pruner-m7 python3 /work/testbed/m7-suspend/offline-shots.py /work/target/m7/chromium-idle.tpcase /work/target/m7/replay/offline /work/target/m7/replay/offline-shots.log 40 70 80
```

## CSV の比較のやり直し

記録には、CSV を保存した後の試験で足した行がある。CSV を保存したときの最後の行（`reconnect?resume=1` の取得番号）より後を落とした写しを作ってから再処理し、出力の正解表と比べる。

```sh
docker exec --user 1000:1000 target-pruner-m7 python3 /work/testbed/score/m7-cut.py /work/target/m7/replay/ff-before.tpcase /work/target/m7/replay/ff-cut.tpcase 23
docker exec --user 1000:1000 target-pruner-m7 java -cp /work/target/m7/replay/cls:/work/target/target-pruner-0.1.jar \
  targetpruner.store.M7Replay /work/target/m7/replay/ff-cut.tpcase /work/target/m7/replay/ff-cut.csv
docker exec --user 1000:1000 target-pruner-m7 python3 /work/testbed/score/m7-export.py /work/target/m7/replay/ff-cut.csv
```

## Chromium API プローブ

`python3 /work/testbed/m7-probe/server.py` を Burp 側の Docker コンテナで実行する。同じネットワーク名前空間の Chromium をプロキシ指定なしで起動し、`--host-resolver-rules=MAP shop.mock 127.0.0.1` でプローブのホスト名を割り当てる。使い捨てプロファイルに `/work/testbed/m7-probe` を展開済み拡張として読み込む。`http://shop.mock:18090/` を開くと、フォーム送信、JSON 送信、履歴更新のイベントが `127.0.0.1:17322` のログに出る。30 秒周期のアラームも同じログで確認できる。
