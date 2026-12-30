# YuaCallRecorder P0｜Galaxy S25 Ultra 的 One UI 與 LINE 通話音訊限制

查閱日期 **2026-12-30**。範圍為零售版 Galaxy S25 Ultra 上，以一般第三方身分安裝的原生 Android App，以及 LINE 一對一語音通話。本文為公開資料研究，尚未在 S25 Ultra 執行實測。以下以「官方文件」、「公開實測」與「待實機驗證」標示證據等級。AOSP 文件與原始碼用於說明 Android 平台規則及參考實作。

## P0 結論

- Samsung 台灣確認 S25 Ultra 支援內建螢幕錄影。Samsung 美國支援頁明列電話、VoIP 和視訊通話為限制。2022 年有 S22 Ultra 內建錄影收錄 LINE 語音的公開報導，但無法從該報導確認遠端音訊的擷取路徑。S25 Ultra 的內建行為及第三方 App 的錄音結果均需分開驗證。 [S01][s01] [S02][s02] [S03][s03]
- 一般 App 的 `AudioPlaybackCapture` 只納入允許擷取且符合條件的媒體播放。若 LINE 的遠端語音以 `USAGE_VOICE_COMMUNICATION` 播放，該音軌在公開 API 下會被排除。未找到可確認 S25 Ultra 上 LINE 實際播放屬性或擷取政策的公開證據。**LINE 遠端語音是否能被第三方數位擷取，待 S25 Ultra 實機驗證。** [S04][s04] [S05][s05] [S12][s12]
- Android 10 起，通話期間一般 App 的麥克風錄音可維持執行卻收到靜音。P0 應以獨立的麥克風與 Playback PCM 驗證雙方語音，在通過測試前不承諾雙向錄音。擴音外洩若只進入麥克風音軌，應記為聲學收音。 [S10][s10] [S13][s13] [S14][s14]

## 1. One UI 內建螢幕錄影與一般 App 的權限界線

Samsung 美國支援頁列有「無聲音」、「媒體」及「媒體與麥克風」三種選項，並明列通話限制。SOGI 手機王曾以 S22 Ultra 及「媒體與麥克風」報導錄到 LINE 雙方語音，文章未提供分軌樣本或足以排除聲學漏音的對照。Samsung 的公開說明也未揭露 S25 Ultra 錄影元件的套件簽章、特權授權、AppOps 狀態、OEM 白名單或音訊政策。即使在 S25 Ultra 重現內建錄音，也只能先確認該組韌體與設定下的可觀察行為。 [S01][s01] [S02][s02] [S03][s03]

Samsung 另在內建「電話」App 提供電話通話錄音，供應狀況視地區、機型及 One UI 版本而定。該說明的適用範圍是 Samsung 電話 App。 [S25][s25]

| 能力或機制 | 內建元件與 Android 平台 | 一般第三方 App 的界線 |
| --- | --- | --- |
| 平台簽章、特權預載、OEM 白名單 | 平台簽章、系統映像中的特權預載及個別權限授予是各自有條件的機制。AOSP 的 `privapp-permissions` 白名單按分割區管理特權授權。Android 15 起，正式版本上平台簽章的非系統 App 另受平台簽章權限白名單規則。Samsung 元件實際走哪一條路徑未獲公開確認。 | 自有簽章、宣告權限或經商店安裝均不會讓 App 取得平台簽章身分、OEM 預載白名單或系統角色。 [S06][s06] [S07][s07] [S08][s08] |
| `CAPTURE_AUDIO_OUTPUT` 與通話、系統混音權限 | AOSP Android 15 將 `CAPTURE_AUDIO_OUTPUT` 宣告為 `signature\|privileged\|role`。`CAPTURE_MEDIA_OUTPUT` 與 `CAPTURE_VOICE_COMMUNICATION_OUTPUT` 也是受保護的系統權限，分別對應受限媒體及特定語音通訊播放擷取。符合條件的系統元件仍受對應權限與擷取政策約束。 | `RECORD_AUDIO` 或 `MediaProjection` 同意不會授予這些權限。不能依賴 `VOICE_CALL`、`VOICE_UPLINK`、`VOICE_DOWNLINK`、直接指定 `REMOTE_SUBMIX` 或 `TYPE_TELEPHONY` 擷取通話上下行。這些音源的文件亦不能證明 LINE VoIP 音軌會出現在電信通話路徑。 [S05][s05] [S06][s06] [S10][s10] [S11][s11] |
| `PROJECT_MEDIA` 與 `MediaProjection` | AOSP 投影服務以 `OP_PROJECT_MEDIA` 管理投影相關 AppOp，並在檢查既有投影授權時考量該項狀態或受保護的 `CAPTURE_VIDEO_OUTPUT`。受保護的 `MANAGE_MEDIA_PROJECTION` 用於管理投影。Samsung 內建錄影的啟動方式不足以判定其 AppOp 或權限。 | `PROJECT_MEDIA` 是 AppOps 操作，第三方通常透過 `createScreenCaptureIntent()` 取得使用者本次同意後的投影權杖。不可依賴持久 AppOp、自行核發權杖、無提示投影，或將投影視為通話音源授權。 [S05][s05] [S06][s06] [S09][s09] [S18][s18] |
| 內建的「媒體與麥克風」 | 此選項說明 Samsung 的操作介面。AOSP SystemUI 有兩個 `AudioRecord` 擷取媒體播放及麥克風的參考實作，可說明這類選項的組成。 | 可用公開 API 分別建立播放與麥克風擷取，實際交付的音訊取決於音源資格、輸入仲裁及裝置路由。不能把內建結果套用到第三方 App，也不能假定可擷取僅允許系統取得的播放內容。 [S02][s02] [S04][s04] [S05][s05] [S13][s13] [S20][s20] |

