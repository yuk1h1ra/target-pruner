# M2 検証環境

[M0](../m0/README.md) の手順でビルドした `target-pruner-m0:local` を使う。次の例ではホストのリポジトリの絶対パスを `/repo/target-pruner` としている。

```sh
docker run --rm --user 1000:1000 -e MAVEN_CONFIG=/tmp/m2 \
  -v /repo/target-pruner:/work -w /work maven:3.9-eclipse-temurin-17 \
  mvn -B -Dmaven.repo.local=/tmp/m2 verify
docker run -d --name target-pruner-m2 --shm-size 512m --user 1000:1000 \
  --add-host m2.test:127.0.0.1 -e DISPLAY=:91 -e HOME=/tmp/m2-home \
  -v /repo/target-pruner:/work target-pruner-m0:local sleep infinity
docker exec target-pruner-m2 mkdir -p /tmp/m2-home /work/target/m2
docker exec -d target-pruner-m2 Xvfb :91 -screen 0 1440x900x24 -ac
docker exec -d target-pruner-m2 openbox
docker exec -d target-pruner-m2 python3 /work/testbed/m2/fixture.py serve
docker exec -d target-pruner-m2 /opt/burp/BurpSuite
```

1. Burp Community の一時プロジェクトを起動して `/work/target/target-pruner-0.1.jar` を読み込む。Target → Scope の Include に `http://m2.test:8090/inside/` を登録し、Proxy → Intercept を Off にする。
2. 「案件を作る」で `/work/target/m2/resume.tpcase` を指定する。以下の要求を順に送り、「保存済み 3 行」が表示されたらスナップショットを取る。

```sh
docker exec target-pruner-m2 python3 /work/testbed/m2/fixture.py body /tmp/m2-request.bin
docker exec target-pruner-m2 curl --fail --noproxy no-bypass -x http://127.0.0.1:8080 \
  -o /tmp/m2-large.bin http://m2.test:8090/inside/large
docker exec target-pruner-m2 curl --fail --noproxy no-bypass -x http://127.0.0.1:8080 \
  --data-binary @/tmp/m2-request.bin -o /tmp/m2-post.bin http://m2.test:8090/inside/post
docker exec target-pruner-m2 curl --fail --noproxy no-bypass -x http://127.0.0.1:8080 \
  -o /tmp/m2-outside.bin http://m2.test:8090/outside
docker exec target-pruner-m2 python3 /work/testbed/m2/fixture.py snapshot \
  /work/target/m2/resume.tpcase /work/target/m2/before.tpcase
```

3. Burp を通常終了し、同じコンテナで Burp を起動し直す。新しい一時プロジェクトで「前回の案件を開く」を押し、スナップショットと比較する。

```sh
docker exec target-pruner-m2 python3 /work/testbed/m2/fixture.py compare \
  /work/target/m2/before.tpcase /work/target/m2/resume.tpcase
```

4. Target scope を再設定する。以下のロックを開始し、`BEGIN IMMEDIATE: write lock acquired` が表示されたら別の端末から要求を送る。

```sh
docker exec target-pruner-m2 python3 /work/testbed/m2/fixture.py lock \
  /work/target/m2/resume.tpcase /tmp/m2-unlock
docker exec target-pruner-m2 curl --fail --noproxy no-bypass -x http://127.0.0.1:8080 \
  -o /tmp/m2-recovery.bin http://m2.test:8090/inside/locked
```

5. 未保存 2 件の赤い帯にある「別の場所に保存」で `/work/target/m2/recovered.tpcase` を指定する。「保存済み 4 行」が表示されたら、元の 3 行と新しい行を検証してからロックを解除する。

```sh
docker exec target-pruner-m2 python3 /work/testbed/m2/fixture.py compare \
  /work/target/m2/before.tpcase /work/target/m2/recovered.tpcase --added /inside/locked
docker exec target-pruner-m2 touch /tmp/m2-unlock
```

6. 5 と同じロック・要求を `recovered.tpcase`・`/tmp/m2-unlock-retry`・`/inside/retry` に対して行い、今回は別の場所へ保存せずロックを解除する。自動再試行で保存済みが 5 行になったら、`compare` に `--added /inside/locked --added /inside/retry` を渡して検証する。
