# YuaCallRecorder v0.1.0-alpha.2｜P0 研究員 B 獨立報告

查核日期 **2026-12-30（Asia/Taipei）**。範圍為 Samsung Galaxy S25 Ultra 的 One UI 7／8、LINE 語音通話、三星原廠錄影及 Android 本地音訊匯入。公開來源均於上述日期查核。

## 結論與證據等級

| 項目 | 狀態 | 判定依據 |
| --- | --- | --- |
| 三星原廠錄影曾錄到 LINE 雙方聲音 | `VERIFIED`（限使用者實測結果） | **實機**。使用者在自己的 Galaxy S25 Ultra 確認聽到自己與對方的聲音。當次 One UI／韌體、出聲路由、錄影音源選項及 MP4 音軌結構均未記錄或尚未查驗。 |
| 路線 B：一般 App 呼叫三星錄影／通話錄音 | **`BLOCKED`** | 在已查核的公開資料中，查無同時符合三星正式公開、一般第三方可呼叫、具錄製授權 UI，且有 S25 Ultra 適用契約的介面。 |
| 路線 C：使用者手動錄影、選取或分享，App 本地提取 | **`IMPLEMENTABLE_UNVERIFIED`** | SAF、Photo Picker、Sharesheet、`MediaExtractor` 與 `MediaMuxer` 有公開契約。尚未取得使用者原始 MP4，也尚未在目標版本用 App 驗證從選取原檔到匯入、播放及匯出的完整流程。 |

- **實機**：使用者第一手回饋，對這次 S25 Ultra 是否曾錄到雙方具最高優先。原始 MP4 尚待查驗。
- **官方**：Samsung／Android 官方支援、開發文件或公開 AOSP 原始碼。適用範圍依各文件所述。
- **公開**：FFmpeg 工具文件、品牌社群答覆等公開佐證。工具文件用於檔案查驗，社群答覆僅作補充。
- **推論／待驗**：可由對照實驗支持或削弱的假說，以及尚待實作驗收的產品設計。

## 1. One UI 7／8 的錄影行為與音訊來源

