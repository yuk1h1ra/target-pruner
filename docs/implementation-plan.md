# Target Pruner 実装計画

[設計書（docs/design.md）](design.md) の決定事項を実現するための計画。設計書の決定事項は変えない。設計書で決まっていない点は「未決事項」（§8）に挙げ、この計画では決めない。以下、設計書の節を「設計§n」と書く。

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
- 設計に必要な機能が Montoya API にそろっている（2.3 節）。特に、通信の原文（`HttpRequestResponse`）を型付きで扱え、プロジェクトに保存する `Persistence` がある。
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
| 原文の保存（§5） | `HttpRequest#toByteArray()` / `HttpResponse#toByteArray()`（`ByteArray`）、`PersistedObject#setHttpRequestResponse` / `setByteArray` / `setChildObject` |
| 案件の識別（§6 永続ID） | `api.project().id()` / `name()` |
| 画面（§3） | `api.userInterface().registerSuiteTab(String, Component)`、`createHttpRequestEditor()` / `createHttpResponseEditor()`（下段の Request／Response）、`registerContextMenuItemsProvider` |
| 終了処理 | `api.extension().registerUnloadingHandler(ExtensionUnloadingHandler)` |
| JSON（ブラウザー拡張との通信） | `api.utilities().jsonUtils()` |

### 2.4 移行手順（マイルストーン M1 で実施）

1. `pom.xml`
   - 依存を `burp-extender-api` から `montoya-api`（実装開始時点の最新版。2026-12-12 時点では 2026.7）に替え、`<scope>provided</scope>` にする（公式例の `compileOnly` に相当。jar に API を同梱しない）。
   - `maven.compiler.source/target` を 11 から 17 に上げる（`maven.compiler.release` = 17 でもよい）。
   - `groupId` の `org.example` は変更候補だが、変えるかは未決（§8）。
2. `src/main/java/burp/BurpExtender.java` を削除し、`targetpruner.TargetPruner implements BurpExtension` を入口にする。`initialize` では `api.extension().setName("Target Pruner")` と最小限の登録だけを行い、重い処理は別スレッドに逃がす。
3. `.idea/artifacts/target_pruner_jar.xml` の旧 API jar 展開設定と、`.idea/misc.xml` の JDK 11 指定を更新する（`.idea/` をコミットし続けるかは未決、§8）。
4. JUnit 5 を test scope で追加し、`mvn -B verify` が通る状態にする。GitHub Actions に `mvn -B verify`（JDK 17、Docker 不要の標準 runner）を追加する。
5. 実機確認: 生成した jar を Burp の Extensions に読み込み、タブが出てエラーが出ないこと。Burp 同梱の Java ランタイムのバージョンもこのとき記録する。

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
- 拡張は個人利用の未署名拡張として `about:debugging` から一時読み込みする前提で始める（配布方法は未決、§8）。

使う WebExtension API（`webRequest` の各イベントで取れる項目、Firefox と Chrome の Manifest V3 での差、`webRequest` の権限）は、M0 の技術検証で MDN／Chrome の公式文書と実機で確かめてから使う。この計画では細部を前提にしない。

### 3.2 Burp 拡張との通信

#### 方式の候補（どれにするかは未決、§8）

| 方式 | 概要 | 長所 | 短所 |
| --- | --- | --- | --- |
| A. ローカル HTTP | Burp 拡張が `127.0.0.1` で小さな HTTP サーバーを開き、ブラウザー拡張の background が `fetch` で JSON を送る | 実装が単純。Firefox と Chrome で同じ | ポートの衝突と、他プロセスからの書き込みを防ぐ認証（共有トークン）が要る |
| B. ローカル WebSocket | A と同じだが常時接続にする | 双方向（Burp 側から「再送して」と言える） | 再接続処理が要る |
| C. 識別ヘッダーの付与 | ブラウザー拡張が送信する通信に操作 ID のヘッダーを付け、Burp 側で読んで外す | 通信と操作の対応が確実になる | 対象サイトへの通信を書き換える。外し忘れると診断結果に影響する |

#### 計画上の前提（どの方式でも共通）

- ブラウザー拡張は「操作イベント」と「観測した通信イベント」を、拡張内の連番付きで送る。Burp 側は連番で重複と欠落を検知する。
- 送信に失敗したら background のキュー（`storage.local`）に残し、再接続後に再送する（設計§6「再接続」）。
- 対応付け（どのクリックから出た通信か）は Burp 側で行う。ブラウザー側の通信イベントと Burp の通信を、メソッド・URL・時刻・本文のハッシュで突き合わせる。1 つに決まらないものは「要確認」にする（設計§3）。
- Burp 拡張と通信するための自分自身の通信は、Proxy 履歴や対象行に混ざらないようにする（ブラウザーのプロキシー除外設定に依存するので M0 で確認）。

