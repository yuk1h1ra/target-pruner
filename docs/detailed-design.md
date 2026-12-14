# Target Pruner 詳細設計（2026-12-12 初版）

[基本設計（design.md）](design.md) と [実装計画（implementation-plan.md）](implementation-plan.md) を、実装者が迷わず作れる粒度まで落としたもの。基本設計の節を「設計§n」、実装計画の節を「計画§n」、第三者レビュー（2026-12-12）の指摘番号を「レビューA1」のように書く。

## 0. この文書の読み方

- **API の確認状況**: Montoya API は Maven Central の `net.portswigger.burp.extensions:montoya-api:2026.7` の jar（`javap`）と同梱の Javadoc で、Firefox の WebExtensions API は MDN で確かめた。確かめられなかったものは「**未確認（M0 で確認）**」と書き、§15 にまとめた。
- **仮の値**: しきい値など、模擬ショップで測って決めるものは「（仮）」と書き、設定で変えられるようにする。
- **判断の理由**: 詳細設計の中で決めたことには「理由:」を添えた。
- **オーナーの決定事項**: 初版でオーナーに問いとして挙げた 10 件は、2026-12-12 にオーナーが決め、本文に反映した。決定の一覧は §16。

## 1. 全体構成

```text
 Firefox Developer Edition                        Burp Suite Community
 ┌───────────────────────────────┐   ローカル HTTP   ┌──────────────────────────────────────┐
 │ content script                 │  (127.0.0.1)    │ Target Pruner（Montoya 拡張）          │
 │  クリック・Enter の検知と要素名  │ ─────────────▶ │  bridge   : イベント受信・認証・連番     │
 │ background（イベントページ）     │  操作・観測した  │  capture  : Proxy の通信を取得         │
 │  webRequest / webNavigation    │  通信のイベント  │  link     : 突き合わせ・経路の木        │
 │  連番付与・送信キュー            │                 │  rules    : 初期選定・重複キー         │
 └──────────────┬────────────────┘                 │  store    : 案件ファイル（SQLite）      │
                │ プロキシ設定で Burp を通す            │  export   : CSV・Excel コピー          │
                └──────────────────────────────────▶ │  ui       : Burp のタブ                │
                         対象サイトへの通信            └──────────────────────────────────────┘
```

- ブラウザー拡張は「起きたこと（操作・ナビゲーション・観測した通信）」を送るだけの薄い作りにする。経路の木・突き合わせ・要確認の判定はすべて Burp 拡張で行う。
  - 理由: Firefox の Manifest V3 の background は常駐しないイベントページで、メモリー上の状態が消えうる（MDN の `background` の項: MV3 では `persistent` は既定で false、Firefox は `background.service_worker` に対応せず `scripts` だけ）。判定を Burp 側に置けば、ブラウザー側で失ってはならない状態は送信キューと連番だけになり、翌日再開も案件ファイル 1 つで済む。
- 番号ヘッダー（`X-TP-Id`）は入れない（オーナー決定。設計§6）。対応付けは突き合わせだけで作り、足りないと分かったときに §8.7 の方針で足す。

## 2. モジュール分割

### 2.1 Burp 拡張（Java 17、Maven）

パッケージは既存の `targetpruner` を根にする（計画§2.4 の入口クラス名に合わせる）。`groupId` は `io.github.yuk1h1ra`（計画§8.1 決定 9）。

| パッケージ | 主なクラス | 役割 | Montoya に依存するか |
| --- | --- | --- | --- |
| `targetpruner` | `TargetPruner`（`BurpExtension`） | 入口。`initialize` で名前を付け、各部品を組み立て、ハンドラーとタブを登録する。重い処理（案件を開くなど）は別スレッドへ | する |
| `targetpruner.capture` | `ProxyCapture`（`ProxyRequestHandler`・`ProxyResponseHandler`）、`ScopeService`、`MessageAdapter` | Proxy の通信を受け取り、Montoya の型を自前の `CapturedRequest`／`CapturedResponse` に変換してキューへ渡す | する（この層だけ） |
| `targetpruner.model` | `CaseInfo`、`Exchange`、`Action`、`PathNode`、`BrowserRequest`、`BrowserSession`、`Gap`、`Override`、列挙型 | データモデル（§3） | しない |
| `targetpruner.store` | `CaseStore`、`CaseWriter`、`Schema`、`Migrations` | 案件ファイルの読み書き（§4） | しない |
| `targetpruner.rules` | `InitialSelector`、`StaticFileRule`、`ParamFilter`、`ValueClassifier`、`PathSegmentClassifier`、`DupKeyBuilder`、`BodyParsers`（`FormParser`・`JsonNormalizer`・`GraphQlDetector`・`MultipartParser`） | 初期選定（§5）と重複キー（§6） | しない |
| `targetpruner.link` | `PageKey`、`PathTree`、`RequestMatcher`、`ActionAttributor`、`ReviewEvaluator` | 経路の木（§7）と突き合わせ（§8） | しない |
| `targetpruner.bridge` | `LocalServer`、`RequestGuard`、`EventDecoder`、`SequenceTracker`、`Pairing` | ローカル HTTP（§9） | しない |
| `targetpruner.export` | `OutputSelector`、`ColumnDef`、`Columns`、`ExportSnapshot`、`CsvWriter`、`ExcelClipboard` | CSV と Excel コピー（§11） | しない |
| `targetpruner.ui` | `MainTab`、`CaseBar`、`ExchangeTableModel`、`ExchangeTable`、`FilterBar`、`DetailPane`、`ExportDialog`、`SettingsPanel`、`StatusBar` | 画面（§10） | 下段のエディターだけする |
| `targetpruner.util` | `Clock`、`Ids`、`Hashes`、`Log` | 時刻（試験で差し替える）、UUID、SHA-256、ログ | しない |

- 判定の部品（`rules`・`link`・`export`）は Montoya の型に依存させない。理由: Burp なしで単体テストできるようにするため。Montoya の `HttpRequest#parameters()` は使わず、自前で解析する（JSON の入れ子や GraphQL をどう返すかが Javadoc から読み取れず、試験もできないため）。
- 依存ライブラリ（jar に同梱。`maven-shade-plugin`）:
  - Gson（JSON の解析と、ローカル HTTP の JSON）。理由: 小さく、依存がない。Montoya の `JsonUtils` はパスを指定して値を読む作りで、モデルの読み書きには向かない。
  - `org.xerial:sqlite-jdbc`（案件ファイル。§4）。
  - 版は M1 の時点の最新に固定する。
- ローカル HTTP のサーバーは JDK 標準の `com.sun.net.httpserver.HttpServer`（`jdk.httpserver` モジュール）を使う。Burp 同梱の Java ランタイムにこのモジュールが入っているかは**未確認（M0 で確認）**。無ければ `ServerSocket` で最小の HTTP/1.1 を自作する。

### 2.2 スレッド

| スレッド | 仕事 | 規則 |
| --- | --- | --- |
| Burp の Proxy スレッド | `handleRequestReceived` などが呼ばれる | バイト列の取り出しとキューへの投入だけ。判定や書き込みをしない（Proxy を遅くしないため） |
| `tp-core`（1本） | キューからイベントを取り、モデルを更新し、判定（選定・重複・突き合わせ・経路）を行う | モデルを書き換えるのはこのスレッドだけ。理由: 遅れて届く応答と手での修正の競合（設計§6）を、1本の順序で解決するため |
| `tp-writer`（1本） | 変更を案件ファイルに書く | §4.3 |
| `tp-http` | ローカル HTTP の受信 | 検証して `tp-core` のキューへ渡すだけ |
| Swing の EDT | 画面 | 画面からの変更（チェック、並べ替え、備考）は「操作イベント」として `tp-core` へ渡す。表への反映は `SwingUtilities.invokeLater` |

## 3. データモデル

時刻はすべて UNIX エポックのミリ秒（`long`、UTC）。ID は UUID 文字列。

### 3.1 番号と並び順の関係（レビューC3 の見直しを含む）

| 名前 | 持つ場所 | 振り方 | 変わるか | 使い道 |
| --- | --- | --- | --- | --- |
| 永続 ID（`Exchange.id`） | 各行 | 取得時に UUID | 変わらない | 他のすべての参照のキー（設計§6） |
| 取得番号（`captureNo`） | 各行 | 案件内で取得した順に 1, 2, 3…（`CaseInfo.nextCaptureNo`） | 変わらない | 画面の「#」列。人が行を指すときの番号 |
| 操作内の通信順（`manualRank`） | 各行 | 取得時に「最大値 + 1000」 | 同じ操作内でのドラッグで変わる | 同じ操作に属する通信を並べる |
| 兄弟操作の順序 | 案件設定（`route.operationOrder`） | 親の経路と子の操作名の順序を保存する。指定がなければ枝の最小取得番号順 | 同じ親の下でのドラッグで変わる | ツリー表示・出力順 |
| 表示の並び順 | 行の外（`settings` の表示状態） | 列見出しのクリック | 自由に変わる | 見た目だけ。他の値を変えない |
| 重複番号（`dupGroupNo`） | 重複キーごと（`dup_group` 表） | 新しい重複キーが現れた順に 1, 2, 3… | キーが同じ限り変わらない | 画面の「重複」列 |
| 手動の代表 | 案件設定（`duplicate.representative.<重複番号>`） | 右クリックで行の永続 ID を指定 | 指定・解除で変わる | 重複グループで優先する通信 |
| 出力の No. | 持たない | 出力のたびに 1 から（設計§4） | 毎回 | CSV／Excel だけ |

- **Burp の履歴番号は持たない**（レビューC3 の結論）。理由: Community では Burp を再起動すると履歴の番号が初めからになり、翌日には別の通信を指してしまう。取得番号が同じ役目（人が行を指す番号）を果たす。同じ Burp を起動している間だけ要る対応（要求と応答の結び付け）は、`InterceptedRequest#messageId()` をメモリー上で使う（§8.1）。`messageId()` は Javadoc で「1 組の要求と応答に固有の ID」とされている。Proxy 履歴の `ProxyHttpRequestResponse#id()` と同じ値かは**未確認**だが、この設計では使わない。
- `manualRank` は間を空けた整数で持ち、間が詰まったら（隣との差が 1 未満になる位置に入れるとき）全行を 1000 刻みで振り直す。振り直しは並び順を変えない。
- 翌日に追加した行は、末尾（最大値 + 1000）に入る（レビューB1）。

### 3.2 案件（`CaseInfo`。`meta` 表）

