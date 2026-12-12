# Target Pruner 実装計画

[設計書（docs/design.md）](design.md) の決定事項を実現するための計画。設計書の決定事項は変えない。PR #1 の時点で未決だった 11 件は 2026-12-12 にオーナーが決め、§8 に「決定事項」と「残る確認事項」としてまとめた。以下、設計書の節を「設計§n」と書く。

## 1. リポジトリの現状（2026-12-12 時点）

| 項目 | 現状 |
| --- | --- |
| ビルド | Maven（`pom.xml`）。`maven.compiler.source/target` = 11 |
| 依存 | `net.portswigger.burp.extender:burp-extender-api:2.3`（旧 Extender API）。scope 指定なし（= compile） |
| コード | `burp.BurpExtender implements IBurpExtender`（`registerExtenderCallbacks` は空）、`targetpruner.TargetPruner`（空クラス） |
| IDE 設定 | `.idea/` をコミット済み。`.idea/artifacts/target_pruner_jar.xml` は旧 API の jar を展開して同梱する設定、`.idea/misc.xml` は JDK 11（temurin-11） |
| テスト・CI | なし（`src/test`、`.github/workflows` ともに無い） |

## 2. Burp 拡張: Montoya API への移行

### 2.1 結論: 移行する（要）

理由（いずれも一次情報で確認したもの）:

- PortSwigger は新規拡張に Montoya API を強く推奨し、旧 Extender API は「もう積極的に保守されていない」と明記している。
  - 出典: <https://portswigger.net/burp/documentation/desktop/extend-burp/extensions/creating>（"We strongly recommend writing Java-based extensions that use the Montoya API." / "the Extender API is no longer actively maintained."）
- 設計に必要な機能が Montoya API にそろっている（2.3 節）。特に、通信の原文（`HttpRequestResponse`）を型付きで扱え、Proxy を通る通信を読み書きするハンドラーがある。なお、プロジェクトに保存する `Persistence` もあるが、Community 前提のため保存には使わない（§8 決定 1・2）。
- ひな形は空なので、移行で失うコードはない。

なお、両 API を 1 つの拡張で併用することもできる（公式例 `multiapi`）が、併用する理由がないので旧 API は外す。

### 2.2 確認した事実（推測ではない）

Maven Central の `net.portswigger.burp.extensions:montoya-api:2026.7`（2026-12-12 時点の最新）の jar と公式リポジトリで確認した。

| 事実 | 確認方法 |
| --- | --- |
| 座標は `net.portswigger.burp.extensions:montoya-api` | 公式 README <https://github.com/PortSwigger/burp-extensions-montoya-api> |
| jar のクラスファイルは major version 61（= Java 17）。Gradle メタデータも `org.gradle.jvm.version: 17` | `javap -v` と `montoya-api-2026.7.module` |
| 入口は `burp.api.montoya.BurpExtension` を実装し `initialize(MontoyaApi)` を書く。`initialize` 完了後にハンドラーが有効になる | `javap`、Javadoc の `BurpExtension` |
| 公式例は依存を `compileOnly`（実行時は Burp が API を提供）にしている | 公式例 `persistence/build.gradle` |
| `Persistence.extensionData()` は Burp プロジェクトに保存され、プロジェクトファイルなしで起動したときはメモリーに置かれる | Javadoc `Persistence#extensionData` |
| ディスク上のプロジェクトファイルは Professional のみ。Community は「メモリー上の一時プロジェクト」だけ | <https://portswigger.net/burp/documentation/desktop/projects> |

### 2.3 設計で使う Montoya API（2026.7 の jar で存在を確認済み）