**官方。** S25 Ultra 出廠為 Android 15／One UI 7，S25 系列是 One UI 8 首批更新機型，台灣 SM-S9380 的支援頁也列有 Android 15、16 手冊。台灣三星確認 S25 Ultra 支援快速面板手動錄影，並提醒選單及儲存位置可能隨版本變動。美國三星列出「無聲音」「媒體」「媒體與麥克風」，同頁將電話、VoIP 與視訊通話列為一般錄影限制。此次查核未找到 One UI 7／8 逐版說明 LINE 音源、音訊混合方式或 MP4 音軌配置的官方規格。使用者這次錄得雙方聲音的結果，適用於當次裝置與通話情境。 [S25 系列出廠規格](https://news.samsung.com/us/samsung-galaxy-s25-series-sets-standard-of-ai-phone-true-ai-companion-unpacked2025/)、[One UI 8 推送公告](https://news.samsung.com/us/samsungs-one-ui-8-expands-more-galaxy-devices/)、[台灣 S25 Ultra 型號支援頁](https://www.samsung.com/tw/support/model.SM-S9380AKGBRI/)、[台灣三星螢幕錄影指南](https://www.samsung.com/tw/support/mobile-devices/how-to-record-your-screen-on-your-samsung-galaxy-device/)、[美國三星螢幕錄影指南](https://www.samsung.com/us/support/answer/ANS10001616/)

**公開。** Samsung MENA 社群管理員曾提到 VoIP 錄音表現受音訊路由、版本與地區設定影響。該答覆所在討論是 Galaxy A，僅支持應記錄這些變因。 [Samsung MENA 社群答覆](https://community.samsung.com/ae/conversations/galaxy-a/Screenshot-and-screen-recorder/r2_16667765?lang=en)

### 音源選項與三種路由

「媒體」的 UI 意義是錄入可擷取的媒體播放聲。「媒體與麥克風」另外要求收音，實際使用的手機或耳機麥克風、通話同時能否有效收音、LINE 播放聲是否列入媒體來源，均待實測。下表是辨識來源的**推論**。 [美國三星螢幕錄影指南](https://www.samsung.com/us/support/answer/ANS10001616/)、[Samsung Gulf 麥克風選項說明](https://www.samsung.com/ae/support/mobile-devices/how-to-use-the-screen-recording-feature-on-your-samsung-galaxy-smartphone/)、[Android 音訊輸入共用規則](https://developer.android.com/media/platform/sharing-audio-input)

| LINE 實際出聲路由 | 「媒體」 | 「媒體與麥克風」 |
| --- | --- | --- |
| 低漏音入耳式耳機 | 對方語句清晰、室內聲標記缺席時，較支持裝置內部的數位播放擷取。若雙方皆清晰，還要另查本機語音來源及音軌。 | 本機聲可能來自耳機或手機麥克風。對方聲若依然清楚，數位來源的解釋較強，仍要排查耳機漏音、側音與路由變動。 |
| 手機聽筒 | 對方聲若可聞可作交叉比較。聽筒靠近手機和臉，仍可能有聲學或機身耦合。 | 本機聲可能由麥克風收錄。對方聲可能較弱，程度會隨聽筒音量、手機位置及使用中的麥克風改變。 |
| 手機擴音 | 對方聲可能出自裝置內部播放來源。若同時出現通話靜音時的室內聲標記，單憑選項名稱無法確認麥克風是否排除。 | 最容易讓喇叭的對方聲與本機聲一起進麥克風，也可能同時疊入數位播放聲。僅此條件聽到雙方時，聲學耦合是優先檢驗的原因。 |

- **原廠特權系統擷取（可能機制）**。若原廠元件經 Samsung 授權透過系統音訊路徑取得訊號，可在聲音由喇叭發出前錄入。Android 公開文件確有特權語音擷取的概念。這台手機當次用的是特權路徑、LINE 播放本身符合某種擷取政策，或兩者皆有，目前無法由外部聽感辨認。 [Android 音訊輸入共用規則](https://developer.android.com/media/platform/sharing-audio-input)、[AudioPlaybackCaptureConfiguration](https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration)
- **麥克風聲學耦合（可能機制）**。麥克風可同時收到本機人聲、環境聲和聽筒／喇叭／耳機的漏音。也可能是「本機麥克風 + 對方數位播放」疊在一起。這兩種情況都可以讓單一音軌聽見雙方。
- **分離數位雙軌（待驗）**。這是檔案中可獨立取出的來源及其擷取方式。即使系統取得兩路數位訊號，也可以先混音再寫成單一軌。兩條音軌或一條雙聲道軌也可能是兩份混音、複製聲道或微弱串音。判定 Level 1 還需逐軌或逐聲道確認雙方隔離，並取得可支持數位擷取的路由證據。

### 查驗原始 MP4

**公開。** 使用三星停止錄影後的原始檔，保留原件，避免先用剪輯或通訊 App 重新輸出。用 `ffprobe` 列舉全部串流，再以 `ffmpeg` 分別取出每一條音軌。以下取軌命令適用於 AAC，且第 2 條命令僅在確有第二條音軌時執行。若其他編碼不相容 M4A，使用可承載該編碼的容器，或逐軌解碼成 WAV 作聆聽分析。 [ffprobe 串流與輸出選項](https://ffmpeg.org/ffprobe.html)、[ffmpeg 串流選擇與封包複製](https://ffmpeg.org/ffmpeg.html)

```sh
ffprobe -v error -show_format -show_streams -of json "原始錄影.mp4"
ffmpeg -n -v error -i "原始錄影.mp4" -map 0:a:0 -c:a copy "音軌-1.m4a"
ffmpeg -n -v error -i "原始錄影.mp4" -map 0:a:1 -c:a copy "音軌-2.m4a"
```

只計 `codec_type=audio` 的串流，另記 `index`、`codec_name`、`channels`、`channel_layout`、`sample_rate`、`start_time`、`duration`、預設軌及標籤。`0:a:1` 是第二條音訊串流的相對序號。`channels=2` 是該串流內的兩個聲道。播放可能只取預設軌，因此需逐軌聆聽，雙聲道也要分開聽左右聲道。若第一條音軌確認為立體聲，可用下列命令把聲道解碼成兩份本地聆聽用 WAV。 [ffprobe 串流資訊](https://ffmpeg.org/ffprobe.html)、[ffmpeg 聲道拆分](https://ffmpeg.org/ffmpeg-filters.html#channelsplit)

```sh
ffmpeg -n -v error -i "原始錄影.mp4" \
  -filter_complex "[0:a:0]channelsplit=channel_layout=stereo[left][right]" \
  -map "[left]" "左聲道.wav" -map "[right]" "右聲道.wav"
```

用實驗中的本機獨講、對方獨講與室內聲標記，對照各軌或聲道的出現時間、清晰度及串音。單一音軌雙方在同一聲道可聞，便可確認該檔輸出含混音。若有兩路各自承載一方，先如實記為聲道或音軌分離，來源仍需要實驗佐證。若音軌數為零，或有軌但全程靜音，兩者應分別記錄。

## 2. 路線 B：三星公開介面查核

納入條件為 **Samsung 正式文件及穩定呼叫契約、普通第三方 App 可用、使用者可在錄製時明確授權、適用 S25 Ultra／One UI 7 或 8**。查核 Samsung Developers 的 Mobile、One UI、Galaxy Store、Galaxy GameDev 與 Knox API 參考，並以 `screen recorder`、`screen recording`、`call recording`、`VoIP`、`Intent`、`ContentProvider` 與 `SDK` 交叉搜尋，對照消費者支援與 Android 公開 API。 [Samsung Mobile](https://developer.samsung.com/mobile)、[Mobile SDK 使用說明](https://developer.samsung.com/mobile/galaxy-sdk-getting-started.html)、[Samsung One UI](https://developer.samsung.com/one-ui)、[Galaxy Store](https://developer.samsung.com/galaxy-store)、[Galaxy GameDev](https://developer.samsung.com/galaxy-gamedev)

| 查核對象 | 權限、呼叫條件及裝置相容性 | 公開查核結果 |
| --- | --- | --- |
| Samsung Screen Recorder 的公開 Intent、ContentProvider 或 SDK | 公開支援列出 S25 Ultra 的快速面板操作。查無正式第三方 action、authority、SDK 方法、授權回傳參數或支援韌體清單，無法建立呼叫條件及相容性承諾。 | **官方／公開查核未找到符合項目**。媒體瀏覽器中的成品可由使用者選取或分享，屬路線 C。 [台灣三星螢幕錄影指南](https://www.samsung.com/tw/support/mobile-devices/how-to-record-your-screen-on-your-samsung-galaxy-device/)、[Samsung Mobile 開發入口](https://developer.samsung.com/mobile) |
| Samsung Phone 通話錄音與 Voice Recorder | 視機型、區域、軟體而定。三星對部分 Galaxy 指出具 Android 15／One UI 7 以上的 Phone App 內建操作，也有手動分享錄音檔流程。 | **官方**。文件描述 Samsung Phone 的撥號通話及檔案分享，查無一般 App 可用的錄製或授權 API，亦缺 LINE VoIP 整合契約。 [Samsung Phone 設定](https://www.samsung.com/us/support/answer/ANS10007266/)、[Samsung 通話錄音可用性](https://www.samsung.com/sa_en/support/mobile-devices/how-to-use-the-call-recording-feature-on-your-samsung-galaxy-smartphone/)、[Samsung 錄音分享](https://www.samsung.com/sg/support/mobile-devices/how-to-record-play-back-and-share-voice-recordings-on-your-samsung-galaxy-phone/) |
| Knox `RestrictionPolicy.setScreenCapture` | 企業管理政策，規格列 `KNOX_RESTRICTION_MGMT`（`signature`），且自 Knox API 35 起棄用。 | **官方**。功能為允許或禁止擷取畫面，沒有開始錄製、回傳音軌或逐次錄製授權。 [Knox RestrictionPolicy](https://docs.samsungknox.com/devref/knox-sdk/reference/com/samsung/android/knox/restriction/RestrictionPolicy.html#setScreenCapture(boolean)) |
| Knox `ApplicationPolicy.TYPE_CALL_RECORDING` | Knox 3.0（Knox API 24）起的通話錄音套件允許清單。文件列 `KNOX_APP_MGMT`（`signature`），自 Knox API 38（Android 15）起，設定此類允許清單需 Device Owner 或 Profile Owner。Android 16 在版本表對應 Knox API 39／40，仍受此條件約束。適用授權由 Knox 企業授權體系提供。 | **官方**。這是核准錄音套件的管理政策，未提供可供一般 App 呼叫的錄音函式、錄製授權 UI 或 LINE 音訊來源。 [Knox ApplicationPolicy](https://docs.samsungknox.com/devref/knox-sdk/reference/com/samsung/android/knox/application/ApplicationPolicy.html#TYPE_CALL_RECORDING)、[Knox 版本對照](https://docs.samsungknox.com/dev/knox-sdk/introduction/knox-version-mapping/)、[Knox 授權說明](https://docs.samsungknox.com/dev/knox-sdk/introduction/about-licenses/) |
| Knox Remote Control／Remote Support、Remote Test Lab | Remote Control 文件列 `KNOX_REMOTE_CONTROL`（`signature`），Android 15 起限 DO／PO 或經 IT 授權的受管理環境。Remote Support 由 IT 主控台、裝置代理及 Knox Suite 方案提供。Remote Test Lab 是遠端測試服務。 | **官方**。部分服務有錄影 UI 或通知，其公開契約限企業支援或測試場景，未提供一般 App 在使用者手機呼叫原廠錄影並取得 LINE 音訊。 [Knox Remote Control](https://docs.samsungknox.com/devref/knox-sdk/reference/com/samsung/android/knox/remotecontrol/package-summary.html)、[Knox API 存取限制](https://docs.samsungknox.com/dev/knox-sdk/faq/api-restrictions/)、[Remote Support 需求](https://docs.samsungknox.com/admin/knox-remote-support/minimum-requirements/)、[Remote Test Lab 功能](https://developer.samsung.com/sdp/blog/en/2021/02/18/get-started-with-remote-test-lab-for-mobile-app-testing) |
| Android 公開 Intent、Provider 與狀態 API | `ACTION_VIDEO_CAPTURE` 委託相機錄影。`CallLog.Calls` 提供通話記錄欄位。`InCallService` 是通話 UI 整合介面。Android 15 的 `DETECT_SCREEN_RECORDING` 可偵測自己 App 是否可見於錄影。`MediaStore`／SAF／分享授權用於媒體或文件存取。 | **官方**。這些介面各有對應功能，公開契約皆未提供由一般 App 啟動三星原廠錄製並取得 LINE 雙方聲音。 [MediaStore](https://developer.android.com/reference/android/provider/MediaStore#ACTION_VIDEO_CAPTURE)、[CallLog.Calls](https://developer.android.com/reference/android/provider/CallLog.Calls)、[InCallService](https://developer.android.com/reference/android/telecom/InCallService)、[Android 15 錄影偵測](https://developer.android.com/about/versions/15/features#screen-recording-detection) |

**官方。** Android 的 `MediaProjection` 有系統授權 UI，並可配合 `AudioPlaybackCaptureConfiguration` 與 `RECORD_AUDIO` 擷取符合條件的播放音訊。條件含相同使用者設定檔、播放器允許，以及 `USAGE_MEDIA`、`USAGE_GAME` 或 `USAGE_UNKNOWN`。這個契約由 Android 提供，啟動的是 App 自己的擷取工作階段。Android 將 `CAPTURE_AUDIO_OUTPUT` 列為一般第三方不可用，AOSP Android 15 參考清單的保護層級為 `signature|privileged|role`。授權投影和授權麥克風的 UI 都只授予各自範圍。這些文件可以界定公開介面，無法推定 Samsung 實作或 LINE 當次使用的音訊屬性。 [Android 擷取指南](https://developer.android.com/media/platform/av-capture)、[投影授權流程](https://developer.android.com/media/grow/media-projection)、[播放擷取條件](https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration)、[Android 權限參考](https://developer.android.com/reference/android/Manifest.permission#CAPTURE_AUDIO_OUTPUT)、[AOSP Android 15 權限定義](https://android.googlesource.com/platform/frameworks/base/+/android-15.0.0_r1/core/res/AndroidManifest.xml#6273)

**路線 B 判定 `BLOCKED`。** 以公開文件為查核邊界，排除反編譯、探測受保護元件、仿造系統簽章及呼叫未公開或受保護 Intent。若 Samsung 日後公開逐次授權 UI、輸出與讀取契約、一般 App 的資格及 S25 Ultra 相容性，再重開驗證。

## 3. 路線 C：手動錄影後本地匯入

使用者先在三星快速面板手動開始和停止錄影，取得原始影片，再在 App 內選取單一影片，或從三星媒體瀏覽器分享單一影片。測試時先告知對方並取得同意。系統選取或分享 UI 所授予的是該檔案的存取，通話錄製的同意由參與者另外確認。

### 單一 URI 的讀取方式

| 入口 | 授權及處理建議 |
| --- | --- |
| `ACTION_OPEN_DOCUMENT`（優先實作） | Android 4.4／API 19 起的 SAF。使用 `CATEGORY_OPENABLE`、`video/*`、單選，處理回傳 `content://` URI。即時處理以目前的讀取授權為主。確有跨重啟重試需求且 grant 支援持久化時，才取 `takePersistableUriPermission` 的讀權並在不需要時釋放。檔案移動、刪除或存取失效時請重新選取。 [Android SAF](https://developer.android.com/training/data-storage/shared/documents-files) |
| Photo Picker | 用 AndroidX `PickVisualMedia(VideoOnly)` 單選。在支援的裝置由系統選取，AndroidX 在選擇器不可用時可回落至 `ACTION_OPEN_DOCUMENT`。預設讀取授權有時效，需長期使用才嘗試持久化讀權。首版可避免要求選擇器轉碼，必要時從「檔案」重新選取原件。 [Android Photo Picker](https://developer.android.com/training/data-storage/shared/photo-picker?authuser=90)、[AndroidX 單選契約](https://developer.android.com/reference/androidx/activity/result/contract/ActivityResultContracts.PickVisualMedia) |
| `ACTION_SEND`（`video/*`） | 讓使用者從媒體瀏覽器手動開啟 Sharesheet 並選取 App。接收 `EXTRA_STREAM` 與授權用 `ClipData`，只接受單一 `content://`，若兩路各帶 URI 則必須一致。拒收多檔、缺少 URI 或無法讀取的分享。先顯示確認與格式資訊再處理，將分享 grant 視為臨時讀權，在接收流程有效時完成讀取或必要暫存。 [Android 接收分享](https://developer.android.com/develop/ui/compose/sharing/receive)、[Android ACTION_SEND 與 URI 授權](https://developer.android.com/reference/android/content/Intent#ACTION_SEND) |

**設計邊界。** 僅開啟此次選定的 URI，讀取該項可用的顯示名稱、大小及串流格式。禁止掃描 `MediaStore`、相簿或錄影資料夾，禁止申請目錄授權或自動啟動原廠錄影。匯入功能無需 `READ_MEDIA_VIDEO`、`MANAGE_EXTERNAL_STORAGE`、`RECORD_AUDIO` 或投影授權。以實際檔案解析確認型別，MIME、檔名與分享來源僅供提示。應使用已在裝置上的影片，供應者若自行下載其雲端檔案，取件可能依賴網路。App 的提取與封裝在本機執行，無上傳。 [Android SAF 單檔授權](https://developer.android.com/training/data-storage/shared/documents-files)、[Photo Picker 存取範圍](https://developer.android.com/training/data-storage/shared/photo-picker)

### AAC 無重編碼封裝

1. 在工作執行緒以唯讀方式開啟 URI。可用 `MediaExtractor.setDataSource(context, uri, null)` 開啟可定位來源。需要控制取消或檔案範圍時可自行開啟 `AssetFileDescriptor`，Photo Picker URI 優先用 `MediaStore.openAssetFileDescriptor()`。交給 extractor 時遵守起始 offset 與長度，確認為整檔才使用整個 FD。Provider 若給 pipe 或其他不可定位來源，在讀取權仍有效時，依 descriptor 的資料範圍將這一個 URI 分塊複製到 App 私有暫存再解析。僅在確有此需要時複製整支影片。 [MediaExtractor 輸入契約](https://developer.android.com/reference/android/media/MediaExtractor)、[ContentResolver FD 行為](https://developer.android.com/reference/android/content/ContentResolver#openAssetFileDescriptor(android.net.Uri,java.lang.String,android.os.CancellationSignal))、[MediaStore FD 開啟方式](https://developer.android.com/reference/android/provider/MediaStore)
2. 逐軌用 `getTrackFormat()` 檢查 `MediaFormat.KEY_MIME`，輸入至少應有一條 `video/*` 軌。列出每條 `audio/*` 的軌索引、編碼、聲道數及可用時長。單條可直接選定，多條時由使用者選擇，首版每次輸出所選的單一來源軌，可再選別軌另存。可播放來源預聽輔助選軌，標籤使用「音軌 1」等客觀資訊。AAC（`audio/mp4a-latm`）且具必要編碼設定時，才走首版 M4A 封裝。 [MediaExtractor 軌道 API](https://developer.android.com/reference/android/media/MediaExtractor)、[MediaMuxer 音軌格式](https://developer.android.com/reference/android/media/MediaMuxer#addTrack(android.media.MediaFormat))
3. `selectTrack()` 之後，`MediaMuxer` 使用 `MUXER_OUTPUT_MPEG_4` 寫入私有 `.part` 檔，傳入帶 AAC codec-specific data 的軌格式，依 `addTrack()`、`start()`、逐樣本 `writeSampleData()`、`stop()`、`release()` 順序處理。逐樣本複製原 AAC 編碼幀，保留軌內順序與相對時間，使用 `getSampleTime()` 的微秒 PTS。需要從零開始時整軌以同一基準平移，避免對各幀重造時間。以 `getSampleSize()` 配置有上限的重用緩衝區，顧及 `Long` 到 `Int` 的轉型。明確處理樣本旗標，勿把 extractor 的整個旗標值直接交給 muxer。首版拒絕加密或未實作重組的 partial frame。另驗收首尾時間、AAC priming／padding 與時長差異，必要時才依已知尾樣本長度寫入文件所述的 EOS PTS。這裡的無損指沒有新增編碼損失，AAC 保持原品質。 [MediaExtractor 樣本 API](https://developer.android.com/reference/android/media/MediaExtractor#getSampleSize())、[MediaMuxer 寫樣本與尾幀時間](https://developer.android.com/reference/android/media/MediaMuxer#writeSampleData(int,java.nio.ByteBuffer,android.media.MediaCodec.BufferInfo))
4. 成功封裝後重開 `.part`，核對可解析出預期的單一 AAC 軌及至少一個可讀樣本，確認 `stop()` 成功後才在同一檔案系統內提交為 `.m4a`。在 `noBackupFilesDir` 保存音檔與必要匯入紀錄，包含來源類別、原選軌索引、編碼、聲道及時長，可依已提交檔案對帳。清除臨時影片副本。顯示 **「三星錄影匯入／混合音軌」**，此標籤代表來源及品質等級，適用於所有路線 C 結果。保留原聲道及所選來源軌，無 Level 1 標記、無去混音或雙方分軌宣告。 [Android `getNoBackupFilesDir()` 與備份排除](https://developer.android.com/identity/data/autobackup)
5. 使用者按匯出時，以 SAF `ACTION_CREATE_DOCUMENT`、`audio/mp4` 和 `.m4a` 建議檔名，將已完成的私有音檔串流複製至使用者選定的目的 URI。以寫入與關閉成功為完成條件。若目的 provider 中途失敗，回報可能留下未完成的匯出檔，保留私有音檔供重試。原影片一律維持唯讀，App 不自動刪除。 [Android SAF 建立檔案](https://developer.android.com/training/data-storage/shared/documents-files#create-file)

### 失敗模式與首版行為

| 情況 | 應有行為 |
| --- | --- |
| 無音軌、空音軌、僅有靜音 | 無音軌、可解析但沒有樣本各自報錯。有正常 AAC 樣本但內容靜音時可以封裝並預聽。檔案的音軌計數無法驗證有人聲。 |
| 多音軌 | 顯示全部音軌及相容狀態，明確選取後才處理。不因預設軌或軌名把音軌指派給本機或對方。 |
| Opus、AC-3、PCM 或其他格式 | 首版回報所選軌的具體編碼及不支援 M4A 匯入。Opus 可能可自 MP4 抽出，但 Android `MediaMuxer` 的公開表為 API 29 起支援 Opus→WebM／Ogg，未列 Opus→MP4。AC-3、PCM 也未列於該 muxer 的 MP4 寫入表。未來若擴充，需逐對驗證來源容器的 extractor 與目標容器的 muxer。需要轉碼時由使用者另行選擇並清楚標示。 [MediaMuxer 容器／編碼表](https://developer.android.com/reference/android/media/MediaMuxer#addTrack(android.media.MediaFormat))、[Android 容器與編解碼支援表](https://developer.android.com/media/platform/supported-formats) |
| 損壞、截斷、格式不合、加密或封裝失敗 | 以實際開檔、軌道與樣本檢查回報。`setDataSource()`、`readSampleData()`、`addTrack()` 或 `stop()` 失敗時丟棄未提交產物。對可疑檔案，單靠 EOF 或容器重開不足以驗證完整性，驗收應用已知損壞樣本及本地解碼測試。 |
| 大檔、provider 無法定位、磁碟不足 | 每次處理一個 URI，分塊讀寫、重用有界樣本緩衝，位元組與時間採 `Long`。以 `StatFs.availableBytes` 預檢，空間預算涵蓋暫存影片（若必要）、M4A 及餘裕。來源大小可能未知，仍需依實際已寫入量與 I/O 錯誤中止。顯示可取消進度，空間不足時清理當次私有暫存與 `.part`。 [Android StatFs](https://developer.android.com/reference/android/os/StatFs#getAvailableBytes())、[ContentResolver FD 行為](https://developer.android.com/reference/android/content/ContentResolver) |
| URI 授權撤銷、檔案移動或 provider 失聯 | 處理 `SecurityException`、`FileNotFoundException` 與讀取 I/O 失敗。請使用者重新選取或分享，當次作業從頭重試。已完成的私有音檔可獨立使用。 [Android SAF 持久授權說明](https://developer.android.com/training/data-storage/shared/documents-files#persist-permissions) |
| 取消、程序終止或重試 | 選取取消時結束流程。工作中在 provider 開啟（支援時傳 `CancellationSignal`）、分塊複製、樣本迴圈、提交前檢查取消。由同一工作關閉 FD、extractor、muxer，等其釋放後清理。重新啟動時清理無在途工作的私有暫存，重試不會將半成品列為成功。 [Android CancellationSignal](https://developer.android.com/reference/android/os/CancellationSignal)、[MediaMuxer 生命週期](https://developer.android.com/reference/android/media/MediaMuxer) |

**實機驗收門檻。** 以使用者同意提供的原始 S25 Ultra MP4，先查音軌再在目標 One UI 測試三種入口、播放及 SAF 匯出。用同一音軌比對重封裝前後的編碼、聲道、樣本內容、時長及首尾可播放性。另以測試檔驗證多軌、無軌、損壞、非 AAC、大檔、取消、權限失效與空間不足。One UI 7 和 8 的結果分開記錄，通過驗收的版本及格式可標為 `VERIFIED`。匯入後能否聽見雙方取決於所選來源軌的內容。

## 4. 五分鐘最小可重現對照實驗

**目標。** 在同一通 LINE 語音通話內比較兩種音源選項與三種出聲路由，先釐清何時可聽到雙方、找出數位播放或麥克風收音的證據。若有電腦與 `ffprobe`，再確認音軌數與分離。五分鐘目標以雙方已就緒、快速面板已有錄影按鈕、耳機已備妥為前提。

1. **0:00–0:35 準備。** 在安靜處與知情同意的對方通話，兩人分處不同房間或地點，避免對方設備的聲音直接傳入手機。優先用低漏音 USB-C 入耳式耳機，使用藍牙時記下型號及實際通話路由。關閉其他音源，固定中等通話音量、講話距離、語速和錄影範圍。截記型號、One UI／Android、完整韌體版本、使用地區／服務供應商版本（可見時）及 LINE 版本。選低錄影畫質縮短搬檔時間。
2. **0:35–3:10 錄六段。** 同一通電話內依表順序操作。每段先確認 LINE 顯示與實際使用的出聲位置，再手動選音源、倒數、開始。每段約 8 秒。頭 2 秒我說「本機一二」、對方安靜，第 3–5 秒對方說「遠端三四」、我安靜，第 6–8 秒對方安靜、我把 LINE 麥克風靜音後輕拍手一次作室內聲標記。下一段開始前解除 LINE 靜音。每段停止並記錄儲存順序及有無路由跳轉。LINE 靜音只用於減少標記經通話回送，拍手若缺席也可能因收音政策或噪音抑制造成。
3. **3:10–5:00 快速回放。** 通話後依序播放六段，在下表記「清楚／微弱／無／無法錄製」，並記音源選項是否正常可選。若可立即取得原檔，照第 1 節查六段的音軌數，優先比對耳機兩段與可清楚聽見雙方的原檔。手機快速回放可先完成來源篩查，逐軌／逐聲道驗證所需時間視搬檔而定。

| 順序 | 出聲路由 | 三星錄影音源 | 本機語句 | 對方語句 | 室內聲標記 | 音軌／備註 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 低漏音耳機 | 媒體 |  |  |  |  |
| 2 | 低漏音耳機 | 媒體與麥克風 |  |  |  |  |
| 3 | 聽筒 | 媒體 |  |  |  |  |
| 4 | 聽筒 | 媒體與麥克風 |  |  |  |  |
| 5 | 擴音 | 媒體 |  |  |  |  |
| 6 | 擴音 | 媒體與麥克風 |  |  |  |  |

- 第 1 段對方清楚，室內聲缺席，第 2 段增加本機聲與室內聲，支持「對方數位播放＋本機麥克風」的解釋。若第 1 段也有本機聲且室內聲缺席，先排查側音或對方回送，再把數位本機語音列為候選。這兩種結果都需靠逐軌及路由對照才能確認對應聲源。
- 對方聲只在第 6 段清晰，切聽筒時變弱，換低漏音耳機後消失，同時室內聲可聞，強烈支持麥克風聲學耦合。若結果仍難分辨，可在同一路由、同一音源選項追加一次降低出聲音量的短樣本。音量關聯可補強判讀，數位路徑也可能隨音量改變。
- 六段都無對方聲時，記下能否開始錄影、是否錄至靜音資料、LINE 路由是否跳轉。可加錄一次非通話的本地自錄語音播放作「媒體」陽性對照。本次結果只適用於當次軟體與路由，並保留使用者此前成功的紀錄。
- 若有兩個音軌或雙聲道，逐路核對獨講段與拍手標記。可分辨混音、雙軌重複、聲道隔離或明顯串音。若只有一軌且兩位說話者都在同一聲道，該檔最多證實錄得混合的雙方聲音。若兩路各自乾淨，記錄實際隔離情況，原廠內部 API 與第三方權限仍需獨立證明。

## 5. alpha.2 建議

- **路線 B — `BLOCKED`。** 暫停消費者版原廠錄影／通話錄音控制的整合。重開條件是三星發布可供一般第三方使用、包含錄製授權 UI 及輸出契約的正式文件，並能在目標韌體驗證。
- **路線 C — `IMPLEMENTABLE_UNVERIFIED`。** 先實作 SAF 單檔選取、AAC→M4A 原樣本重封裝、私有保存與 SAF 匯出，再接 Photo Picker 和單檔分享。以使用者的原始錄影和六組對照完成 P0 驗收，產品入口及成品明示「三星錄影匯入／混合音軌」。