| 項目 | 型 | 必須 | 意味 |
| --- | --- | --- | --- |
| `schemaVersion` | int | 必須 | 案件ファイルの形式の版（§4.2） |
| `caseId` | UUID | 必須 | 案件の ID |
| `caseName` | string | 必須 | 案件名（作るときに入力。既定はファイル名） |
| `createdAt` / `updatedAt` | long | 必須 | 作成・最終更新の時刻 |
| `nextCaptureNo` | long | 必須 | 次に振る取得番号 |
| `appVersion` | string | 必須 | 最後に書いた拡張の版（調査用） |
| `pairedOrigin` | string | 任意 | ペアリング済みのブラウザー拡張の Origin（§9.3） |
| `token` | string | 必須 | ローカル HTTP の共有トークン（§9.3） |

### 3.3 通信（`Exchange`。`exchange` 表）— 1 通信 1 行

| 項目 | 型 | 必須 | 意味 |
| --- | --- | --- | --- |
| `id` | UUID | 必須 | 永続 ID |
| `captureNo` | long | 必須 | 取得番号（一意） |
| `manualRank` | long | 必須 | 操作内の通信順 |
| `source` | enum `BURP` / `BROWSER` / `BOTH` | 必須 | どちらで見えたか。`BROWSER` は Burp 未通過（§10.5） |
| `inScope` | bool | 必須 | 取得時に Target scope の範囲内だったか（`HttpRequest#isInScope()`） |
| `host` / `port` / `secure` | string / int / bool | `BROWSER` 以外は必須 | 通信先（レビューA5）。`HttpRequest#httpService()` の `host()`・`port()`・`secure()` |
| `method` | string | 必須 | メソッド（大文字） |
| `url` | string | 必須 | 完全な URL（`HttpRequest#url()`、`BROWSER` はブラウザーが観測した URL） |
| `requestedAt` | long | 必須 | Burp が要求を受けた時刻（`BROWSER` はブラウザーの `timeStamp`） |
| `respondedAt` | long | 任意 | 応答を受けた時刻 |
| `statusCode` | int | 任意 | 応答の状態コード |
| `responseMime` | string | 任意 | `HttpResponse#mimeType()` の名前（静的ファイルの判定に使う） |
| `request` | bytes | `BROWSER` 以外は必須 | Request の原文（丸ごと） |
| `response` | bytes | 任意 | Response の原文（丸ごと）。範囲外では保存しない |
| `responseOmitted` | bool | 必須 | 範囲外のため応答を保存しなかったら true |
| `selected` | bool | 必須 | 対象選定 |
| `note` | string | 必須（空可） | 備考。取得時に初期選定の自動の文言（§5.4）を入れ、以後は人が直せる |
| `dupKey` | string | 必須 | 重複キー（§6）。設定や上書きが変わったら作り直す |
| `dupExcluded` | bool | 必須 | 「重複から外す」で、この行だけ単独のグループにする |
| `linkActionId` | UUID | 任意 | この通信を出した操作（§8） |
| `linkNodeId` | UUID | 任意 | 操作がなく、画面にだけ結び付けたときのノード（§8.4） |
| `linkConfidence` | enum `CONFIRMED` / `ESTIMATED` / `NONE` | 必須 | 経路の確度 |
| `linkReason` | string | 任意 | 推定・未確定の理由（画面の「要確認」の説明に出す） |
| `browserRequestId` | UUID | 任意 | 突き合わせた `BrowserRequest` |
| `transitionOverride` | string | 任意 | 人が直した経路の文字列。あればこれを出す |
| `reviewCleared` | bool | 必須 | 人が「要確認を外す」をしたら true |
| `editedFields` | set<string> | 必須 | 人が直した項目の名前（`selected`・`note`・`transition`・`review`・`dupExcluded`） |

- **要確認（レビューB2）**: 列には持たず、`linkConfidence != CONFIRMED && !reviewCleared` で計算する。重複の判定には確度の項目を設けない。理由: 重複キーは決まった規則から一意に作るので「自信がない」状態がなく、違っていたら §6.6 の上書きで直す。
- **遅れて届いた応答で上書きしない（設計§6）**: `editedFields` にある項目は、応答の到着・突き合わせのやり直し・設定の変更・初期選定のやり直しのどれでも書き換えない。経路は `linkActionId` が後から変わっても、`transitionOverride` があればそちらを出す。

### 3.4 操作（`Action`。`action` 表）

| 項目 | 型 | 必須 | 意味 |
| --- | --- | --- | --- |
| `id` | UUID | 必須 | 永続 ID |
| `browserSessionId` / `seq` | UUID / long | 必須 | 送ってきたブラウザーの起動ごとの ID と連番（§9） |
| `tabId` | int | 必須 | タブ |
| `kind` | enum `CLICK` / `ENTER` / `TYPED` / `BOOKMARK` / `NEW_TAB` / `BACK_FORWARD` / `RELOAD` / `LINK_NAV` / `OTHER_NAV` | 必須 | 操作の種類（§7.2） |
| `label` | string | `CLICK`・`ENTER` は必須 | 要素名（例: `購入する`、`キーワード（Enter）`） |
| `labelContext` | string | 任意 | 同じ文言の要素を区別する補足（§7.5） |
| `pageUrl` | string | 必須 | 操作した時点の画面の URL |
| `fromNodeId` | UUID | 任意 | 操作した画面のノード |
| `toNodeId` | UUID | 任意 | 操作の結果たどり着いた画面のノード（画面が変わらなければ空） |
| `time` | long | 必須 | 操作の時刻（ブラウザーの時計） |

### 3.5 経路ノード（`PathNode`。`path_node` 表）

| 項目 | 型 | 必須 | 意味 |
| --- | --- | --- | --- |
| `id` | UUID | 必須 | 永続 ID |
| `pageKey` | string | 必須 | 画面のキー（§7.1）。案件内で一意 |
| `parentId` | UUID | 根は空 | 親ノード |
| `edgeActionId` | UUID | 根は空 | 親からこのノードに来た操作 |
| `depth` | int | 必須 | 根からの段数 |
| `rootLabel` | string | 根は必須 | 根の表示（§7.4） |
| `sampleUrl` | string | 必須 | 最初に見た URL（画面での説明用） |

### 3.6 ブラウザーで観測した通信（`BrowserRequest`。`browser_request` 表）

| 項目 | 型 | 必須 | 意味 |
| --- | --- | --- | --- |
| `id` | UUID | 必須 | 永続 ID |
| `browserSessionId` / `seq` | UUID / long | 必須 | 送信元と連番 |
| `requestId` | string | 必須 | `webRequest` の `requestId`（MDN: ブラウザーのセッション内で一意） |
| `tabId` / `frameId` | int | 必須 | タブ（タブに属さないなら -1）とフレーム |
| `type` | string | 必須 | `main_frame`・`xmlhttprequest` など |
| `method` / `url` | string | 必須 | メソッドと URL |
| `time` | long | 必須 | `onBeforeRequest` の `timeStamp` |
| `bodyDigest` | string | 任意 | 本文の要約（§8.2） |
| `statusCode` / `fromCache` / `error` | int / bool / string | 任意 | `onCompleted`／`onErrorOccurred` の結果 |
| `matchedExchangeId` | UUID | 任意 | 突き合わせた通信 |

### 3.7 その他の表

| 表 | 項目 | 意味 |
| --- | --- | --- |
| `browser_session` | `id`、`origin`、`firstSeenAt`、`lastSeenAt`、`maxContiguousSeq`、`receivedSeqs`（欠けがある範囲だけ） | 連番の管理（§9.5） |
| `gap` | `id`、`browserSessionId`、`fromSeq`、`toSeq`、`timeFrom`、`timeTo` | 取り戻せなかった欠落。この時間帯の行は要確認にする（§9.5） |
| `dup_group` | `dupKey`（主キー）、`groupNo`（一意） | 重複番号の対応（§3.1） |
| `override` | `kind`（`PARAM` / `SEGMENT`）、`host`、`scopeKey`、`decision`（`ID` / `ACTION` / `LITERAL`） | 人による判定の上書き（§6.6） |
| `settings` | `key`、`value`（JSON） | 案件ごとの設定（§10.6）と表示状態（列の幅・並び順・フィルター） |

### 3.8 記録の区切りラベル（レビューB6 の結論）

- 今は入れない。機能もデータの項目も持たない（オーナー決定。§16）。
- 将来の拡張: 一般ユーザー・管理者のようにロールを変えて記録する使い方が要るようになったら、ラベルの項目を足し（案件ファイルの版を上げて移行する。§4.2）、重複キーに入れるかをそのときに決める。

## 4. 案件ファイル

### 4.1 形式

- 1 案件 = 1 ファイル。SQLite 3 のデータベースで、拡張子は `.tpcase`。案件を作るときにユーザーがファイルの保存場所を選ぶ（設計§5）。
- 理由: 原文を丸ごと（数 MB の応答も）持ち、手での修正のような小さな変更を頻繁に書き、途中で止まっても壊れないことが要る。SQLite はトランザクションと書き込み途中の復旧（ジャーナル）を持ち、行単位で更新でき、1 ファイルで持ち運べる。JSON を丸ごと書き直す方式は、案件が大きくなると保存のたびに全量を書くことになる。
- 原文は `BLOB` で丸ごと持つ（切らない）。
- `sqlite-jdbc` はネイティブライブラリを使う。Burp の拡張として読み込んだときに Windows・macOS・Linux で動くかは**未確認（M0 で確認）**。動かない場合は、純 Java の代案（追記ログ＋定期的なまとめファイル）に切り替える。

### 4.2 版番号と移行

- `PRAGMA user_version` と `meta.schemaVersion` に同じ版番号（最初は 1）を書く。
- 開くときに版を比べる。
  - 同じ: そのまま開く。
  - 古い: 開く前に `<名前>.tpcase.bak-v<旧版>` へ複製し、`Migrations` で 1 版ずつ上げる。移行は 1 トランザクション。
  - 新しい（新しい拡張で書いたもの）: 開かずに「この案件は新しい版の Target Pruner で作られています」と出す。

### 4.3 書き込みの原子性

- 設定: `journal_mode=WAL`、`synchronous=FULL`、`foreign_keys=ON`。理由: WAL は書き込み中も画面からの読み出しを止めず、`synchronous=FULL` でコミットした内容を電源断でも失わない。
- 書くのは `tp-writer` だけ。`tp-core` からの変更を受け取り、**最大 500 ms（仮）または 200 件（仮）ごとに 1 トランザクション**でまとめて書く。手での修正（チェック・備考・経路・並べ替え）は待たずにすぐコミットする。
- 案件を閉じるとき・Burp の拡張が外れるとき（`api.extension().registerUnloadingHandler`）は、キューを書き切ってから `PRAGMA wal_checkpoint(TRUNCATE)` で 1 ファイルに戻す。
- WAL を使うので、開いている間は同じ場所に `-wal`・`-shm` ファイルができる。案件ファイルを複製・移動するのは閉じてからにする（README に書く）。

### 4.4 保存失敗からの復旧（設計§6）

