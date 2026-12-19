# RX-8 CAN 信号定義 v0.4.7

全信号が **日本仕様2005年式 Type S では未検証**。物理量・各ビットは研究用の参考値。警報や車両制御には使わない。時刻は Android の単調時計による受信時刻。鮮度はアプリ側の初期設定で、送信周期の保証ではない。

## 出典

- A は [commaai/opendbc の mazda_rx8.dbc](https://github.com/commaai/opendbc/blob/master/opendbc/dbc/mazda_rx8.dbc)。信号名、位置、符号、係数を参照。
- B は [Antipixel RX8-Dash](https://github.com/Antipixel/RX8-Dash#message-0x420---coolant-temperature--warning-lights)。警告灯のビット配置を参照。
- C は [rnd-ash RX8 CANBUS](https://github.com/rnd-ash/rx8-reverse-engineering/wiki/RX8-CANBUS)。0x420、0x430 の DLC は A が8、C が7。必要なバイトが揃う両形式のみ許容。
- D は [topolittle RX8-CAN-BUS](https://github.com/topolittle/RX8-CAN-BUS/blob/main/README.md)。2006年式などの事例。ブレーキに 0x212 を用いており、A の 0x292 とは不一致。両者を自動で同一視しない。

バイト・ビットは0始まり。単一ビットは LSB=0。複数バイトは BE。指定なしは符号なし、全ビット使用。範囲は符号化上または表示上の範囲で、実車の正常範囲を表さない。0x201 は v0.4.6 の飽和処理を継承。実装は CanSignals.kt、PidRegistry.kt、CanFrameParser.kt。

| CAN ID | DLC | 信号 | 位置・長さ | 変換と範囲 | 鮮度 | 根拠 |
|---|---|---|---|---|---|---|
|201|8|RPM|B0–1 16bit|x/4、0–16383.75 rpm|3秒|A,D|
|201|8|車速|B4–5 16bit|max(0,(x−10000)/100)、0–555.35 km/h|3秒|A,D|
|201|8|アクセル|B6 8bit|min(100,x/2)、0–100 %|3秒|A,D|
|420|7,8|水温|B0 8bit|x−40、−40–215 °C|6秒|A,C,D|
|420|7,8|油圧表示、CEL、油量表示|B4.0、B5.6、B6.7 各1bit|各0/1、油圧は数値化不可|6秒|B|
|430|7,8|燃料残量|B0 8bit|x×100/255、0–100 %|15秒|A,C|
|250|8|吸気温|B3 8bit|x−40、−40–215 °C|15秒|A,D|
|250|8|ペダル生値、処理値|B2、B6 各8bit|各x、0–255 raw|6秒|A|
|081|8|操舵角|B2–3 signed 16bit|x、−32768–32767 °|6秒|A,D|
|292|8|ブレーキ、駐車ブレーキ|B5.3、B4.6 各1bit|各0/1|6秒|A、Dと相違|
|4B0|8|左前、右前、左後、右後|B0、2、4、6から各16bit|各x/100−100、−100–555.35 km/h|6秒|A|

## フィルターと検証

単独は ATCRA と3桁ID。ペアは ATCF420 と ATCM7EF を両方要求し、11bit ID の bit4 だけを無視。対象外 ID の実受信、設定失敗、6秒の受信途絶または有効フレーム欠如で停止。全受信への代替なし。VP11 がマスクを正しく適用できるかは未確認。

CAN Lab は車載ネットワークから隔離したベンチ専用。独立した解析器と既知の送信源で、対象の個体・ファームウェア・フィルターごとに初期化、監視、停止、異常終了時の送信と ACK の両方を確認する。機器名、トレース、試験条件、レビュー担当を添えて審査する。現時点の正式登録数は0件。ATI の自己申告だけで個体の真正性は保証できない。ファームウェア変更時は再検証が必要。