## 4. データモデル

保存形式は、全原文を丸ごと持つこと（設計§5）と保存失敗からの復旧（設計§6）を満たせるかで決める。保存先の候補は §8 の未決事項に挙げる。以下はどの保存先でも共通の論理モデル。

### 4.1 案件（Case）

| 項目 | 内容 |
| --- | --- |
| `caseId` | 案件の ID（UUID）。Burp の `project().id()` と対応付けて持つ |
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

対象選定・重複番号・要確認は、別々の項目として持つ（設計§3）。取得番号・表示の並び順・手動の並び順は、別々の項目（表示の並び順は行の外）として持ち、互いに計算で作らない（設計§6）。

### 4.3 操作と経路（ブラウザー記録）

- `Action`: `actionId`、`tabId`、`parentActionId`（経路の木の親）、種別（クリック／Enter／戻る／遷移）、要素名、時刻。
- `ExchangeLink`: `exchangeId` と `actionId` の対応、確度（確定／推定）。1 回のクリックで複数の API が呼ばれたら、同じ `actionId` を持つ複数の行になる（設計§1）。

### 4.4 翌日の再開（設計§5）

- 案件のデータは追記を基本にし、書き込みが途中で止まっても前の正しい状態に戻せる形にする（例: 書き込み用の一時ファイルを作ってから置き換える、追記ログと定期的なまとめを組み合わせる）。具体的な方式は保存先とあわせて決める（§8）。
- 起動時に案件を読み込み、永続 ID・取得番号・手動の並び順・手で直した内容・経路が前日と同じであることを確認する（M2 の完了条件）。

## 5. 処理の流れ（初期選定と CSV）

- **初期選定（設計§2）**: 通信を受けた時点で規則を当てて `selected` の初期値を決める。規則は純粋関数として実装し、単体テストで設計§2 の各例（クエリも本文も空の POST、パラメーターなしの GET、静的画像、`v` だけの GET、`GET /report.png?id=42`）を確かめる。
- **重複（設計§4）**: URL のクエリ値を `{数値}`／`{文字列}` に置き換えた形などから重複キーを作り、ID の値だけが違うものを同じグループにする。`action=add` と `action=remove` のように動作を表す値が違うものは別グループにする。「ID の値」と「動作を表す値」をどう見分けるかの規則は M3 で模擬ショップの正解表と照らして詰める。
- **CSV 出力（設計§4）**: 表示条件とは関係なく、選定した全行を `manualRank` の順に並べ、各重複グループの先頭を採る。その行の実値と経路を出し、番号を振り直す。経路が要確認のままの行は推定した経路を入れ、備考に「遷移要確認」と書く。プレビューを開いた時点の行と値を固定して（スナップショット）、その内容を出す（設計§6）。

## 6. マイルストーン

各段階は前の段階の完了条件を満たしてから始める。

| 段階 | 内容 | 完了条件 |
| --- | --- | --- |
| **M0 技術検証** | Burp 同梱の Java のバージョン、Montoya の最小拡張の読み込み、Firefox `webRequest` で取れる項目、ローカル通信（§3.2 の候補）の試作、ブラウザー拡張の通信が Proxy 履歴に混ざらないか | 調べた結果を `docs/` に記録し、§8 の技術的な未決事項に判断材料がそろっている |
| **M1 移行と基盤** | §2.4 の手順。JUnit 5、GitHub Actions | `mvn -B verify` が CI で通る。jar を Burp に読み込むとタブが出る |
| **M2 取得と保存** | Proxy の通信取得、データモデル（§4.1〜4.2）、全原文の保存、永続 ID・取得番号、翌日再開、保存失敗からの復旧 | Burp を終了・再起動しても、全行の永続 ID・取得番号・原文（バイト単位で一致）が残る。保存失敗を起こす試験で復旧できる |
| **M3 初期選定と重複** | 設計§2 の規則、設計§4 の重複グループ、模擬ショップ（初版） | 規則の単体テストが通る。模擬ショップの「同じ通信か」の正解表と比べた指標（§7.3）を記録する |
| **M4 画面** | History に似た表、別項目の列、フィルターバー、下段（Request／Response・経路・備考）、ドラッグ並べ替え | 手動の並び順を変えても取得番号と表示の並び順が変わらない。手で直した内容が保存・再開後も残る |
| **M5 ブラウザー記録（Firefox）** | §3 の拡張と通信、経路の木、通信との対応付け、要確認 | 模擬ショップの「どのクリックから出た通信か」の正解表と比べた指標を記録する。遅れて届いた応答が手で直した内容を上書きしない |
| **M6 CSV 出力** | 列選択ダイアログ、6 列の既定、Excel へのコピー、スナップショット | 出力行の選び方（設計§4）の単体テストが通る。Excel で先頭のゼロ・改行などが崩れない |
| **M7 総合検証と Chrome** | §7 の全試験、Chrome 対応 | §7 の全試験項目の結果と指標がそろい、問題があれば課題として記録されている |