## 2. LINE 遠端播放的可驗證假設

| 層次 | Android 文件支持的判讀 | LINE／S25 Ultra 的證據狀態 |
| --- | --- | --- |
| 系統音訊模式 | Android 將 `AudioManager.MODE_IN_COMMUNICATION` 定義為語音／視訊聊天或 VoIP 通話建立時的通訊模式。電信通話對應 `MODE_IN_CALL`。 | `MODE_IN_COMMUNICATION` 是 LINE 通話的合理首要假設。可用 `AudioManager.getMode()` 記錄接通前後的系統模式，該值無法識別哪個 App 設定模式，也無法揭露 LINE 某個播放器的屬性。**待實機驗證。** [S10][s10] [S15][s15] |
| 遠端聲音的播放屬性 | `AudioAttributes.USAGE_VOICE_COMMUNICATION` 適用於 VoIP 等語音通訊。第三方 Playback Capture 只接受 `USAGE_MEDIA`、`USAGE_GAME` 或 `USAGE_UNKNOWN`。 | 語音通訊是合理的遠端語音 usage 假設。LINE 支援頁有 Android「語音通話模式」和 `OpenSL` 選項，但未說明它們與 Android 模式、音源或播放 usage 的對應。鈴聲、通話提示音及 LINE 內一般媒體應獨立判讀。**待實機驗證。** [S04][s04] [S12][s12] [S21][s21] |
| 通話上行的實體麥克風 | `MediaRecorder.AudioSource.VOICE_COMMUNICATION` 是為 VoIP 調校的麥克風輸入，預設屬隱私敏感音源。裝置可依路徑啟用回音消除等前處理。 | LINE 實際使用的輸入音源、前處理及不同模式的差異未公開。診斷原型以自身錄音狀態與雙方語音樣本判定可錄性。**待實機驗證。** [S10][s10] [S11][s11] [S12][s12] [S17][s17] |

**第三方 Playback Capture 的資格條件須同時成立。** 原型需要 `RECORD_AUDIO`、使用者同意且仍有效的 `MediaProjection`，以及同一 Android 使用者設定檔中的播放 App。播放音軌須屬於上述三種 usage 之一，並符合來源 App 的 manifest 及 App／播放器的擷取政策。來源 App 以 Android 10（API 29）以上為目標且未宣告時，manifest 預設允許。以 Android 9（API 28）以下為目標時，須明確選擇允許。App 或播放器設定的政策依最嚴格者生效，普通擷取端須符合 `ALLOW_CAPTURE_BY_ALL`。 [S04][s04] [S05][s05]

**LINE 設定為拒絕擷取在技術上可行。** 若其 manifest 設有 `android:allowAudioPlaybackCapture="false"`，該 App 的播放會被排除於一般第三方擷取。若特定播放器採 `ALLOW_CAPTURE_BY_SYSTEM` 或 `ALLOW_CAPTURE_BY_NONE`，也會排除普通擷取。若只有通話音軌採 `USAGE_VOICE_COMMUNICATION`，即使 manifest 允許，該音軌仍會被排除。因此播放側可能讀到 PCM 卻沒有對方語音，沒有其他合格播放時可能呈現靜音。空白、全零、低音量或 `isClientSilenced()` 的值無法單獨推定 LINE 的 manifest、usage 或播放器政策。黑箱測試可確認特定條件下聽見什麼，內部旗標仍可能無從辨識。 [S04][s04] [S05][s05] [S10][s10]