| 用途（設計§） | API |
| --- | --- |
| Proxy 通信の取得（§1, §5） | `api.proxy().registerRequestHandler(ProxyRequestHandler)` / `registerResponseHandler(ProxyResponseHandler)`。`InterceptedRequest/InterceptedResponse#messageId()`、`InterceptedResponse#initiatingRequest()` |
| 既存の Proxy 履歴の取り込み（§5） | `api.proxy().history()` → `ProxyHttpRequestResponse#id()`, `time()`, `request()`, `response()`, `timingData()` |
| 原文の保存（§5） | `HttpRequest#toByteArray()` / `HttpResponse#toByteArray()`（`ByteArray`）で取り出し、案件ファイルに書く（`Persistence` は使わない） |
| 番号ヘッダーの読み取りと削除（§3.2） | `ProxyRequestHandler#handleRequestReceived(InterceptedRequest)` で `headerValue` を読み、`withRemovedHeader` で外して `ProxyRequestReceivedAction.continueWith` で返す。念のため `api.http().registerHttpHandler(HttpHandler)` の `handleHttpRequestToBeSent`（全ツール）でも外して `RequestToBeSentAction.continueWith` で返す |
| 画面（§3） | `api.userInterface().registerSuiteTab(String, Component)`、`createHttpRequestEditor()` / `createHttpResponseEditor()`（下段の Request／Response）、`registerContextMenuItemsProvider` |
| 終了処理 | `api.extension().registerUnloadingHandler(ExtensionUnloadingHandler)` |
| JSON（ブラウザー拡張との通信） | `api.utilities().jsonUtils()` |

### 2.4 移行手順（マイルストーン M1 で実施）

1. `pom.xml`
   - 依存を `burp-extender-api` から `montoya-api`（実装開始時点の最新版に固定する。2026-12-12 時点では 2026.7。§8 決定 10）に替え、`<scope>provided</scope>` にする（公式例の `compileOnly` に相当。jar に API を同梱しない）。
   - `maven.compiler.source/target` を 11 から 17 に上げる（`maven.compiler.release` = 17 でもよい）。
   - `groupId` を `org.example` から `io.github.yuk1h1ra` に変える（§8 決定 9）。
2. `src/main/java/burp/BurpExtender.java` を削除し、`targetpruner.TargetPruner implements BurpExtension` を入口にする。`initialize` では `api.extension().setName("Target Pruner")` と最小限の登録だけを行い、重い処理は別スレッドに逃がす。
3. `.idea/` をコミットから外す（`git rm -r --cached .idea` と `.gitignore` への追加。§8 決定 9）。旧 API jar の展開設定などは各自の IDE で作り直す。
4. JUnit 5 を test scope で追加し、`mvn -B verify` が通る状態にする。GitHub Actions に `mvn -B verify`（JDK 17、Docker 不要の標準 runner）を追加する。
5. 実機確認: 生成した jar を Burp Community（固定した Montoya API の版以上）の Extensions に読み込み、タブが出てエラーが出ないこと。Burp 同梱の Java ランタイムのバージョンもこのとき記録する。

## 3. ブラウザー記録拡張

### 3.1 構成（Firefox 先行、Chrome は後段で対応）

```text
browser-extension/
  manifest.json        … Firefox 用（Chrome 用は差分を後段で用意）
  src/content/         … content script: クリック・Enter 送信の検知と要素名の決定
  src/background/      … 通信の観測、操作と通信の対応付け、Burp 拡張への送信、再送キュー
  test/                … 要素名決定などの単体テスト
```

- **content script**: `click` と、入力欄での Enter による送信を検知する。要素名は表示テキスト → `aria-label` → `title` → `alt` → `placeholder` の順で取り、文字がなければ「（検索アイコン）」のような括弧付きの説明を作る（設計§1）。Enter 送信は「入力欄名（Enter）」とする。画面名は入れない。
- **background**: `webRequest` の `onBeforeRequest` / `onCompleted` / `onErrorOccurred` などで、タブ ID・時刻・URL・メソッド・発生元を観測する。`webNavigation` で戻る／進む・別タブ生成を観測する。
- **経路の木**: 操作をタブごとの木として持つ。戻る操作の後の操作は、元の地点のノードから枝分かれさせる（設計§1）。別タブで開いた SSO などは、開いた元の操作の子として扱う（設計§1）。
- 拡張は Firefox Developer Edition に署名なしで入れる（§8 決定 7）。Firefox 版を先に作り、Chrome 版は M7 で作る。

