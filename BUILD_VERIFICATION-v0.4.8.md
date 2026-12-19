# CarDashBoard v0.4.8 検証記録

2026-12-20 JST。ベースは v0.4.7（19da889）。Windows、Android Studio 同梱 JBR、Android SDK Build Tools 36.0.0。既存の .idea 変更はコミット対象外。

## ビルド

```powershell
$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat --offline assembleDebug assembleRelease testDebugUnitTest lintRelease --continue --console=plain
```

|タスク|結果|
|---|---|
|assembleDebug|成功。apksigner verify 終了コード0|
|assembleRelease|成功。未署名。apksigner verify は想定どおり終了コード1|
|testDebugUnitTest|139件、失敗0、エラー0、スキップ0。既存122件を維持、MultiCanTest 17件追加|
|lintRelease|成功。エラー0、警告18。SDK・依存更新推奨7、ラベル重複1、Modifier 引数2、SDK分岐1、未使用色7|

両 APK の aapt dump badging は dev.aw.cardashboard、versionCode 14、versionName 0.4.8。署名鍵の変更なし。

|ファイル|SHA-256|
|---|---|
|CarDashBoard-v0.4.8-debug.apk|94CD5557179757193B7C520F1F46786A576BE077C0418E771326D4B2CB2288D9|
|CarDashBoard-v0.4.8-release-unsigned.apk|36D70CB344A2B02AC9ED41DE03A66D63364F6579D0DF703C7143E8D9F044359F|

## JVM 模擬試験

- 7 ID から空集合を除く127通りについて共通ビット、全2048 ID の許容判定と上限を検査。Extended の許容数64、全7 ID の許容数256。フィルター設定の各段階で失敗を模擬し、全受信や PID 要求がないことを確認。
- 分割と連結を含む ELM テキストを ElmFramer、CanBenchmarkManager.ingest、VehicleDataRepository に入力。201、420、430、250 の個別更新、200 の除外、7FF の範囲外判定、Classic 用の値と時刻、Telemetry 用の信号、ギア、個別期限切れと回復を確認。
- 破損行と不正 DLC、BUFFER FULL 判定・集計、ID ごとの Hz・周期・最大間隔、CSV、認可の分離、設定移行、DEMO の1〜6速推定とデータ分離を確認。
- 模擬時計を100ms刻みで進め25万行（約6時間56分相当）を処理。対象20万、対象外5万、直近表示35行、ID集計5件。別試験では1万2000件を入力し RAW 記録1万行・保存上限超過2000件、計測終了後の受信継続を確認。保存超過は CAN 欠落数ではない。

## 未検証

上記は JVM の模擬入力で、実時間の長期運転、ヒープ測定、エミュレーター画面試験、実機・実車、隔離された物理 CAN ベンチ試験は行っていない。VP11 のマスク実装、対象外トラフィックの影響、SPP 帯域、4 ID の安定同時取得、実測 Hz、実車の信号とギア校正は未確認。独立解析器による送信・ACK 抑止の登録はなく、正式 CAN Live は無効。ベンチ手順は [CAN_SIGNALS.md](CAN_SIGNALS.md) に記載。
