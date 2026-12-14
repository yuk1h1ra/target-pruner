# M7 総合検証と Chrome

Linux x86_64 の Docker で Burp Suite Community 2026.12.2、Firefox Developer Edition 163.0b3、Chromium 131.0.6778.33 を使用した。Firefox と Burp は前回の同意済み環境を複製した。Chromium のテストプロファイルでは規約画面が出なかった。新しい同意操作は行っていない。[再現手順](../testbed/m7-procedure.md)

## Chrome Manifest V3

| 項目 | 公式資料と実測 |
| --- | --- |
| バックグラウンド | Chrome は service worker でリスナーをトップレベルに登録する。Chromium は MV3 の展開済みフォルダーを読み込み、カードに service worker を表示した。Firefox は既存のイベントページを使う。[Chrome のイベント](https://developer.chrome.com/docs/extensions/develop/concepts/service-workers/events)・[Chromium の導入画面](m7/chromium-installed.png) |
| 通信観測 | `webRequest` と要求先・起点に対するホスト権限を使用した。フォーム POST の `formData`、JSON POST の `raw.bytes`、`initiator`、`requestId`、完了時の `statusCode` と `fromCache=false` を Chromium のプローブで観測した。Chrome のメモリーキャッシュだけで完結する要求には API 上の観測制限がある。[Chrome webRequest](https://developer.chrome.com/docs/extensions/reference/api/webRequest)・[プローブ](../testbed/m7-probe/)・[ログ](m7/chromium-api.log) |
| ナビゲーション | `onHistoryStateUpdated` で `pushState` 後の URL を観測し、別ホストの SSO 子タブとその API を案件で確認した。[Chrome webNavigation](https://developer.chrome.com/docs/extensions/reference/api/webNavigation)・[Chromium の全件採点](m7/chromium-scores.log) |
| ペアリングと再送 | service worker のローカル POST には `chrome-extension://<ID>` の Origin が付いた。Burp は Host・トークン・登録した Origin の完全一致を確認する。Chromium で 30 秒周期のアラームと、Burp 再起動後の送信を確認した。キューと連番はストレージに保存し、worker 起動時にアラームの存在を確認する。[Chrome のネットワーク要求](https://developer.chrome.com/docs/extensions/develop/concepts/network-requests)・[alarms](https://developer.chrome.com/docs/extensions/reference/api/alarms)・[プローブログ](m7/chromium-api.log) |
| プロキシ | Chromium の既定のループバック例外を維持した。直通要求は両ブラウザーで `BROWSER`、curl の要求は `BURP`、送信口の URL は両案件とも 0 行だった。[Chromium のプロキシ仕様](https://chromium.googlesource.com/chromium/src/+/HEAD/net/docs/proxy.md#implicit-bypass-rules)・[Firefox の全件採点](m7/firefox-scores.log)・[Chromium の全件採点](m7/chromium-scores.log) |

## 指標

クリック由来の正解表は 17 件。メソッド・URL・通信元・経路を照合し、ポーリング 3 件はカート画面から出た自動通信として、クリックへの確定を誤りとした。手動修正前に採点した。別タブやページ再読み込み時に生じる favicon、再接続のために再実行したポーリング、待機中の再送試験の直通要求は集計の母数に含めなかった。同一 URL の並行 2 件は個別の組順を識別できないため、対応の検証はメソッド・URL・件数までとした。[クリック由来の正解表](../testbed/answers/m7-click-origin.csv)

| 指標 | Firefox | Chromium |
| --- | ---: | ---: |
| 両方で取得 | 15 | 15 |
| 片方のみで取得 | 2 | 2 |
| 取りこぼし | 0 / 17 | 0 / 17 |
| 経路または起点の誤り | 4 / 17 | 4 / 17 |
| 誤確定 | 3 / 17 | 3 / 17 |
| 要確認 | 6 / 17（35.3%） | 6 / 17（35.3%） |
| 経路ツリーで遅延 API 1 行を直す時間 | 9.440 秒 | 10.057 秒 |

遅延発行の API 1 件は直後に押した別のボタンへ推定されたため、経路ツリーから手で直した。残る誤りは両ブラウザーとも SPA のポーリング 3 件。2 本の同時・同一 URL はどちらも要確認だった。Chrome の初回試行でループバックへのページ内 fetch が取得されなかったため、両ブラウザーで別タブへの直接ナビゲーションを使って、片方だけに見える応答を検証した。[Firefox 採点](m7/firefox-scores.log)・[Chromium 採点](m7/chromium-scores.log)・[Firefox の計時](m7/firefox-edit.log)・[Chromium の計時](m7/chromium-edit.log)

### ポーリングの誤確定の原因と修正

上の指標は修正前の Burp 拡張で記録した値。カート画面ではクリックから 2 ms 後に画面切り替え API、1,002 ms・2,004 ms・3,003 ms 後にポーリング 3 件が出た（Firefox の生イベント）。

- **原因 1（実装の逸脱。修正済み）**: 詳細設計 §8.3 の手順 4 は、ナビゲーションで「新しい画面を読み込む間」（`onCommitted` から `onCompleted` まで、最大 10 秒）の通信だけを操作に結び付ける。実装は SPA の `historyStateUpdated` も読み込み開始として扱った。SPA には `onCompleted` がないため、画面切り替え後の 10 秒間はすべての通信がクリックに確定した。3 件目のポーリングは操作の窓 3,000 ms の外だったが、これによって確定していた。`historyStateUpdated` では読み込みの期間を開始しないように修正し、単体テストを追加した。経路の木の作り方は変えていない。
- **原因 2（設計の範囲。未対応）**: 1・2 件目のポーリングは、操作の窓の中に操作が 1 つだけあるため、手順 3 で確定する。時刻だけでは「クリックの処理が 1 秒後に出した API」（例: 遅延 API）と区別できない。誤確定を 0 にするには判定規則を変える必要があるため、オーナーへの確認事項にした。

手動修正後の両案件を、修正前と修正後の JAR で生イベントから再処理して採点した。変化はポーリングの 3 件目だけだった。M5 の測定案件（78 件）も再処理し、全指標が変わらないことを確かめた。[再処理の採点](m7/spa-replay.log)

| 条件（操作の窓） | Firefox 誤確定 | Firefox 要確認 | Chromium 誤確定 | Chromium 要確認 | M5 の誤確定（画面共通） |
| --- | ---: | ---: | ---: | ---: | ---: |
| 修正前（3,000 ms） | 3 | 5 / 17 | 3 | 5 / 17 | 0 |
| 修正後（3,000 ms） | 2 | 6 / 17 | 2 | 6 / 17 | 0 |
| 修正後（800 ms、参考） | 0 | 8 / 17 | 0 | 8 / 17 | 6 |

再処理した案件は遅延 API の手動修正を含むため、要確認は手動修正前の採点より 1 件少ない。修正前の採点に当てはめると、修正後は誤確定 2 / 17、要確認 7 / 17（41.2%）になる。操作の窓を 800 ms に縮めると M7 の誤確定は 0 になるが、M5 で遅延 API 6 件が直後の別ボタンに確定するため、しきい値の変更だけでは誤確定 0 にならない。

### 繰り返しの通信の規則（2026-12-13 オーナー決定）

残る 2 件に対し、詳細設計 §8.3 の手順 5 と §8.4 の表に規則を足して実装した。同じタブで、間に操作（クリック・Enter）もメインフレームの読み込みもないまま、同じ重複キーの通信が 2 件以上あれば、全件を「繰り返しの通信（自動更新の可能性）」の要確認にする。結び付ける操作と経路は変えない。Burp の通信と対応した行は Burp 側の重複キー（本文を含む）、ブラウザーだけの行はメソッドと URL から作った重複キーを使う。単体テストを 2 件足した。

上の「修正後（3,000 ms）」の JAR を「規則なし」とし、同じ保存済み記録を規則ありの JAR で再処理して比べた。M5 は測定案件（78 件）を現行しきい値で再処理した。[再処理の採点と CSV 差分](m7/repeat-rule.log)

| 記録 | 条件 | 取りこぼし | 誤確定 | 要確認 |
| --- | --- | ---: | ---: | ---: |
| M7 Firefox | 規則なし | 0 / 17 | 2 / 17 | 6 / 17（35.3%） |
| M7 Firefox | 規則あり | 0 / 17 | 0 / 17 | 10 / 17（58.8%） |
| M7 Chromium | 規則なし | 0 / 17 | 2 / 17 | 6 / 17（35.3%） |
| M7 Chromium | 規則あり | 0 / 17 | 0 / 17 | 10 / 17（58.8%） |
| M5 測定 | 規則なし | 0 / 78 | 30（画面共通 0） | 29 / 78（37.2%） |
| M5 測定 | 規則あり | 0 / 78 | 30（画面共通 0） | 29 / 78（37.2%） |

M5 の誤確定は増えず、取りこぼしは両方とも 0 件だった。M5 では全指標と要確認の理由の内訳が変わらなかった。M7 で変わったのは両ブラウザーとも 4 行。ポーリング 1・2 件目が要確認になり、誤確定が 0 件になった。Product APIs の 1 クリックで並行に出た `/shop/delay/2` と `/shop/delay/8` も、ID だけが違う同じ重複キーのため要確認になった。この 2 件は経路が正しく、要確認が増えた分の作業になる。手動修正前の採点に当てはめると、要確認は 11 / 17（64.7%）になる。

再処理した記録から、既定の 6 列で CSV を作り直して正解表の 1〜9 行と比べた。ポーリングの代表行の備考は「遷移要確認」になり、正解と一致した。代わりに `/shop/delay/2` の代表行の備考に「／遷移要確認」が付いた。正解表は規則を足す前の判定で作ったもので、変えていない。10 行目以降は、M7 の後の試験で同じ案件に足した行のため比べていない。

### 同時に始まった通信を繰り返しから外す（2026-12-13 オーナー決定）

1 回のクリックで並行に出た同じ重複キーの通信は、繰り返しの規則から外した。同じ区切り・同じ重複キーの通信を開始時刻の順に並べ、前との開始の差が `attr.repeatGapMs` 以下なら 1 つのまとまりとし、まとまりが 2 つ以上のときだけ全件を要確認にする。詳細設計 §8.3 の手順 5・§8.4・§8.5 に追記してから実装し、設定画面にも表示する。単体テストを 1 件足し、既存の 2 件に並行の場合を加えた。

しきい値は記録から決めた。同じタブ・同じ区切り・同じ重複キーの通信の開始の差を調べると、1 クリックで並行に出た通信は 0〜2 ms だった。M7 の `/shop/delay/*`・`/shop/twin` と、M5 の各注文の twin が当たる。間隔をあけた繰り返しは 999〜1,001 ms（M7 のポーリング）と 1,698〜1,704 ms（M5 のポーリング）だった。採点の母数外の M5 の台帳送信を含めても、最小は 491 ms だった。両者の間に十分な余裕がある値として、オーナーが例に挙げた 100 ms を既定にした。[開始の差と再処理の採点](m7/repeat-burst.log)

前の節の「規則あり」の JAR を「変更前」とし、同じ保存済み記録を再処理して比べた。

| 記録 | 条件 | 取りこぼし | 誤確定 | 要確認 |
| --- | --- | ---: | ---: | ---: |
| M7 Firefox | 変更前 | 0 / 17 | 0 / 17 | 10 / 17（58.8%） |
| M7 Firefox | 変更後（100 ms） | 0 / 17 | 0 / 17 | 8 / 17（47.1%） |
| M7 Chromium | 変更前 | 0 / 17 | 0 / 17 | 10 / 17（58.8%） |
| M7 Chromium | 変更後（100 ms） | 0 / 17 | 0 / 17 | 8 / 17（47.1%） |
| M5 測定 | 変更前 | 0 / 78 | 30（画面共通 0） | 29 / 78（37.2%） |
| M5 測定 | 変更後（100 ms） | 0 / 78 | 30（画面共通 0） | 29 / 78（37.2%） |

誤確定と取りこぼしは増えなかった。M7 で変わったのは両ブラウザーとも `/shop/delay/2`・`/shop/delay/8` の 2 行で、確定に戻った。ポーリング 1・2 件目は要確認のまま。M5 は全指標と要確認の理由の内訳が変わらなかった。手動修正前の採点に当てはめると、M7 の要確認は 9 / 17（52.9%）になる。作り直した CSV の 1〜9 行は、両ブラウザーとも正解表と一致した。

手動修正後、両ブラウザーで `/shop/delay/2` を Product APIs の先頭にドラッグし、経路順から 10 行を CSV に保存した。実出力は両ブラウザーでバイト単位で一致し、UTF-8 BOM と CRLF があった。正解との差はポーリングの代表行の備考 1 セルで、期待した「遷移要確認」が空欄だった。手動経路、再採番、重複の代表、直通行の除外は正解と一致した。この比較は、`burp-only` の行を §8.4 に合わせる前の正解表との比較である。直した後の正解表との比較は「正解表を §8.4 に合わせる」の節にある。[正解表](../testbed/answers/m7-export.csv)・[Firefox の CSV](m7/firefox-actual.csv)・[Chromium の CSV](m7/chromium-actual.csv)・[Firefox の差分](m7/firefox-csv-diff.log)・[Chromium の差分](m7/chromium-csv-diff.log)

### Chrome の未接続の判断と休止中の記録（2026-12-14 オーナー決定）

Chrome の拡張だけ、「未接続」とするまでの時間を長くした。新しい設定 `bridge.offlineAfterChromeMs`（既定 75,000 ms）を足し、案件のペアリング済みの Origin が `chrome-extension://` で始まるときに使う。Firefox は今までどおり `bridge.offlineAfterMs`（30,000 ms）を使う。状態バーの「接続中・未接続」と、行の「ブラウザー未接続」の判断の両方に当てる。詳細設計 §8.4・§8.5 に書き足してから実装した。設定画面には「未接続と判断するまで（Firefox）」「未接続と判断するまで（Chrome）」の 2 つが出る。

値は Chromium 131 での測定から決めた。

| 測定 | 結果 |
| --- | --- |
| 無操作で 10 分 | 受信 20 回で、間隔は 29,995〜30,006 ms（中央値 30,000 ms）。service worker は同じものが動き続け、一度も止められなかった。30 秒のアラームが、休止までの 30 秒の直前に worker を起こすためと考える。[受信](m7/chromium-idle-receive.log)・[worker](m7/chromium-idle-worker.log) |
| worker を止める | DevTools の `ServiceWorker.stopAllWorkers` で止めた。24.5 秒後の次のアラームで別の worker として起こされ、受信の間隔は 30,020 ms だった。[受信](m7/chromium-stop-receive.log)・[worker](m7/chromium-stop-worker.log) |

無操作時の受信は、休止の有無にかかわらず 30 秒ごとになる。これまでの 30,000 ms のままだと、受信のたびに状態バーが一瞬「未接続」になりうる。Chrome の alarms の説明では、アラームは指定より遅れることがある。アラーム 1 回分が遅れても「未接続」と出さないよう、2 周期の 60 秒に余裕 15 秒を足して 75 秒にした。

休止中の操作と通信が抜けないかは、worker を止めた直後にショップのタブで操作して確かめた。4 回とも、worker の一覧が空になったのを確かめてから操作した。

| 休止中にしたこと | イベントから worker が起きるまで | 記録 |
| --- | --- | --- |
| 「Immediate API」をクリック（DevTools の入力で、ページには信頼されたクリックになる） | 2 ms | 操作と要求・完了が届き、`/shop/now?from=button` は `TOP > Immediate API` で確定 |
| 「Orders」のリンクをクリック（画面遷移） | 4 ms | 操作、要求、`committed`・`completed`、favicon が届き、`/shop/orders/41` は `TOP > Orders` で確定 |
| 操作なしで `fetch`（2 回） | 2 ms | 要求と完了が届き、「操作なし（自動の通信の可能性）」の要確認 |

連番は 1〜22 が欠けずにそろい、`gap` の行は 0 件だった。Burp が受けた通信は全件がブラウザーの観測と対応した（`BOTH`）。イベントの発生から Burp の受信までは 4〜25 ms だった。休止中の操作と通信は記録から抜けなかった。1 回目の試行では、背面のタブ（`visibilityState` が `hidden`）に DevTools からクリックを送ったため、クリックがページに届かなかった。試験の手順の問題で、タブを前面にしてやり直した。[操作の時刻](m7/chromium-suspend-actions.log)・[worker](m7/chromium-suspend-worker.log)・[案件の記録](m7/chromium-suspend-case.log)

この作業で、ブラウザー未接続の判断の不具合も見つけて直した。行の判断は、最後の受信時刻（エポックからのミリ秒）を、設定値用の読み込み関数で 600,000 に切り詰めていた。そのため、ブラウザーが接続中でも、Burp だけが見た通信はすべて「ブラウザー未接続」になっていた（3b3b582 から）。直した後は、詳細設計 §8.4 のとおり「ブラウザーで見えない通信」として直前の操作に仮に結び付ける（要確認のまま）。単体テストには実際の時刻の大きさの値を使った。保存済みの記録を再処理すると、変わったのは両ブラウザーとも `burp-only?q=1` の 1 行だった。経路が空から `TOP > Cart view > Immediate API`（仮）になった。このときの正解表では、この行の経路を空としていた（次の節で §8.4 に合わせた）。

| 記録 | 条件 | 取りこぼし | 誤確定 | 要確認 | 経路違い |
| --- | --- | ---: | ---: | ---: | ---: |
| M7 Firefox | 変更前（24099b3） | 0 / 17 | 0 / 17 | 8 / 17（47.1%） | 1 |
| M7 Firefox | 変更後 | 0 / 17 | 0 / 17 | 8 / 17（47.1%） | 2 |
| M7 Chromium | 変更前（24099b3） | 0 / 17 | 0 / 17 | 8 / 17（47.1%） | 1 |
| M7 Chromium | 変更後 | 0 / 17 | 0 / 17 | 8 / 17（47.1%） | 2 |
| M5 測定 | 変更前・変更後 | 0 / 78 | 30（画面共通 0） | 29 / 78（37.2%） | 51 |

[再処理の比較](m7/offline-replay.log)

Burp を起動し直して新しい JAR（`/work/target/target-pruner-0.1.jar`。この節の変更を含むビルド）を読み込み、Chrome とペアリングした案件の画面で 75 秒を確かめた。設定画面には「未接続と判断するまで（Firefox）」30000 と「（Chrome）」75000 が出た。Chromium を接続中にしてから終了し、最後の受信からの時間ごとに状態バーを撮った。40.1 秒と 69.4 秒では「接続中」で、80.1 秒では「未接続」だった。以前の 30 秒なら、40 秒の時点で「未接続」になっていた。[読み込んだ拡張](m7/burp-extension-reloaded.png)・[設定画面](m7/chromium-offline-settings.png)・[40 秒](m7/chromium-offline-40s.png)・[70 秒](m7/chromium-offline-70s.png)・[80 秒](m7/chromium-offline-80s.png)・[撮影の時刻](m7/chromium-offline-shots.log)

### 正解表を §8.4 に合わせる（2026-12-14 オーナー決定）

設計は変えず、Burp だけが見た通信の行には §8.4 のとおり仮の経路を入れる。正解表の `burp-only?q=1` の行の経路を、空から `TOP > Cart view > Immediate API` に直した。この値は実装の出力から写したものではなく、生のイベントで確かめた。要求の直前の操作（全タブ）は、両ブラウザーとも Immediate API のクリックだった。Firefox では 51.0 秒前、Chromium では 1.8 秒前で、その経路は正解表の 8 番の手順と同じ。出力の正解表（`testbed/answers/m7-export.csv`）では、この行を Immediate API の下、`now?from=button` の次（8 行目）に移し、備考の「遷移要確認」は残した。

同じ保存済みの記録を今の JAR で再処理し、直した正解表で採点し直した。

| 記録 | 取りこぼし | 誤確定 | 要確認 | 経路違い |
| --- | ---: | ---: | ---: | ---: |
| M7 Firefox | 0 / 17 | 0 / 17 | 8 / 17（47.1%） | 1 |
| M7 Chromium | 0 / 17 | 0 / 17 | 8 / 17（47.1%） | 1 |

残る経路違い 1 件は、遅延 API（`late?from=timer`）を直後に押した Immediate API に仮帰属したもの（既知、要確認）。

CSV も作り直して比べた。記録には、採点と CSV 保存の後の試験（再起動、保存失敗、スナップショット）で足した行がある。このため、手動修正と CSV 保存をしたときの最後の行（`reconnect?resume=1`。Firefox は取得番号 23、Chromium は 29）より後の行を落とした写しを再処理した（`testbed/score/m7-cut.py`）。写しには手動修正（遅延 API の経路と `/shop/delay/2` の並べ替え）が入っている。既定の 6 列の CSV は、両ブラウザーとも 10 行すべてが正解表と一致した。UTF-8 BOM と CRLF もあり、両ブラウザーの CSV はバイト単位で同じだった（SHA-256 `64108e21…`）。[採点と CSV の比較](m7/answer-fix-replay.log)・[Firefox の CSV](m7/firefox-replayed-actual.csv)・[Chromium の CSV](m7/chromium-replayed-actual.csv)

## 検証計画 §7 の確認

| 試験 | 結果 |
| --- | --- |
| 同じ通信の判定 | M3 の固定 38 件を別案件へ再生した。取得漏れ、選定の過不足、過誤結合、重複の見落としは各 0 件だった。[正解表](../testbed/answers/same-request.csv)・[採点](m7/dedup-scores.log) |
| 取得番号・表示順・手動順 | Firefox の経路ツリーでは取得 #3 を #2 の上に移動し、一覧を # 昇順にすると #2、#3 の順になる。CSV の順序と No. は手動順に従った。[手動順](m7/firefox-manual-order.png)・[取得順](m7/firefox-capture-order.png) |
| 永続 ID | Burp を通常終了して再開し、案件の全行の UUID、取得番号、要求・応答の BLOB、手動順、選定、備考、経路の上書きを比較した。Chromium の 28 行、Firefox の 27 行がすべて一致した。[Chromium の照合](m7/chromium-restart.log)・[Firefox の照合](m7/firefox-restart.log)・[Firefox の再開画面](m7/firefox-restart.png) |
| 遅い応答と編集 | 8 秒遅れる API をブラウザーから送り、応答が空の間に経路を手動編集した。Firefox は 8,004 ms 後、Chromium は 8,012 ms 後に応答が保存され、手動経路は同じ値だった。[Firefox の照合](m7/late-response.log)・[Chromium の照合](m7/chromium-late-response.log)・[Chromium の編集時の画面](m7/chromium-late-response.png) |
| 保存失敗 | SQLite の書き込みロック中に両ブラウザーから要求を送った。どちらも未保存 2 件を表示し、ロック解除後に要求と応答を保存した。書き込み途中でプロセスを終了した後の WAL 復旧は Maven の既存試験で再確認した。[Firefox の画面](m7/save-failure.png)・[Firefox の再試行](m7/save-retry.log)・[Chromium の画面](m7/chromium-save-failure.png)・[Chromium の再試行](m7/chromium-save-retry.log)・[Maven](m7/maven-verify.log) |
| 出力スナップショット | プレビューを開いてから、選定対象の要求をブラウザーから送った。Chromium 案件は開いたまま保存した CSV が 10 行で、「最新にする」の後にプレビューが 11 行になった。Firefox 案件は 12 行の CSV を保存し、更新後に送った POST を含む 13 行になった。[Chromium の CSV](m7/chromium-actual.csv)・[Chromium の更新後](m7/chromium-preview-refreshed.png)・[Firefox の CSV](m7/firefox-snapshot.csv)・[Firefox の更新後](m7/firefox-preview-refreshed.png) |
| Excel 貼り付け | Excel を使う Windows・macOS の確認はオーナーが実施する。CSV と HTML クリップボードの単体試験を再実行した。[手順書](m7-owner-checklist.md)・[Maven](m7/maven-verify.log) |
| 並行、遅延、自動更新、SSO、SPA、片方のみ、再接続 | 両ブラウザーで実機採点した。Chromium は Burp 再起動後に再接続し、案件を閉じた間の直通要求を拡張の再読み込みと Chromium 終了・再起動後に元のセッションで送った。新しい要求は新しいセッションで記録した。Firefox は案件を閉じた間と Burp 拡張をアンロードした間の直通要求を、再開後に送った。前者では Firefox 拡張の無効化・再有効化も行った。後者の連番 94 は、アドレスバーに URL を 2 回続けて入力した要求だった。[Chromium 採点](m7/chromium-scores.log)・[Firefox 採点](m7/firefox-scores.log)・[Chromium の再送](m7/chromium-reconnect.log)・[Firefox の再送](m7/firefox-reconnect.log) |

Java 41 件、ブラウザー拡張の Node テスト 3 件が成功した。[Maven](m7/maven-verify.log)・[Node](m7/recorder-unit.log)

## 課題

### 対応済み

- Chrome の MV3 用マニフェスト、非同期メッセージの応答、再送アラーム、Chrome 拡張 Origin のペアリング、および展開済み拡張の導入手順を追加した。
- Chromium でも片方だけの観測を再現できるよう、M7 の模擬ショップではループバックの API を別タブで直接開く。
- SPA の画面切り替えを読み込み中のナビゲーションとして扱い、10 秒間の通信をクリックに確定していた実装を、詳細設計 §8.3 の手順 4 に合わせて修正した。ポーリングの誤確定は各ブラウザー 3 件から 2 件になった。
- Burp 再起動、遅い応答と編集、保存失敗、出力スナップショットを、Firefox と Chromium の両方の案件で確認した。
- 繰り返しの通信の規則（オーナー決定）を詳細設計 §8.3・§8.4 に足して実装した。M7 のポーリングの誤確定は両ブラウザーとも 0 件になった。M5 の指標は変わらなかった。
- 開始の差が 100 ms 以内の同じ通信を 1 つのまとまりとして繰り返しから外し（オーナー決定）、1 クリックで並行に出た API を確定に戻した。
- Chrome の拡張だけ、未接続とするまでの時間を 75 秒にした（オーナー決定）。Chromium で、休止中の操作と通信が記録から抜けないことを確かめた。
- 詳細設計 §9.3 に、Chrome の拡張の Origin の形（`chrome-extension://<ID>`、ID は a〜p の 32 文字）を書き足した（オーナー決定）。実装の Origin の確認（`chrome-extension://[a-p]{32}` と完全一致）と食い違いはない。大文字や短い ID を 403 にする単体テストを足した。
- 行のブラウザー未接続の判断が、最後の受信時刻を 600,000 に切り詰めていた不具合を直した。
- 正解表の `burp-only` の行を §8.4 に合わせて直し（オーナー決定）、M7 の指標と CSV の比較をやり直した。Chrome の 75 秒の表示を、新しい JAR を読み込んだ Burp の画面で確かめた。

### 残件

- 直後にクリックした操作へ遅延 API を仮帰属する問題が各 1 件あり、要確認として残る。
- 1 クリックの処理が同じ重複キーの API を 100 ms より遅れて出すと、経路が正しくても繰り返しとして要確認になる。今回の記録にはその例はなかった。
- 模擬ショップの M7 のポーリング間隔は 1 秒で、詳細設計 §14.2 の 5 秒と違う。
- ブラウザー拡張は、トークンが違う案件から 401 を受けると送信を止める。Burp で別のブラウザーの案件を開いた後に元の案件を開き直しても、Firefox は 40 秒以上「未接続」のままだった。再開には拡張の無効化・再有効化か再ペアリングが要る。Chromium でも、Burp で別の案件を作ったときに同じく 401 で止まっていた。
- 無操作の 10 分では、Chromium は service worker を止めなかった。休止中の試験は DevTools から止めて行った。Chrome が自分で止めた場合の確認ではない。
- Microsoft Excel と Windows・macOS 上の案件ファイル、および Windows・macOS の Chrome への導入をオーナーが確認する。

## オーナーへの確認事項

- なし。