| 状況 | 動き |
| --- | --- |
| コミットの失敗（ディスクが一杯、書き込み不可、ファイルのロック） | トランザクションは戻る。未保存の変更は `tp-writer` のキューにメモリー上で残す。画面の上に赤い帯「保存できていません（未保存 N 件）」を出し、10 秒（仮）ごとに書き直す。帯の「別の場所に保存」で、新しいファイルに案件全体を書き出してから（`VACUUM INTO`）、そちらに切り替えて未保存分を書く |
| 書き込み途中の強制終了・電源断 | 次に開くとき SQLite が WAL から自動で戻す。コミット前の分は失われるが、最大 500 ms（仮）分の取得だけで、手での修正はすぐコミットしているので残る |
| ファイルの破損（開けない、`PRAGMA integrity_check` が ok でない） | 開かずに知らせ、直前のバックアップ（§4.5）から開くかを聞く |
| 未保存のまま Burp を終える | 終了処理でキューを書き切る。書けなければ、キューの中身を `<名前>.tpcase.unsaved-<時刻>.json` に書き、次に開くときに取り込むかを聞く |

### 4.5 バックアップ

- 案件を開いたとき、その日の最初の 1 回だけ `<名前>.tpcase.bak-<YYYYMMDD>` を作る（`VACUUM INTO`）。古いものは 3 世代（仮）まで残す。理由: 翌日再開が必須なので、前日の終わりの状態に戻れる道を 1 つ持つ。

### 4.6 翌日再開の手順

1. Burp を起動し、拡張を読み込む。拡張は前回開いていた案件のパスを `api.persistence().preferences()` の `getString` で読み（Javadoc: 拡張と Burp の再読み込みをまたいで残る。jar で確認）、「前回の案件を開く」を出す。開かれていない間に Proxy を通った通信は記録しない（§12）。
2. 案件を開くと、全行・経路の木・設定・上書き・重複番号を読み込む。永続 ID・取得番号・手動の並び順・手で直した内容・経路が前日と同じであること（計画§4.4）は、M2 の試験で確かめる。
3. Firefox を起動すると、ブラウザー拡張は新しい `browserSessionId` で接続する（`tabId` はブラウザーを起動し直すと別物になるため、セッション ID と組にして扱う）。経路の木は案件に残っているので、前日に見た画面に入れば、そのノードから続く（§7）。
4. 前日に送り切れなかったブラウザー拡張のキューは、前日の `browserSessionId` のまま送られ、通常どおり突き合わせる。

## 5. 初期選定（設計§2）

### 5.1 手順

通信を受けた時点で、`InitialSelector.select(request, response?)` を次の順に当て、最初に決まったもので `selected` と `note` の初期値にする。応答が後から届いて静的ファイルと分かった場合は、人が直していなければ（`editedFields` に `selected` がなければ）選定を外す。

1. 範囲外（`inScope == false`）→ 選定しない。
2. メソッドが `OPTIONS`・`HEAD`・`TRACE`・`CONNECT` → 選定しない。
3. メソッドが `POST`・`PUT`・`PATCH`・`DELETE` → 選定する（パラメーターの有無を問わない）。
4. それ以外（`GET` と、知らないメソッド）:
   1. 業務パラメーター（クエリのパラメーターから §5.3 の業務外のものを除いたもの）がある → 選定する。静的ファイルの拡張子でも選定する（`GET /report.png?id=42` のため）。
   2. 静的ファイル（§5.2）→ 選定しない。
   3. パスに ID の段（§6.2）がある → 選定し、備考に設定の文言（既定「パスパラメーターではない場合、診断対象外です」）を入れる。
   4. それ以外 → 選定しない。
- 知らないメソッド（WebDAV など）を GET と同じに扱う理由: 取りこぼしより余計な候補のほうが害が小さい（レビューA2）。

### 5.2 静的ファイルの判定（既定値。設定で変えられる）

- パスの拡張子（`HttpRequest#fileExtension()` 相当を自前で取る）が次のどれか: `css, js, mjs, map, png, jpg, jpeg, gif, svg, ico, webp, avif, bmp, woff, woff2, ttf, otf, eot, mp3, mp4, webm, wav`
- または応答の MIME（`HttpResponse#mimeType()`）が `CSS`・`SCRIPT`・`IMAGE_*`・`FONT_WOFF`・`FONT_WOFF2`・`SOUND`・`VIDEO`。
- `pdf`・`html` は静的に入れない。理由: 帳票や画面の出力で ID により中身が変わることが多い。

### 5.3 業務外パラメーター（既定値。設定で変えられる）

- 名前が完全一致: `_`, `v`, `ver`, `cb`, `fbclid`, `gclid`, `_ga`
- 名前が前方一致: `utm_`
- 判定は名前だけで行う（値は見ない）。大文字小文字は区別しない。

### 5.4 設定で変えられるもの

| 設定 | 既定 |
| --- | --- |
| ID のある GET の備考の文言 | 「パスパラメーターではない場合、診断対象外です」 |
| 業務外パラメーターの一覧（完全一致・前方一致） | §5.3 |
| 静的ファイルの拡張子・MIME | §5.2 |
| パスの段の ID 判定の上書き | なし（§6.6） |

- 設定を変えても、既にある行の選定は自動では変えない。画面の「初期選定をやり直す」で、人が直していない行（`editedFields` に `selected` も `note` もない行）にだけ当て直す。理由: 人が見て決めた選定を、設定の変更で黙って変えないため。

## 6. 重複キー（設計§4、レビューA1）

### 6.1 キーの形

```text
dupKey = METHOD | scheme://host:port | 正規化したパス | クエリのキー | 本文のキー
```

例: `GET|https://shop.example:443|/api/users/{id}/orders|page=*|`。`dupExcluded` の行は末尾に `|#<id>` を足して単独にする。

### 6.2 パスの段

1. パスを `/` で分け、各段を URL デコードする（`%2F` などは段の中にとどめる）。末尾の `/` は残す。
2. 各段を `PathSegmentClassifier` で判定し、ID なら `{id}` に置き換え、そうでなければそのまま残す。
3. ID と判定する形（`ValueClassifier` と共通）:
   - 数字だけ（`^[0-9]+$`）
   - UUID（`^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$`）
   - 16 文字以上の 16 進で、数字を 1 つ以上含む
   - 20 文字以上の英数字・`-`・`_` で、英字と数字の両方を含む（トークンや短縮 ID）
4. `;` のパスパラメーター（`;jsessionid=...`）は段から外し、キーに入れない。

### 6.3 クエリとフォーム本文

1. `&` で分け、名前と値を URL デコードする（`+` は空白）。デコードできなければ元の文字列のまま。
2. 業務外パラメーター（§5.3）は外す。
3. 各パラメーターの値を判定する。
   - **動作（`ACTION`）**: `^[A-Za-z][A-Za-z_-]{0,31}$`（英単語の形）、または `true`・`false`。値をそのままキーに入れる。
   - **値（それ以外。ID の形・空・日本語・記号入りなど）**: 値をキーに入れない（`*`）。
4. 同じ名前が何回出ても 1 つにまとめる（`a[]=1&a[]=2` と `a[]=1` は同じ）。動作の値が複数あれば、並べ替えて `,` でつなぐ。
5. 名前で並べ替えて `名前=値または*` を `&` でつなぐ。
- **値を区別しない名前の既定一覧**（自由入力のパラメーター名。設定で変えられる）: `q, query, keyword, keywords, search, s, word, name, email, tel, comment, message, title, text, password, token`。これらは形にかかわらず「値」として扱い、重複にまとめる（オーナー決定。§16）。理由: 検索語や氏名のような自由入力は英単語の形でも動作ではない。値の形の判定をそのまま当てると、検索語ごとに別の行になる。

### 6.4 本文の種類ごとの扱い

`Content-Type` で分ける。

| 種類 | 本文のキー |
| --- | --- |
| 本文なし | 空 |
| `application/x-www-form-urlencoded` | §6.3 と同じ手順で作り、先頭に `F:` |
| `multipart/form-data` | 各部分の名前を集める。ファイルの部分は `名前=<file>`、文字の部分は §6.3 の値の判定。先頭に `M:` |
| JSON（`application/json`、`+json`） | GraphQL なら §6.5。そうでなければ `J:` ＋ JSON の正規化（下記） |
| それ以外（XML、テキスト、バイナリなど） | `B:` ＋ 本文の SHA-256。本文がバイト単位でまったく同じものだけ重複にまとめ、ほかは別の行にする（オーナー決定。§16）。理由: 構造の分からない本文を中身の違うまままとめると、別物を 1 行に潰して取りこぼす |

**JSON の正規化**:
1. 解析して、葉までのキーの経路を集める（例: `$.user.id`、配列は `[*]` にまとめる）。
2. 葉の値は、キー名が「動作キーの一覧」にあるときだけ、§6.3 の動作の判定をして、動作ならキーに入れる。それ以外の葉は値を入れない。
   - 動作キーの既定一覧（設定で変えられる）: `action, method, op, operation, operationName, cmd, command, mode, type, event`
   - JSON の本文では、この一覧にあるキーの値だけを動作の値とする。クエリとフォームは値の形で判定する（オーナー決定。§16）。理由: JSON の本文には `"status":"active"` や `"name":"taro"` のような英単語の形のデータが多く、値の形だけで判定するとほとんど別の行になる。
3. 経路を並べ替えて `,` でつなぐ。トップレベルが配列なら、各要素のキーの和集合をとる。
4. JSON として解析できなければ「それ以外」と同じに扱う。

### 6.5 GraphQL

- 判定: JSON の本文に文字列の `query` があり、その先頭（空白・コメントを除く）が `query`・`mutation`・`subscription`・`{` のどれか。またはパスの最後の段が `graphql`。GET の場合は、クエリの `query`・`operationName` で同じ判定をする。
- キー: `G:` ＋ 操作名。
  - 操作名は `operationName`。なければ `query` の文字列から最初の操作名（`query Foo` の `Foo`）を取る。名前のない操作は、操作の種類と最初のフィールド名（例: `query{user}`）。
  - `variables` の中身はキーに入れない（値の違いはまとめる）。
  - 1 回の通信で複数の操作を送る（トップレベルが配列）ときは、各操作名を並べ替えて `,` でつなぐ。

### 6.6 手での上書き（設計§4、オーナー決定 5）

| 上書き | 対象の範囲（`scopeKey`） | 指定のしかた |
| --- | --- | --- |
| パラメーター（クエリ・フォーム・multipart・JSON の動作キー） | ホスト＋パラメーター名（JSON は経路 `$.a.b`） | 表の右クリック、または下段のパラメーター一覧の右クリックで「動作として扱う／値として扱う」 |
| パスの段 | ホスト＋その段より前の段（正規化後）＋段の位置 | 下段のパスの表示で段を右クリックして「ID として扱う／ID として扱わない」 |
| 行 | 行 | 「重複から外す」（`dupExcluded`） |

