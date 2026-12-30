# YuaCallRecorder P0 技術可行性研究：Android 14 / 15 / 16 音訊擷取與平台硬性限制報告

- **專案**：YuaCallRecorder（免 Root、免 ADB 的 LINE 通話錄音原生 Android App）
- **文件定位**：P0 核心平台專家技術可行性核實報告
- **查閱日期**：2026-12-30
- **合規紅線**：免 Root、免 ADB、免 Shizuku、不注入/Hook LINE、不呼叫隱藏 API（Non-SDK interfaces）、不繞過系統授權視窗、不濫用 `AccessibilityService` 作為錄音規避手段
- **狀態分類定義**：
  - `可行`：Android 公開 SDK 明文支援，在目標版本與合規前提下可穩定執行。
  - `待實機驗證`：公開文件未明確保證、高度取決於 LINE 實際音訊管線實作（如 `AudioAttributes.USAGE_*`、manifest 設定）或 OEM ROM 客製化行為，必須以診斷原型實機實測確認。
  - `不可行`：Android 官方文件與 AOSP 框架明文禁止、要求系統/簽章特權權限，或於無特權第三方 App 下必然被系統拒絕或強制靜音。
  - `待核實`：本次查閱尚未於官方文件取得完全確鑿定義之邊緣細節，已於內文顯式標註。

---

## 0. 執行摘要（Executive Summary）

在嚴格遵守「免 Root、免 ADB、免系統簽章、不濫用無障礙服務、目標版本符合 Google Play 最新 `targetSdk` 規範（API 36 / Android 16）」的前提下，**標準第三方 Android App 對 LINE VoIP 通話實現「穩定、通用、真正雙向數位錄音（Level 1）」面臨兩道由 Android OS 核心架構刻意設立的硬性隱私防線**：

1. **遠端下行音訊防線（`AudioPlaybackCaptureConfiguration` 阻斷 VoIP）**：官方規範明文規定 `AudioPlaybackCaptureConfiguration` **僅可擷取 `USAGE_MEDIA`、`USAGE_GAME`、`USAGE_UNKNOWN` 三種用途**，**明確禁止擷取 `USAGE_VOICE_COMMUNICATION`**，且目標 App 可透過 manifest `android:allowAudioPlaybackCapture="false"` 或 `ALLOW_CAPTURE_BY_SYSTEM` / `ALLOW_CAPTURE_BY_NONE` 完全封鎖第三方擷取。AOSP 原始碼（`AudioService.java` 與 `AudioPolicyMix.cpp`）進一步證實：顯式請求 `USAGE_VOICE_COMMUNICATION` 會因欠缺系統權限 `CAPTURE_VOICE_COMMUNICATION_OUTPUT` 而直接拋出 `UnsupportedOperationException`；改用 UID/排除規則繞道則會在 `AudioPolicyMix` 被靜默過濾為全零 PCM。**除非實機證實 LINE 通話未採 `USAGE_VOICE_COMMUNICATION` 且未封鎖 playback capture（可能性極低，列為最優先實機驗證點），否則無法數位擷取遠端下行語音。**
2. **本地上行麥克風防線（Android 10+ 音訊輸入併發政策阻斷一般 App 共用麥克風）**：官方「Sharing audio input」規範明文指出：**兩個一般 App 永遠無法同時取得麥克風音訊**；當 `AudioManager.getMode()` 為 `MODE_IN_COMMUNICATION`（VoIP 通話模式）或另一 App 正使用隱私敏感來源 `VOICE_COMMUNICATION` 時，通話端永遠保有麥克風，第三方錄音 App 使用 `MIC` / `VOICE_RECOGNITION` / `UNPROCESSED` 會被框架強制靜音（`AudioRecordingConfiguration.isClientSilenced() == true`，回傳全零 PCM）；若第三方 App 反向改用 `VOICE_COMMUNICATION` 搶奪，依「同為隱私敏感來源時後啟動者優先」規則，反而會把 LINE 自身的麥克風靜音、破壞通話本身。
3. **特權 `AudioSource` 全數封鎖**：`VOICE_CALL`、`VOICE_DOWNLINK`、`VOICE_UPLINK`、`REMOTE_SUBMIX` 全數需要系統特權權限 `CAPTURE_AUDIO_OUTPUT`（官方明文「不開放第三方 App 使用」）；且提示詞中提及之 `VOICE_RECALL` **於 Android 公開 SDK 中並不存在**（常見為 `VOICE_RECOGNITION` 或 `VOICE_CALL` 之誤植）。
4. **會話生命週期與使用者體驗硬約束（Android 14–16）**：Google Play 自 2026-08-31 起要求新上架與更新 App 必須 `targetSdk >= 36`（Android 16），無法藉由降版規避限制。Android 14+ 強制 `MediaProjection` 每次會話重新授權且禁止重用 token、強制註冊 `MediaProjection.Callback`、嚴格要求 `FOREGROUND_SERVICE_MEDIA_PROJECTION` 與 `FOREGROUND_SERVICE_MICROPHONE` 雙類型前置檢查；Android 15 QPR1+ 顯示大型可點擊停止之狀態列晶片並於鎖屏自動終止投影（純音訊無 `VirtualDisplay` 之鎖屏存活在 OEM 上仍列為 `待實機驗證`）；同時因 `RECORD_AUDIO` 屬 while-in-use 權限且 `BOOT_COMPLETED` / `SYSTEM_ALERT_WINDOW` 背景豁免大幅收緊，App 無法背景無感自動啟動錄音。
5. **P0 工程策略結論**：P0 階段不應先假設雙向數位錄音必然可行，而應建置一個**嚴格雙軌分離、零隱瞞、可量化判定五級結果的合法診斷原型**，以實機數據回答：「在目標 Android 14/15/16 機型與當前版本 LINE 上，遠端播放與本地麥克風究竟落入五級中的哪一級」，並以硬性訊號指標杜絕「擴音環境收音（Level 3）冒充雙向數位音訊（Level 1）」的假陽性誤判。

### 核心結論快速總覽表

| 研究主題 | 核心平台規則摘要 | 適用 Android / API | 查閱日期 | 狀態分類 |
| :--- | :--- | :--- | :--- | :--- |
| Google Play Target SDK 要求 | 2026-08-31 起新 App / 更新須 `targetSdk >= 36`（Android 16）；不可降版規避限制 | API 35–36（Android 15–16） | 2026-12-30 | `可行`（合規強制前提） |
| `MediaProjection` 每次重新授權與單次使用 | 禁止快取 `Intent` 重複呼叫 `getMediaProjection()`，禁止同實例重複 `createVirtualDisplay()` | API 34+（Android 14+） | 2026-12-30 | `可行`（須手動授權；無感重用為 `不可行`） |
| `MediaProjection` 鎖屏持續錄製 | Android 15 QPR1+ 螢幕鎖定自動停止畫面投影並觸發 `onStop()`；純音訊無 `VirtualDisplay` 之鎖屏存活依賴實機/OEM | API 35 QPR1+ / 36 | 2026-12-30 | `待實機驗證`（官方未保證純音訊豁免） |
| `AudioPlaybackCapture` 擷取 `USAGE_VOICE_COMMUNICATION` | 官方明文僅允許 `MEDIA` / `GAME` / `UNKNOWN`；顯式請求 `USAGE_VOICE_COMMUNICATION` 拋 `UnsupportedOperationException`，繞道則全零靜音 | API 29–36（Android 10–16） | 2026-12-30 | `不可行` |
| `AudioPlaybackCapture` 擷取 LINE 實機下行音訊 | 僅在 LINE 未用 `USAGE_VOICE_COMMUNICATION` 且未設 `allowAudioPlaybackCapture="false"` / `ALLOW_CAPTURE_BY_SYSTEM|NONE` 時可能成功 | API 29–36（Android 10–16） | 2026-12-30 | `待實機驗證`（理論上高度傾向不可行） |
| `VOICE_CALL` / `VOICE_DOWNLINK` / `VOICE_UPLINK` / `REMOTE_SUBMIX` | 全數需要系統保留權限 `CAPTURE_AUDIO_OUTPUT`，第三方 App 無法取得 | API 4–36 / API 19–36 | 2026-12-30 | `不可行` |
| 第三方 App 與 LINE VoIP 併發錄製本地麥克風 | 兩一般 App 不可同時收麥克風；`MODE_IN_COMMUNICATION` 下通話優先，一般 App 被靜音（`isClientSilenced()==true`），搶 `VOICE_COMMUNICATION` 會害 LINE 靜音 | API 29–36（Android 10–16） | 2026-12-30 | `不可行`（標準 AOSP 規則；各 OEM 實機差異 `待實機驗證`） |
| `foregroundServiceType="mediaProjection\|microphone"` 前景手動啟動 | 具前景 Activity 引導授權、依序啟動 FGS、顯示即時通知即可合法運作；無 6 小時硬性 FGS timeout | API 34–36（Android 14–16） | 2026-12-30 | `可行` |
| 背景靜默自動啟動 `microphone` / `mediaProjection` FGS | `RECORD_AUDIO` 為 while-in-use 權限，背景啟動拋 `SecurityException`；Android 15 亦禁止 `BOOT_COMPLETED` 啟動兩者且收緊 `SYSTEM_ALERT_WINDOW` | API 34–36（Android 14–16） | 2026-12-30 | `不可行` |

---

## 1. Google Play Target SDK 規範與合規基準

YuaCallRecorder 若以正常原生 Android App 形態開發與發布（包含 Play Store 上架或現代裝置相容性目標），必須先鎖定現行 Target SDK 規範，確認所有平台限制皆為「無法靠調低 `targetSdkVersion` 繞過」的剛性邊界。

| 項目 | 官方硬性規範 | 官方來源 URL | 適用版本 / API Level | 查閱日期 | 狀態分類 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| 新 App 與 App 更新 Target SDK | 自 **2026 年 8 月 31 日**起，手機與平板之新上架 App 與更新必須以 **Android 16（API level 36）或以上**為目標（Wear OS / Automotive OS 為 API 35+；TV / XR 為 API 34+；可於 Play Console 申請延展至 2026-11-01）。 | https://developer.android.com/google/play/requirements/target-sdk | Android 16 / API 36 | 2026-12-30 | `可行`（強制目標基準） |
| 既有未更新 App 可用性下限 | 既有 App 必須至少以 **Android 15（API level 35）或以上**為目標，才能持續對較新 Android 版本裝置的新使用者顯示與供下載。 | https://developer.android.com/google/play/requirements/target-sdk | Android 15 / API 35 | 2026-12-30 | `可行`（強制下限） |
| 行為變更套用邏輯 | Android 14/15/16 的核心變更分為「針對 `targetSdk >= 34/35/36` 生效」與「針對所有執行於該 OS 版本之 App 生效（不論 `targetSdk`）」兩類；以 API 36 為目標代表 **Android 14、15、16 全部行為變更皆會完整生效**。 | https://developer.android.com/about/versions/16/behavior-changes-16 <br> https://developer.android.com/about/versions/16/behavior-changes-all | Android 14–16 / API 34–36 | 2026-12-30 | `可行`（架構設計基準） |

