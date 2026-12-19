# ver0.4.8

CarDashBoard 0.4.8（14） / dev.aw.cardashboard

**CAN Live の物理検証記録は0件です。正式監視は開始できません。CAN Lab は車載 CAN から隔離されたベンチ専用です。** 実車での通常利用には OBD2 を使用してください。

## 主な変更

- Settings に Engine、Vehicle Status、Extended、Custom を追加。既定は 0x201 単独。旧フィルター選択を引き継ぎます。
- Extended は 201、420、430、250 を同じ ATMA セッションで受信処理します。ATCF000 と ATCM18E で最大64 ID が通り、対象外はアプリ側で破棄します。Bluetooth 到達前の削減には限界があります。VP11 での4 ID 安定受信は未確認です。
- Custom は対応7 ID から選択可能です。許容数が64を超える組み合わせは適用できません。全7 ID 一括では256 ID が通るため使用できません。設定失敗時の全受信への切替はありません。
- 最新フレーム、時刻、周期、鮮度、エラーを ID ごとに保持。Classic の 201 と Telemetry の水温・燃料・吸気温が独立して更新されます。CAN 未対応信号は欠測です。並列 PID 要求はありません。
- Live Data、Diagnostics、CSV に要求 ID、マスク、観測 ID、受信 Hz、最大間隔、受信量、破棄件数などを追加。欠落数は確認できないため unknown とします。
- DEMO は6段の変速と各温度、電圧、燃料、負荷、スロットルを模擬します。実車の取得可否とは独立しています。

## 配布

CarDashBoard-v0.4.8-debug.apk はデバッグ署名済みです。CarDashBoard-v0.4.8-release-unsigned.apk は未署名で、**そのままではインストールできません**。

[操作方法](https://github.com/nekodamasi34/CarDashBoard/blob/v0.4.8/README.md) ・ [CAN 信号と受信条件](https://github.com/nekodamasi34/CarDashBoard/blob/v0.4.8/CAN_SIGNALS.md) ・ [検証記録](https://github.com/nekodamasi34/CarDashBoard/blob/v0.4.8/BUILD_VERIFICATION-v0.4.8.md)