## 3. 併行擷取、Audio Focus 與音訊路由

### 音訊仲裁及診斷

1. **麥克風與播放使用兩個 `AudioRecord`。** 麥克風端用 `setAudioSource(MIC)`，播放端用 `setAudioPlaybackCaptureConfig(...)`。同一個 builder 不能同時設定實體音源與播放擷取。原型應測試 mic-only、playback-only、dual 三組條件，獨立保存 PCM，先判讀各軌再評估混音。播放是否有效取決於播放擷取政策，實體麥克風是否有效則另受輸入仲裁。 [S04][s04] [S10][s10] [S13][s13]
2. **LINE 可取得輸入優先權，原型可能在通話接通後被靜音。** Android 10 起可動態切換輸入，原型即使先開始、仍在錄音狀態且 `read()` 回傳正值，也可能收到靜音 PCM。一般雙 App 同錄情境中，隱私敏感音源優先，前景介面和開始順序影響其餘排序。Android 文件在 `MODE_IN_CALL` 或 `MODE_IN_COMMUNICATION` 的通話情境給通話方輸入優先。Android 11 延續此規則，並讓 App 設定自身擷取的隱私敏感性。原型改用 `VOICE_COMMUNICATION`、切到前景或先啟動，均無法保證在 LINE 通話中取得輸入。文件所述的輔助服務輸入例外也沒有授予遠端音軌。 [S10][s10] [S13][s13] [S14][s14]
3. **Audio Focus 管理播放行為。** 焦點請求涉及播放的暫停、淡出或降低音量，麥克風仲裁及 Playback Capture 資格由前述政策決定。Android 15 起，目標 API 35 以上的 App 也必須位於頂層或執行前景服務才能請求焦點。原型只錄音時不主動請求焦點或改變系統通訊模式，避免測試本身干擾 LINE。 [S10][s10] [S15][s15] [S16][s16]
4. **分別記錄靜音、失敗及路由變動。** 對兩個 recorder 註冊 `registerAudioRecordingCallback()`，按時間戳記錄自身有效配置的 `isClientSilenced()`、輸入裝置、格式與效果。同步檢查初始狀態、啟動例外、`read()` 回傳值、連續零樣本／低能量與有效語句。若 `isClientSilenced()` 為真，可記為系統套用擷取靜音。若沒有回呼或值為假，但遠端片語缺席，仍要檢查投影、過濾條件及播放端是否實際有聲。 [S05][s05] [S10][s10] [S14][s14]
5. **測試由可見畫面啟動。** 先取得麥克風執行階段權限與系統投影同意，再依目標 SDK 支援的順序啟動所需前景服務，使用 `microphone`／`mediaProjection` 類型及對應權限，投影服務進入前景後再取得投影。記錄 `MediaProjection.Callback.onStop()`。測試主動停止、系統收回、切換 App 和鎖屏。Android 文件說明 Android 15 QPR1 起螢幕投影會在鎖屏時自動停止，S25 Ultra 上實際的投影與音軌終止行為須量測。 [S05][s05] [S18][s18] [S19][s19]

### 四種路由

下表為預期的路由與聲學差異。實際裝置、格式、政策靜音及 AEC 情況均為**待實機驗證**。使用 LINE 或系統介面切換通話路由，記錄 `AudioManager.getCommunicationDevice()` 與原型自身 `AudioRecord.getRoutedDevice()`。前者提供所選通訊輸出，後者回報原型錄音物件的有效路由。兩者都無法直接確認 LINE 的實際麥克風或播放 usage。 [S10][s10] [S14][s14] [S15][s15] [S22][s22]

