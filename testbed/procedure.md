# 模擬ショップでの M3 検証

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