- 上書きを変えたら、全行の `dupKey` を `tp-core` で作り直す。新しく現れたキーには続きの重複番号を振る。使われなくなったキーの番号は欠番として残す（重複番号が他のグループに移らないようにするため）。

### 6.7 出力行の選び方（設計§4）

`OutputSelector`:
1. 全通信で経路ツリーを組み立て、操作内の通信、子の操作の順に深さ優先でたどる。子の操作には案件に保存した兄弟順を適用する。経路未確定は末尾に置く。
2. この順序のうち `selected == true` の行を候補にする。既定では `source == BROWSER`（Burp 未通過）の行を除く（§10.5）。
3. `dupKey` ごとに、手動で指定した代表が候補にあれば採る。なければ候補の先頭を採る。代表のツリー上の位置の順に No. を 1 から振る。
4. 代表の行の実値と経路を出す（§11.2）。

## 7. 経路の木（設計§1、レビューA6）

### 7.1 画面のキー（`PageKey`）

- メインフレームの URL から作る: `scheme://host:port` ＋ §6.2 で正規化したパス ＋ §6.3 で正規化したクエリ。
- フラグメントは捨てる。ただし `#/` か `#!/` で始まるもの（ハッシュでの画面切り替え）は、パスと同じ手順で正規化して足す。
- 理由: 重複キーと同じ正規化を使い、「ID だけが違う画面」を同じ画面とみなす。`/orders/1` と `/orders/2` を別ノードにすると、一覧から詳細を開くたびに木が広がる。

### 7.2 ブラウザーのイベントから操作の種類を決める

`webNavigation.onCommitted` の `transitionType` と `transitionQualifiers`（MDN で確認。値の一覧: `link`・`typed`・`auto_bookmark`・`reload`・`form_submit`・`generated`・`keyword` など、修飾に `forward_back`・`from_address_bar`・`client_redirect`・`server_redirect`）を使う。Firefox がどの値を実際に返すかは、MDN に「多くの値は Firefox で未対応」とあり**未確認（M0 で確認）**。

| 状況 | 種類 | 木での扱い |
| --- | --- | --- |
| 修飾に `forward_back` | `BACK_FORWARD` | 着いた画面のノードへ移るだけ（辺を作らない） |
| `typed`・`generated`・`keyword`、または修飾に `from_address_bar` | `TYPED` | 根からやり直す |
| `auto_bookmark` | `BOOKMARK` | 根からやり直す |
| `reload` | `RELOAD` | 今のノードのまま |
| 新しいタブで、開いた元のタブがない（`onCreatedNavigationTarget` が来ない） | `NEW_TAB` | 根からやり直す |
| ページから開いた新しいタブ（`target=_blank`、`window.open`、別タブの SSO。`webNavigation.onCreatedNavigationTarget` の `sourceTabId` がある） | `LINK_NAV` | 開いた元のタブの直前の操作の続きとする（オーナー決定。§16）。新しいタブの今いるノードは、元のタブのノードから始める |
| `link`・`form_submit` と、直前（§8.3 の窓の中）に同じタブのクリック・Enter がある | その `CLICK`／`ENTER` | 操作した画面のノードから辺を張る（§7.3） |
| `client_redirect`・`server_redirect` | 前の操作の続き | 新しい辺は作らず、リダイレクト先のノードを前の操作の行き先にする |
| SPA の画面切り替え（`webNavigation.onHistoryStateUpdated`） | 直前のクリック・Enter があればそれ、なければ `OTHER_NAV` | `link` と同じ |
| 上のどれにも当たらない | `OTHER_NAV` | 今のノードからの辺にし、ラベルは「（自動遷移）」。確度は推定 |

- Firefox が `transitionType` を返さない場合の代わり: content script が `click`／`keydown(Enter)` を送ったかどうか、`tabs.onCreated` の `openerTabId` で判定する（**M0 で確認**）。

### 7.3 木の作り方

各タブ（`browserSessionId` と `tabId` の組）について「今いるノード」を `tp-core` が持つ。

1. 操作 `a` の結果、画面のキー `K` に着いた。
2. `K` のノードがまだない → 今のノード `P` の子として作る（辺は `a`、`depth = P.depth + 1`）。根からやり直す種類なら、`K` を根として作る。
3. `K` のノード `N` がある:
   - 根からやり直す種類なら、`N` に移るだけ。
   - `P.depth + 1 < N.depth`（今の道のほうが短い）なら、`N` の親を `P`、辺を `a` に付け替え、`N` の下のノードの `depth` を直す。これで経路はいつも「その画面に至る最短の操作列」になる。`P` が `N` の子孫になることは深さの関係からなく、輪はできない。
   - それ以外は、`N` に移るだけ（一度見た画面に戻ったら、そこから枝分かれする）。
4. 今のノードを `N` にする。
- 通信の行の経路は、行を出したときではなく、出力するときに木から作る。付け替えがあれば、前の行の経路も短いほうに変わる。人が直した経路（`transitionOverride`）は変わらない。

### 7.4 経路の文字列

- 操作 `a` から出た通信の経路 = 「`a` を操作した画面のノードの経路」 ＋ ` > ` ＋ `a` のラベル。
- ノードの経路 = 根の表示 ＋ 根からそのノードまでの辺のラベルを ` > ` でつないだもの。
- 根の表示（オーナー決定。§16）: 案件ごとに「TOP とする画面の URL」を設定する（§10.8 の設定 `path.topUrl`）。経路はいつもその TOP から書く。
  - 設定した TOP の画面（画面のキーが `path.topUrl` の画面のキーと同じ）のノードは、いつも根にし、根の表示は `TOP`。
  - 設定した TOP 以外の画面から記録を始めたとき（URL の直接入力・ブックマークなど）は、その画面を根にし、`TOP（/mypage）` のように括弧でパスを添える。
  - `TOP（/パス）` の根のノードに、後から `TOP` の木の中のノードからの操作で着いたときは、そのノードを `TOP` の木に付け替える（経路をできるだけ TOP から書くため。付け替え元の `P` は `TOP` の木にあり、`N` の子孫ではないので輪はできない）。
  - TOP の URL は案件を作るときに入力を求め、設定画面で後から変えられる。経路の文字列は出力のときに木から作るので、変えたら次の表示と出力から新しい TOP で書く。未設定の間は、パスが `/` の画面を TOP とみなす。
- 操作なしで画面に結び付いた通信（読み込み時のサブリソース・自動更新）は、そのノードの経路だけ（操作を足さない）。
- ラベル = `label` ＋（あれば）`［labelContext］`。例: `TOP > 注文履歴 > 詳細［注文番号 1001］`。

### 7.5 要素名と、同じ文言の要素の区別（content script）

要素名（`label`）:
1. クリックされた要素から、最も近い `a`・`button`・`input[type=submit|button|image]`・`[role=button|link|menuitem|tab]`・`label`・`summary` を探す（なければクリックされた要素）。
2. 次の順で最初に空でないもの: 表示テキスト（`innerText` を空白でまとめたもの）→ `aria-label` → `aria-labelledby` の先のテキスト → `title` → `alt`（中の `img` を含む）→ `value`（ボタン型の `input`）→ `placeholder`。
3. どれもなければ、要素の種類とクラス名・アイコン名から括弧付きの説明を作る（例: `（検索アイコン）`、`（画像ボタン）`）。
4. 40 文字（仮）を超えたら切って `…` を付ける。
- Enter 送信: 入力欄で `keydown` の `Enter`（IME 変換中の `isComposing` は除く）を検知し、入力欄名を `label[for]` → 囲む `label` → `aria-label` → `placeholder` → `name` の順で取って `入力欄名（Enter）` とする。

同じ文言の区別（`labelContext`。レビューA6）:
1. 同じ文書の中で、見えていて同じ `label` を持つ操作可能な要素を数える。1 つだけなら補足なし。
2. 2 つ以上なら、次の順で最初に取れたものを補足にする。
   1. 要素が表の行（`tr`、`[role=row]`）の中にあれば、その行の最初の空でないセルの文字列。
   2. 要素が一覧の項目（`li`、`article`、`[role=listitem]`）の中にあれば、その中の最初の見出しか、最初の 20 文字。
   3. 直前にある最も近い見出し（`h1`〜`h6`、`[role=heading]`、`legend`）の文字列。
   4. どれもなければ、同じ文言の中での順番（`3番目`）。
3. 補足も 30 文字（仮）で切る。

### 7.6 タブに属さない通信

- `tabId == -1`（Service Worker など。MDN: タブに関係ない通信は -1）の通信は、木に結び付けない。突き合わせ（§8.2）だけ行い、経路は空、確度 `NONE`、理由「タブに属さない通信」で要確認にする。

## 8. 突き合わせ（レビューC1 の (a)）

ここでの「突き合わせ」は 2 段に分ける。

- **段 1**: Burp で取った通信（`Exchange`）と、ブラウザーで観測した通信（`BrowserRequest`）を対応させる（`RequestMatcher`）。
- **段 2**: ブラウザーで観測した通信を、どの操作から出たかに結び付ける（`ActionAttributor`）。

### 8.1 Burp 側で受け取るもの

- `handleRequestReceived`（Javadoc: Proxy が要求を受け取る前に呼ばれる）で、`messageId()`・`httpService()`・`toByteArray()`・`isInScope()`・受け取った時刻を取り、`Exchange` を作る。要求は書き換えず `ProxyRequestReceivedAction.continueWith(request)` で返す。
- `handleResponseReceived` で、`messageId()` から同じ `Exchange` を探して応答を付ける（`InterceptedResponse#messageId()` は要求と応答の組に固有、と Javadoc にある）。`messageId → exchangeId` の対応はメモリー上だけで持つ。
- ここで取る要求は、Proxy が受け取ったとき（Intercept で人が書き換える前）のもの。人が Intercept で書き換えた場合に何を保存すべきかは、この拡張の用途（記録）では受け取った形でよいとする。

### 8.2 段 1: 通信と通信の対応（`RequestMatcher`）

候補の条件（すべて満たす）:
1. メソッドが同じ。
2. URL が同じ（両方を正規化してから比べる: スキームとホストを小文字、既定のポートを省く、フラグメントを捨てる。クエリの順は変えない）。
3. 時刻の差が窓の中: `browser.time - 500 ms（仮） ≤ exchange.requestedAt ≤ browser.time + 3000 ms（仮）`。ブラウザーの `onBeforeRequest` は送る前、Burp は受け取った後なので、Burp のほうが遅い前提で非対称にする。同じ PC の時計なので、時計のずれは考えない。
4. 本文の要約がある場合はそれも同じ。
   - ブラウザー: `onBeforeRequest` の `requestBody`（`extraInfoSpec` に `"requestBody"` を入れる。MDN で確認）が `formData` なら、名前と値を並べ替えて SHA-256。`raw` ならバイト列をつないで SHA-256。`error` か本文がなければ要約なし。
   - Burp: 本文がフォームなら同じ手順で、そうでなければ本文のバイト列の SHA-256。
   - どちらかに要約がなければ、この条件は見ない。