> **架構意涵**：P0 診斷原型應直接設定 `compileSdk = 36`、`targetSdk = 36`（並向下測試 Android 14 / 15 / 16 實機），避免在開發期出現「低 targetSdk 勉強可跑、升級後全面崩潰」的假可行結論。

---

## 2. Android 14 / 15 / 16 核心平台 API 硬性規定與限制核實

### 2.1 `MediaProjection` 與 `MediaProjectionManager`

`AudioPlaybackCaptureConfiguration` 的合法憑證來源即是 `MediaProjection`，因此 `MediaProjection` 的授權、生命週期與鎖屏限制直接決定 YuaCallRecorder 遠端擷取管線的可用上限。

#### 關鍵硬性規定明細

1. **Android 14+ 每次會話強制重新授權與禁止重用 Token**
   - 官方定義「單一會話（single capture session）」為對 `MediaProjection.createVirtualDisplay()` 的單次呼叫，且每個 `MediaProjection` 實例僅能使用一次。
   - 對 `targetSdk >= 34`（Android 14+）的 App，以下行為皆會拋出 **`SecurityException`**：
     - 快取 `MediaProjectionManager.createScreenCaptureIntent()` 回傳之 `Intent`，重複傳入 `getMediaProjection()` 超過一次。
     - 對同一個 `MediaProjection` 實例呼叫 `createVirtualDisplay()` 超過一次（即使前次尚未呼叫 `stop()`）。
     - 在已呼叫 `stop()` 或已收到 `MediaProjection.Callback.onStop()` 後，再次呼叫 `createVirtualDisplay()`。
   - 若僅是畫面方向或尺寸變更，不可重開 `VirtualDisplay`，必須改用 `VirtualDisplay.resize()` 與 `VirtualDisplay.setSurface()`。