使う WebExtension API（`webRequest` の各イベントで取れる項目、Firefox と Chrome の Manifest V3 での差、`webRequest` の権限）は、M0 の技術検証で MDN／Chrome の公式文書と実機で確かめてから使う。この計画では細部を前提にしない。

### 3.2 Burp 拡張との通信

#### 決めた方式（§8 決定 3）

- **ローカル HTTP**: Burp 拡張が `127.0.0.1` で小さな HTTP サーバーを開き、ブラウザー拡張の background が JSON を送る。送るのは、詳しい情報（経路・クリック名）と、通信を伴わないクリック。Burp 側は次をすべて確かめ、満たさない要求は捨てる。
  - 共有トークンが一致する。
  - `Host` が `127.0.0.1:<port>` である。
  - `Origin` がこのブラウザー拡張のものである。
- **対応付けの土台**: ブラウザー側で観測した通信と Burp の通信を、メソッド・URL・時刻・本文のハッシュで突き合わせる。どこまで一致したら「確定」にするかは決めていない（§8 決定 4）。
- **Firefox の番号ヘッダー（補強）**: Firefox では各通信に短い番号ヘッダーを付ける。例: `X-TP-Id: <ブラウザー起動ごとの乱数>-<tabId>-<seq>-<転送回数>`。
  - ヘッダーは、Burp 拡張との死活確認が直近で成功しているときだけ付ける（Burp を通らない状態で対象サイトへヘッダーを送らないため）。
  - Burp 側は `ProxyRequestHandler#handleRequestReceived` で読み取って保存し、ヘッダーを外してから先へ送る。念のため `HttpHandler`（全ツール）でも外す（§2.3）。
  - 番号のない通信は「要確認」にする。
- **Chrome**: 番号ヘッダーは付けず、突き合わせだけで対応付ける。
- M0 で Burp Community の実機により確かめること（§8.2）: 外したヘッダーが Proxy 履歴に写るか、ヘッダーを付けたことで CORS のプリフライトが増えないか、ローカル HTTP の通信が Proxy 履歴に混ざらないか。

#### 共通の前提

- ブラウザー拡張は「操作イベント」と「観測した通信イベント」を、拡張内の連番付きで送る。Burp 側は連番で重複と欠落を検知する。
- 送信に失敗したら background のキュー（`storage.local`）に残し、再接続後に再送する（設計§6「再接続」）。
- 対応付け（どのクリックから出た通信か）は Burp 側で行う。1 つに決まらないものは「要確認」にする（設計§3）。
- Burp 拡張と通信するための自分自身の通信は、Proxy 履歴や対象行に混ざらないようにする（ブラウザーのプロキシー除外設定に依存するので M0 で確認）。

## 4. データモデル

保存先は案件ごとの独自ファイルで、案件を作るときにユーザーが保存場所を選ぶ（§8 決定 2）。Burp のプロジェクト保存（`extensionData()`）には頼らない（§8 決定 1）。ファイルの中の形式は、全原文を丸ごと持つこと（設計§5）と保存失敗からの復旧（設計§6）を満たせるかで M2 で決める。以下は論理モデル。

### 4.1 案件（Case）

| 項目 | 内容 |
| --- | --- |
| `caseId` | 案件の ID（UUID）。案件ファイルに持つ（Community の一時プロジェクトに頼らないため、Burp の `project().id()` とは結び付けない） |
| `nextCaptureNo` | 次に振る取得番号 |
| `schemaVersion` | 保存形式の版。将来の移行に使う |

### 4.2 通信（Exchange）— 1 通信 1 行（設計§3）