決め方:
- `Exchange` から見て候補がちょうど 1 つで、その `BrowserRequest` から見ても候補がちょうど 1 つ → 対応を確定し、`source = BOTH`。
- 候補が複数（同じ URL の同時通信など）→ 両方の候補を時刻の順に並べ、時刻の差が最も小さい組から順に 1 対 1 で当てる。当てた組は「推定」として段 2 の確度を下げる（§8.4）。
- 候補がゼロ:
  - `Exchange` 側: 窓の終わり＋猶予 10 秒（仮）までにブラウザーの通信が来なければ「ブラウザーに対応なし」とし、§8.4 の表のとおりに扱う。後から届いても（再送キュー）、そのときにやり直す。
  - `BrowserRequest` 側: 同じ猶予の後も対応がなく、`fromCache != true` で `error` もなければ、`source = BROWSER`（Burp 未通過）の `Exchange` を作る（§10.5）。キャッシュから返した通信と、失敗した通信は行にしない。
- 段 1 のやり直しは、新しいイベントが届いたとき、そのイベントの時刻の前後の窓の中だけで行う。

### 8.3 段 2: 通信と操作の結び付け（`ActionAttributor`）

`BrowserRequest` r（タブ t、時刻 T）について:
1. 同じタブの操作のうち、`T - 3000 ms（仮） ≤ action.time ≤ T` のもの（操作の窓）を集める。
2. r がそのタブのメインフレームのナビゲーション（`type == main_frame`）なら、§7.2 で決めた操作に結び付ける。
3. それ以外:
   - 窓の中の操作がちょうど 1 つ → その操作に結び付ける（確定）。
   - 2 つ以上 → 最も新しい操作に結び付ける（推定、理由「直前に複数の操作」）。
   - ゼロ → 今いる画面のノードに結び付ける（`linkNodeId`、推定、理由「操作なし（自動の通信の可能性）」）。
4. 操作がナビゲーションを起こしたとき、新しい画面の読み込み中（`onCommitted` から `onCompleted` まで、ただし最大 10 秒（仮））の通信は、その操作に結び付ける。SPA の画面切り替え（`onHistoryStateUpdated`）は文書を読み込まないので、読み込み中の期間を作らない。
5. 繰り返しの通信（2026-12-13 オーナー決定）: 同じタブで、間に操作がないまま同じ重複キー（§6）の通信が間隔をあけて繰り返されたら、その全件を自動更新の可能性ありとして要確認にする（§8.4）。結び付ける操作と経路は 1〜4 のまま変えない。
   - 間隔（2026-12-13 オーナー決定）: 同じ区切り・同じ重複キーの通信を開始時刻の順に並べ、前の通信との開始の差が `attr.repeatGapMs`（§8.5）以下なら同じ「まとまり」とする。まとまりが 2 つ以上あるときだけ、全件を要確認にする。1 回のクリックで並行に出た通信（ID だけが違う API の同時呼び出しなど）は 1 つのまとまりなので、この規則では要確認にしない。
   - 「間に操作がない」: 2 件の間に、そのタブの操作（クリック・Enter）もメインフレームの `onCommitted`（URL 入力・再読み込み・戻るを含む）もないこと。区切りはタブごとに数え、別のタブの操作では区切らない。
   - 重複キー: Burp の通信と対応した行はその行の重複キー（本文を含む）、ブラウザーだけの行はメソッドと URL から作った重複キーを使う。

### 8.4 確度と要確認の付け方

| 状況 | `linkConfidence` | `linkReason` |
| --- | --- | --- |
| 段 1 が 1 対 1 で、段 2 が確定 | `CONFIRMED` | — |
| 段 1 が複数候補から当てた | `ESTIMATED` | 同じ通信が複数 |
| 段 2 が複数の操作から選んだ | `ESTIMATED` | 直前に複数の操作 |
| 段 2 で操作がなく画面に結び付けた | `ESTIMATED` | 操作なし（自動の通信の可能性） |
| §8.3 の手順 5 で間隔をあけた繰り返しの通信に当たり、ほかの理由で確度が下がっていない | `ESTIMATED` | 繰り返しの通信（自動更新の可能性） |
| ブラウザーが接続中なのに、段 1 の候補がない | `ESTIMATED` | ブラウザーで見えない通信。時刻が最も近い直前の操作（全タブから）に仮に結び付ける |
| ブラウザーが未接続（最後の受信から、Firefox は 30 秒（仮）、Chrome は 75 秒（仮）以上。§8.5） | `NONE` | ブラウザー未接続 |
| 欠落（`gap`）の時間帯に入る | 元の確度から `CONFIRMED` を外す | 記録の欠落 |
| `tabId == -1` | `NONE` | タブに属さない通信 |

- 要確認 = `linkConfidence != CONFIRMED && !reviewCleared`（§3.3）。
- CSV では、要確認の行も推定した経路を入れ、備考に「遷移要確認」を足す（設計§4）。`NONE` で経路がない行は、経路を空にして備考に「遷移要確認」を足す。

### 8.5 しきい値（すべて仮。設定で変えられる）

| 設定名 | 仮の値 | 意味 |
| --- | --- | --- |
| `match.windowBeforeMs` | 500 | 段 1 の窓（Burp がブラウザーより早く見える許し） |
| `match.windowAfterMs` | 3000 | 段 1 の窓（Burp がブラウザーより遅く見える許し） |
| `match.graceMs` | 10000 | 対応なしと決めるまでの猶予 |
| `attr.actionWindowMs` | 3000 | 段 2 の操作の窓 |
| `attr.navigationMaxMs` | 10000 | ナビゲーション中の通信を操作に結び付ける上限 |
| `attr.repeatGapMs` | 100 | 同じ重複キーの通信を同時（1 つのまとまり）とみなす開始の差の上限（§8.3 の手順 5）。M7・M5 の記録では、並行の開始差が 0〜2 ms、間隔をあけた繰り返しが 491 ms 以上だった |
| `bridge.offlineAfterMs` | 30000 | ブラウザーを未接続とみなすまでの時間（Firefox。ペアリング済みの Origin が `chrome-extension://` で始まらないとき） |
| `bridge.offlineAfterChromeMs` | 75000 | ブラウザーを未接続とみなすまでの時間（Chrome。ペアリング済みの Origin が `chrome-extension://` で始まるとき） |

- M5 で模擬ショップと正解表から、誤って確定した数と要確認の割合を測って決める（計画§8.2 d）。
- 未接続の判断は、状態バーの「接続中・未接続」（§10.1）と、§8.4 の「ブラウザー未接続」の両方に使う。どちらの設定を使うかは、案件の `pairedOrigin`（§9.3）で決める。
- Chrome の値の決め方: Chrome の拡張は service worker で動き、何もしなければ 30 秒で止められ、イベントが来ると起こされる。送信待ちのイベントがないときの送信（ハートビート）は、Chrome で使える最短の 30 秒周期のアラームで起きたときにしか出せない。M7 の Chromium 131 で、操作をしない状態を 10 分測ると、受信の間隔は 29995〜30006 ms（中央値 30000 ms）だった。この間 service worker は止められなかった（30 秒のアラームが休止までの 30 秒の直前に起こすため）。worker を DevTools から止めても、次のアラームで起こされて間隔は 30020 ms だった。つまり、休止の有無にかかわらず無操作時の受信は 30 秒ごとで、Firefox 向けの 30000 ms とほぼ同じになり、状態バーが受信のたびに一瞬「未接続」になりうる。アラームは Chrome の都合で遅れることがある（Chrome の alarms の説明）ため、アラーム 1 回分が遅れても未接続と出さないよう、2 周期（60 秒）に余裕 15 秒を足した 75 秒にする。測定は [M7 の結果](m7-results.md) にある。
- 設定は案件ごとに持ち、変えたら全行の段 1・段 2 をやり直す（人が直した経路は変えない）。

### 8.6 時刻

- ブラウザーの時刻は `Date.now()`／`webRequest` の `timeStamp`（MDN: エポックからのミリ秒）、Burp の時刻は `System.currentTimeMillis()`。同じ PC で動かす前提なので、そのまま比べる。

### 8.7 番号ヘッダーを足す場合（今は作らない）

M5 の測定で要確認の割合が高すぎたときに限り、計画§8.4 の方針で足す。そのときに変えるのは `RequestMatcher` の段 1 だけ（番号が一致すれば候補を 1 つに絞る）にし、他の部品は変えない。データモデルには `Exchange.tpId` を足す（版を上げる）。

## 9. ローカル HTTP

### 9.1 待ち受け

- `127.0.0.1` だけで待ち受ける（`0.0.0.0` や `localhost` の名前では待たない）。ポートの既定は `17321`（仮）。設定で変えられる。使えなければ知らせ、変更を促す。
- 案件を開いていないときも待ち受ける。ただしイベントは「案件なし」として 409 を返し、ブラウザー拡張側のキューに残させる。
- Firefox がローカルの通信をプロキシに通さないか（`network.proxy.allow_hijacking_localhost` の既定）は**未確認（M0 で確認）**。通すと Burp の履歴にこの通信が混ざるので、混ざった場合は Proxy の要求ハンドラーで宛先が `127.0.0.1:<このポート>` のものを記録しない。

### 9.2 エンドポイント

すべて JSON（UTF-8）。要求の本文は最大 1 MiB（仮）。

| メソッドとパス | 用途 | 成功時 |
| --- | --- | --- |
| `GET /v1/ping` | 死活確認と状態 | 200 `{"protocol":1,"caseOpen":true,"caseName":"…","serverTime":1765500000000}` |
| `POST /v1/pair` | 初回のペアリング（§9.3） | 200 `{"paired":true}` |
| `POST /v1/events` | イベントの送信（まとめて） | 200 `{"ackSeq":120,"missing":[[101,103]]}` |

`POST /v1/events` の本文:

```json
{
  "protocol": 1,
  "browserSessionId": "3f1c…",
  "events": [
    {"seq": 118, "type": "action", "time": 1765500000123, "tabId": 7,
     "kind": "click", "label": "詳細", "labelContext": "注文番号 1001",
     "pageUrl": "https://shop.example/orders"},
    {"seq": 119, "type": "navigation", "time": 1765500000140, "tabId": 7, "frameId": 0,
     "event": "committed", "url": "https://shop.example/orders/1001",
     "transitionType": "link", "transitionQualifiers": []},
    {"seq": 120, "type": "request", "time": 1765500000150, "tabId": 7, "frameId": 0,
     "requestId": "1234", "requestType": "xmlhttprequest", "method": "POST",
     "url": "https://shop.example/api/cart", "bodyDigest": "sha256:9f86…"},
    {"seq": 121, "type": "requestDone", "time": 1765500000300, "requestId": "1234",
     "statusCode": 200, "fromCache": false},
    {"seq": 122, "type": "tabCreated", "time": 1765500000400, "tabId": 9,
     "openerTabId": 7, "sourceTabId": 7, "url": "https://sso.example/login"},
    {"seq": 123, "type": "gap", "time": 1765500000500, "fromSeq": 50, "toSeq": 80,
     "timeFrom": 1765499990000, "timeTo": 1765499995000}
  ]
}
```