## 7. 検証計画の実施方法（設計§6）

### 7.1 模擬ショップ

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
| Excel のセルで先頭のゼロや改行などが崩れない | M6 | 先頭ゼロ・改行・カンマ・ダブルクォート・`=` で始まる値を含む行を出し、Excel で開いて確認する |
| 試す状況（並行・遅延・自動更新・別タブ・SPA・片方でしか見えない通信・再接続） | M3（同一性）、M5（クリック由来）、M7（総合） | 模擬ショップと正解表で指標を出す |

## 8. 未決事項とリスク

この計画では決めない。決める人と時期を付けて解消する。

| # | 事項 | 内容・選択肢 | 決める時期 |
| --- | --- | --- | --- |
| 1 | 対象とする Burp のエディション | 翌日再開（設計§5）を Burp のプロジェクト保存（`extensionData()`）で実現すると、Community ではメモリー上にしか残らない。Professional 前提にするか、Community も対象にするか | M0 |
| 2 | 保存先 | (a) Burp プロジェクト（`extensionData()`）、(b) 案件ごとの独自ファイル（どこに置くか）、(c) 両方。全原文を丸ごと保存するとデータが大きくなる。保存失敗からの復旧のしやすさも比べる | M0〜M2 |
| 3 | ブラウザー拡張と Burp 拡張の通信方式 | §3.2 の A／B／C。C は対象サイトへの通信を書き換えるので、採るかは特に要確認 | M0 |
| 4 | 通信の対応付けの規則 | ブラウザー側と Burp 側の通信を、どの項目がどこまで一致したら「確定」にするか。決まらないものは要確認にする前提 | M3〜M5 |
| 5 | 「ID の値」と「動作を表す値」の見分け方 | 設計§4 の `action=add`／`action=remove` の区別を、自動でどこまで判定するか（パラメーター名の一覧、値の種類、手での指定） | M3 |
| 6 | Excel で崩れない出し方 | CSV をそのまま Excel で開くと先頭のゼロが落ちることがある。CSV の書き方の工夫で足りるか、Excel へのコピー（タブ区切りなど）の形式で対応するか | M6 |
| 7 | ブラウザー拡張の配布・読み込み方法 | 一時読み込みで足りるか、署名や社内配布が要るか | M5 |
| 8 | 秘密値を含むデータの扱い | 設計§4 で秘密値も実値で出すことは決定済み。そのうえで、保存ファイルや CSV の置き場所・権限をどうするか | M2 |
| 9 | `groupId`（`org.example`）と `.idea/` の扱い | `groupId` を変えるか。`.idea/` をコミットし続けるか | M1 |
| 10 | Montoya API の版の追従 | 2026.x と頻繁に版が上がる。どの版を最低にするか（Burp 本体の版とあわせて） | M1 |
| 11 | 重複グループから出す 1 行の解釈 | 設計§4 に「ID の値だけが違う通信は、最後の 1 行にまとめる」と「手動の並び順で各重複グループの先頭を採る」の 2 つの書き方がある。両者が同じことを指すのか（例: 最後の 1 行を手で先頭に動かす運用）、どちらを優先するのかを設計者に確認する。この計画の §5 は「手動の並び順で各重複グループの先頭を採る」で書いている | M6 より前 |

### リスク

- 全原文を丸ごと保存するため、案件が長いとデータ量と保存時間が大きくなる。M2 で大きな応答（数 MB 級）を含む試験をする。
- 自動更新や並行通信が多い画面では、クリックとの対応付けが「要確認」に偏るおそれがある。M5 で要確認の割合を測って判断する。
- ブラウザー拡張の API は Firefox と Chrome で差がある。Chrome 対応（M7）で作り直しが出るおそれがあるので、ブラウザー依存の部分を background の一部に閉じ込める。
- 旧 Extender API はもう積極的に保守されていない（§2.1）ため、旧 API に戻す選択肢は取らない。
