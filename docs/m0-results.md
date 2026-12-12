# M0 技術検証結果

2026-12-12 に Linux x86_64 の Docker コンテナで検証した。Burp Suite Community Edition 2026.12.2-55479 は Xvfb 上で一時プロジェクトを開き、Firefox Developer Edition 163.0b3 は同じコンテナの検証専用プロファイルで操作した。Firefox の初回画面では診断・操作データ送信を無効にして続行した。試作の通信先は同じコンテナの模擬サイトとループバックの受信口。再現手順は [testbed/m0](../testbed/m0/README.md) を参照。

## Burp と保存

| 確認項目 | 観測結果 | 設計への影響 |
| --- | --- | --- |
| Java、Montoya、画面 | Burp 同梱の Java は `25.0.5.1+2-LTS`（`/opt/burp/jre`）。実施時点の最新 Montoya API `2026.7` で `javac --release 17` によりビルドし、API を JAR に同梱せず、公式の Extensions → Installed → ＋ で読み込めた。独自タブも開けた。 [読み込み](m0/burp-loaded.png)・[タブ](m0/burp-tab.png)・[Montoya 公式](https://github.com/PortSwigger/burp-extensions-montoya-api) | M1 の Java 17 ビルドと `provided` の方針を維持できる。M1 開始時点で API の最新版を再確認する。 |
| §15 #1 `jdk.httpserver` | 実行中の Java でモジュールを検出し、拡張内から `HttpServer` を起動できた。 [ログ](m0/burp.log) | 検証したランタイムでは JDK 同梱サーバーを使える。 |
| §15 #2 SQLite | `sqlite-jdbc 3.51.1.0` を同梱し、拡張から一時 DB ファイルを作成、テーブルを作成し、INSERT した値 `m0` と SQLite `3.51.1` を SELECT できた。 [ログ](m0/burp.log) | Linux x86_64 で SQLite 案を継続できる。Windows／macOS は Linux Docker で実 OS を試せないため未確認。各 OS の Burp で同じ JAR を確認し、ネイティブライブラリーが使えない場合は設計 §15 の純 Java 追記ログ案を評価する。 |
| Target scope | Target → Scope に `http://m0.test:8090/shop/` を登録。`api.scope().isInScope(url)` と Proxy ハンドラーの `request.isInScope()` は、`/shop/` で true、`/outside` で false を返した。 [設定画面](m0/burp-scope.png)・[ログ](m0/burp.log) | 取得時の範囲内外を Montoya で判定できる。 |
| §15 #12 ID | POST `/shop/body/POST` の要求と応答の `messageId()` はともに 28、同じ通信の Proxy 履歴 `id()` は 24。PUT、PATCH、DELETE とフォームの POST でも要求・応答の ID は一致した。 [ログ](m0/burp.log) | 要求・応答の一時的な結合に `messageId()` を使える。履歴の ID との変換や永続 ID への流用を前提にしない。 |

## Firefox の観測

| 確認項目 | 観測結果 | 設計への影響 |
| --- | --- | --- |
| §15 #6 権限 | 通常インストール時に `m0.test` と `127.0.0.1` が許可画面に出た。Add の直後、両ホストが `permissions.getAll().origins` に入っていた。 [許可画面](m0/firefox-install.png)・[ログ](m0/burp.log)・[MDN](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/manifest.json/host_permissions) | 初回許可で使える。権限が後で外される場合に備え、接続の診断で有無を調べられる。 |
| §15 #7 通常インストール | `xpinstall.signatures.required=false` と `browser_specific_settings.gecko.id` を指定し、アドオンマネージャーの「Install Add-on From File…」で署名なし XPI を導入。Firefox の再起動後も有効。ID 設定を削除した対照 XPI の通常インストールは拒否された（画面のエラーは汎用メッセージ）。 [再起動後](m0/firefox-restarted.png)・[ID なし](m0/firefox-no-id.png)・[Mozilla の手順](https://extensionworkshop.com/documentation/develop/test-permission-requests/) | 固定の Gecko ID を付け、通常インストールを手順化できる。 |
| `onBeforeRequest` | `requestId`、URL、メソッド、`timeStamp`（ミリ秒）、`tabId`、`frameId`、`parentFrameId`、`type`、`originUrl`／`documentUrl`（要求により省略）、`proxyInfo` を観測。同じタブでメインフレームは 0、iframe は 15032385537。 [ログ](m0/burp.log)・[MDN](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/API/webRequest/onBeforeRequest) | タブとフレームで観測を結び付ける。フレーム ID を 32 ビット整数に狭めず、オプション項目は欠損を許容する。 |
| §15 #9 本文 | JSON の POST・PUT・PATCH・DELETE は全て `requestBody.raw` のバイト列から取得できた。フォーム POST は `formData.q=["fixture"]`、GET は `requestBody: null`。 [ログ](m0/burp.log) | JSON はバイト列で照合できる。フォームのパース済みデータだけから送信原文を復元する前提は置かず、本文の比較可否を入力型別に扱う。 |
| クリック・Enter | 実際のボタンとリンクのクリック時にラベル・時刻・タブ・フレームを記録。Search 入力欄の Enter イベントが時刻 `1797079941918`、フォーム POST が `1797079941924`、303 後に `/shop/submitted` を表示。 [模擬サイト](m0/firefox-fixture.png)・[Enter 後の画面](m0/firefox-enter.png)・[ログ](m0/burp.log) | 操作と通信を別々に観測できる。通常の Enter キー入力すべてを送信とみなせるかはこの試作の範囲外で、M4 では送信イベントとの組み合わせも確認する。 |
| §15 #5 ナビゲーション | URL 入力は `typed / [from_address_bar]`、リンクは `link / []`、戻る・進むは `link / [forward_back]`、303 後は `link / [server_redirect]`、iframe は `auto_subframe`。リンクによる新規タブは `openerTabId: 2`、新タブ ID は 3。 [ログ](m0/burp.log)・[MDN](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/API/webNavigation/onCommitted) | 経路の分岐では `transitionType` と qualifier と opener を併用する。戻ると進むに同じ qualifier が付くため、方向が必要な場合は履歴状態から判定する。 |
| §15 #8 アラーム | `delayInMinutes` と `periodInMinutes` を `1/60` に設定。初回は 1,001 ms 後、その次は 1,001 ms 後に到達した。1 秒周期を実測した。下限の厳密な値やスリープ時の保証は未確認。 [ログ](m0/burp.log)・[MDN](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/API/alarms/create) | Firefox で少なくとも 1 秒周期を選べる。イベント発生時の再送も使えば周期に依存しない復旧経路を持てる。 |

Firefox 側は MV3 の `background.scripts` で動かした。Chrome は公式資料で確認し、MV3 は `background.service_worker` を使い、通常の拡張でもホスト権限付きで非ブロッキングの `webRequest` を利用できる。Chrome での実測は M7。 [Chrome の移行手順](https://developer.chrome.com/docs/extensions/develop/migrate/to-service-workers)・[Chrome webRequest](https://developer.chrome.com/docs/extensions/reference/api/webRequest)

## ローカル HTTP

| 確認項目 | 観測結果 | 設計への影響 |
| --- | --- | --- |
| §15 #3 Origin と CORS | background の `fetch` は手動で Origin を設定せず、`moz-extension://7e759b71-da3b-47f3-b882-73db9775258e` が付いた。許可済みの `127.0.0.1` への認証付き JSON POST は CORS 応答ヘッダーなしで 204、受信したログに OPTIONS はなかった。 [ログ](m0/burp.log) | 設計 §9.3 のペアリングと Origin の確認を維持できる。試作では比較対象の UUID を固定した。 |
| Host・トークン・Origin | コンテナ内からの対照 POST は全条件一致で 204、Host 不一致、トークン不一致、Origin 不一致、Origin 欠落の各ケースで 403 を返した。 [対照試験](m0/bridge-controls.log)・[ログ](m0/burp.log) | 三条件の照合を受信口で行える。 |
| §15 #4／計画 §8.2 c Proxy と対象行 | `no_proxies_on=""`、`allow_hijacking_localhost=false`。模擬サイトの通信が Burp Proxy に入る設定で、ブラウザーからの受信口への POST は Burp の Proxy 履歴、要求・応答ハンドラー、ブラウザー側の対象通信イベントのいずれにも出なかった。試作では Proxy ハンドラーとブラウザーの対象通信イベントを対象行の入力とし、製品版の行テーブルは M3 で確認する。 [Proxy 履歴](m0/burp-history.png)・[ログ](m0/burp.log) | 明示的なループバック除外設定を手順化できる。異なるプロキシー構成では接続を確認し、除外設定を案内する。 |

詳細設計 §15 #10 の Burp 再起動後の `preferences()` は M1、#11 の Excel 貼り付けは M6 で検証する。Firefox の `onCompleted` と `onErrorOccurred` の個別フィールドはこの試作では収集していない。M4 では [完了](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/API/webRequest/onCompleted) と [エラー](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/API/webRequest/onErrorOccurred) を `requestId` で結び付け、成功・失敗を確認する。

## オーナーへの確認事項

今回の結果から変更を求める事項はない。