2. **Android 14+ 強制與 Foreground Service 綁定之嚴格呼叫順序**
   - 對 `targetSdk >= 34` 的 App，啟動順序不可顛倒：
     1. 呼叫 `createScreenCaptureIntent()` 啟動系統授權對話框，等待使用者同意取得 `Activity.RESULT_OK` 與 `resultData`。
     2. **先**呼叫 `startForegroundService()` 並在 Service 內以 `ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` 完成 `startForeground()`。
     3. **後**呼叫 `MediaProjectionManager.getMediaProjection(resultCode, resultData)`。
   - 若在取得使用者授權前就啟動 `mediaProjection` FGS，或在啟動該類型 FGS 前就呼叫 `getMediaProjection()`，系統會直接拋出 **`SecurityException`**。此外，AOSP `MediaProjectionManagerService.handleForegroundServicesChanged()` 監控該 UID 之 FGS 狀態：一旦該 UID 不再有任何運行中的 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` 服務，系統會主動終止活躍的 `MediaProjection` 並觸發 `onStop()`。
3. **`MediaProjection.Callback` 註冊義務與資源清理**
   - 自 Android 14（`targetSdk >= 34`）起，若未先呼叫 `mediaProjection.registerCallback(callback, handler)` 即呼叫 `createVirtualDisplay()`，系統直接拋出 **`IllegalStateException`**。
   - 官方 `av-capture` 指南亦強調：即使僅用於音訊擷取，當系統或使用者撤銷 token 時，音訊串流會立即停止輸送資料，若未監聽 `Callback.onStop()` 並停機，App 會持續錄入無聲資料（全零 PCM）。
   - Android 14 新增 `onCapturedContentResize(int width, int height)` 與 `onCapturedContentVisibilityChanged(boolean isVisible)` 回呼，主要服務於單一 App 畫面共享之視訊尺寸與可見性同步。
   - *實作邊界標註*：僅呼叫 `AudioPlaybackCaptureConfiguration.Builder(mediaProjection)` 而不呼叫 `createVirtualDisplay()` 時，是否仍會觸發「未註冊 callback 拋 `IllegalStateException`」於公開文件未單獨明文區分（屬 `待實機驗證`），但工程上**必須一律於取得 `MediaProjection` 後立刻註冊 `Callback` 並實作 `onStop()`**。
4. **單一 App 畫面共享（App Screen Sharing）vs 全螢幕擷取**
   - Android 14 起，`createScreenCaptureIntent()` 預設行為等同於 `createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice())`，授權畫面會提供使用者選擇「單一 App（Single app）」或「整個螢幕（Entire screen）」。
   - 若選擇單一 App：系統會自動切換/帶起目標 App 至前景，且排除狀態列、導覽列、通知等系統 UI。
   - App 可傳入 `MediaProjectionConfig.createConfigForDefaultDisplay()`（API 34）強制限制僅呈現全螢幕選項；**但官方文件明文警告（Warning）**：若 App 濫用 opt-out，裝置製造商（OEM）有權覆寫該 opt-out 設定。
   - *與音訊擷取之交互核實*：經查 AOSP `AudioService.canProjectAudio()` 與 `MediaProjectionManagerService.canProjectAudio()`，`TYPE_SCREEN_CAPTURE` 之 `canProjectAudio()` 回傳 `true`，且 AOSP 並未在 `canProjectAudio()` 中依單一 App 視窗自動注入 UID 過濾條件。然而部分 Android 14/15/16 OEM 實作於使用者選擇「單一 App」時是否限制音訊擷取範圍或隨目標 App 退至背景而中斷音訊，官方文件無明確保證，列為 **`待實機驗證`**。（另查 `MediaProjectionConfig` 公開參考文件，`PROJECTION_SOURCE_APP` / `PROJECTION_SOURCE_DISPLAY` 常數標示為 API level 37、`isAudioRequested()` 等仍屬新一代 API，於當前 API 34–36 穩定目標不可依賴。）
5. **Android 15 QPR1 / Android 16 狀態列晶片、防詐/隱私保護與鎖屏自動停止**
   - 自 **Android 15 QPR1** 起（對所有 App 生效，沿用至 Android 16）：
     - 系統於狀態列顯示**大型顯著 MediaProjection 提示晶片（status bar chip）**，使用者可隨時點擊立即終止共享/錄製。
     - **螢幕鎖定（keyguard locked）時，系統自動停止進行中的 screen projection** 並派發 `MediaProjection.Callback.onStop()`。
     - Android 15 亦加入螢幕共享保護（Screenshare Protection），於共享期間自動遮蔽通知與密碼/OTP 敏感畫面（系統內建錄影程式可豁免，但第三方 App 不豁免）。
   - *AOSP 進階核實（`MediaProjectionStopController.java`）*：在 AOSP `main` 分支中，鎖屏事件（`STOP_REASON_KEYGUARD`）會阻止於已鎖屏狀態啟動新的 projection；但對於已運行中且**未建立 `VirtualDisplay`**（`getVirtualDisplayId() == Display.INVALID_DISPLAY`）的 session，AOSP `isExempt()` 存在豁免判斷，此外亦存在受 feature flag `stopMediaProjectionOnCallEnd()` 控制的 `STOP_REASON_CALL_END`（於 Telecom 通話結束時自動停止通話期間建立之 projection）。**重要提醒**：上述純音訊無 `VirtualDisplay` 之豁免屬於 AOSP 內部實作，**非官方公開 API 承諾**，且通話時距離感測器息屏（未上鎖）與按電源鍵/逾時上鎖（Keyguard locked）行為不同、各 OEM 亦可能自訂更嚴格策略，故必須列為 **`待實機驗證`**，並於架構上假設鎖屏隨時可能觸發 `onStop()`。

#### 2.1 核實結論表

| 規則 / API 項目 | 硬性規定摘要 | 官方來源 URL | 適用 Android / API | 查閱日期 | 狀態分類 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| 每次會話重新授權 / 禁止重用 Token | 重複使用 `Intent` 或重複呼叫 `createVirtualDisplay()` 拋 `SecurityException` | https://developer.android.com/about/versions/14/behavior-changes-14 <br> https://developer.android.com/reference/android/media/projection/MediaProjection | Android 14+ / API 34+（`targetSdk >= 34`） | 2026-12-30 | `不可行`（重用 token）；`可行`（每次重授權） |
| 啟動 FGS 與 `getMediaProjection()` 順序 | 須先獲授權 → 先啟動 `mediaProjection` FGS → 再呼叫 `getMediaProjection()`，否則拋 `SecurityException` | https://developer.android.com/reference/android/media/projection/MediaProjectionManager <br> https://developer.android.com/develop/background-work/services/fgs/service-types | Android 14+ / API 34+ | 2026-12-30 | `可行`（嚴格依序呼叫） |
| `MediaProjection.Callback` 強制註冊 | 未註冊即呼叫 `createVirtualDisplay()` 拋 `IllegalStateException`；須於 `onStop()` 釋放資源 | https://developer.android.com/media/grow/media-projection <br> https://developer.android.com/reference/android/media/projection/MediaProjection.Callback | Android 14+ / API 34+ | 2026-12-30 | `可行`（強制實作） |
| 單一 App vs 全螢幕擷取 (`MediaProjectionConfig`) | 預設給使用者二選一；`createConfigForDefaultDisplay()` 可要求全螢幕，但 OEM 可覆寫 opt-out；單一 App 模式對純音訊擷取之 OEM 差異未明文保證 | https://developer.android.com/media/grow/media-projection <br> https://developer.android.com/reference/android/media/projection/MediaProjectionConfig | Android 14–16 / API 34–36 | 2026-12-30 | `待實機驗證`（單一 App 與 `AudioPlaybackCapture` 互動） |
| 狀態列晶片與鎖屏自動停止 | Android 15 QPR1+ 強制顯示狀態列晶片且鎖屏自動停用 screen projection；AOSP 內部對無 `VirtualDisplay` 實作豁免但非公開 API 保證 | https://developer.android.com/about/versions/15/behavior-changes-all <br> https://developer.android.com/media/grow/media-projection <br> https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/media/projection/MediaProjectionStopController.java | Android 15 QPR1+ / API 35–36（所有 App） | 2026-12-30 | `待實機驗證`（純音訊鎖屏存活）；`不可行`（隱藏狀態列晶片） |

---

### 2.2 `AudioPlaybackCaptureConfiguration`

`AudioPlaybackCapture` API 自 Android 10（API 29）引入，是第三方 App 在免 Root 條件下唯一合法擷取其他 App 播放音訊的公開機制，但其安全模型**刻意將語音通話排除在外**。

#### 關鍵硬性規定明細

1. **必要前提條件**
   - 擷取端 App 必須持有 `RECORD_AUDIO` 執行期權限。
   - 擷取端 App 必須經由 `MediaProjectionManager.createScreenCaptureIntent()` 獲得使用者同意之有效 `MediaProjection` token。
   - 擷取端 App 與播放端 App 必須位於**同一個 User Profile**（個人設定檔、Work Profile、Android 15 Private Space 彼此隔離，無法跨設定檔擷取）。
   - 於 `AudioRecord.Builder` 中呼叫 `setAudioPlaybackCaptureConfig()` 時，**不可**同時呼叫 `setAudioSource()`（拋 `IllegalStateException`）；於 `AudioPlaybackCaptureConfiguration.Builder` 中，**不可**同時混用 `addMatchingUsage()` 與 `excludeUsage()`，亦不可同時混用 `addMatchingUid()` 與 `excludeUid()`（拋 `IllegalStateException`）。
2. **嚴格的 `AudioAttributes.USAGE_*` 白名單（VoIP 致命阻斷點）**
   - 官方 `AudioPlaybackCaptureConfiguration` 類別規格明文要求，被擷取之播放器（`AudioTrack`、`MediaPlayer`、AAudio 等）的 `AudioAttributes` usage **必須**是以下三者之一：
     - `AudioAttributes.USAGE_UNKNOWN`
     - `AudioAttributes.USAGE_GAME`
     - `AudioAttributes.USAGE_MEDIA`
   - **「All other usages CAN NOT be captured.」**——包含但不限於：
     - `USAGE_VOICE_COMMUNICATION`（電話或 VoIP 語音通話，如 WebRTC / LINE 標準語音路徑）
     - `USAGE_VOICE_COMMUNICATION_SIGNALLING`（通話中提示音/DTMF）
     - `USAGE_ALARM`、`USAGE_NOTIFICATION*`、`USAGE_ASSISTANT`、`USAGE_ASSISTANCE_*`
   - **AOSP 雙重阻斷機制驗證（官方規格 + AOSP `AudioService.java` & `AudioPolicyMix.cpp`）**：
     - 雖然 `Builder.addMatchingUsage(@AttributeUsage int usage)` 的編譯期註解列舉了全部 usage 常數（因此傳入 `USAGE_VOICE_COMMUNICATION` 可通過編譯），但在執行期：
       1. **情境 A（顯式 `addMatchingUsage(USAGE_VOICE_COMMUNICATION)`）**：`AudioRecord.Builder.buildAudioPlaybackCaptureRecord()` 會建立 `ROUTE_FLAG_LOOP_BACK | ROUTE_FLAG_RENDER` 的 `AudioMix` 並向 `AudioService` 註冊 `AudioPolicy`。`AudioService` 偵測到 `mix.containsMatchAttributeRuleForUsage(USAGE_VOICE_COMMUNICATION)` 後，強制要求系統權限 `Manifest.permission.CAPTURE_VOICE_COMMUNICATION_OUTPUT`；第三方 App 欠缺此權限導致註冊失敗，`AudioRecord.Builder.build()` 直接拋出 **`UnsupportedOperationException("Error: could not register audio policy")`**。
       2. **情境 B（使用 `addMatchingUid(lineUid)` 或 `excludeUsage(...)` 或僅列 `MEDIA/GAME/UNKNOWN`）**：`AudioRecord` 可順利建立並進入 `RECORDSTATE_RECORDING`，但因 `mix->mVoiceCommunicationCaptureAllowed` 為 `false`，底層 `AudioPolicyMix.cpp` 在比對串流時遇到 `AUDIO_USAGE_VOICE_COMMUNICATION` 直接 `return false`，該通話串流不會混入 loopback mix，App 僅讀到**全零靜音 PCM**。
3. **三層 Capture Policy 取「最嚴格交集（Most Restrictive）」規則**
   - 目標 App 可於三個層級控制其播放音訊是否允許被擷取，系統一律套用三者中**最嚴格**者：
     1. **Manifest 層**：`<application android:allowAudioPlaybackCapture="true|false">`
        - 目標 App `targetSdkVersion >= 29`（Android 10+）：未設定時預設為 `true`（允許）。
        - 目標 App `targetSdkVersion <= 28`（Android 9 以下）：未設定時預設為 `false`（禁止第三方擷取）。
     2. **App 執行期層**：`AudioManager.setAllowedCapturePolicy(policy)`（僅影響呼叫之後新建的 player，不影響已開啟的 `AudioTrack`/`MediaPlayer`）。
     3. **單一 Player 層**：`AudioAttributes.Builder.setAllowedCapturePolicy(policy)`（或原生 AAudio `AAudioStreamBuilder_setAllowedCapturePolicy()`）。
   - 三種政策常數與有效結果矩陣（對應底層 `AudioPolicyMix.cpp` 旗標）：

| Manifest `allowAudioPlaybackCapture` | Runtime / Player Policy | 底層旗標效應 | 第三方 App（含 `MediaProjection`） | 系統特權組件（具 `CAPTURE_MEDIA_OUTPUT` / `CAPTURE_AUDIO_OUTPUT`） |
| :--- | :--- | :--- | :--- | :--- |
| `true`（或 targetSdk >= 29 預設） | `ALLOW_CAPTURE_BY_ALL` | 無阻擋旗標 | **可擷取**（限 `MEDIA` / `GAME` / `UNKNOWN` 且同 Profile） | 可擷取 |
| `true` | `ALLOW_CAPTURE_BY_SYSTEM` | `AUDIO_FLAG_NO_MEDIA_PROJECTION` | **禁止**（回傳全零靜音） | 可擷取 |
| `false`（或 targetSdk <= 28 預設） | `ALLOW_CAPTURE_BY_ALL` 或 `ALLOW_CAPTURE_BY_SYSTEM` | `AUDIO_FLAG_NO_MEDIA_PROJECTION` | **禁止**（回傳全零靜音） | 可擷取 |
| 任意值 | `ALLOW_CAPTURE_BY_NONE` | `AUDIO_FLAG_NO_SYSTEM_CAPTURE` | **禁止**（回傳全零靜音） | **禁止** |

#### 2.2 核實結論表

| 規則 / API 項目 | 硬性規定摘要 | 官方來源 URL | 適用 Android / API | 查閱日期 | 狀態分類 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| 擷取 `USAGE_MEDIA` / `USAGE_GAME` / `USAGE_UNKNOWN` | 同 User Profile 且有效政策為 `ALLOW_CAPTURE_BY_ALL` 時可無額外延遲複製播放混音 | https://developer.android.com/media/platform/av-capture <br> https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration | Android 10–16 / API 29–36 | 2026-12-30 | `可行` |
| 擷取 `USAGE_VOICE_COMMUNICATION` | 官方明文禁止；顯式指定時 `AudioService` 因缺 `CAPTURE_VOICE_COMMUNICATION_OUTPUT` 拋 `UnsupportedOperationException`，未顯式指定時由 `AudioPolicyMix` 過濾為全零靜音 | https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration <br> https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/audio/AudioService.java <br> https://android.googlesource.com/platform/frameworks/av/+/refs/heads/main/services/audiopolicy/common/managerdefinitions/src/AudioPolicyMix.cpp | Android 10–16 / API 29–36 | 2026-12-30 | `不可行` |
| 擷取 `ALLOW_CAPTURE_BY_SYSTEM` / `ALLOW_CAPTURE_BY_NONE` / manifest `false` 之音訊 | 三層取最嚴格交集；對第三方 App 一律封鎖為靜音 | https://developer.android.com/media/platform/av-capture <br> https://developer.android.com/reference/android/media/AudioAttributes | Android 10–16 / API 29–36 | 2026-12-30 | `不可行` |
| 實機擷取 LINE 通話遠端語音 | 取決於 LINE 實際採用的 `AudioAttributes.USAGE_*`（幾乎必然為 `USAGE_VOICE_COMMUNICATION`，但需實機量測排除特例）與 manifest/runtime capture policy | https://developer.android.com/media/platform/av-capture | Android 14–16 / API 34–36 | 2026-12-30 | `待實機驗證`（高度預期 `不可行`） |

---

### 2.3 `AudioRecord` / `MediaRecorder`、`AudioSource` 與麥克風併發擷取規則

#### 2.3.1 `MediaRecorder.AudioSource` 全部公開常數與系統權限邊界核實

經直接核實官方 `MediaRecorder.AudioSource` 參考文件（`https://developer.android.com/reference/android/media/MediaRecorder.AudioSource`），Android 公開 SDK 共定義 **11 個**常數。其中須特別勘誤：**`VOICE_RECALL` 並不存在於 Android 公開 SDK**（實務上常與 `VOICE_RECOGNITION` 或 `VOICE_CALL` 混淆）。

