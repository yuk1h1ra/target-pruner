# 模擬ショップでの検証

## M3 初期選定と重複

M3 は [通信の正解表](answers/same-request.csv) の 38 件を対象にする。手順 01〜32 で初期選定と重複の各形式を試す。手順 33〜35 は並行送信し、34・35 は応答まで 2 秒・8 秒待つ。36 と 37 は 5 秒間隔でカートの件数を取得し、38 は別ホストの SSO に送る。

## Docker での再現

以下はリポジトリを `/repo/target-pruner` に置いた例。M0 の [検証環境](m0/README.md) で作成した `target-pruner-m0:local` を使う。ホスト上の Java や Maven は不要。

```sh
docker run --rm --user 1000:1000 -e MAVEN_CONFIG=/tmp/m3 \
  -v /repo/target-pruner:/work -w /work maven:3.9-eclipse-temurin-17 \
  mvn -B -Dmaven.repo.local=/tmp/m3 verify
docker run -d --name target-pruner-m3 --shm-size 512m --user 1000:1000 \
  --add-host shop.mock:127.0.0.1 --add-host sso.mock:127.0.0.1 \
  -e DISPLAY=:93 -e HOME=/tmp/m3-home \
  -v /repo/target-pruner:/work target-pruner-m0:local sleep infinity
docker exec target-pruner-m3 mkdir -p /tmp/m3-home /work/target/m3
docker exec -d target-pruner-m3 Xvfb :93 -screen 0 1440x900x24 -ac
docker exec -d target-pruner-m3 openbox
docker exec -d target-pruner-m3 python3 /work/testbed/mock-shop/shop.py
docker exec -d target-pruner-m3 python3 /work/testbed/mock-shop/shop.py --sso
docker exec -d target-pruner-m3 /opt/burp/BurpSuite
```

1. Burp Community の一時プロジェクトで `/work/target/target-pruner-0.1.jar` を読み込む。Target → Scope の Include に `http://shop.mock:8090/shop/` を登録し、Proxy → Intercept を Off にする。
2. 「案件を作る」で `/work/target/m3/shop.tpcase` を作る。次の再生コマンドを実行する。各要求の `X-M3-Step` ヘッダーで正解表の行を特定する。並行要求の取得番号が前後しても照合できる。
3. 「保存済み 38 行」の表示後に採点し、SQLite のスナップショットを取る。Burp を通常終了し、同じコンテナで再起動する。新しい一時プロジェクトで「前回の案件を開く」を選び、スナップショットと照合する。

```sh
docker exec target-pruner-m3 python3 /work/testbed/mock-shop/replay.py
docker exec target-pruner-m3 python3 /work/testbed/score/m3.py /work/target/m3/shop.tpcase \
  --snapshot /work/target/m3/before.tpcase
docker exec target-pruner-m3 python3 /work/testbed/score/m3.py /work/target/m3/shop.tpcase \
  --compare /work/target/m3/before.tpcase
```

ショップと SSO だけを分けて起動するときは、`docker compose -f testbed/mock-shop/compose.yml up -d` を使う。Burp コンテナを Compose のネットワークにつなぎ、上記 `--add-host` は省く。
## M5 Firefox の操作と通信を照合する

[M0 の Docker イメージ](m0/README.md) で Burp Community と Firefox Developer Edition を起動する。各アプリの同意済み環境を使う。模擬ショップのホスト名はコンテナのループバックにマッピングし、`python3 /work/testbed/mock-shop/shop.py --m5` を実行する。

[README の手順](../README.md#firefox-developer-edition-で経路を記録する) で JAR と XPI を導入してペアリングする。Burp の Target scope には `http://shop.mock:8090/shop/` と `http://127.0.0.1:8090/shop/` を追加する。Proxy Intercept を Off にし、範囲外のログを停止する質問には No を選ぶ。TOP は `http://shop.mock:8090/shop/` にする。

1. Firefox の URL バーから TOP を開く。
2. Product APIs を押す。3 本の API が並行して始まる。
3. Parallel twins を押す。同じ URL への要求が 2 件始まる。
4. Account tab を押して別タブを開く。
5. 新しいタブの Account data を押す。そのタブを閉じる。
6. TOP の Orders を開く。
7. Firefox の戻るボタンで TOP に戻る。
8. Keyword に `boots` を入力して Enter を押す。Firefox の戻るボタンで TOP に戻る。
9. Keyword を `hat` に変更し、検索アイコンを押す。Firefox の戻るボタンで TOP に戻る。
10. Cart view を押す。DOM を維持したまま SPA の画面が切り替わる。
11. Direct API を押す。ループバックの API は Firefox のプロキシー例外に該当する。
12. 自分で新しいタブを開き、URL バーから `http://shop.mock:8090/shop/mypage` を開く。

操作の間は 3 秒以上空け、検索欄にフォーカスを当ててから送信する場合も同様とする。最後の操作から 13 秒以上待ち、Target Pruner の「すべて開く」でツリーを確認する。Burp の Proxy → HTTP history でフィルターを無効にし、全行を選択して Save items で XML に書き出す。以下のコマンドで正解照合と受信口の履歴混入を確認する。

```sh
docker exec target-pruner-m5 python3 /work/testbed/score/m5.py \
  /work/target/m5/shop.tpcase --proxy-history /work/target/m5/proxy-history.xml
```

遅延中の手動編集を試すときは、一覧の URL フィルターを `/shop/delay/8?manual=2` に設定する。Firefox の URL バーで同じパスを開き、Burp で行の状態コードが空のうちに経路を変更する。応答を保存した後、元の手動経路が表示されることを確かめる。