- `type` は `action`・`navigation`（`event` は `committed`・`historyStateUpdated`・`createdNavigationTarget`・`completed`）・`request`・`requestDone`（`error` を含む）・`tabCreated`・`tabRemoved`・`gap`。
- 知らない `type` や項目は捨てて受け取る（新しい拡張と古い Burp 拡張の組み合わせで止めないため）。`protocol` が違う大きな版なら 426 を返す。
- 1 回の送信は最大 200 件（仮）。

### 9.3 認証（共有トークン・Host・Origin）

すべての要求で次をすべて確かめ、1 つでも満たさなければ本文を読まずに捨てる。

| 確認 | 規則 | 満たさないとき |
| --- | --- | --- |
| 共有トークン | `Authorization: Bearer <token>` が案件の `token` と一致（定数時間で比べる） | 401 |
| Host | `Host` ヘッダーが `127.0.0.1:<ポート>` と完全一致 | 421（DNS rebinding 対策） |
| Origin | 拡張の Origin の形（Firefox は `moz-extension://<UUID>`、Chrome は `chrome-extension://<ID>`）で、ペアリング済みの `pairedOrigin` と完全一致 | 403 |

- **トークン**: 32 バイトの乱数を Base64URL にしたもの。案件を作るときに作り、画面の「ブラウザー連携」に表示して、ユーザーがブラウザー拡張の設定画面に貼る。案件ごとに変わる。画面から作り直せる（作り直したら `pairedOrigin` も消す）。
- **Origin とペアリング**: Firefox の拡張の Origin（`moz-extension://<UUID>`）の UUID は、MDN によると拡張の ID ではなく「ブラウザーのインスタンスごとに乱数で作られる」。前もって決められないので、正しいトークンを持った最初の `POST /v1/pair` の Origin を `pairedOrigin` に記録し、以後はそれと比べる。画面に記録した Origin を出し、「ペアリングを解除」できるようにする。
- **Chrome の拡張の Origin**: `chrome-extension://<ID>` の形で、ID は小文字の a〜p の 32 文字（M7 の Chromium では service worker からのローカル POST にこの Origin が付いた）。ペアリングでは Firefox と同じく ID を前もって決めず、正しいトークンを持った最初の `POST /v1/pair` の Origin を `pairedOrigin` に記録して、以後はそれと完全一致で比べる。受け付ける Origin の形はこの 2 つだけで、ほかの形（`http(s)://` のウェブページなど）はペアリングでも 403 にする。
- 拡張の background からの `fetch` で `Origin` ヘッダーが付くかは**未確認（M0 で確認）**。付かない場合は、Origin の確認を外し、トークンと Host で守る（設計の決定を変えることになるので、そのときはオーナーに知らせる）。
- CORS の応答ヘッダー（`Access-Control-Allow-Origin`）は返さない。ブラウザー拡張は `host_permissions` に `http://127.0.0.1/*` を持って送る（拡張の権限で CORS を越えられるかは**未確認（M0 で確認）**）。理由: ウェブページから読めないようにするため。

### 9.4 ブラウザー拡張の送信とキュー

- イベントは発生したら連番を振り、`storage.local` のキューに積んでから送る（送る前に積む）。連番の次の値も `storage.local` に持つ。理由: イベントページが止まると、メモリーの値は消える。
- 送信: キューの先頭から最大 200 件を `POST /v1/events`。200 が返れば `ackSeq` 以下を消す。
- 失敗（つながらない、5xx、409）: 1 秒から倍々で最大 30 秒の間隔で再送する。イベントページが止まっても再開できるよう `alarms` も使う（Firefox で 1 分未満の周期が使えるかは**未確認（M0 で確認）**）。
- 401／403／421: 再送しない。拡張のアイコンにバッジを出し、設定画面で「トークンを確かめてください」と出す。キューは残す。
- キューの上限は 20,000 件（仮）。超えたら古いものから捨て、捨てた範囲を `gap` イベントにして送る。
- `browserSessionId` は `runtime.onStartup` と `runtime.onInstalled` で作り直す（ブラウザーを起動し直すと `tabId` と `requestId` が別物になるため）。前のセッションのキューは前の ID のまま送る。

### 9.5 連番による欠落の検知（Burp 側 `SequenceTracker`）

- `browserSessionId` ごとに、受け取った連番の集合を「ここまで全部ある（`maxContiguousSeq`）」と「その先で受け取った範囲」で持つ。
- 同じ連番が 2 回来たら 2 回目は捨てる（再送による重複）。
- 返す `ackSeq` は `maxContiguousSeq`。`missing` は、`maxContiguousSeq` より先で抜けている範囲。拡張は `missing` の範囲がキューに残っていれば先に送り直す。
- `gap` イベント、または 5 分（仮）たっても埋まらない抜けは、`gap` 表に記録する。その時間帯（前後の受け取れたイベントの時刻）に入る行の確度から `CONFIRMED` を外す（§8.4）。

## 10. 画面

Burp のタブ「Target Pruner」（`api.userInterface().registerSuiteTab`）の中に、案件バー、「経路ツリー」「一覧」「設定」のタブ、状態バーを置く。通信を選ぶと下段に原文と詳細を出す。初期表示は経路ツリーとする。

### 10.0 経路ツリー

- 経路を `>` で分け、同じ経路の先頭部分を共通の操作にまとめる。操作は太字にし、選定数 / 通信数を表示する。操作内の通信を `manualRank` 順に並べ、その下に子の操作を出す。
- M4 の操作は手動経路から組み立てる。指定のない兄弟は、その枝で最も小さい取得番号の順に置く。既に順序を指定した親に操作が増えたときは、その操作を指定済みの兄弟の後ろに置く。経路を作れない通信は最後の「経路未確定（要確認 N）」に並べる。
- 操作の開閉と「すべて開く」「すべて閉じる」を用意する。「重複を隠す」は他の表示条件を掛ける前に決めた代表を表示する。手動代表が現在のグループに属さなければ既定の代表を使う。

### 10.1 案件バーと状態バー

- 案件バー: 「新しい案件」「案件を開く」「閉じる」、案件名、ファイルの場所。
- 状態バー: 行数（全体／表示中／選定）、ブラウザー連携の状態（接続中・未接続・最後に受け取った時刻・拒否した要求の数）、保存の状態（保存済み・未保存 N 件）。

### 10.2 表の列

| 列 | 中身 | 並べ替え | 編集 |
| --- | --- | --- | --- |
| # | 取得番号 | 可 | 不可 |
| 選定 | チェック | 可 | 可（`editedFields` に `selected`） |
| 重複 | 重複番号。代表には ★ を付け、同じグループの他の行は灰色 | 可 | 不可 |
| 要確認 | 要確認なら「要確認」。カーソルを当てると `linkReason` | 可 | 右クリックで外す |
| 通信元 | `Burp`／`両方`／`Burp 未通過` | 可 | 不可 |
| 範囲 | 範囲内／範囲外 | 可 | 不可 |
| ホスト | `host`（既定以外のポートは `:port` 付き） | 可 | 不可 |
| メソッド | `method` | 可 | 不可 |
| URL | パスとクエリ（実値） | 可 | 不可 |
| 状態 | 状態コード | 可 | 不可 |
| 長さ | 応答の長さ | 可 | 不可 |
| MIME | 応答の MIME | 可 | 不可 |
| 遷移 | 経路の文字列（§7.4） | 可 | 下段で直す |
| 備考 | `note` | 可 | 可 |
| 時刻 | `requestedAt`（hh:mm:ss） | 可 | 不可 |

- 列の表示・幅・順は案件の `settings` に保存する。

### 10.3 フィルターバー

- 条件ごとにオン・オフのボタンを並べる（設計§3）。既定でオンのもの: 「範囲内だけ」「静的ファイルを隠す」。
- 条件: 範囲内だけ／選定だけ／要確認だけ／重複の代表だけ／静的ファイルを隠す／Burp 未通過を隠す／メソッド（複数選択）／文字列（URL と備考を含むものだけ。正規表現の切り替えあり）。
- フィルターは表示だけを変える。出力（§6.7）には関係しない（設計§4）。

### 10.4 並べ替え（レビューB1）

- 経路ツリーで通信を操作にドロップすると、その操作の経路を `transitionOverride` に保存し、要確認を解除する。既存の操作に結び付けた通信は、その操作内の末尾に追加する。
- 同じ操作の通信行の間にドロップすると、その操作内の通信順を変える。一覧では列による表示順を変えられる。
- 操作行は、同じ親に属する操作行の前後にドロップすると並べ替えられる。枝全体が移動し、経路文字列と操作内の通信順は保持される。最上位の操作にも同じ規則を用いる。
- 右クリックの「この行を代表にする」は、並び順を保ったまま重複グループの代表の永続 ID を保存する。

### 10.5 ブラウザーでしか見えない通信（レビューB3）

- `source = BROWSER` の行は、表に「Burp 未通過」と出す（灰色）。原文がないので、下段の Request／Response は空にし、「Burp を通っていないため原文がありません」と出す。
- 選定の初期値は §5 の規則を、ブラウザーが観測した URL・メソッドで当てる。
- CSV と Excel コピーでは既定で出さない。列選択ダイアログの「Burp 未通過の行も出す」で出せる。そのときパラメーター列は、`formData` があればそれ、なければ空。
- 理由: Burp を通っていない通信は Professional での再送などの診断手順に乗らない。ただ、Proxy の設定漏れに気づくきっかけになるので、表からは消さない。

### 10.6 下段

- 左右に分ける。左: Request／Response（`createHttpRequestEditor(EditorOptions.READ_ONLY)`、`createHttpResponseEditor(EditorOptions.READ_ONLY)`）。`setRequest` には、保存した通信先と原文から `HttpRequest.httpRequest(HttpService.httpService(host, port, secure), ByteArray.byteArray(bytes))` で作り直したものを渡す（いずれも jar で確認）。範囲外で応答を保存していない行は「範囲外のため応答は保存していません」と出す。
  - 512 KiB を超えるメッセージは、全バイトを 4 KiB ごとに読める 16 進表示にする（オーナー承認）。
- 右上: 経路。今の経路と確度・理由、根から順に辺のラベル。「経路を手で直す」で文字列を直せる（`transitionOverride`）。「手で直したものを消す」で木から作る経路に戻す。
- 右中: パラメーターの一覧（名前、値、判定（ID・動作・値）、上書きの有無）。右クリックで判定を上書き（§6.6）。パスの段も同じ一覧に「パスの 2 段目」として出す。
- 右下: 備考（複数行）。

