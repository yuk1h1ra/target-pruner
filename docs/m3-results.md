# M3 初期選定と重複の検証結果

2026-12-13 に Linux x86_64 の Docker コンテナで検証した。Maven 3.9 / Temurin JDK 17 で 17 件の単体テストが成功した。実機検証には Burp Suite Community Edition 2026.12.2 と Xvfb を使い、`http://shop.mock:8090/shop/` を Target scope に登録した。[Maven ログ](m3/maven-verify.log)・[Target scope](m3/burp-scope.png)

## 正解表との比較

模擬ショップの HTTP 要求を Burp Proxy に送り、保存された SQLite 案件を `X-M3-Step` で正解表に照合した。重複の指標は、比較可能な全 703 組を母数とした。[再現手順](../testbed/procedure.md)・[正解表](../testbed/answers/same-request.csv)・[再生ログ](m3/replay.log)・[採点ログ](m3/scores.log)

| 指標 | 結果 |
| --- | --- |
| 取得 | 38 / 38 行。範囲外 2 件は要求だけを保存 |
| 初期選定 | 選定 30 件。誤選定 0 件、選定漏れ 0 件、備考の不一致 0 件 |
| 誤って確定した重複 | 0 / 703 組 |
| 取りこぼし | 取得漏れ 0 件、同一グループへの統合漏れ 0 / 703 組 |
| 要確認の割合 | 重複判定では該当なし（詳細設計 §3.3）。経路の確度は全 38 行で `NONE`（38 / 38、100%）。経路の正解照合は M5 |

`GET /shop/image/42` はパスの ID で初期選定し、静的 MIME `IMAGE_PNG` の応答で自動解除した。業務パラメーターのある `GET /shop/report.png?id=42` は選定を維持した。パス ID、検索語、フォーム、JSON、GraphQL、multipart、XML の各組と、2 秒・8 秒の遅延を含む並行取得を正解表で確認した。[採点ログ](m3/scores.log)・[Proxy 履歴](m3/burp-history.png)

Burp を通常終了して別プロセスの一時プロジェクトから前回の案件を開いた。再起動前の SQLite スナップショットと再開後の案件は、38 行すべてで UUID、取得番号、手動順、原文、選定、備考、重複キーと重複番号が一致した。手動順で代表を変えること、手動編集の保持、M2 案件の移行とバックアップは単体テストで確認した。[再開画面](m3/burp-reopened.png)・[比較ログ](m3/restart.log)

重複キーは、エンコードされたスラッシュや区切り記号を含む値も区別できるよう、構成要素を JSON で構造化して保存した。パス段とパラメーターの上書きは判定と保存で扱い、行から操作する画面は M4 の一覧と下段で扱う。[判定の設定画面](m3/burp-settings.png)
