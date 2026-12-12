# M1 検証環境

リポジトリのルートから、JDK 17 の Maven コンテナでビルドする。

```sh
docker run --rm --user "$(id -u):$(id -g)" -e MAVEN_CONFIG=/tmp/m2 \
  -v "$PWD:/work" -w /work maven:3.9-eclipse-temurin-17 \
  mvn -B -Dmaven.repo.local=/tmp/m2 verify
```

Burp の検証には [M0 の Docker イメージ](../m0/Dockerfile) を使う。リポジトリのルートをコンテナ内の `/work` にマウントし、M0 と同様に Xvfb と openbox を起動する。検証ログの出力先として `/work/target/m1` を作成しておく。

次のコマンドは Burp のコンテナ内で実行する。Montoya API の JAR はコンパイル時に使う。

```sh
mkdir -p /work/target/m1 /tmp/m1-probe
curl -fsSL https://repo.maven.apache.org/maven2/net/portswigger/burp/extensions/montoya-api/2026.7/montoya-api-2026.7.jar -o /tmp/m1-montoya.jar
javac --release 17 -cp /tmp/m1-montoya.jar -d /tmp/m1-probe /work/testbed/m1/PreferencesProbe.java
jar cf /tmp/m1-preferences.jar -C /tmp/m1-probe .
M1_PROBE_MODE=write /opt/burp/BurpSuite
```

1. Community Edition の一時プロジェクトを開き、Extensions → Installed → ＋ から `/work/target/target-pruner-0.1.jar` を導入する。Output、Errors、Target Pruner タブを確認する。
2. 同じ画面から `/tmp/m1-preferences.jar` を導入する。初回の Output に `read=null` と `wrote=/tmp/m1-fixture.sqlite` が出ることを確認する。
3. Burp を通常終了する。同じコンテナおよびホームディレクトリで、環境変数 `M1_PROBE_MODE` を外して `env -u M1_PROBE_MODE /opt/burp/BurpSuite` で起動する。新しい一時プロジェクトで検証用拡張の Output または `/work/target/m1/preferences.log` を開き、別の PID で同じ値が読めることを確認する。