| 路由 | 原型本地麥克風 | 遠端 Playback 及聲學漏音 | AEC 影響 |
| --- | --- | --- | --- |
| 藍牙耳機（Classic HFP／SCO、LE Audio） | 通話可能採耳機麥克風。原型有可能使用不同輸入、被靜音，或在連線轉換時變更格式。Classic SCO 與 LE Audio 分開實測，耳機已配對或 A2DP 媒體可播放不足以確認通話路徑。 | 遠端聲音多在耳側，手機麥克風通常收不到足夠遠端聲音。數位 Playback 仍受 usage 與擷取政策限制。 | 耳機、平台或 LINE 的前處理可能不同。記錄有效取樣率、裝置及切換後的回音表現。 [S04][s04] [S12][s12] [S17][s17] [S22][s22] [S23][s23] |
| 有線／USB-C 耳機 | 分開測試有麥克風的 USB 耳麥，以及只有輸出的 USB-C 轉接器或耳機。後者在有可用輸入時可能由手機麥克風收音。原型可能被靜音或路由到不同裝置。 | 耳機通常減少遠端漏音。USB 音訊裝置只是通話路由之一，Playback 的公開資格規則仍適用。 | 外接裝置可能自行處理，平台也可能套用不同輸入處理。記錄實際路由及效果。 [S04][s04] [S17][s17] [S23][s23] [S24][s24] |
| 擴音（Speakerphone） | 使用手機麥克風時，原型若獲有效輸入，可能同時收到本地語音、環境音與揚聲器漏音。 | 四類中最容易出現把聲學漏音誤判為遠端數位擷取的情況，需以獨立 Playback PCM 和低漏音路由複驗。 | 音量、距離、環境反射和 AEC 都會改變可聞的遠端成分。原型的麥克風軌可能因前處理降低遠端成分。 [S04][s04] [S17][s17] [S23][s23] |
| 一般聽筒（Earpiece） | 通話通常以手機麥克風作上行，原型仍可能被靜音。 | 聽筒靠近耳朵時，遠端漏音通常較擴音小，適合做低漏音對照。Playback 的公開資格規則仍適用。 | 輸出與麥克風配置改變時，前處理可能跟著切換。遠端可聽但麥克風軌缺少遠端片語是合理結果。 [S04][s04] [S15][s15] [S17][s17] [S23][s23] |

AEC 以遠端播放參考訊號抑制實體麥克風上的回音。`AcousticEchoCanceler` 綁定特定錄音 session，且有些裝置會依音源自動啟用。原型可用自身配置的 `getEffects()` 和遠端單獨說話段落檢查聲學變化。`isAvailable()` 只表示裝置有實作，無法確認 LINE 的 AEC 狀態或保證本次通話的效果。 [S10][s10] [S17][s17] [S23][s23]

## 4. S25 Ultra 實機驗證清單

**共 13 項，證據等級均為「待實機驗證」。** 目標為免 Root、免 ADB、只用 Android 公開 API 與使用者可操作介面的診斷。以下條件為 P0 診斷設計，並無實測結果。

每次記錄機型代碼、韌體版本與安全更新、CSC／地區、Android、One UI、LINE 與原型版本、原型 target SDK、使用者設定檔、耳機型號與韌體，以及 LINE 通話選項。雙方同意後，用獨特片語依序錄本地單獨說、遠端單獨說、雙方同時說及靜默。另記通話對端是否聽見本地、S25 是否聽見對端。媒體控制組使用同設定檔、已知允許政策及指定 usage 的自有測試音。每個聲稱支援的組合至少跨三通獨立測試重複。原始雙軌、通話階段、音訊模式與路由事件以同一單調時鐘對照。

