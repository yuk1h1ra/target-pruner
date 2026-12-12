# M4 画面の検証結果

Linux x86_64 の Docker で検証した。ビルドには Maven 3.9 / Temurin JDK 17、画面の確認には Burp Suite Community Edition 2026.12.2 と Xvfb を使った。

画面見直し時の図と元の HTML を保存している。[提案図](m4/tree-proposal.png)・[元の HTML](m4/tree-proposal.html)

| 確認項目 | 結果 |
| --- | --- |
| タブと経路 | 初期表示は「経路ツリー」。手動経路の共通部分 `TOP > Orders` を共有し、`Detail` の下に注文 41 と 42 を表示した。「一覧」へ切り替えて # の昇順にし、ツリーへ戻っても操作内の表示順は変わらなかった。[ツリー](m4/tree-expanded.png)・[一覧](m4/tree-list-tab.png) |
| ドラッグと代表 | 経路未確定から #2 を `Detail` にドロップした。手動経路 `TOP > Orders > Detail` が保存され、表示中の経路未確定の要確認は 3 件から 2 件に減った。#2 を手動代表に指定すると、その行に ★ が付き、#1 は灰色になった。その後 #2 を #1 の前にドラッグして操作内の順序を入れ替えた。[ドロップの操作](m4/tree-drag.png)・[代表と同じ操作に属する通信](m4/tree-expanded.png) |
| 開閉・重複フィルター・再開 | 「すべて閉じる」で通信行を折りたたみ、「すべて開く」で展開した。「重複を隠す」で #1 を非表示にし、`Cart` を折りたたんだ。別プロセスの Burp で「前回の案件を開く」を押し、手動経路・要確認・代表・操作内順序・開閉・重複フィルター・一覧の列ソートを照合した。模擬ショップの 7 行すべてで永続 ID と原文のダイジェストが一致した。[すべて閉じる](m4/tree-collapsed.png)・[重複を隠す](m4/tree-filtered.png)・[再開](m4/tree-reopened.png)・[再起動前後の照合](m4/tree-restart.log) |
| 出力行の順序 | 単体テストで、経路の深さ優先順、未確定の末尾配置、手動代表の優先と代表自身のツリー位置を確認した。選定されていない手動代表は候補内の先頭に戻る。CSV と Excel の画面は M6 の範囲。[`mvn -B verify` ログ](m4/tree-maven.log) |
| 原文 | 範囲内の要求と小さい応答は Burp の読み取り専用エディターで表示する。512 KiB を超える原文は承認済みの 4 KiB 単位の 16 進表示とし、3,145,911 バイトの応答は最終ページまで表示できる。模擬ショップの生成本文と再開した案件の本文をバイト単位で照合した。[数 MB の応答](m4/tree-large.png)・[通信ログ](m4/tree-replay.log) |

## 再現手順

[M2 検証環境](../testbed/m2/README.md) の Docker 起動方法を流用し、ホスト名マッピングを `--add-host shop.mock:127.0.0.1` に変えて `/work/testbed/mock-shop/shop.py` を起動する。スクリーンショットの環境ではコンテナ内に `fonts-noto-cjk` を入れた。Target scope に `http://shop.mock:8090/shop/` を登録し、Intercept を Off にする。新しい案件を `/work/target/m4/tree.tpcase` に作る。

```sh
docker exec target-pruner-m4 python3 /work/testbed/score/m4.py
```

1. #1 の手動経路を `TOP > Orders > Detail` にし、#3 を `TOP > Cart` にする。
2. #2 を `Detail` の操作行へドラッグし、「この行を代表にする」を選ぶ。#2 を #1 の上端へドラッグして、同じ操作内の #1 の手前に挿入する。
3. 「すべて閉じる」「すべて開く」を試し、「重複を隠す」を有効にする。「一覧」タブで # を昇順にし、経路ツリーに戻って `Cart` を折りたたむ。
4. 下のコマンドでスナップショットを作る。Burp を通常終了し、新しい一時プロジェクトで「前回の案件を開く」を押す。同じコマンドを再実行する。

```sh
docker exec target-pruner-m4 python3 /work/testbed/score/m4.py \
  --case /work/target/m4/tree.tpcase --snapshot /work/target/m4/tree-snapshot.json
```

## 兄弟操作の並べ替え

- 同じ模擬ショップの案件を開いた。未指定の状態では `TOP` の下に `Orders`、`Cart` の順で表示された。`Cart` を別の親に属する `Detail` へドロップしても順序は変わらなかった。`Cart` を同じ親の `Orders` の上にドラッグすると枝全体が移動した。[操作前](m4/operation-order-before.png)・[操作後](m4/operation-order-after.png)
- Burp を通常終了して別プロセスの一時プロジェクトで案件を再開した。`Cart`、`Orders` の順が復元され、通信の取得番号と手動経路は元の案件と一致した。[再開画面](m4/operation-order-reopened.png)・[保存内容の照合](m4/operation-order-restart.log)
- Docker の Maven で単体テスト 21 件が成功した。既定順、別の親への移動の拒否、保存と再読込、枝を含む深さ優先の出力順、新しく現れた兄弟の末尾追加を確認した。[Maven ログ](m4/operation-order-maven.log)

再現するには、上の手順で作った案件の経路ツリーをすべて開き、`Cart` の操作行を `Orders` の操作行の上端にドラッグする。Burp を終了し、「前回の案件を開く」から順序を確認する。

## オーナーへの確認事項

- 手動順を保存した親に新しい兄弟操作が加わった場合、並べ替え済みの操作の後ろに追加する方針でよいですか？
