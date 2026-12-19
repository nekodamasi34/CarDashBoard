# CarDashBoard v0.4.7 検証記録

2026-12-19〜20 JST。Windows、Android Studio 同梱 JBR、Gradle Wrapper、Android SDK Build Tools 36.0.0。ベース master 3b348c7（v0.4.6）。作業前からある .idea/gradle.xml、.idea/deviceManager.xml は対象外。

## 最終実行

```powershell
$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat --offline assembleDebug assembleRelease testDebugUnitTest lintRelease --continue --console=plain
```

|タスク|結果|
|---|---|
|assembleDebug|成功、デバッグ署名検証成功|
|assembleRelease|成功、未署名。apksigner verify は想定どおり終了コード1|
|testDebugUnitTest|122件、失敗0、エラー0、スキップ0。既存111件、追加11件|
|lintRelease|成功、エラー0、警告18|

初回に FilterChip の import 不足、次に Compose 内の StateFlow.value 読み出しを修正し再実行した。残る警告は SDK・依存更新推奨7、重複ラベル1、既存 HUD の Modifier 引数2、テーマの SDK 分岐1、未使用色7のうち、更新推奨の内訳は OldTargetApi 1 と GradleDependency 6。

両 APK を aapt dump badging で確認。dev.aw.cardashboard、versionName 0.4.7、versionCode 13。既存署名鍵の変更なし。

|配布ファイル|SHA-256|
|---|---|
|CarDashBoard-v0.4.7-debug.apk|F75419D0C3A9AC2C8D2F12B12E763062121AC9D6FAE59D66105178B05738BC91|
|CarDashBoard-v0.4.7-release-unsigned.apk|DA3EB8394FC7B9D8BD7AC7870FD45819C48998E8E6F11265D429A3AD4DAE9853|

## 確認範囲

- JVM は通信世代の無効化、再接続の直列化、監視中の OBD 遷移拒否、断片・連結入力、バッファ上限、受信途絶、物理検証記録の一致条件、フィルター失敗、受動初期化、監視終了後の集計、7 ID の DLC・符号・ビット、PID 対応検出、動的取得、鮮度、6段の推定・変速、設定変換、HUD ページ復元を検証。
- 模擬時刻10万回の監視と20万標本の更新を試験。実時間の耐久試験やヒープ測定はしていない。
- Android 35 x86_64、1080×2400、420 dpi の一時エミュレーターに Debug APK をインストール。開発中に Dashboard の欠測表示、DEMO 開始、Classic と Telemetry の縦横画面、左右スワイプ、回転と再起動後の選択ページ復元、再起動時に DEMO が残らないことを画面確認。Classic は既存の文字盤・寸法・フォント関連コードとテストを維持。旧 APK との画素比較は未実施。最終の CAN 管理分離・集計変更後も APK の上書きインストールと起動に成功し、未接続時の Live Data と Diagnostics を画面確認。
- Nothing Phone (4a) Pro、VP11、2005年式日本仕様車での通信は未実施。Bluetooth の実切断・復帰、受信帯域、ATCF/ATCM、実車信号・PID、タイヤ補正、長時間運用、受信 Hz・遅延・FPS を別途検証する。
- CAN Live のソフトウェアと物理検証を区別する。独立した解析器で送信・ACK 抑止を確認した記録は0件。正式開始不可。CAN Lab は隔離ベンチ限定。[定義・出典と検証条件](CAN_SIGNALS.md) を参照。