| `AudioSource` 常數 | 整數值 | 引入 API | 來源說明（依官方文件） | 所需權限 | 需 `CAPTURE_AUDIO_OUTPUT`？ | 預設隱私敏感？ | 第三方免 Root 狀態分類 |
| :--- | :---: | :---: | :--- | :--- | :---: | :---: | :--- |
| `DEFAULT` | 0 | API 1 | 預設音訊輸入來源（多數等同 `MIC`） | `RECORD_AUDIO` | **否** | 否 | `可行`（單獨使用）；與 LINE 併發 `不可行` |
| `MIC` | 1 | API 1 | 麥克風音訊來源 | `RECORD_AUDIO` | **否** | 否 | `可行`（單獨使用）；與 LINE 併發 `不可行` |
| `VOICE_UPLINK` | 2 | API 4 | 語音通話上行（Tx）音訊來源 | `RECORD_AUDIO` + **`CAPTURE_AUDIO_OUTPUT`** | **是（系統保留）** | N/A | `不可行` |
| `VOICE_DOWNLINK` | 3 | API 4 | 語音通話下行（Rx）音訊來源 | `RECORD_AUDIO` + **`CAPTURE_AUDIO_OUTPUT`** | **是（系統保留）** | N/A | `不可行` |
| `VOICE_CALL` | 4 | API 4 | 語音通話上行 + 下行（Tx + Rx）音訊來源 | `RECORD_AUDIO` + **`CAPTURE_AUDIO_OUTPUT`** | **是（系統保留）** | N/A | `不可行` |
| `CAMCORDER` | 5 | API 7 | 針對錄影調校、與相機同向之麥克風來源 | `RECORD_AUDIO` | **否** | **是** | `可行`（單獨）；併發時具搶佔通話風險 |
| `VOICE_RECOGNITION` | 6 | API 7 | 針對語音辨識調校之麥克風來源 | `RECORD_AUDIO` | **否** | 否 | `可行`（單獨）；與 LINE 併發 `不可行` |
| `VOICE_COMMUNICATION` | 7 | API 11 | 針對 VoIP 通話調校之麥克風（通常含 AEC/AGC） | `RECORD_AUDIO` | **否** | **是** | `可行`（單獨）；與 LINE 併發將搶走/破壞 LINE 麥克風（`待實機驗證` 破壞行為） |
| `REMOTE_SUBMIX` | 8 | API 19 | 供遠端接收器（如 Wi-Fi Display）使用之輸出混音（會將音訊從本機喇叭/耳機改道至 submix，排除鈴聲/鬧鐘/通知） | `RECORD_AUDIO` + **`CAPTURE_AUDIO_OUTPUT`** | **是（系統保留）** | N/A | `不可行` |
| `UNPROCESSED` | 9 | API 24 | 盡可能未經前處理的原始麥克風音訊（硬體不支援時退回 `DEFAULT`） | `RECORD_AUDIO` | **否** | 否 | `可行`（單獨）；與 LINE 併發 `不可行` |
| `VOICE_PERFORMANCE` | 10 | API 29 | 供即時處理與播放（如卡拉 OK）之低延遲麥克風來源，降低與播放路徑耦合 | `RECORD_AUDIO` | **否** | 否 | `可行`（單獨）；與 LINE 併發 `不可行` |
| *`VOICE_RECALL`*（勘誤） | — | — | **Android 公開 SDK 不存在此常數**（研判為 `VOICE_RECOGNITION` 或 `VOICE_CALL` 之誤植） | — | — | — | `不可行`（無此 API） |

**關於系統權限 `CAPTURE_AUDIO_OUTPUT` 及相關特權權限核實**：
- `Manifest.permission.CAPTURE_AUDIO_OUTPUT`（API 19）：官方明確標註 **`Not for use by third-party applications.`**，保護層級為系統/簽章特權，Google Play 與一般使用者安裝之第三方 App 無法取得。
- 相關系統特權權限（均不可供一般第三方 App 使用）：`CAPTURE_MEDIA_OUTPUT`、`CAPTURE_VOICE_COMMUNICATION_OUTPUT`、`MODIFY_AUDIO_ROUTING`、`CALL_AUDIO_INTERCEPTION`。若第三方 App 仍嘗試以 `VOICE_CALL` / `VOICE_DOWNLINK` / `VOICE_UPLINK` / `REMOTE_SUBMIX` 呼叫 `AudioRecord.Builder.build()`，依官方 `AudioRecord.Builder.build()` 文件將因欠缺權限而拋出 **`UnsupportedOperationException`**（或 `MediaRecorder.start()` 拋出例外）。

#### 2.3.2 Android 10+ 音訊輸入共享（Sharing Audio Input）與通話併發靜音規則

即使 YuaCallRecorder 放棄遠端數位音訊、僅嘗試同步錄製**本地麥克風**（例如 `MIC` / `VOICE_RECOGNITION` / `UNPROCESSED`），Android 10（API 29）起實施並延續至 Android 16 的 `AudioPolicyManager` 併發擷取政策仍是極關鍵的阻礙：

1. **核心原則（不報錯，但靜默塞零）**：
   - 自 Android 10 起，系統允許兩個 App 同時建立並呼叫 `AudioRecord.startRecording()` 而**不拒絕啟動**（與 Android 9 以前的「先佔先贏直接報錯」不同）；取而代之的是由系統動態決定誰能收到真實麥克風訊號，**落敗者持續運作但收到全零靜音（silence）**，並透過 `AudioRecordingConfiguration.isClientSilenced()` 回報 `true`。
   - 官方規則白紙黑字寫明：**「Two ordinary apps can never capture audio at the same time.」**（兩個使用者安裝的一般 App 永遠無法同時取得麥克風音訊。）
2. **「兩個一般 App（Two ordinary apps）」優先權矩陣**：
   - 兩者皆非隱私敏感來源（`MIC` / `VOICE_RECOGNITION` / `UNPROCESSED` / `VOICE_PERFORMANCE`）：具有前景可見 UI 者勝；若皆無 UI，**較晚啟動者勝**。
   - **僅一方為隱私敏感來源**（`VOICE_COMMUNICATION` 或 `CAMCORDER`，或透過 API 30 `AudioRecord.Builder.setPrivacySensitive(true)` 顯式標記）：**隱私敏感方永遠獲勝**，另一方就算處於前景頂層 UI 或較晚啟動錄音，仍收到全零靜音。
   - **兩方皆為隱私敏感來源**（例如 LINE 與 YuaCallRecorder 同時開 `VOICE_COMMUNICATION`）：**較晚啟動者取得音訊，較早啟動者被靜音**！這意味著若 YuaCallRecorder 在 LINE 通話中以 `VOICE_COMMUNICATION` 開錄，可能會直接搶走麥克風並讓 LINE 通話變成「對方完全聽不到使用者講話」，屬於不可接受的破壞性副作用。
3. **「語音通話 + 一般 App（Voice call + ordinary app）」規則**：
   - 官方定義：**只要 `AudioManager.getMode()` 回傳 `MODE_IN_CALL` 或 `MODE_IN_COMMUNICATION`，即視為活躍語音通話**（VoIP 通話如 LINE 正常會將音訊模式設為 `MODE_IN_COMMUNICATION`）。
   - 在活躍語音通話期間：
     - **通話端永遠保有麥克風音訊**。
     - 除通話端外，僅**無障礙服務（`AccessibilityService`）**或持有 `CAPTURE_AUDIO_OUTPUT` 之預裝特權 App 可在系統規則下併發取得音訊。
     - 另自 Android 11（API 30）起，App 可透過 `AudioRecord.Builder.setPrivacySensitive(true)` / `MediaRecorder.setPrivacySensitive(true)` / `AAudioStreamBuilder_setPrivacySensitive(true)` 覆寫預設行為，連預裝的 Google Assistant 都無法併發擷取。
   - **合規紅線**：雖然文件提及 `AccessibilityService` 的併發規則，但 Google Play 政策明文禁止將無障礙服務用於遠端/通話錄音，且本專案合規前提已排除無障礙濫用；故標準第三方 App 在 AOSP 規則下與 `MODE_IN_COMMUNICATION` 併發錄製麥克風屬 **`不可行`**（惟部分 OEM ROM 之 `AudioPolicyManager` 客製化可能偶有偏離 AOSP 行為，仍需於診斷原型中實測記錄 `isClientSilenced()` 與 LINE 是否受影響）。
4. **前處理效應覆寫規則**：
   - 當多個擷取會話並存時，系統僅啟用最高優先權活躍 App 請求的前處理效應（如 AEC、NS、AGC），其餘 client 的前處理設定會被忽略；可透過 `AudioRecordingConfiguration.getEffects()` vs `getClientEffects()` 觀察。

#### 2.3 核實結論表

| 規則 / API 項目 | 硬性規定摘要 | 官方來源 URL | 適用 Android / API | 查閱日期 | 狀態分類 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `VOICE_CALL` / `VOICE_DOWNLINK` / `VOICE_UPLINK` / `REMOTE_SUBMIX` | 均強制要求系統權限 `CAPTURE_AUDIO_OUTPUT`，第三方 App 無法使用 | https://developer.android.com/reference/android/media/MediaRecorder.AudioSource <br> https://developer.android.com/reference/android/Manifest.permission | Android 1.6–16 / API 4–36（`REMOTE_SUBMIX` API 19+） | 2026-12-30 | `不可行` |
| `VOICE_RECALL` 常數核實 | 公開 SDK `MediaRecorder.AudioSource` 不存在此常數 | https://developer.android.com/reference/android/media/MediaRecorder.AudioSource | Android 全版本 | 2026-12-30 | `不可行`（不存在） |
| 兩個一般 App 同時取得麥克風 | AOSP 明文禁止兩一般 App 同時取得麥克風；低優先權者被靜默填零（`isClientSilenced()==true`） | https://developer.android.com/media/platform/sharing-audio-input <br> https://source.android.com/docs/core/audio/implement-policy | Android 10–16 / API 29–36 | 2026-12-30 | `不可行`（OEM 偏離行為 `待實機驗證`） |
| `MODE_IN_COMMUNICATION` 期間併發錄麥克風 | 通話方優先保有麥克風；一般非無障礙 App 無法併發收音，若強開 `VOICE_COMMUNICATION` 恐反向靜音 LINE | https://developer.android.com/media/platform/sharing-audio-input <br> https://developer.android.com/reference/android/media/AudioRecord.Builder | Android 10–16 / API 29–36（`setPrivacySensitive` API 30+） | 2026-12-30 | `不可行`（各 OEM 實機表現 `待實機驗證`） |

---

### 2.4 Foreground Service（FGS）限制（Android 14 / 15 / 16）

YuaCallRecorder 診斷原型同時涉及 `AudioPlaybackCapture`（需 `mediaProjection`）與本地麥克風（需 `microphone`），在 `targetSdk = 36` 下必須全面滿足 Android 12–16 的 FGS 嚴格規範。

#### 關鍵硬性規定明細

1. **Manifest 與執行期類型宣告（Android 14+ 強制）**
   - `targetSdk >= 34` 必須在 `<service>` 明確宣告 `android:foregroundServiceType="mediaProjection|microphone"`，並宣告對應權限：
     - `android.permission.FOREGROUND_SERVICE`（API 28）
     - `android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION`（API 34，保護層級 `normal|instant`）
     - `android.permission.FOREGROUND_SERVICE_MICROPHONE`（API 34，保護層級 `normal|instant`）
     - `android.permission.RECORD_AUDIO`（`dangerous` 執行期權限）
     - `android.permission.POST_NOTIFICATIONS`（API 33+，用於顯示 FGS 狀態通知）
   - 呼叫 `ServiceCompat.startForeground(service, id, notification, foregroundServiceType)` 時：
     - 傳入的型別必須是 manifest 所宣告型別的子集（傳入未宣告型別拋 `IllegalArgumentException`；未宣告任何型別拋 `MissingForegroundServiceTypeException`；缺對應權限拋 `SecurityException`）。
     - 建議**按需傳入子集**：僅進行麥克風測試時傳 `FOREGROUND_SERVICE_TYPE_MICROPHONE`；僅進行 MediaProjection 測試時傳 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`；雙軌並行時再以 bitwise OR 傳入 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION | FOREGROUND_SERVICE_TYPE_MICROPHONE`（兩項執行期前置條件皆須已滿足）。