| 編號 | 假設／測試 | 紀錄與判定 |
| --- | --- | --- |
| H01 | **擷取控制組。** 無通話時播允許擷取的 `USAGE_MEDIA` 測試音，確認 playback-only。再以自有播放器分開測拒絕擷取的媒體及 `USAGE_VOICE_COMMUNICATION`。無通話時另測 mic-only。 | 合格測試音進 Playback 軌，兩種排除條件各自無測試音，麥克風收得到本地片語。控制組失敗時，相關 LINE 測試記為無法判定。 |
| H02 | **LINE 的系統模式。** 量測通話前、來電／撥號、接通、切路由及掛斷後的 `getMode()`。 | 記錄出入 `MODE_IN_COMMUNICATION` 的時間及其他觀察值。只將結果用於判讀系統模式。 |
| H03 | **LINE 遠端語音能否進入公開 Playback Capture。** 預設 LINE 設定下先測 playback-only。通話兩端確認遠端片語已傳到 S25，再以低漏音路由複驗。通話前後重跑媒體控制組，若可同步確認測試播放器仍在出聲，可加做通話中控制。 | 獨立 Playback 軌須重現遠端指定片語才記為捕捉到遠端語音。LINE 提示音、一般媒體或僅存在於麥克風軌的語句不計。若有合格控制音而無遠端片語，只確認該測試條件下未擷取到 LINE 遠端內容。 |
| H04 | **LINE 通話期間的麥克風輸入。** mic-only 分別在 LINE 接通前起錄及接通後起錄，含原型畫面可見與已啟動合規前景服務後切回 LINE。 | 標記可聽語句、`isClientSilenced()`、近零能量、啟動／讀取失敗、掛斷後是否恢復，以及對端是否持續收到本地語音。 |
| H05 | **雙 `AudioRecord` 併行。** 先用媒體控制組建立無通話的雙軌基準，再於通話中比較 mic-only、playback-only、dual，含先開麥克風及先開 Playback 的順序。 | 分別記錄兩軌的有效語句、靜音、錯誤、時間差／漂移和丟幀。確認啟動原型是否使 LINE 本身失聲、降音量或改路由。 |
| H06 | **藍牙。** 分別以已確認的 Classic HFP／SCO 與 LE Audio 通話裝置重做 H03–H05。 | 記錄通訊裝置、原型輸入、實際格式、遠端片語、漏音及對端回音。LE Audio 未成功協商時標為未覆蓋。 |
| H07 | **有線／USB-C。** 比較帶輸入的 USB 耳麥與只有輸出的耳機／轉接器，重做 H03–H05。 | 記錄是否選到 USB 麥克風或手機麥克風，檢查兩軌語句、漏音與效果。 |
| H08 | **擴音。** 固定姿勢與音量跑 H03–H05，再改變一個音量級距，對照可聞的遠端成分和 AEC。 | 遠端片語若只出現在麥克風軌，標為聲學收音。記錄本地清晰度、環境噪音及對端的回音。 |
| H09 | **一般聽筒。** 保持相同測試片語，重跑 H03–H05 並與擴音比較。 | 比較本地語音、遠端漏音與 Playback 結果，記錄貼耳時的螢幕／投影狀態。 |
| H10 | **Samsung 內建對照。** 另開測試通話，將原型關閉，分別測「媒體」與「媒體與麥克風」。先做無通話媒體控制，再用低漏音路由與擴音重測。 | 記錄錄影能否啟動、兩種聲音選項的本地與遠端片語及通話前後落差。內建結果只歸屬於該機型／韌體與內建元件。 |
| H11 | **LINE 可見設定是否改變行為。** 從預設出發，若介面有「語音通話模式」或 `OpenSL`，每次只變動一個選項，重跑 H02–H05，測完恢復原設定。 | 記錄顯示值、雙方是否仍可通話、系統模式、路由及兩軌差異。介面沒有該選項時標為未覆蓋。 |
| H12 | **接通、掛斷及切換路由。** 通話中切換聽筒／擴音，接上與拔除 USB 耳機，藍牙斷線／重連。 | 對照事件時間和音訊缺口，判定靜音、路由、取樣格式、通話品質及掛斷時的恢復。 |
| H13 | **前景服務與投影生命週期。** 由可見畫面與使用者同意啟動，切回 LINE、鎖屏、從系統介面停止投影，再以新的同意重試。 | 記錄兩軌何時失效、`onStop()` 與服務狀態，確認原型不會把失效期間寫成正常雙向錄音。 |

**P0 判定。** H01 通過後，只有在同一通電話的雙軌同時取得可辨認的本地及遠端片語、跨通話可重複，且通話品質未受影響時，才標示該測試組合支援雙向數位錄音。只有本地片語、只有擴音漏音、系統靜音、投影中止或證據不足的結果，應按實際觀察輸出。

## 來源與證據等級