### 10.7 要確認の意味（レビューB2）

- 画面の「要確認」は「この行がどの操作から出たかが確定していない」ことだけを表す。重複の判定には要確認を付けない（§3.3）。
- 「要確認を外す」は、経路を人が見て正しいと判断したときに使う（`reviewCleared`）。経路を手で直したときも外す。

### 10.8 設定画面

| 設定 | 種類 |
| --- | --- |
| TOP とする画面の URL（`path.topUrl`。§7.4） | 1 行の文字列（URL） |
| ID のある GET の備考の文言 | 1 行の文字列 |
| 業務外パラメーター（完全一致・前方一致） | 一覧の編集 |
| 値を区別しないパラメーター名（§6.3） | 一覧の編集 |
| JSON の動作キー（§6.4） | 一覧の編集 |
| 静的ファイルの拡張子・MIME | 一覧の編集 |
| パラメーターとパスの段の判定の上書き | 一覧（追加・削除。普段は右クリックで足す） |
| 突き合わせのしきい値（§8.5） | 数値 |
| ブラウザー連携（ポート、トークンの表示・作り直し、ペアリング済みの Origin と解除） | — |
| 「初期選定をやり直す」「重複キーを作り直す」 | ボタン |

- 設定は案件ごとに `settings` 表に持つ。新しい案件は組み込みの既定値で始まる。

### 10.9 右クリックメニュー（表）

選定する／外す、この行を代表にする、重複から外す／戻す、要確認を外す、このパラメーターを動作として扱う／値として扱う（下位メニューに名前の一覧）、行を削除（確認あり。永続 ID は使い回さない）。

## 11. CSV と Excel コピー

### 11.1 列選択ダイアログ（レビューB4）

- ボタン「出力…」で開く。左に列の一覧（チェックと順番の上下）、右にプレビュー（先頭 50 行（仮））。
- **開いた時点で `ExportSnapshot` を作る**: 出す行と各列の値を文字列にして固定する。以後、表で行が変わってもプレビューと出力は変わらない（設計§6）。「最新にする」ボタンで作り直す。
- 下に「CSV に保存…」「Excel 用にコピー」と、「Burp 未通過の行も出す」のチェック。
- 選んだ列と順は案件の `settings` に覚える。

選べる列（既定でオンは最初の 6 つ）:

| 列 | 作り方 |
| --- | --- |
| No. | §6.7 のツリー深さ優先順で 1 から |
| メソッド | `method` |
| URL | §11.2 |
| パラメーター | §11.2 |
| 遷移 | §7.4（`transitionOverride` があればそれ） |
| 備考欄 | `note`。要確認なら末尾に「遷移要確認」（`note` が空でなければ `／` で区切る） |
| 取得番号 | `captureNo` |
| 重複番号 | 重複番号 |
| 同じグループの行数 | 同じ重複キーで選定した行の数 |
| ホスト | `host`（既定以外のポートは付ける） |
| パス | パス（実値、クエリなし） |
| Content-Type | 要求の `Content-Type` |
| 状態コード | `statusCode` |
| 取得時刻 | `requestedAt`（`yyyy-MM-dd HH:mm:ss`、PC の時間帯） |
| リクエストヘッダー | 要求のヘッダー（Cookie を含む）を 1 行 1 ヘッダーで |
| Cookie | 要求の `Cookie` の値 |
| 通信元 | Burp／両方／Burp 未通過 |
| 要確認の理由 | `linkReason` |

### 11.2 各列の作り方

**URL**: `scheme://host[:port]` ＋ パス（実値）＋ クエリ。ポートは既定（http 80、https 443）なら省く。クエリの各値は、数字だけなら `{数値}`、それ以外（空を含む）は `{文字列}` に置き換える。名前と並びは元のまま。値のない名前（`?flag`）はそのまま。

**パラメーター**（実値。URL デコードせず、通信どおり符号化された形のまま。オーナー決定。§16）:
- GET など本文のないもの: クエリの文字列（`?` の後ろ）をそのまま出す。例: `keyword=%E5%95%86%E5%93%81&page=2`。
- フォーム本文: 本文をそのまま出す（同じ形）。
- multipart: 文字の部分は `名前=値`。ファイルの部分は `名前={file: ファイル名, Content-Type, N bytes}`（設計§4。例: `{file: name.pdf, application/pdf, 123456 bytes}`）。ファイル名がなければ `（名前なし）`。
- JSON・GraphQL・XML・テキスト: 本文をそのまま（UTF-8 として読めなければ `{binary: N bytes}`）。
- 本文がない POST など: 空。
- 業務外パラメーターも外さずに出す（実値の一覧なので）。
- Excel 用コピーのパラメーター列も同じ形にする。

### 11.3 CSV ファイル

- 文字コードは UTF-8 で、先頭に BOM（`EF BB BF`）。各レコードの終わりは CRLF。
- 囲み方は RFC 4180: 値に `,`・`"`・CR・LF のどれかがあれば `"` で囲み、中の `"` は `""` にする。それ以外は囲まない。
- 値の中の改行は元のまま（LF のまま）にする。値そのものは加工しない（先頭の `=` などもそのまま。設計§4）。
- 1 行目は列名。
- ファイル名の既定: `<案件名>_targets_<yyyyMMdd-HHmm>.csv`。
- 書き込みは一時ファイルに書いてから置き換える。

### 11.4 Excel 用コピー

- クリップボードに 2 つの形を同時に載せる（`Transferable`）。
  1. HTML の表（`text/html`）: 各セルを `<td style="mso-number-format:'\@'">` にして文字列として扱わせ、値は HTML エスケープ、セル内の改行は `<br style="mso-data-placement:same-cell">` にする。
  2. タブ区切りの文字列（`text/plain`）: HTML を受け付けない貼り先のため。タブと改行を含む値は `"` で囲む。
- これで先頭のゼロ・長い数字・`=` で始まる値・セル内の改行が崩れないと考えているが、Excel で実際にそうなるか、Java の `text/html` のクリップボードが Windows・macOS で Excel の受け取れる形になるかは**未確認（M6 で確認。計画§8.2 e）**。
- Excel の 1 セルは 32,767 文字まで（Microsoft の仕様。未確認）。超える値は Excel 用コピーでだけ、末尾に `…（以下省略）` を付けても 32,767 文字に収まる位置で手前を切り、`…（以下省略）` を付ける。コピーの後に「長い値を切った行があります（No. …）」と出す。CSV では切らない（オーナー決定。§16）。

## 12. エラー処理とログ

| 場面 | 扱い |
| --- | --- |
| Proxy のハンドラー内の例外 | すべて捕まえ、通信はそのまま通す（`continueWith`）。ログに残し、状態バーのエラー数を増やす。Proxy を止めない |
| 案件を開いていないときの通信 | 記録しない。状態バーに「案件が開かれていません」と出す。最初の 1 回だけ Burp のイベントログ（`raiseInfoEvent`）にも出す |
| 案件ファイルの保存失敗 | §4.4 |
| 解析できない本文（JSON の誤りなど） | 「それ以外」の扱いに落とし（§6.4）、行は作る。ログは出さない（多すぎるため）。下段のパラメーター一覧に「解析できません」と出す |
| ローカル HTTP の拒否 | 応答コードを返し、理由ごとの件数を数える。同じ理由は 1 分に 1 回だけログに出す（トークンなどの値は書かない） |
| 移行の失敗 | トランザクションを戻し、案件を開かない。`.bak-v<旧版>` が残っていることを知らせる |

- ログは Montoya の `api.logging()` を使う: 普段の記録は `logToOutput`、失敗は `logToError(String, Throwable)`、ユーザーに知らせたいものは `raiseErrorEvent`（いずれも jar で確認）。
- ログに原文・パラメーターの値・トークンを書かない（行は取得番号と永続 ID で指す）。理由: 拡張の出力は Burp の画面から他の人に見せることがある。
- ブラウザー拡張は `console` に出し、直近 200 件（仮）を `storage.local` に残して設定画面で見られるようにする。

## 13. ブラウザー拡張のファイル構成

```text
browser-extension/
  manifest.json             … Manifest V3（Firefox）
  src/background/main.js    … 起動、リスナーの登録（トップレベルで登録する）
  src/background/observe.js … webRequest・webNavigation・tabs のイベントを送信イベントに変える
  src/background/digest.js  … 本文の要約（crypto.subtle の SHA-256）
  src/background/queue.js   … storage.local のキュー、連番、gap
  src/background/bridge.js  … ローカル HTTP への送信、再送、ペアリング
  src/content/recorder.js   … click・Enter の検知と background への送信
  src/content/labeler.js    … 要素名と同じ文言の区別（§7.5）
  src/options/options.html  … ポート、トークン、接続の確認、権限の許可、ログの表示
  src/options/options.js
  test/                     … labeler・queue・digest の単体テスト（Node の node:test。Docker の node イメージで実行）
  build.sh                  … .xpi（zip）を作る（Docker で実行）
```

- `manifest.json` の主な項目: `manifest_version: 3`、`browser_specific_settings.gecko.id`（`target-pruner@yuk1h1ra.github.io`。MDN: MV3 の署名には必須。署名なしでの通常インストールにも要るかは**未確認（M0 で確認）**）、`background.scripts`、`permissions`: `webRequest`・`webNavigation`・`tabs`・`storage`・`alarms`、`host_permissions`: `<all_urls>`（観測のため）と `http://127.0.0.1/*`、`content_scripts`: `<all_urls>`・`all_frames: true`・`run_at: document_start`。
- Firefox の MV3 では、`host_permissions` をインストール時に与えるか、ユーザーが後で許可するかは**未確認（M0 で確認）**。後で許可する場合に備え、設定画面に「権限を許可」（`permissions.request`）を置く。
- `webRequest` は観測だけ（`blocking` を使わない）。要求を書き換えない。
- Manifest V3 にする理由: Chrome 版（後の段階）と共通にしやすいため。MV3 の background が常駐しない点は §1 のとおり、状態を持たない作りで吸収する。

## 14. 試験の設計

### 14.1 単体テスト（JUnit 5、`mvn -B verify`）