| 項目 | 内容 | 設計§ |
| --- | --- | --- |
| `id` | **案件内で変わらない永続 ID**（UUID）。並べ替え・削除・再起動で変わらない。他の全情報はこの ID で参照する | §6 |
| `captureNo` | **取得番号**。Burp 拡張が通信を受けた順に振る単調増加の整数。一度振ったら変えない。Burp の Proxy 履歴番号（`ProxyHttpRequestResponse#id()`）は別項目 `burpHistoryId` として持つ | §6 |
| `manualRank` | **手動の並び順**。ドラッグで変わるのはこの値だけ。間を空けた整数（例: 1000 刻み）で持ち、詰まったら振り直す | §3, §4 |
| （表示の並び順） | 行には持たない。表の見た目の状態（列とソート方向）として別に持つ | §6 |
| `rawRequest` / `rawResponse` | Request／Response の原文を丸ごと（バイト列）。途中で切らない | §5 |
| `source` | `burp` / `browser` / `both`。片方でしか見えない通信を区別する | §6 |
| `selected` | 対象選定のチェック | §3 |
| `dupGroup` | 重複番号（重複グループ） | §3, §4 |
| `needsReview` | 要確認 | §3 |
| `transition` | 経路（「TOP > … 」の各段の配列）と、確定／推定の区別 | §1, §4 |
| `note` | 備考 | §3, §4 |
| `editedFields` | 手で直した項目の一覧。ここに載った項目は、遅れて届いた応答や再計算で上書きしない | §6 |
| `capturedAt` / `respondedAt` | 時刻 | — |
| `tpId` | Firefox が付けた番号ヘッダー（`X-TP-Id`）の値。Burp 側で外す前に読み取ったもの。なければ空 | §1 |

対象選定・重複番号・要確認は、別々の項目として持つ（設計§3）。取得番号・表示の並び順・手動の並び順は、別々の項目（表示の並び順は行の外）として持ち、互いに計算で作らない（設計§6）。

### 4.3 操作と経路（ブラウザー記録）

- `Action`: `actionId`、`tabId`、`parentActionId`（経路の木の親）、種別（クリック／Enter／戻る／遷移）、要素名、時刻。
- `ExchangeLink`: `exchangeId` と `actionId` の対応、確度（確定／推定）、根拠（番号ヘッダー／突き合わせ）。1 回のクリックで複数の API が呼ばれたら、同じ `actionId` を持つ複数の行になる（設計§1）。

### 4.4 翌日の再開（設計§5）

- 案件のデータは追記を基本にし、書き込みが途中で止まっても前の正しい状態に戻せる形にする（例: 書き込み用の一時ファイルを作ってから置き換える、追記ログと定期的なまとめを組み合わせる）。具体的な方式は M2 で決める。
- 起動時に案件を読み込み、永続 ID・取得番号・手動の並び順・手で直した内容・経路が前日と同じであることを確認する（M2 の完了条件）。

## 5. 処理の流れ（初期選定と CSV）

- **初期選定（設計§2）**: 通信を受けた時点で規則を当てて `selected` の初期値を決める。規則は純粋関数として実装し、単体テストで設計§2 の各例（クエリも本文も空の POST、パラメーターなしの GET、静的画像、`v` だけの GET、`GET /report.png?id=42`）を確かめる。
- **重複（設計§4）**: URL のクエリ値を `{数値}`／`{文字列}` に置き換えた形などから重複キーを作り、ID の値だけが違うものを同じグループにする。`action=add` と `action=remove` のように動作を表す値が違うものは別グループにする。「ID の値」と「動作を表す値」は値の形で自動判定し（数字や UUID なら ID、英単語なら動作）、パラメーター名ごとに手で直せるようにする（§8 決定 5）。直した内容は案件ファイルに保存する。
- **CSV 出力（設計§4）**: 表示条件とは関係なく、選定した全行を `manualRank` の順に並べ、各重複グループの先頭を採る。その行の実値と経路を出し、番号を振り直す。経路が要確認のままの行は推定した経路を入れ、備考に「遷移要確認」と書く。プレビューを開いた時点の行と値を固定して（スナップショット）、その内容を出す（設計§6）。Excel へのコピーは崩れない形（先頭のゼロ、長い数字、セル内の改行）にし、CSV ファイルは加工せずそのまま出す（§8 決定 6）。Excel へのコピーをどう実現するかは M6 で確かめる。