2. **背景啟動限制與 While-in-Use 權限禁令（Android 12 / 14 / 15）**
   - **Android 12+（`targetSdk >= 31`）**：App 在背景不可啟動 FGS，否則拋出 `ForegroundServiceStartNotAllowedException`（僅特定豁免如使用者點擊通知/Widget/氣泡、前景 Activity 轉換等例外）。
   - **Android 14+（`targetSdk >= 34`）While-in-Use 硬性檢查**：`RECORD_AUDIO` 屬 while-in-use 權限，僅在 App 處於前景時有效。若 App 在背景嘗試啟動 `microphone` FGS，即使一般背景啟動條件獲豁免（例如電池最佳化關閉或背景事件），系統仍視為當下無權限而**立即拋出 `SecurityException`**（且呼叫 `PermissionChecker.checkSelfPermission()` 在背景仍回傳 `PERMISSION_GRANTED`，無法靠它預先判斷是否會崩潰！）。僅於少數 while-in-use 豁免情境（如使用者主動點擊本 App 通知、Widget 或系統組件/可見他方 App 派發之 PendingIntent）下允許。
   - **Android 15（`targetSdk >= 35`）新增背景封鎖**：
     - 禁止於 `BOOT_COMPLETED` 廣播接收器啟動 `mediaProjection`、`microphone`、`camera`、`mediaPlayback`、`phoneCall`、`dataSync` 類型 FGS（否則拋 `ForegroundServiceStartNotAllowedException`；其中 `microphone` 自 Android 14 起即已禁止）。
     - 收緊 `SYSTEM_ALERT_WINDOW` 背景啟動 FGS 豁免：除持有該權限外，App **當下必須已顯示可見的 `TYPE_APPLICATION_OVERLAY` 視窗**，否則拋 `ForegroundServiceStartNotAllowedException`。
   - **Android 15（`targetSdk >= 35`）Audio Focus 限制**：非頂層 App 且未運行 FGS 時請求 Audio Focus 會直接回傳 `AUDIOFOCUS_REQUEST_FAILED`。（註：通話錄音診斷原型**絕不應請求 Audio Focus**，否則會中斷或靜音 LINE 通話。）
3. **Android 15 / 16 超時（Timeout）與 Job 配額規則**
   - **FGS 6 小時超時適用範圍（重要釐清）**：Android 15（API 35）針對 `targetSdk >= 35` 新增的「24 小時內累計最多 6 小時」硬性超時機制與 `Service.onTimeout(int startId, int fgsType)`（超時後僅數秒緩衝呼叫 `stopSelf()`，否則觸發 `Fatal Exception: android.app.RemoteServiceException` 崩潰），官方文件明確指出**目前僅套用於 `dataSync` 與 `mediaProcessing` 兩種類型**（另 `shortService` 維持約 3 分鐘上限並自 API 34 起具 `onTimeout(int)`）。
   - **`mediaProjection` 與 `microphone` 兩種類型截至 Android 16 並無 6 小時硬性 FGS timeout**。但工程上仍建議覆寫 `Service.onTimeout(int, int)` 作為防禦性安全停機點；且若後續產品加入背景轉碼或雲端上傳，切勿使用 `dataSync` / `mediaProcessing` 長駐，應改採 `WorkManager` 或 user-initiated data transfer jobs。
   - **Android 16（API 36，對所有運行於 Android 16 之 App 生效）**：與 FGS 同時執行的 `JobScheduler` / `WorkManager` / `DownloadManager` 背景工作**不再豁免 job runtime quota**，一律受 App Standby Bucket 執行配額限制；同時 `JobInfo.Builder.setImportantWhileForeground()` 正式完全失效。
4. **通知可見性、可滑除行為與系統隱私指示（Android 12–16）**
   - **優先級與即時顯示**：FGS 通知優先級須為 `PRIORITY_LOW` 以上（否則系統在通知抽屜額外加入警示訊息）；自 Android 12 起系統預設可能延遲約 10 秒顯示 FGS 通知，錄音服務應呼叫 `NotificationCompat.Builder.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)` 確保使用者即刻知情並可操作停止按鈕。
   - **`POST_NOTIFICATIONS`（Android 13+）**：官方註明即使使用者未授予 `POST_NOTIFICATIONS`，App 仍可啟動 FGS（不會因此崩潰），但該 FGS 通知不會顯示於通知抽屜。作為透明合規錄音原型，應主動向使用者請求通知權限以展示錄音狀態與一鍵停止操作。
   - **Android 14（全部 App）可滑除持續通知**：自 Android 14 起，即便設定 `setOngoing(true)`（`FLAG_ONGOING_EVENT`），使用者於**解鎖狀態下仍可手動滑除 FGS 通知**（僅 `CallStyle`、Media 播放控制、DPC 等少數特例不可滑除；鎖屏與「全部清除」時則不會被滑除）。注意滑除通知不代表停止 FGS，但應提供 App 內與通知內明確停止機制。
   - **強制隱私指示器**：使用麥克風時系統狀態列強制顯示綠色麥克風隱私點；使用 `MediaProjection` 時於 Android 15 QPR1+ 強制顯示大型狀態列晶片，App 無法且不可嘗試隱藏。
   - **Google Play 審查提醒**：於 Google Play 上架含 `mediaProjection` 或 `microphone` FGS 之 App 時，須於 Play Console 提交功能說明與操作錄影審查，證明其屬核心可見功能。

#### 2.4 核實結論表

| 規則 / API 項目 | 硬性規定摘要 | 官方來源 URL | 適用 Android / API | 查閱日期 | 狀態分類 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `foregroundServiceType="mediaProjection\|microphone"` 與對應權限 | 強制宣告類型與 `FOREGROUND_SERVICE_MEDIA_PROJECTION`、`FOREGROUND_SERVICE_MICROPHONE`；按實際階段傳入對應型別並先滿足前置授權 | https://developer.android.com/develop/background-work/services/fgs/service-types <br> https://developer.android.com/develop/background-work/services/fgs/launch | Android 14–16 / API 34–36 | 2026-12-30 | `可行` |
| 背景靜默啟動 `microphone` / `mediaProjection` FGS | `RECORD_AUDIO` 屬 while-in-use 權限，背景啟動拋 `SecurityException`；Android 15 禁止 `BOOT_COMPLETED` 啟動兩者且收緊 `SYSTEM_ALERT_WINDOW` | https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start <br> https://developer.android.com/about/versions/15/behavior-changes-15 | Android 14–16 / API 34–36 | 2026-12-30 | `不可行` |
| Android 15/16 FGS Timeout（6 小時限制） | 6 小時 / 24 小時限制與 `Service.onTimeout(int, int)` 目前僅適用 `dataSync` 與 `mediaProcessing`；`mediaProjection` 與 `microphone` 無此 6 小時硬限 | https://developer.android.com/develop/background-work/services/fgs/timeout <br> https://developer.android.com/reference/android/app/Service | Android 15–16 / API 35–36 | 2026-12-30 | `可行`（`mediaProjection`/`microphone` 不受 6 小時限） |
| Android 16 並行 Job 配額限制 | 與 FGS 並行之 `JobScheduler` / `WorkManager` / `DownloadManager` 任務不再豁免執行配額 | https://developer.android.com/develop/background-work/services/fgs/changes <br> https://developer.android.com/about/versions/16/behavior-changes-all | Android 16 / API 36（所有 App） | 2026-12-30 | `可行`（轉檔/上傳需配合配額設計） |
| 通知可見性與使用者透明度 | 須具 `PRIORITY_LOW`+ 通知、建議 `FOREGROUND_SERVICE_IMMEDIATE`；Android 13+ 須 `POST_NOTIFICATIONS` 才顯示於抽屜；Android 14+ 解鎖可滑除 `setOngoing(true)` 通知 | https://developer.android.com/develop/ui/compose/notifications/notification-permission <br> https://developer.android.com/reference/android/app/Notification.Builder <br> https://developer.android.com/about/versions/14/behavior-changes-all | Android 12–16 / API 31–36 | 2026-12-30 | `可行` |

---

## 3. 錄音結果 5 級嚴格分類標準

為杜絕過往 Android 通話錄音專案常見的「把擴音喇叭回音當成雙向數位錄音」或「把靜音檔當成錄音成功」之誤判，本專案建立嚴格、可機測的 **5 級錄音結果分類（Level 1 – Level 5）**。所有實機測試紀錄必須以**隔離耳機測試（有線/藍牙耳機）＋三段式發話腳本（遠端獨講 / 本地獨講 / 雙講）**為準，並依下表判定最終等級。

