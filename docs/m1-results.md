# M1 移行と基盤の検証結果

2026-12-12 に Linux x86_64 の Docker コンテナで検証した。Maven のビルドには Temurin JDK 17、実機検証には M0 と同じ Burp Suite Community Edition 2026.12.2-55479 と Xvfb を使用した。Burp 同梱の Java は Corretto `25.0.5.1+2-LTS`。

- `mvn -B verify` で JUnit 5 のテスト 1 件が成功した。配布 JAR の入口クラスは Java 17（クラスファイルバージョン 61）で、Gson 2.15.0、SQLite JDBC 3.54.1.0 と JDBC サービス定義を確認した。Montoya 2026.7 は実装開始時の最新版として provided に固定し、配布 JAR から外した。[JAR の検査ログ](m1/jar.log)・[Montoya 公式リリース](https://github.com/PortSwigger/burp-extensions-montoya-api/releases/tag/2026.7)
- `target-pruner-0.1.jar` を Extensions → Installed → ＋ から読み込み、登録メッセージ、空の Errors パネル、Target Pruner タブ内の「No case open」を確認した。[読み込み](m1/burp-loaded.png)・[Errors](m1/burp-errors.png)・[タブ](m1/burp-tab.png)
- 詳細設計 §15 #10 は [検証専用の拡張](../testbed/m1/PreferencesProbe.java) で確認した。最初の一時プロジェクト（PID 336）で `m1.lastCase` が未設定の状態から `/tmp/m1-fixture.sqlite` を書き込んだ。Burp を通常終了し、同じユーザー設定で新しい一時プロジェクト（PID 882）を開くと、拡張の自動読み込み時に同じ値を取得できた。2 回目は読み出しのみを実行した。[再起動前](m1/preferences-before.png)・[再起動後](m1/preferences-after.png)・[ログ](m1/preferences.log)

再現手順は [M1 検証環境](../testbed/m1/README.md) を参照。