## 6. マイルストーン

各段階は前の段階の完了条件を満たしてから始める。

| 段階 | 内容 | 完了条件 |
| --- | --- | --- |
| **M0 技術検証** | Burp Community で行う。Burp 同梱の Java のバージョン、Montoya の最小拡張の読み込み、Firefox `webRequest` で取れる項目、ローカル HTTP と番号ヘッダーの試作、§8.2 の実機確認 | 調べた結果を `docs/` に記録し、§8.2 の M0 の確認事項にすべて答えが出ている |
| **M1 移行と基盤** | §2.4 の手順（`groupId` の変更、`.idea/` をコミットから外す、を含む）。JUnit 5、GitHub Actions | `mvn -B verify` が CI で通る。jar を Burp に読み込むとタブが出る |
| **M2 取得と保存** | Proxy の通信取得、データモデル（§4.1〜4.2）、全原文の保存、永続 ID・取得番号、翌日再開、保存失敗からの復旧 | Burp を終了・再起動しても、全行の永続 ID・取得番号・原文（バイト単位で一致）が残る。保存失敗を起こす試験で復旧できる |
| **M3 初期選定と重複** | 設計§2 の規則、設計§4 の重複グループ、模擬ショップ（初版） | 規則の単体テストが通る。模擬ショップの「同じ通信か」の正解表と比べた指標（§7.3）を記録する |
| **M4 画面** | History に似た表、別項目の列、フィルターバー、下段（Request／Response・経路・備考）、ドラッグ並べ替え | 手動の並び順を変えても取得番号と表示の並び順が変わらない。手で直した内容が保存・再開後も残る |
| **M5 ブラウザー記録（Firefox）** | §3 の拡張と通信（ローカル HTTP・番号ヘッダー）、経路の木、通信との対応付け、要確認 | 模擬ショップの「どのクリックから出た通信か」の正解表と比べた指標を記録し、その結果から対応付けの規則を決める（§8 決定 4）。遅れて届いた応答が手で直した内容を上書きしない |
| **M6 CSV 出力** | 列選択ダイアログ、6 列の既定、Excel へのコピー（実現方法の確認を含む）、スナップショット | 出力行の選び方（設計§4）の単体テストが通る。Excel へのコピーで先頭のゼロ・長い数字・改行などが崩れない。CSV ファイルは加工されていない |
| **M7 総合検証と Chrome** | §7 の全試験、Chrome 対応 | §7 の全試験項目の結果と指標がそろい、問題があれば課題として記録されている |

## 7. 検証計画の実施方法（設計§6）

### 7.1 模擬ショップ

- 検証はすべて Burp Community で行う（§8 決定 1）。
- 検証用の小さな Web アプリをこのリポジトリ内（例: `testbed/mock-shop/`）に置き、`docker compose` で起動する（ホストに依存を入れない）。
- 試す状況（設計§6）をそれぞれ再現できる画面・API を用意する: 並行・遅延した通信、自動更新（定期的なポーリング）、別タブ（別ホストの SSO を含む）、SPA の画面遷移、ブラウザーと Burp のどちらか片方でしか見えない通信、再接続（Burp 拡張やブラウザー拡張の再起動）。
- 遅延や並行はサーバー側で決まった値で再現できるようにし、結果が毎回同じになるようにする。

### 7.2 正解表