| 等級 | 名稱 | 嚴格技術定義 | Track A（PlaybackCapture）量化特徵 | Track B（Mic）量化特徵 | 系統狀態指標特徵 | 典型成因與誠實產品標示原則 |
| :---: | :--- | :--- | :--- | :--- | :--- | :--- |
| **Level 1** | **真正雙向數位音訊** <br>（True Bidirectional Digital Audio） | 在**耳機隔離（非擴音）**條件下，同時於數位層獨立取得「遠端下行語音」與「本地上行語音」（雙軌分離或數位混音），且**不影響 LINE 通話雙方正常聽見彼此**。 | 遠端獨講時段：有效語音 RMS > -40 dBFS、Peak > -25 dBFS、非全零（`zero_ratio < 0.2`），且於耳機模式下依然存在。 | 本地獨講時段：有效語音 RMS > -40 dBFS、Peak > -25 dBFS、`isClientSilenced() == false`；且 LINE 對方確認能清晰聽見本地語音。 | `AudioPlaybackConfiguration` 出現可擷取 usage（非 `VOICE_COMMUNICATION`）且政策為 `ALLOW_CAPTURE_BY_ALL`；且本地麥克風未被併發政策靜音。 | **在標準 AOSP Android 14–16 上對標準 VoIP 預期極難達成**；唯有實機完整通過「耳機隔離＋雙端聽感確認＋雙軌獨立有效能量」三項檢驗，方得標記為 Level 1。 |
| **Level 2** | **單方音訊** <br>（Unidirectional Digital Audio） | 僅有其中一方（僅本地麥克風 **或** 僅遠端數位 playback）取得清晰有效數位語音；另一方為全零靜音或無法擷取。分為 **Level 2-Local**（僅本地）與 **Level 2-Remote**（僅遠端）。 | **2-Remote**：遠端獨講時段具清晰數位訊號（耳機模式有效）；<br>**2-Local**：全零靜音（`zero_ratio ≈ 1.0`）或未啟動。 | **2-Local**：本地獨講時段具清晰人聲、遠端獨講時段僅為環境底噪（耳機模式下無遠端人聲）；<br>**2-Remote**：被靜音（`zero_ratio ≈ 1.0`）。 | **2-Remote**：Track B `isClientSilenced() == true`；<br>**2-Local**：Track A 無匹配可擷取 playback（如 LINE 使用 `USAGE_VOICE_COMMUNICATION`）。 | 最常見的部分成功型態之一。UI 與報告必須**明確揭露「僅錄到單方聲音」**，絕不可稱為雙向通話錄音。 |
| **Level 3** | **麥克風環境收音（擴音耦合）** <br>（Acoustic Coupling via Speakerphone） | 遠端數位擷取失敗（Track A 全零），但當裝置開啟擴音喇叭（Speakerphone）時，由 Track B 麥克風透過空氣聲學耦合撿到擴音喇叭放出的遠端聲音（常伴隨 AEC 壓制、房間混響、失真或時斷時續）。 | 全零靜音（`zero_ratio ≈ 1.0` 或遠端獨講能量 < -70 dBFS）。 | **耳機/聽筒模式**：遠端獨講無聲音；<br>**擴音模式**：Track B 於遠端獨講時出現衰減/帶混響之遠端語音，但隨音量、距離與系統 AEC 劇烈波動。 | Track A 無數位遠端音訊；`AudioManager.getCommunicationDevice().type == TYPE_BUILTIN_SPEAKER`；`AudioRecordingConfiguration.getEffects()` 常顯示 AEC 啟用中。 | **絕對紅線：嚴禁將 Level 3 冒充或包裝成 Level 1 真正雙向數位音訊！** 只要戴上耳機遠端聲音即消失，即鐵證屬於 Level 3；產品上若提供此模式，必須誠實標示「擴音環境收音（需開擴音且音質受環境與回音消除影響）」。 |
| **Level 4** | **靜音 / 零資料** <br>（Silence / Zero-PCM Data） | 所有 API 初始化與 `startRecording()` 均成功無拋例外，`AudioRecord.read()` 持續回傳正數 byte/short，但兩軌 PCM 樣本全為 0（或僅極微弱底噪、雙方語音皆不存在）。 | `zero_sample_ratio == 1.0`（或 `all_zero_frame_ratio > 0.99`、`Peak == 0`）。 | `zero_sample_ratio == 1.0`（或 `isClientSilenced() == true` 導致全零緩衝區）。 | Track A 因 `USAGE_VOICE_COMMUNICATION` / `ALLOW_CAPTURE_BY_SYSTEM|NONE` 被 `AudioPolicyMix` 靜默過濾；Track B 因 `MODE_IN_COMMUNICATION` 併發規則觸發 `isClientSilenced() == true`；或 `MediaProjection` 已停機但錄音管線未關閉。 | **在標準 AOSP Android 14–16 + 標準 LINE VoIP 下，這是最具代表性的預期結果之一**。診斷原型必須即時偵測連續全零訊框並明確標示為 Level 4（附根因碼），不可將靜音檔交付使用者偽裝成功。 |
| **Level 5** | **不支援 / API 拒絕** <br>（Unsupported / API Rejected） | 在授權、FGS 啟動、`AudioRecord` 建置或 `startRecording()` 階段即遭系統直接拒絕並拋出例外或回傳未初始化狀態，完全無法進入錄音迴圈。 | 未產生有效 PCM 串流。 | 未產生有效 PCM 串流。 | 典型例外：`SecurityException`（缺權限/FGS 順序錯/token 重用/`CAPTURE_AUDIO_OUTPUT` 缺失）、`UnsupportedOperationException`（顯式 `addMatchingUsage(USAGE_VOICE_COMMUNICATION)` 或裝置不支援格式）、`IllegalStateException`（未註冊 `MediaProjection.Callback`）、`ForegroundServiceStartNotAllowedException`（背景啟動 FGS）。 | 用於精準辨識系統政策阻斷點（如驗證 `VOICE_CALL`、`REMOTE_SUBMIX`、顯式 `USAGE_VOICE_COMMUNICATION` 之必然拒絕），於診斷報告記錄完整例外型別、堆疊與當下裝置狀態。 |

### 防偽判別鐵律：如何 100% 區分 Level 1 與 Level 3？

任何實機測試宣稱「錄到雙方聲音」前，**必須強制通過以下三道防偽關卡**，任一關卡未過即不得判定為 Level 1：

1. **硬體聲學隔離測試（Headset Isolation Gate）**：接上有線耳機（`TYPE_WIRED_HEADSET` / `TYPE_USB_HEADSET`）或藍牙耳機（`TYPE_BLUETOOTH_SCO` / `TYPE_BLE_HEADSET`），確認擴音喇叭完全靜音。若此時遠端人聲消失，則先前擴音錄到的聲音 100% 是 **Level 3**。
2. **雙軌分離歸屬測試（Dual-Track Attribution Gate）**：禁止在採集層混音！必須檢驗獨立存檔的 `track_a_playback.wav` 與 `track_b_mic.wav`。唯有 **`track_a_playback.wav` 在遠端獨講時段獨立具備清晰遠端人聲（RMS > -40 dBFS）**，才是數位遠端擷取；若遠端人聲只出現在 `track_b_mic.wav` 而 `track_a_playback.wav` 為全零，則必為 **Level 3**（除非某 OEM 驅動異常將下行數位混入一般 `MIC` 來源，此時耳機隔離測試將可進一步鑑別並單獨註記為 OEM 特殊路由）。
3. **通話無損性檢驗（Call Integrity Gate）**：在錄音期間，遠端測試人員必須能正常、不間斷地聽見本地測試人員講話。若 YuaCallRecorder 透過 `VOICE_COMMUNICATION` 搶奪麥克風導致 LINE 對方失聲，則該組態視為**破壞通話（不合格）**，不得列為可行方案。

---

## 4. 合法診斷原型音訊管線與驗證指標設計

在嚴格恪守合規紅線（免 Root、免 ADB、免 Shizuku、不注入 LINE、不呼叫隱藏 API、不繞過系統授權視窗、不使用無障礙服務）的前提下，P0 診斷原型的目標是：**以最乾淨的官方公開 API，系統性實測並記錄每一組音訊配置在 LINE 通話前後與通話中的真實表現，產出不可爭辯的量化診斷報告。**

### 4.1 合法診斷原型架構與啟動時序

```mermaid
flowchart TD
    A["前景 Activity：檢查/請求 RECORD_AUDIO 與 POST_NOTIFICATIONS"] --> B["呼叫 MediaProjectionManager.createScreenCaptureIntent(config)"]
    B -->|"使用者於系統視窗明確同意 (RESULT_OK)"| C["startForegroundService() 啟動 DiagnosticCaptureService"]
    C --> D["ServiceCompat.startForeground() 傳入 mediaProjection|microphone 類型與 FOREGROUND_SERVICE_IMMEDIATE 通知"]
    D --> E["呼叫 getMediaProjection(resultCode, data) 取得單次 Token"]
    E --> F["立即 mediaProjection.registerCallback(cb, handler) 監聽 onStop()"]
    F --> G["啟動系統狀態監測器: AudioPlaybackCallback + AudioRecordingCallback + OnModeChanged + OnCommDeviceChanged"]
    G --> H1["Track A 管線: AudioRecord + AudioPlaybackCaptureConfiguration (獨立存檔 track_a.pcm)"]
    G --> H2["Track B 管線: AudioRecord + 指定 AudioSource (獨立存檔 track_b.pcm)"]
    H1 --> I["即時訊號分析器 (100ms 視窗: RMS / Peak / Zero-Ratio)"]
    H2 --> I
    G --> J["事件時間軸紀錄器 (diagnostics.jsonl)"]
    I --> J
    F -->|"onStop() 觸發 (使用者點擊晶片/鎖屏/他方投影)"| K["安全停機: 停止兩軌 AudioRecord、釋放資源、結算五級判定並 stopSelf()"]
```

#### 關鍵合規實作原則

1. **絕不搶奪 Audio Focus**：診斷原型僅作純被動讀取與監測，不呼叫 `AudioManager.requestAudioFocus()`，避免對 LINE 通話造成中斷或降音。
2. **嚴格雙軌分離取樣與時間戳對齊**：Track A 與 Track B 皆統一請求 `ENCODING_PCM_16BIT`、單聲道（`CHANNEL_IN_MONO`）或立體聲對照、48 kHz（主流 Android HAL 原生取樣率，減少重取樣誤差），兩軌分別於獨立高優先權背景執行緒（`THREAD_PRIORITY_URGENT_AUDIO`）執行 `AudioRecord.read()`，並以 `SystemClock.elapsedRealtimeNanos()` 標記每塊 buffer 的單調時間戳，絕不在採集期混音。
3. **動態 FGS 類型子集**：執行「僅麥克風」對照實驗時僅啟動 `FOREGROUND_SERVICE_TYPE_MICROPHONE`；執行「僅播放擷取」實驗時啟動 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`；執行「雙軌同步」實驗時同時啟動 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION | FOREGROUND_SERVICE_TYPE_MICROPHONE`。
4. **防禦性停機**：同時監聽 `MediaProjection.Callback.onStop()` 與 `Service.onTimeout(int, int)`，任一觸發即刻寫入事件紀錄、flush PCM/JSON 檔案、釋放 `AudioRecord` 與 `MediaProjection`（呼叫 `stop()`），並停止服務。

### 4.2 控制變因實機實驗矩陣

診斷原型應內建可切換之測試組態（Profile），針對每台目標實機執行標準化測試腳本（**階段 0：通話前背景音樂基準 10 秒** → **階段 1：接通 LINE 語音通話，遠端獨講 15 秒** → **階段 2：本地獨講 15 秒** → **階段 3：雙講 10 秒** → **階段 4：測試鎖屏 15 秒** → **階段 5：掛斷通話後 5 秒**）：

