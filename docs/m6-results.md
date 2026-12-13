# M6 CSV と Excel 用コピーの検証結果

「出力…」で列の選択と並べ替え、先頭 50 行のプレビュー、CSV の保存、Excel 用のコピーができる。列設定は案件に保存する。画面のフィルターにかかわらず、案件の選定行から経路順と手動代表に従って出力する。プレビューを開いた時点の値は「最新にする」を押すまで固定する。

## Docker での確認

| 項目 | 結果 |
| --- | --- |
| 単体テスト | Java 17 で 34 件成功。経路順・手動代表・採番、ブラウザーのみの通信の扱い、URL、符号化された実値、アップロード、要確認の備考、CSV、クリップボード、列設定を確認した。[Maven ログ](m6/maven-verify.log) |
| Burp Community 2026.12.2 の CSV | [M5 の Firefox 操作で採取した案件](m5-measure-results.md)を複製して開いた。出力ダイアログから保存した 13 行、1,950 バイトが正解と完全一致した。[プレビュー](m6/burp-preview.png)・[実出力](m6/actual.csv)・[正解](m6/expected.csv)・[照合ログ](m6/csv-comparison.log) |
| スナップショット | ダイアログを開いた後に複製案件の備考を更新した。コピーは元の備考を保持し、「最新にする」の後は更新した値になった。[照合ログ](m6/snapshot.log) |
| LibreOffice Calc 7.3.7 | Excel 用コピーボタンから通常の貼り付けで、`0007`、20 桁の数字、セル内 LF・カンマ・引用符・HTML の特殊文字、`=1+2` を文字列として保持した。32,800 文字の単一行は、クリップボードの HTML では末尾の「…（以下省略）」を含めて 32,767 文字。Calc は貼り付け時にそのセルへ改行を 2 つ挿入した。ほかの文字と末尾の文言は一致した。[切り詰め通知](m6/burp-copy-limit.png)・[貼り付け画面](m6/calc-paste.png)・[保存した ODS](m6/calc-paste.ods)・[照合ログ](m6/calc-comparison.log) |
| Microsoft Excel | 未確認。Windows と macOS のクリップボード経由の受け取り方も未確認。 |

Burp の初回起動では規約画面が出たため、同意せずに終了した。M5 の同意済み設定から `.BurpSuite` と `.java` を複製して再起動すると一時プロジェクトを開けた。Firefox Developer Edition の同意済みプロファイルも別の作業ディレクトリへ複製し、新しい同意操作は行わなかった。[Burp の規約画面](m6/burp-terms.png)

## 再現手順

1. Docker の Maven で `mvn -B verify` を実行する。[M2 の起動例](../testbed/m2/README.md)と同じ要領で、M5 の同意済み設定を複製した Burp Community の一時プロジェクトに作成した JAR を読み込む。
2. コンテナ内で `docs/m5-measure/baseline.tpcase.gz` を別の場所へ展開する。Burp で案件を開き、「出力…」から既定の 6 列で `/work/target/m6/actual.csv` に保存する。
3. コンテナ内でテストベッドの固定値から生成した正解と照合する。

   ```sh
   python3 /work/testbed/score/m6.py csv /work/target/m6/actual.csv /work/target/m6/expected.csv
   ```

4. もう一つ案件を展開し、開く前に `python3 /work/testbed/score/m6.py prepare-calc /work/target/m6/calc-fixture.tpcase` でテスト用の備考を入れる。案件を開き、Excel 用にコピーする。Calc の A1 に貼り付け、インポート画面は既定の設定で進んで ODS に保存する。コピーした HTML と ODS を照合する。

   ```sh
   xclip -selection clipboard -o -t 'text/html;charset=UTF-8' > /work/target/m6/clipboard.html
   python3 /work/testbed/score/m6.py calc /work/target/m6/calc-paste.ods /work/target/m6/clipboard.html
   ```

## オーナーへの確認事項

- Calc 7.3.7 では約 32,767 文字の単一行を貼るとセル内に改行が加わりますが、Calc でもこの長さの単一行を完全に保持することを要件に含めますか？