- 「どの通信が同じものか」と「どのクリックから出た通信か」は別の正解表にし、別々に検証する（設計§6）。
- 正解表は CSV で持ち、各行に模擬ショップの決まった操作手順の番号と、期待する重複グループ・期待する経路を書く。

### 7.3 指標と比べ方

- 指標（設計§6）: 誤って確定した数、取りこぼし、要確認の割合、手で直すのにかかった時間。
- 前の 3 つは、拡張の保存データ（またはエクスポート）と正解表を比べる小さなスクリプトで数える。手で直すのにかかった時間は、試験者が計って記録する。

### 7.4 試験項目と実施する段階

| 試験項目（設計§6） | 段階 | 方法 |
| --- | --- | --- |
| 取得番号・表示の並び順・手動の並び順が混ざらない | M2（単体）、M4（画面） | 単体テストと、画面操作の手順書による確認 |
| 案件の中で変わらない永続 ID を持つ | M2 | 再起動の前後で全行の ID を比べる |
| 手で直した内容を遅れて届いた応答で上書きしない | M2（単体）、M5（実機） | 応答を遅らせる模擬ショップの API で確認 |
| 保存に失敗したときに復旧できる | M2 | 書き込み途中での強制終了、ディスクの書き込み不可を再現する |
| プレビューを開いた時点の内容を固定して出す | M6 | プレビュー表示後に行を変えても出力が変わらないこと |
| Excel のセルで先頭のゼロや改行などが崩れない | M6 | 先頭ゼロ・長い数字・改行・カンマ・ダブルクォート・`=` で始まる値を含む行を Excel へのコピーで貼り付けて確認する。CSV ファイルは元の値のまま（加工なし）であることを確認する |
| 試す状況（並行・遅延・自動更新・別タブ・SPA・片方でしか見えない通信・再接続） | M3（同一性）、M5（クリック由来）、M7（総合） | 模擬ショップと正解表で指標を出す |

## 8. 決定事項・残る確認事項・リスク

### 8.1 決定事項（2026-12-12 オーナー決定）

PR #1 で未決事項として挙げた 11 件は、次のとおり決めた。

| # | 事項 | 決定 | 反映先 |
| --- | --- | --- | --- |
| 1 | 対象とする Burp のエディション | Community 前提。検証も Community で行う。`extensionData()` のプロジェクト保存には頼らない | 設計 冒頭・§5、§2、§7.1 |
| 2 | 保存先 | 案件ごとの独自ファイル。案件を作るときにユーザーが保存場所を選ぶ | 設計§5、§4 |
| 3 | ブラウザー拡張と Burp 拡張の通信方式 | 詳しい情報（経路・クリック名）と通信を伴わないクリックは、ローカル HTTP（`127.0.0.1`、共有トークン、`Host` と `Origin` の確認）で送る。対応付けの土台はメソッド・URL・時刻・本文ハッシュの突き合わせ。Firefox では番号ヘッダー（`X-TP-Id`）で補強し、死活確認が直近で成功しているときだけ付ける。Burp 側は `ProxyRequestHandler#handleRequestReceived` で読み取って保存・削除し、`HttpHandler`（全ツール）でも念のため削除する。番号のない通信は要確認。Chrome はヘッダーなし（突き合わせだけ） | §3.2 |
| 4 | 通信の対応付けの規則 | 今は決めない。模擬ショップと正解表で、誤確定の数と要確認の割合を測ってから決める（8.2） | §6 M5 |
| 5 | 「ID の値」と「動作を表す値」の見分け方 | 値の形で自動判定する（数字や UUID なら ID、英単語なら動作）。パラメーター名ごとに手で直せる | 設計§4、§5 |
| 6 | Excel で崩れない出し方 | Excel へのコピーを崩れない形（先頭のゼロ、長い数字、セル内の改行）にする。CSV ファイルは加工せずそのまま出す。実現方法は M6 で確かめる | 設計§4、§5、§6 M6、§7.4 |
| 7 | ブラウザー拡張の入れ方 | Firefox Developer Edition に署名なしで入れる。Firefox 版を先に作る。Chrome は M7 のまま | 設計 冒頭、§3.1 |
| 8 | 秘密値を含むデータの扱い | ツール側では何もしない（権限設定・暗号化なし）。置き場所と PC の管理に任せる | 設計§4 |
| 9 | `groupId` と `.idea/` の扱い | `groupId` を `io.github.yuk1h1ra` に変え、`.idea/` はコミットから外す。M1 で実施する | §2.4、§6 M1 |
| 10 | Montoya API の版 | 実装を始める時点の最新に固定し、Burp 本体もそれ以上の版に上げて使う | 設計 冒頭、§2.4 |
| 11 | 重複グループから CSV に出す 1 行 | 手動の並び順で先頭の行。設計§4 の書き方もこれに合わせた（ID の値だけが違う通信は同じ重複グループとして 1 行にまとめ、出すのは手動の並びで先頭の行） | 設計§4、§5 |