| 實驗維度 | 測試組別 | 驗證目的 | 預期結果（依官方文件推論） |
| :--- | :--- | :--- | :--- |
| **Track A（PlaybackCapture）** | `A0`：通話前播放 YouTube / 本機測試音（`USAGE_MEDIA`） | 正向基準（Sanity Check），證明本原型 `MediaProjection` + `AudioPlaybackCapture` 管線本身完全正常 | Level 1/2 有效數位音訊（排除程式碼錯誤） |
| **Track A（PlaybackCapture）** | `A1`：`addMatchingUsage(MEDIA, GAME, UNKNOWN)`（LINE 通話中） | 驗證 LINE 遠端下行是否意外走可擷取 usage | 預期 Level 4 全零靜音（若非零須立即檢查 `AudioPlaybackConfiguration`） |
| **Track A（PlaybackCapture）** | `A2`：顯式 `addMatchingUsage(USAGE_VOICE_COMMUNICATION)` | 負向對照，驗證 Android 14–16 `AudioService` 權限攔截 | 預期 Level 5 拋出 `UnsupportedOperationException` |
| **Track A（PlaybackCapture）** | `A3`：`excludeUsage(USAGE_ALARM)`（不顯式列 `VOICE_COMMUNICATION`） | 驗證繞道排除規則是否仍被 `AudioPolicyMix` 過濾 | 預期 Level 4 全零靜音 |
| **Track B（Microphone）** | `B1`：`MIC` / `B2`：`VOICE_RECOGNITION` / `B3`：`UNPROCESSED` / `B4`：`VOICE_PERFORMANCE` | 驗證非隱私敏感來源在 LINE `MODE_IN_COMMUNICATION` 期間是否被 `isClientSilenced()==true` 靜音，以及 OEM 是否偏離 AOSP | 預期 Level 4（`isClientSilenced()==true`）；若 OEM 允許併發，須再驗耳機 vs 擴音 |
| **Track B（Microphone）** | `B5`：`VOICE_COMMUNICATION`（**危險破壞性實驗**） | 驗證是否會搶奪 LINE 麥克風導致對方聽不到本地語音 | 預期本地錄到聲音但 **LINE 對方失聲**（或被 LINE 搶回） |
| **Track B（Microphone）** | `B6`：`VOICE_CALL` / `VOICE_DOWNLINK` / `VOICE_UPLINK` / `REMOTE_SUBMIX` | 負向對照，驗證無 `CAPTURE_AUDIO_OUTPUT` 時之 API 拒絕 | 預期 Level 5 拋出 `UnsupportedOperationException` |
| **音訊輸出路由** | `R1`：有線/USB 耳機、`R2`：藍牙耳機（SCO / LE Audio）、`R3`：聽筒、`R4`：擴音喇叭 | 嚴格區分 Level 1（耳機下仍有效）與 Level 3（僅擴音下由麥克風耦合） | 辨識聲學耦合假陽性 |
| **MediaProjection 範圍與鎖屏** | `P1`：`createConfigForDefaultDisplay()` vs `P2`：`createConfigForUserChoice()` 選單一 App（LINE）；並測試息屏 vs 按電源鍵上鎖 | 驗證單一 App 選擇對音訊擷取影響，及 Android 15 QPR1+/16 鎖屏對純音訊 `MediaProjection` 是否觸發 `onStop()` | 實機確認 OEM 與 OS 差異 |

### 4.3 訊號層量化驗證指標（PCM Signal Metrics）

所有指標以每 **100 ms 視窗（48 kHz 下為 4,800 samples）** 與 **階段彙總（遠端獨講 / 本地獨講 / 雙講）** 雙層計算（16-bit signed PCM，$x_i \in [-32768, 32767]$）：

