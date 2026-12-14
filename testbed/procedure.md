# 模擬ショップでの検証

M7 で Firefox と Chromium を両方試すときは [総合検証の手順](m7-procedure.md) を参照。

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

## M5 の操作数を増やした測定

[測定結果](../docs/m5-measure-results.md) と同じ操作を再現するには、前回の同意済み Firefox プロファイルと Burp の設定を別の Docker コンテナへ複製する。以下の例はコンテナ名を `target-pruner-m5-measure`、リポジトリのマウント先を `/work` とする。M0 の Docker イメージを使い、`shop.mock` をコンテナのループバックに割り当てる。Firefox は `--marionette` を加えて起動し、コンテナのポートを公開しない。Firefox の HTTP プロキシは `127.0.0.1:8080`、ループバック宛ては直接接続とする。

Burp の一時プロジェクトで現在の JAR を読み込み、Intercept を Off にして、Target scope に `http://shop.mock:8090/shop/measure/` を登録する。TOP を同じ URL とする新規案件を `/work/target/measure/measurement.tpcase` に作り、現在の XPI を同意済みプロファイルに導入してペアリングする。専用プロファイルでは初期タブを 1 個だけ開き、他のサイトを開かない。

```sh
docker exec target-pruner-m5-measure mkdir -p /work/target/measure
docker exec -w /work/testbed/measure/observer target-pruner-m5-measure zip -q /work/target/measure/observer.xpi manifest.json background.js
docker exec -d target-pruner-m5-measure python3 /work/testbed/measure/shop.py /work/target/measure/ledger.jsonl
docker exec target-pruner-m5-measure python3 /work/testbed/measure/drive.py --install-observer /work/target/measure/observer.xpi
docker exec target-pruner-m5-measure python3 /work/testbed/measure/drive.py
```

手順はログイン、各注文の詳細と GET・PUT・PATCH・DELETE、戻る、次ページ、検索 Enter、別タブ、カートの SPA 遷移、4 回のポーリングを順に実行する。測定対象はショップが応答した要求。Firefox がキャッシュから戻った場合は戻る操作を進め、通信の母数には加えない。最後の操作から 15 秒以上待ち、案件のコピーを採点する。

```sh
docker exec target-pruner-m5-measure python3 /work/testbed/measure/snapshot.py /work/target/measure/measurement.tpcase /work/target/measure/baseline.tpcase
docker exec target-pruner-m5-measure python3 /work/testbed/measure/score.py /work/target/measure/baseline.tpcase /work/target/measure/ledger.jsonl /work/target/measure/baseline.csv
docker exec target-pruner-m5-measure javac -cp /work/target/target-pruner-0.1.jar -d /work/target/measure /work/testbed/measure/Replay.java
docker exec target-pruner-m5-measure cp /work/target/measure/baseline.tpcase /work/target/measure/narrow-match.tpcase
docker exec target-pruner-m5-measure java -cp /work/target/measure:/work/target/target-pruner-0.1.jar targetpruner.store.Replay /work/target/measure/narrow-match.tpcase 100 150 3000
docker exec target-pruner-m5-measure python3 /work/testbed/measure/score.py /work/target/measure/narrow-match.tpcase /work/target/measure/ledger.jsonl /work/target/measure/narrow-match.csv
```

`Replay` の末尾 3 引数は §8.5 の時刻窓（前、後、操作の順でミリ秒）。設定ごとに同じ基準案件をコピーして使う。測定用アドオンは `X-Mock-Response-Id` を読み取り Firefox の `requestId` と一緒に記録する。サーバーの採番、Firefox の観測、ページ内 API の呼び出し元の申告はループバックの台帳に集める。案件側の Burp 原文に保存された応答 ID と、案件の生イベントに保存された Firefox の `requestId` で各段を検証する。台帳の HTTP 通信は模擬ショップの測定母数から除く。

保存済みの証跡から再処理する場合は、`gzip -dc /work/docs/m5-measure/baseline.tpcase.gz` をコンテナ内で新しい案件ファイルに書き出し、上の `Replay` と採点に渡す。台帳は `/work/docs/m5-measure/ledger.jsonl` を使う。記録したしきい値の組は [結果の表](../docs/m5-measure-results.md#しきい値を変えた結果) にある。既存のパス段上書きで注文番号を固定値にした結果を再現する場合は、基準のコピーに `Replay` の引数 `500 3000 3000 --detail-page-as-literal` を渡す。