### 8.2 残る確認事項

| # | 事項 | 内容 | 時期 |
| --- | --- | --- | --- |
| a | 外したヘッダーが Proxy 履歴に写るか | `handleRequestReceived` で `X-TP-Id` を外したとき、Proxy 履歴の Request に元のヘッダーが残るかを Community の実機で確かめる（決定 3） | M0 |
| b | ヘッダーで CORS プリフライトが増えないか | 別オリジンへの通信に `X-TP-Id` を付けたとき、ページから見てプリフライト（`OPTIONS`）が新たに発生しないかを確かめる（決定 3） | M0 |
| c | ローカル HTTP の通信が Proxy 履歴に混ざらないか | ブラウザー拡張から `127.0.0.1` の Burp 拡張への通信が、Proxy を通らず履歴に残らないかを確かめる（決定 3） | M0 |
| d | 対応付けの規則 | 模擬ショップと正解表で、誤って確定した数と要確認の割合を測り、どの項目がどこまで一致したら「確定」にするかを決める（決定 4） | M5 |
| e | Excel へのコピーの実現方法 | 先頭のゼロ・長い数字・セル内の改行が崩れない形式を実際の Excel で確かめて決める（決定 6） | M6 |
| f | Montoya API の具体的な版 | 実装を始める時点の最新版を調べて固定し、使う Burp 本体の版をそれ以上にする（決定 10） | M1 |

### 8.3 リスク

- 全原文を丸ごと保存するため、案件が長いとデータ量と保存時間が大きくなる。M2 で大きな応答（数 MB 級）を含む試験をする。
- 自動更新や並行通信が多い画面では、クリックとの対応付けが「要確認」に偏るおそれがある。M5 で要確認の割合を測って判断する。
- ブラウザー拡張の API は Firefox と Chrome で差がある。Chrome 対応（M7）で作り直しが出るおそれがあるので、ブラウザー依存の部分を background の一部に閉じ込める。
- 旧 Extender API はもう積極的に保守されていない（§2.1）ため、旧 API に戻す選択肢は取らない。
- 番号ヘッダー（決定 3）に関するもの:
  - Service Worker などタブに属さない通信は `tabId` が `-1` になり、経路の木に結び付けられない。扱いは M5 で決める。
  - リダイレクトや認証の再送で、1 つの `requestId` に複数の通信が出る。番号の「転送回数」で区別するが、取りこぼしがないか M5 で確かめる。
  - 他の拡張が通信を書き換えて、付けたヘッダーを取り消すことがある。そのときは番号のない通信として要確認になる。
  - 権限が取り消されるなどでヘッダーが付かなくなると、番号のない通信が急に増える。急増したら警告を出す。
  - ブラウザーのプロキシー除外先（Burp を通らない宛先）への通信では、ヘッダーが外されないまま相手に届いてしまう。M0 で漏れ方を確かめ、防ぎ方を決める。
