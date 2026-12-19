# ver0.4.7

CarDashBoard 0.4.7（13）・dev.aw.cardashboard

**CAN Live はソフトウェアの監視経路を実装済みです。VP11 の物理的な送信・ACK 抑止は未検証で、正式開始は無効です。** ATCSM1 の OK や ATMA 受信は検証証拠に含めません。CAN Lab は隔離ベンチ専用です。未検証のアダプターを車載 CAN に接続して監視しないでください。

- 接続世代管理、単一 Reader、再接続排他、段階別タイムアウトとストール記録、ログ上限を追加。
- CAN Lab は5/15/30秒と毎回の追加確認を伴う無制限実験に対応。受動監視の初期化から ECU 要求を除外。正常時の時間上限と異常時停止を分離。
- 0x201 単独を初期値に7 IDを解析。0x420 + 0x430 のマスク受信は実機未検証。全フレームへの切り替えなし。全信号が参考値。
- OBD2 は対応ビットマップ検出と動的ポーリングを追加。水温、RPM、車速を含む14 PID。取得可否と更新頻度は車両・機器によって変わります。
- Dashboard、HUD、Live Data、Diagnostics、Settings の5画面。Classic の文字盤を維持し、Telemetry、6MTギア推定、受信鮮度、診断CSVと設定保存を追加。
- 2005年式日本仕様 RX-8、VP11、Nothing Phone (4a) Pro での実測試験は未実施。ギア推定は未校正。実車の通信速度、描画FPS、長時間安定性は未確認。

## APK

- CarDashBoard-v0.4.7-debug.apk はデバッグ署名済みでインストール可能です。
- CarDashBoard-v0.4.7-release-unsigned.apk は未署名です。**そのままではインストールできません。** 配布には適切なリリース署名が必要です。

[操作方法](https://github.com/nekodamasi34/CarDashBoard/blob/v0.4.7/README.md) ・ [信号定義](https://github.com/nekodamasi34/CarDashBoard/blob/v0.4.7/CAN_SIGNALS.md) ・ [ビルド検証](https://github.com/nekodamasi34/CarDashBoard/blob/v0.4.7/BUILD_VERIFICATION-v0.4.7.md)