| 指標名稱 | 計算公式 / 定義 | 診斷用途與判讀門檻 |
| :--- | :--- | :--- |
| **RMS（dBFS）** | $\text{RMS}_{\text{dBFS}} = 20 \log_{10}\left(\frac{\sqrt{\frac{1}{N}\sum_{i=1}^N x_i^2}}{32768}\right)$（全零時記為 `-Inf` / `-120 dBFS`） | 衡量語音有效響度。正常人聲約 `-35` 至 `-12 dBFS`；環境靜默底噪約 `-70` 至 `-50 dBFS`；框架靜音為 `-Inf`。 |
| **Peak（dBFS）與 `max_abs_sample`** | $\max_i |x_i|$ 及 $20\log_{10}(\max_i |x_i| / 32768)$ | 快速確認是否存在任何非零樣本，以及是否發生削波（`max_abs_sample >= 32767`）。 |
| **Zero-Sample Ratio** | $\frac{\#\{i : x_i = 0\}}{N}$ | 辨識 Android 框架靜音的核心鐵證：`AudioPolicyManager` 填零時為 `1.0000`；真實麥克風即使在無響室仍有類比熱雜訊，其 zero-sample ratio 通常 `< 0.05`。 |
| **All-Zero Frame Ratio & Max Consecutive Zero Duration** | 連續 20 ms 子框全部樣本為 0 之比例，及最長連續全零毫秒數 | 偵測通話中途發生之「突發靜音」（如 LINE 接通瞬間 Track B 被接管，或鎖屏瞬間 Track A 中斷）。 |
| **非零極低雜訊偵測（Digital Silence Floor）** | `Peak < -85 dBFS`（`max_abs_sample <= 2`）之視窗比例 | 防止部分 OEM DSP 在靜音時注入 ±1 LSB 抖動雜訊（dithering）而繞過嚴格的 `x_i == 0` 檢查。 |
| **分時語音隔離比（Remote-Only vs Local-Only SNR）** | 遠端獨講時段 Track A / Track B 的 RMS 減去靜默基準底噪 | 防止「只看整段錄音平均 RMS」導致本地麥克風能量掩蓋遠端全零靜音。 |
| **跨軌時間延遲互相關（Normalized Cross-Correlation, NCC）** | 當 Track A 與 Track B 皆非零時，計算 lag $\tau \in [0, 150]\text{ ms}$ 之正規化互相關峰值 | 檢查 Track B 是否高度耦合了 Track A 的喇叭放音（聲學回授），以及確認兩軌時鐘漂移（clock drift）。 |

### 4.4 系統狀態與音訊路由監測（100% 公開 SDK API）

| 公開 API（均不需 Root / 隱藏 API） | 引入 API | 可取得之關鍵診斷欄位 | 隱私匿名化邊界與實務避坑提醒 |
| :--- | :---: | :--- | :--- |
| `AudioRecord.registerAudioRecordingCallback()` <br> `AudioRecord.getActiveRecordingConfiguration()` <br> `AudioManager.getActiveRecordingConfigurations()` | API 24 / 29 | • `isClientSilenced()`（**核心證據**：是否遭併發政策靜音）<br>• `getClientAudioSessionId()`（比對自身 `audioRecord.audioSessionId` 與他方 session）<br>• `getClientAudioSource()` / `getAudioSource()`（觀察他方是否啟用 `VOICE_COMMUNICATION(7)`）<br>• `getAudioDevice()`（實際輸入硬體）<br>• `getEffects()` vs `getClientEffects()`（觀察系統實際啟用之 AEC/NS/AGC）<br>• `getFormat()` vs `getClientFormat()` | 經查 AOSP `AudioRecordingConfiguration.anonymizedCopy()`，非特權 App 取得之他方錄音設定會剝離 `uid` 與 `packageName`，但**完整保留 `sessionId`、`clientSource`、`isClientSilenced`、`audioDevice` 與 `effects`**。對照 LINE 通話前後差集即可精準鎖定 LINE 的錄音行為。 |
| `AudioManager.registerAudioPlaybackCallback()` <br> `AudioManager.getActivePlaybackConfigurations()` | API 26 | • `AudioPlaybackConfiguration.getAudioAttributes()`：<br>  - `getUsage()`（**核心證據**：直接觀測活躍播放串流是 `USAGE_VOICE_COMMUNICATION` 還是 `USAGE_MEDIA`/`UNKNOWN`！）<br>  - `getContentType()`（如 `CONTENT_TYPE_SPEECH`）<br>  - `getAllowedCapturePolicy()`（匿名化後保留 `ALLOW_CAPTURE_BY_ALL` vs `ALLOW_CAPTURE_BY_NONE`） | 1. 經查 AOSP `AudioPlaybackConfiguration.anonymizedCopy()`，他方之 `uid`/`pid`/`playerType` 會被剝離，且 `ALLOW_CAPTURE_BY_SYSTEM` 會被映射為 `ALLOW_CAPTURE_BY_NONE`；**但 `getUsage()` 與是否允許第三方擷取（`ALLOW_CAPTURE_BY_ALL`）完整可見！**<br>2. **重要避坑**：`AudioPlaybackConfiguration.getAudioDeviceInfo()`（API 31）已於 **API 36 正式棄用**，官方明文註記 **`"this information was never populated"`**，診斷原型**絕不可依賴該方法**！ |
| `AudioManager.getMode()` <br> `AudioManager.addOnModeChangedListener()` | API 1 / 31 | 即時追蹤音訊模式：`MODE_NORMAL(0)`、`MODE_RINGTONE(1)`、`MODE_IN_CALL(2)`、`MODE_IN_COMMUNICATION(3)` | 確認 LINE 接通後是否確實切入 `MODE_IN_COMMUNICATION`，直接印證是否觸發「Voice call + ordinary app」併發規則。 |
| `AudioManager.getCommunicationDevice()` <br> `AudioManager.addOnCommunicationDeviceChangedListener()` | API 31 | 當前通話輸出裝置 `AudioDeviceInfo.getType()`（`TYPE_BUILTIN_EARPIECE`、`TYPE_BUILTIN_SPEAKER`、`TYPE_WIRED_HEADSET`、`TYPE_USB_HEADSET`、`TYPE_BLUETOOTH_SCO`、`TYPE_BLE_HEADSET`） | 官方已於 **API 34 棄用 `isSpeakerphoneOn()`**，改以此 API 精準判別是否處於擴音模式（防範 Level 3 誤判）。 |
| `MediaProjection.Callback` + `KeyguardManager.isKeyguardLocked` | API 21 / 34 | `onStop()`、`onCapturedContentVisibilityChanged()`、`onCapturedContentResize()` 觸發精準時間戳，對照 `ACTION_SCREEN_OFF` / `ACTION_USER_PRESENT` | 驗證鎖屏與單一 App 切換對 `MediaProjection` 存活之實際影響。 |

### 4.5 自動化五級判定決策邏輯（供原型輸出摘要使用）

診斷原型於每次實驗結束時輸出 `session_report.json`（含裝置型號、OS/SDK 版本、安全修補程式日期、LINE 版本、實驗組態、狀態事件時間軸、兩軌分段統計與自動判定等級）：

1. 若任一必要 API 於初始化/啟動即拋出例外或 `STATE_UNINITIALIZED` → 該軌標記 **`Level 5（不支援 / API 拒絕）`**（記錄例外類名與訊息）。
2. 若兩軌皆進入錄音迴圈，但於遠端獨講與本地獨講時段均滿足 `all_zero_frame_ratio >= 0.99` 或 `Peak < -85 dBFS` → 判定 **`Level 4（靜音 / 零資料）`**，並附上系統根因摘要（如 `playback_usage_seen=USAGE_VOICE_COMMUNICATION`、`mic_isClientSilenced=true`）。
3. 若 Track A 在遠端獨講時段為靜音（`Peak < -70 dBFS`），且 Track B 在本地獨講有語音、但僅在 `commDevice == TYPE_BUILTIN_SPEAKER` 時於遠端獨講時段出現語音（耳機隔離組為靜音）→ 判定 **`Level 3（麥克風環境收音 / 擴音耦合）`**。
4. 若僅一軌於對應發話時段有清晰有效語音（RMS > -40 dBFS）且另一軌為靜音 → 判定 **`Level 2-Local`** 或 **`Level 2-Remote`**。
5. 若且唯若在**耳機隔離（非擴音）組**中，Track A 於遠端獨講時段具備獨立有效語音（RMS > -40 dBFS、非全零），**且** Track B 於本地獨講時段具備獨立有效語音（`isClientSilenced()==false`），**且**人工核對 LINE 對方通話期間可全程清晰聽見本地語音 → 方可判定為 **`Level 1（真正雙向數位音訊）`**。

---

## 5. 待實機驗證與交叉審查清單

以下事項受限於 LINE 實作細節或 OEM 系統客製化，**無法僅憑官方文件給出絕對結論**，必須列入 P0 實機測試與跨角色交叉審查清單：

1. **LINE 現行版本實際音訊屬性與路由實測（最優先）**：
   - LINE 語音通話與視訊通話（一般 1v1 通話、群組通話、切換擴音/耳機/藍牙時），`AudioManager.getActivePlaybackConfigurations()` 實際回報的 `AudioAttributes.getUsage()` 是 `USAGE_VOICE_COMMUNICATION` 還是其他值？`getAllowedCapturePolicy()` 是否已被設為限制狀態？
   - LINE 通話啟動後 `AudioManager.getMode()` 是否全程維持 `MODE_IN_COMMUNICATION`？`getActiveRecordingConfigurations()` 中 LINE 所佔用的 `clientAudioSource` 是否為 `VOICE_COMMUNICATION(7)`？
2. **各主流 OEM ROM（Android 14 / 15 / 16）音訊併發與 `MediaProjection` 差異矩陣**：
   - 至少涵蓋 **Google Pixel（純 AOSP 基準）**、**Samsung One UI**、**Xiaomi HyperOS**、**OPPO ColorOS / Sony / ASUS** 等實際目標機型。
   - 驗證項目 A：在 LINE 通話期間，Track B（`MIC` / `VOICE_RECOGNITION` / `UNPROCESSED`）在各 OEM 上是否皆 100% 觸發 `isClientSilenced() == true`，或有無 OEM 偏離 AOSP 允許併發（以及若有，是否反而造成通話回音或斷音）？
   - 驗證項目 B：在 Android 15 QPR1 / Android 16 實機上，僅建立 `AudioPlaybackCaptureConfiguration`（**不呼叫 `createVirtualDisplay()`**）時，按下電源鍵上鎖螢幕是否會觸發 `MediaProjection.Callback.onStop()`？（核對 AOSP `MediaProjectionStopController` 豁免在真實 Pixel 與各 OEM 上是否成立。）
   - 驗證項目 C：在 Android 14/15/16 上，僅用於 `AudioPlaybackCaptureConfiguration` 而不呼叫 `createVirtualDisplay()` 時，未註冊 `MediaProjection.Callback` 是否會拋例外？以及使用者於授權對話框選擇「單一 App（LINE）」vs「整個螢幕」時，Track A 擷取行為有無差異？
   - 驗證項目 D：通話期間靠近臉部觸發距離感測器息屏（未鎖定 Keyguard）vs 長時間通話觸發自動鎖屏（鎖定 Keyguard）之行為差異。
3. **跨審查議題（產品 / 法務 / 商店政策）**：
   - 若實機驗證證實主流 Android 14–16 裝置上對 LINE 通話僅能達到 **Level 4（靜音）**、**Level 2（單方）** 或 **Level 3（擴音環境收音）**，產品定位應如何調整（例如：明確轉型為「誠實標示之擴音環境錄音＋會議輔助」或「僅於特定經實測支援機型提供」，或評估是否終止專案）？
   - 若申請上架 Google Play，需與法務/合規審查確認：`FOREGROUND_SERVICE_MEDIA_PROJECTION` 與 `FOREGROUND_SERVICE_MICROPHONE` 的 Play Console 審查影片說帖、各國通話錄音告知義務（單方/雙方同意法規），以及確保絕不碰觸 Play 政策禁止的無障礙服務通話錄音紅線。

---

## 6. 官方參考來源索引（查閱日期：2026-12-30）

所有下述 URL 均於 2026-12-30 直接查閱並核實原文：

### Android Developers 官方指南與行為變更
1. Google Play Target API Level 規範：https://developer.android.com/google/play/requirements/target-sdk
2. Media Projection 開發指南（含單一 App 畫面共享、狀態列晶片與鎖屏自動停止）：https://developer.android.com/media/grow/media-projection
3. 擷取視訊與音訊播放（`AudioPlaybackCapture` 指南）：https://developer.android.com/media/platform/av-capture
4. 音訊輸入共享與併發錄音規則（Sharing audio input）：https://developer.android.com/media/platform/sharing-audio-input
5. Foreground Service 總覽：https://developer.android.com/develop/background-work/services/fgs
6. Foreground Service 類型規格（`mediaProjection`、`microphone`、`mediaProcessing`、`dataSync`）：https://developer.android.com/develop/background-work/services/fgs/service-types
7. Foreground Service 啟動與通知規定：https://developer.android.com/develop/background-work/services/fgs/launch
8. Foreground Service 背景啟動與 While-in-Use 權限限制：https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start
9. Foreground Service 超時行為（Android 15+）：https://developer.android.com/develop/background-work/services/fgs/timeout
10. Foreground Service 版本變更總覽（Android 9–16）：https://developer.android.com/develop/background-work/services/fgs/changes
11. 通知執行期權限（`POST_NOTIFICATIONS`）：https://developer.android.com/develop/ui/compose/notifications/notification-permission
12. Android 14 行為變更（目標為 Android 14+ 的 App）：https://developer.android.com/about/versions/14/behavior-changes-14
13. Android 14 行為變更（所有 App，含可滑除持續通知）：https://developer.android.com/about/versions/14/behavior-changes-all
14. Android 15 行為變更（目標為 Android 15+ 的 App）：https://developer.android.com/about/versions/15/behavior-changes-15
15. Android 15 行為變更（所有 App，含 MediaProjection 狀態列晶片與鎖屏停止）：https://developer.android.com/about/versions/15/behavior-changes-all
16. Android 16 行為變更（目標為 Android 16+ 的 App）：https://developer.android.com/about/versions/16/behavior-changes-16
17. Android 16 行為變更（所有 App，含並行 FGS Job 配額限制）：https://developer.android.com/about/versions/16/behavior-changes-all

### Android SDK API 參考文件
18. `MediaProjection`：https://developer.android.com/reference/android/media/projection/MediaProjection
19. `MediaProjectionManager`：https://developer.android.com/reference/android/media/projection/MediaProjectionManager
20. `MediaProjectionConfig`：https://developer.android.com/reference/android/media/projection/MediaProjectionConfig
21. `MediaProjection.Callback`：https://developer.android.com/reference/android/media/projection/MediaProjection.Callback
22. `AudioPlaybackCaptureConfiguration`：https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration
23. `AudioPlaybackCaptureConfiguration.Builder`：https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration.Builder
24. `AudioAttributes`：https://developer.android.com/reference/android/media/AudioAttributes
25. `MediaRecorder.AudioSource`：https://developer.android.com/reference/android/media/MediaRecorder.AudioSource
26. `AudioRecord`：https://developer.android.com/reference/android/media/AudioRecord
27. `AudioRecord.Builder`：https://developer.android.com/reference/android/media/AudioRecord.Builder
28. `AudioRecordingConfiguration`：https://developer.android.com/reference/android/media/AudioRecordingConfiguration
29. `AudioPlaybackConfiguration`：https://developer.android.com/reference/android/media/AudioPlaybackConfiguration
30. `AudioManager`：https://developer.android.com/reference/android/media/AudioManager
31. `Manifest.permission`：https://developer.android.com/reference/android/Manifest.permission
32. `Notification.Builder`：https://developer.android.com/reference/android/app/Notification.Builder
33. `Service`（含 `onTimeout(int, int)`）：https://developer.android.com/reference/android/app/Service

### AOSP 平台文件與框架實作佐證
34. AOSP Audio Policy 實作文件（併發靜音政策）：https://source.android.com/docs/core/audio/implement-policy
35. AOSP `AudioPlaybackCaptureConfiguration.java`：https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/media/java/android/media/AudioPlaybackCaptureConfiguration.java
36. AOSP `AudioRecord.java`（`buildAudioPlaybackCaptureRecord`）：https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/media/java/android/media/AudioRecord.java
37. AOSP `AudioService.java`（`CAPTURE_VOICE_COMMUNICATION_OUTPUT` 權限檢查）：https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/audio/AudioService.java
38. AOSP `AudioPolicyMix.cpp`（`AUDIO_USAGE_VOICE_COMMUNICATION` 與 `AUDIO_FLAG_NO_MEDIA_PROJECTION` / `NO_SYSTEM_CAPTURE` 過濾）：https://android.googlesource.com/platform/frameworks/av/+/refs/heads/main/services/audiopolicy/common/managerdefinitions/src/AudioPolicyMix.cpp
39. AOSP `MediaProjectionStopController.java`（鎖屏與通話結束停止機制）：https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/media/projection/MediaProjectionStopController.java
40. AOSP `AudioPlaybackConfiguration.java`（`anonymizedCopy` 欄位保留邊界）：https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/media/java/android/media/AudioPlaybackConfiguration.java
41. AOSP `AudioRecordingConfiguration.java`（`anonymizedCopy` 欄位保留邊界）：https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/media/java/android/media/AudioRecordingConfiguration.java
