# CarDashBoard v0.4.8

Mazda RX-8（2005年式 前期 Type S 6MT）向けの読み取り専用 Android ダッシュボード。Kotlin / Jetpack Compose、Bluetooth Classic SPP、Veepeak OBDCheck VP11 を想定。Android 12 以降、Application ID は dev.aw.cardashboard、versionCode は14。

**実車利用の通信モードは OBD2 です。CAN Live は独立解析器による物理検証が未登録のため開始できません。CAN Lab は隔離されたテストベンチ専用です。** 運転中に端末を操作しないでください。

## 使い方

1. Dashboard のデモ開始で Bluetooth 接続なしに確認できます。実測データとは分離しています。
2. 通常利用では Android 側で機器をペアリングし、Bluetooth 権限を許可。Dashboard で OBD2 を選び機器をタップ。モードや機器を変更するときは切断してから接続してください。選択や画面移動だけでは接続しません。
3. HUD は横スワイプで Classic と Telemetry を切り替えます。左上または戻る操作で終了。最終ページを保存。Classic の Orbitron は [SIL OFL](https://github.com/google/fonts/tree/main/ofl/orbitron) で APK の assets/licenses に同梱しています。
4. Live Data は値・単位・取得元・ID・直近2標本の実測 Hz・経過時間・状態を表示。通常画面は250ms間隔で状態を購読。未対応・古い値・異常は欠測。Classic の CAN は旧仕様どおり3秒で古い値と明示、4秒で STALE、復帰は250ms以内の間隔で500ms継続。停止・切断・エラーは欠測。
5. Diagnostics から OBD2 ベンチマーク、CAN Lab / RAW、診断 CSV、機器診断、通信ログを確認できます。Settings には優先モード、機器、ポーリング、CAN ID、車両設定、HUD インジケーターとテーマがあります。機器は一覧の先頭に優先表示。設定はアプリ専用 SharedPreferences に保存し、実験同意は保存しません。

## 複数 ID の受信

Settings で次回の CAN プロファイルを選択します。監視中に設定を変更しても現在のセッションには反映されません。切断後、隔離ベンチ上で Dashboard → CAN Lab から機器と時間を選んで開始してください。

|プロファイル|取得対象|ハードウェア許容数|
|---|---|---|
|Engine（初期値）|201|1|
|Vehicle Status|420、430|2|
|Extended|201、420、430、250|64|
|Custom|201、420、430、250、081、292、4B0から選択|最大64。超過時は適用せず直前の選択を保持|

Extended は 4 ID を同じ ATMA セッションで処理します。ELM327 の単一マスクでは最大60種類の対象外 ID も Bluetooth を通ります。64 はアプリの保護上限で、VP11 の性能保証ではありません。全7 ID の一括指定は256 IDを通すため無効です。旧単独設定は Engine または Custom、旧ペアは Vehicle Status に移行します。

Live Data に対象・許容条件・受信 ID、各信号の状態を表示します。Diagnostics で ID 別の周期、最大間隔、件数、Hz、SPP受信量、対象外破棄、範囲外異常を確認できます。CAN Lab / RAW の「診断 CSV」で Engine と Extended の測定を別々に保存し、同じ入力・時間で比較してください。フィルターの数式と試験手順は [CAN_SIGNALS.md](CAN_SIGNALS.md) を参照してください。

Classic は 201 の値を保持します。Telemetry は信号ごとの期限を適用し、CAN 未対応の ECU 電圧、負荷、油温、スロットルは欠測表示です。DEMO では独立した温度・燃料・電圧・負荷・スロットルと6段の模擬走行を表示します。模擬値は車両の対応状況を示しません。

## 通信と取得項目

DashboardViewModel が ObdController を保持。ConnectionManager が世代と状態、排他を管理し、BluetoothTransport が Socket、書き込みと応答待ちを管理。ElmFramer は分割・連結受信に対応。Reader は1本、要求も同時に1つ。旧世代の結果は破棄し、切断時は Socket を閉じて Reader 終了を待ちます。OBD2 の自動再試行は初回を含め最大3回。明示停止と CAN 停止後は自動再開しません。

PidRegistry が 0100、必要時のみ0120、0140を取得。ObdManager が対象 PID の優先度、最小間隔、応答時間の移動平均から順番を決定。RPM優先、バランス、RPM専用、ATAT1/2に対応。NO DATA はその接続で再要求しません。RPM・車速・水温のほか、負荷、吸気温、アクセルD、スロットル、MAF、点火時期、短期・長期燃料補正 B1、燃料残量、ECU電圧、油温を対応時だけ取得。0142 は ECU 電圧でありアダプター電圧ではありません。

CanLiveSession と CanMonitorSession が認可と監視を管理。受動経路は ECU への0100を省略し ATSP6、整形解除、DLC、プロトコル、サイレント設定とハードウェアフィルターを確認。正式経路は登録済み個体・ファームウェア・フィルターに限定。実験は毎回同意し5/15/30秒または追加確認後に時間無制限。正常時の無制限監視は画面・標本数・計測時間に依存しません。CAN ERROR、DATA ERROR、BUFFER FULL、NO DATA、I/O 異常、予期しない終了、6秒の途絶などで停止。停止時は既受信の終端を確認し、必要時のみ CR 1文字を送り > 復帰を確認して切断します。

通信ログ35行、RAW表示35行、計測RAW最大1万行、応答キュー8件、通常応答8192文字、監視行512文字、OBD統計直近4096件・計測32768件が上限。[CAN信号と出典](CAN_SIGNALS.md) に7 IDと制約を記載。

VehicleDataRepository が実測時刻・鮮度を保持。GearEstimator は [2005年10月 Type S カタログ](https://www.goo-net.com/catalog/MAZDA/RX8/10030301/) の 3.760 / 2.269 / 1.539 / 1.187 / 1.000 / 0.843、最終4.444、225/45R18を初期値として使用。実車未校正。回転数÷車速をタイヤ外周と減速比から算出した理論値と比較。12km/h未満、時刻差350ms超、古い標本、候補不安定時などは判定せず、クラッチやニュートラルを断定しません。Settings で既知のギアと定速時の回転数、車速を入力すると全段共通の補正係数を計算します。

[リリースノート](RELEASE_NOTES-v0.4.8.md) ・ [検証記録](BUILD_VERIFICATION-v0.4.8.md) ・ [従来の Classic HUD 仕様](RELEASE_NOTES-v0.4.6.md)