| 來源 | 證據等級 | 查閱日期 |
| --- | --- | --- |
| [S01 Samsung 台灣｜Galaxy 裝置螢幕錄影及支援機型][s01] | 官方文件 | 2026-12-30 |
| [S02 Samsung 美國｜Galaxy 螢幕錄影、音源選項及通話限制][s02] | 官方文件 | 2026-12-30 |
| [S03 SOGI 手機王｜Galaxy S22 Ultra 等機型的 LINE 通話錄音報導][s03] | 公開實測 | 2026-12-30 |
| [S04 Android Developers｜AudioPlaybackCaptureConfiguration][s04] | 官方文件 | 2026-12-30 |
| [S05 Android Developers｜Capture video and audio playback][s05] | 官方文件 | 2026-12-30 |
| [S06 AOSP Android 15｜平台 Manifest 權限定義][s06] | 官方文件（上游原始碼） | 2026-12-30 |
| [S07 AOSP｜Privileged permission allowlist][s07] | 官方文件 | 2026-12-30 |
| [S08 AOSP｜Signature permission allowlist][s08] | 官方文件 | 2026-12-30 |
| [S09 AOSP｜MediaProjectionManagerService 投影授權與 AppOps][s09] | 官方文件（上游原始碼） | 2026-12-30 |
| [S10 Android Developers｜Sharing audio input][s10] | 官方文件 | 2026-12-30 |
| [S11 Android Developers｜MediaRecorder.AudioSource][s11] | 官方文件 | 2026-12-30 |
| [S12 LINE 支援中心｜語音通話或視訊通話功能發生問題][s12] | 官方文件 | 2026-12-30 |
| [S13 Android Developers｜AudioRecord.Builder][s13] | 官方文件 | 2026-12-30 |
| [S14 Android Developers｜AudioRecord][s14] | 官方文件 | 2026-12-30 |
| [S15 Android Developers｜AudioManager][s15] | 官方文件 | 2026-12-30 |
| [S16 Android Developers｜Manage audio focus][s16] | 官方文件 | 2026-12-30 |
| [S17 Android Developers｜AcousticEchoCanceler][s17] | 官方文件 | 2026-12-30 |
| [S18 Android Developers｜Media projection][s18] | 官方文件 | 2026-12-30 |
| [S19 Android Developers｜Foreground service types][s19] | 官方文件 | 2026-12-30 |
| [S20 AOSP SystemUI｜ScreenInternalAudioRecorder][s20] | 官方文件（上游原始碼） | 2026-12-30 |
| [S21 Android Developers｜AudioAttributes][s21] | 官方文件 | 2026-12-30 |
| [S22 Android Developers｜Audio Manager self-managed call guide][s22] | 官方文件 | 2026-12-30 |
| [S23 AOSP｜Concurrent capture][s23] | 官方文件 | 2026-12-30 |
| [S24 AOSP｜USB digital audio][s24] | 官方文件 | 2026-12-30 |
| [S25 Samsung｜Samsung 電話 App 的通話錄音功能及供應條件][s25] | 官方文件 | 2026-12-30 |

[s01]: https://www.samsung.com/tw/support/mobile-devices/how-to-record-your-screen-on-your-samsung-galaxy-device/
[s02]: https://www.samsung.com/us/support/answer/ANS10001616/
[s03]: https://www.sogi.com.tw/articles/line_samsung_oppo_realme/6258975
[s04]: https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration
[s05]: https://developer.android.com/media/platform/av-capture
[s06]: https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android15-release/core/res/AndroidManifest.xml
[s07]: https://source.android.com/docs/core/permissions/perms-allowlist
[s08]: https://source.android.com/docs/core/permissions/signature-permission-allowlist
[s09]: https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/media/projection/MediaProjectionManagerService.java
[s10]: https://developer.android.com/media/platform/sharing-audio-input
[s11]: https://developer.android.com/reference/android/media/MediaRecorder.AudioSource
[s12]: https://help.line.me/line/smartphone?contentId=20000267&lang=zh-Hant
[s13]: https://developer.android.com/reference/android/media/AudioRecord.Builder
[s14]: https://developer.android.com/reference/android/media/AudioRecord
[s15]: https://developer.android.com/reference/android/media/AudioManager
[s16]: https://developer.android.com/media/optimize/audio-focus
[s17]: https://developer.android.com/reference/android/media/audiofx/AcousticEchoCanceler
[s18]: https://developer.android.com/media/grow/media-projection
[s19]: https://developer.android.com/develop/background-work/services/fgs/service-types
[s20]: https://android.googlesource.com/platform/frameworks/base/+/72dd460fa0e6/packages/SystemUI/src/com/android/systemui/screenrecord/ScreenInternalAudioRecorder.java
[s21]: https://developer.android.com/reference/android/media/AudioAttributes
[s22]: https://developer.android.com/develop/connectivity/bluetooth/ble-audio/audio-manager
[s23]: https://source.android.com/docs/core/audio/concurrent
[s24]: https://source.android.com/docs/core/audio/usb
[s25]: https://www.samsung.com/sa_en/support/mobile-devices/how-to-use-the-call-recording-feature-on-your-samsung-galaxy-smartphone/
