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

手動修正後、両ブラウザーで `/shop/delay/2` を Product APIs の先頭にドラッグし、経路順から 10 行を CSV に保存した。実出力は両ブラウザーでバイト単位で一致し、UTF-8 BOM と CRLF があった。正解との差はポーリングの代表行の備考 1 セルで、期待した「遷移要確認」が空欄だった。手動経路、再採番、重複の代表、直通行の除外は正解と一致した。[正解表](../testbed/answers/m7-export.csv)・[Firefox の CSV](m7/firefox-actual.csv)・[Chromium の CSV](m7/chromium-actual.csv)・[Firefox の差分](m7/firefox-csv-diff.log)・[Chromium の差分](m7/chromium-csv-diff.log)

## 検証計画 §7 の確認

| 試験 | 結果 |
| --- | --- |
| 同じ通信の判定 | M3 の固定 38 件を別案件へ再生した。取得漏れ、選定の過不足、過誤結合、重複の見落としは各 0 件だった。[正解表](../testbed/answers/same-request.csv)・[採点](m7/dedup-scores.log) |
| 取得番号・表示順・手動順 | Firefox の経路ツリーでは取得 #3 を #2 の上に移動し、一覧を # 昇順にすると #2、#3 の順になる。CSV の順序と No. は手動順に従った。[手動順](m7/firefox-manual-order.png)・[取得順](m7/firefox-capture-order.png) |
| 永続 ID | Burp を通常終了して再開し、Chromium の案件 28 行の UUID、取得番号、要求・応答の BLOB、手動順と経路の上書きを比較した。すべて一致した。[再起動の照合](m7/chromium-restart.log) |
| 遅い応答と編集 | 応答が空の間に経路を手動編集した。8,004 ms 後に応答が保存され、手動経路は同じ値だった。[SQLite の照合](m7/late-response.log) |
| 保存失敗 | SQLite の書き込みロック中は未保存 2 件を表示し、ロック解除後に要求と応答を保存した。書き込み途中でプロセスを終了した後の WAL 復旧は Maven の既存試験で再確認した。[保存失敗画面](m7/save-failure.png)・[再試行](m7/save-retry.log)・[Maven](m7/maven-verify.log) |
| 出力スナップショット | Chromium 案件で 10 行のプレビューを開いてから選定対象の要求を送った。開いたまま保存した CSV は 10 行で、「最新にする」の後にプレビューが 11 行になった。[保存した CSV](m7/chromium-actual.csv)・[更新後のプレビュー](m7/chromium-preview-refreshed.png) |
| Excel 貼り付け | Excel を使う Windows・macOS の確認はオーナーが実施する。CSV と HTML クリップボードの単体試験を再実行した。[手順書](m7-owner-checklist.md)・[Maven](m7/maven-verify.log) |
| 並行、遅延、自動更新、SSO、SPA、片方のみ、再接続 | 両ブラウザーで実機採点した。Chromium は Burp 再起動後に再接続した。Firefox は案件を閉じた間の直通要求をキューに残し、ブラウザー拡張の無効化・再有効化と案件の再開後に同じ連番で送った。[Chromium 採点](m7/chromium-scores.log)・[Firefox 採点](m7/firefox-scores.log)・[Firefox の再送](m7/firefox-reconnect.log) |

Java 35 件、ブラウザー拡張の Node テスト 3 件が成功した。[Maven](m7/maven-verify.log)・[Node](m7/recorder-unit.log)

## 課題

### 対応済み

- Chrome の MV3 用マニフェスト、非同期メッセージの応答、再送アラーム、Chrome 拡張 Origin のペアリング、および展開済み拡張の導入手順を追加した。
- Chromium でも片方だけの観測を再現できるよう、M7 の模擬ショップではループバックの API を別タブで直接開く。

### 残件

- SPA 切り替え後の自動通信をクリック由来に確定する事例が両ブラウザーで 3 件ずつあった。直後にクリックした操作へ遅延 API を仮帰属する問題も各 1 件あった。
- Chrome の 30 秒アラームと Burp の既定の未接続判定 30 秒が近いため、無操作時の接続表示はアラームの遅れに影響される。
- Microsoft Excel と Windows・macOS 上の案件ファイルをオーナーが確認する。

## オーナーへの確認事項

- SPA の初回ロード API を維持しつつ、画面更新のポーリングを「画面に属する要確認」に切り替える条件を設計しますか？
- Chrome の無操作時に接続表示を安定させるため、ブラウザー別の未接続判定時間を設けますか？
- 詳細設計 §9.3 に、ペアリング対象として Chrome 拡張の Origin 形式を追記しますか？

M5 の測定では通信窓を縮めた条件でポーリング 4 件が誤確定し、別の操作がない条件で起点を切る案が残った。M7 ではクエリで識別できる 3 件のポーリングすべてが現行窓でも確定した。SPA 遷移イベントだけでは直後の取得と自動更新を区別できないため、次の変更の評価では初回ロード・遅延発行・定期通信を別々に採点する。設計と判定規則の前後比較は未実施。[M5 の測定](m5-measure-results.md#変更案と見込み)