| 対象 | 主な場合 |
| --- | --- |
| `InitialSelector` | 設計§2 の各例: クエリも本文も空の POST、PUT・PATCH・DELETE（パラメーターなし）、パラメーターなしの GET、`GET /api/orders/42`（選定＋備考の文言）、静的画像、`v` だけ・`_` だけ・`utm_*` だけの GET、`GET /report.png?id=42`、範囲外、OPTIONS、応答が後から静的と分かった場合、人が直した行に当て直さないこと |
| `PathSegmentClassifier`／`ValueClassifier` | 数字、UUID、16 進、トークン、英単語、`true`、空、日本語、`v2` のような短い英数字（ID にしない）、上書き |
| `DupKeyBuilder` | `/users/123/orders` と `/users/124/orders` が同じ、`action=add` と `action=remove` が別、`q=shoes` と `q=bag` が同じ、`a[]=1&a[]=2` と `a[]=1` が同じ、フォーム・multipart（ファイル部分）・JSON（入れ子、配列、動作キー）・GraphQL（`operationName`、名前なし、配列でのまとめ送り、GET）・XML（本文がまったく同じならまとめ、1 バイトでも違えば別）、自由入力の名前（`keyword`・`email`）、`dupExcluded` |
| `OutputSelector` | 表示条件と無関係、経路ツリーの深さ優先順、指定した代表、`selected` だけ、Burp 未通過の既定除外、番号の振り直し |
| `PageKey`／`PathTree` | 新しい画面、戻る・リンクで戻ったときの枝分かれ、URL 入力・ブックマーク・新しいタブで根から、最短への付け替えと子孫の深さ、輪ができないこと、ハッシュでの画面切り替え |
| `RequestMatcher`／`ActionAttributor` | 1 対 1、同じ URL の同時通信、窓の外、本文の要約の一致と不一致、操作 0・1・2 つ、ナビゲーション中の通信、`tabId = -1`、遅れて届いたイベントでのやり直し、人が直した経路を変えないこと |
| `SequenceTracker` | 重複、抜けと `missing`、`gap`、セッションごとの独立 |
| `RequestGuard` | トークン・Host・Origin のそれぞれの不一致、ペアリング |
| `CsvWriter` | BOM、CRLF、`,`・`"`・改行を含む値、先頭のゼロ・`=` の値が加工されないこと、空の値 |
| `ExcelClipboard` | HTML エスケープ、`mso-number-format`、セル内の改行、32,767 文字を超える値（`…（以下省略）` を含めて 32,767 文字に収まる） |
| パラメーター列 | クエリ・フォームが符号化された形のまま（`keyword=%E5%95%86%E5%93%81&page=2`）で、CSV と Excel 用コピーで同じ |
| `ExportSnapshot` | 作った後に行を変えても中身が変わらない |
| `CaseStore` | 書いて読み戻すと全項目が同じ（原文はバイト単位）、版の移行、新しい版の拒否、コミット失敗の後のキューの保持と再書き込み、書き込み中の強制終了（別プロセスを kill）からの復旧 |
| ブラウザー拡張（`node:test`） | `labeler`（文字なし要素、Enter、同じ文言の補足の各順位）、`queue`（連番、上限で gap、ack での削除）、`digest`（`formData` と Java 側の要約が一致すること。共通の試験データを使う） |

- 時刻は `Clock` を差し替えて決まった値にする。

### 14.2 模擬ショップと正解表

- 置き場所: `testbed/mock-shop/`（`docker compose` で起動。計画§7.1）。
- 画面と API（設計§6 の試す状況ごと）:

| 状況 | 模擬ショップの画面・API |
| --- | --- |
| 並行した通信 | 1 クリックで 3 つの API を同時に呼ぶ商品詳細 |
| 遅延 | 応答を 2 秒・8 秒遅らせる API（決まった値） |
| 自動更新 | 5 秒ごとのポーリング（カートの件数） |
| 別タブ | `target=_blank` の別ホスト SSO（`sso.mock` などのホスト名で 2 つ目のコンテナ）、ユーザーが自分で開く新しいタブ |
| SPA | `history.pushState` とハッシュでの画面切り替え |
| 片方でしか見えない通信 | プロキシの除外先にした API（ブラウザーだけ）、ブラウザーのキャッシュ（Burp だけに出ないもの）、Burp の Repeater からの送信（Burp だけ。Proxy は通らないので記録されないことの確認） |
| 再接続 | Burp 拡張の読み込み直し、ブラウザー拡張の再読み込み、Burp を止めている間の操作 |
| 重複 | パスの ID（`/orders/{id}`）、`action=add/remove`、検索語、JSON の API、GraphQL（名前あり・なし・まとめ送り）、multipart のアップロード、PUT・PATCH・DELETE、ID のある GET |
| 同じ文言の要素 | 注文一覧の各行の「詳細」「キャンセル」 |

- 正解表（`testbed/answers/`、CSV）:
  - `same-request.csv`（どの通信が同じものか）: 手順番号、メソッド、URL、期待する重複グループの名前。
  - `click-origin.csv`（どのクリックから出た通信か）: 手順番号、メソッド、URL、期待する経路の文字列。
  - 試験の手順書（`testbed/procedure.md`）: 正解表の手順番号どおりに操作する。手で直す時間は、ここに書いた手順で計る（レビューE）。
- 比べるスクリプト（`testbed/score/`。Docker で実行）: 案件ファイル（SQLite）を読み、正解表と比べて、誤って確定した数、取りこぼし、要確認の割合を出す。

### 14.3 設計§6 の試験項目との対応

| 試験項目（設計§6） | 単体テスト | 模擬ショップ・手順 | 段階 |
| --- | --- | --- | --- |
| 取得番号・表示の並び順・手動の並び順が混ざらない | `CaseStore`、`ExchangeTableModel`（列での並べ替えで `manualRank` が変わらない、ドラッグで `captureNo` が変わらない） | 画面の手順書 | M2・M4 |
| 案件の中で変わらない永続 ID | `CaseStore` の読み戻し | Burp の再起動前後で全行の ID を比べる | M2 |
| 手で直した内容を遅れて届いた応答で上書きしない | `ActionAttributor`、`InitialSelector`（`editedFields`） | 8 秒遅れの API に応答が来る前に選定と経路を直す | M2・M5 |
| 保存に失敗したときに復旧できる | `CaseStore` の失敗・強制終了 | 書き込み不可のフォルダーへの移動、ディスク容量を絞った Docker ボリューム | M2 |
| プレビューを開いた時点の内容を固定して出す | `ExportSnapshot` | ダイアログを開いた後に行を変えて出す | M6 |
| Excel のセルで先頭のゼロや改行などが崩れない | `ExcelClipboard`、`CsvWriter` | 先頭ゼロ・長い数字・改行・カンマ・`"`・`=` で始まる値の行を Excel に貼る | M6 |
| 試す状況（並行・遅延・自動更新・別タブ・SPA・片方だけ・再接続） | `RequestMatcher`、`ActionAttributor`、`SequenceTracker` | §14.2 の各画面と正解表 | M3・M5・M7 |

## 15. 未確認の事項（M0 などで確認）

| # | 事項 | 確認する段階 | 確認できなかったときの代案 |
| --- | --- | --- | --- |
| 1 | Burp 同梱の Java に `jdk.httpserver` があるか | M0 | `ServerSocket` で最小の HTTP を自作 |
| 2 | `sqlite-jdbc` が Burp の拡張として Windows・macOS・Linux で動くか | M0 | 純 Java の追記ログ＋まとめファイル |
| 3 | Firefox の拡張の background からの `fetch` に `Origin` が付くか、`host_permissions` で 127.0.0.1 への CORS を越えられるか | M0 | Origin の確認を外す（オーナーに知らせる） |
| 4 | Firefox がローカルの通信をプロキシに通さないか（`network.proxy.allow_hijacking_localhost`）（計画§8.2 c） | M0 | Proxy のハンドラーでその宛先を記録しない |
| 5 | Firefox の `webNavigation.onCommitted` が返す `transitionType`・`transitionQualifiers` の値 | M0 | content script のイベントと `tabs.onCreated` の `openerTabId` で判定 |
| 6 | Firefox の MV3 で `host_permissions` がインストール時に与えられるか | M0 | 設定画面の「権限を許可」 |
| 7 | 署名なしの通常インストールに `gecko.id` が要るか、手順（`xpinstall.signatures.required`、ファイルからインストール）が Developer Edition で通るか | M0 | 一時読み込みの手順も README に書く |
| 8 | Firefox の `alarms` の最短の周期 | M0 | 送信の失敗を、次のイベントの発生時にも再送する |
| 9 | `onBeforeRequest` の `requestBody` が PUT・PATCH・DELETE で取れるか（MDN は POST・PUT だけを書いている） | M0 | 取れないメソッドは本文の要約なしで突き合わせる |
| 10 | `preferences()` が Community でも Burp の再起動後に残るか（Javadoc は残ると書く） | M1 | 毎回「案件を開く」で選ぶ |
| 11 | Java の `text/html` のクリップボードが Excel に表として貼れるか、`mso-number-format` が効くか（計画§8.2 e） | M6 | タブ区切りに `="…"` を付ける形などを試す |
| 12 | `InterceptedRequest#messageId()` が要求と応答で同じ値になるか（Javadoc ではそう読める）。Proxy 履歴の `id()` との関係 | M0 | 応答ハンドラーの `initiatingRequest()` の原文で結び付ける |

## 16. 決定事項（2026-12-12 オーナー決定）

初版でオーナーへの確認事項として挙げた 10 件は、次のとおり決まった。

| # | 事項 | 決定 | 反映先 |
| --- | --- | --- | --- |
| 1 | リンクから開いた新しいタブ（`target=_blank`、`window.open`、別タブの SSO）の経路 | 元の操作の続きにする。自分で開いた新しいタブは TOP から | §7.2、設計§1 |
| 2 | 経路の根 | 案件ごとに TOP とする画面の URL を設定する。経路はいつもその TOP から書く。設定した TOP 以外の画面から記録を始めたときは「TOP（/mypage）」のようにパスを添える | §7.4、§10.8、設計§1 |
| 3 | JSON の本文の動作の値 | キー名の一覧（action、operationName、method、type など。設定で変更可）にあるものだけを動作の値とする。クエリとフォームは値の形で判定する | §6.4、§10.8 |
| 4 | 自由入力のパラメーター名 | q、keyword、search、name、email、comment など（設定で変更可）は、既定で値（区別しない）として扱い、重複にまとめる | §6.3、§10.8 |
| 5 | 構造の分からない本文（XML、テキスト、バイナリなど） | 本文がまったく同じものだけ重複にまとめ、ほかは別の行にする | §6.4 |
| 6 | 記録の区切りラベル（ロール） | 今は不要。機能もデータの項目も入れない（将来の拡張） | §3.8 |
| 7 | 拡張を読み込む前の Proxy 履歴の取り込み | 入れない | 設計§2、計画§2.3 |
| 8 | Excel 用コピーで 32,767 文字を超える値 | 手前で切り、末尾に「…（以下省略）」と書く。CSV は切らない | §11.4 |
| 9 | CSV のパラメーター列の形 | URL デコードせず、通信どおり符号化された形のまま出す（例: `keyword=%E5%95%86%E5%93%81&page=2`）。Excel 用コピーも同じ | §11.2、設計§4 |
| 10 | 案件ファイルの形式 | SQLite（`sqlite-jdbc`。jar が約 12 MB 大きくなってよい）。M0 で動かなければ純 Java の形式に切り替える方針はそのまま | §4.1、§15 |
