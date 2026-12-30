# YuaCallRecorder v0.1.0-alpha.2 P0 獨立研究報告（研究員 A）：Android 公開音訊、MediaProjection、FGS 與可見待命工作階段

- **角色**：YuaCallRecorder v0.1.0-alpha.2 P0 研究員 A（Android 公開音訊、MediaProjection、FGS 與可見待命工作階段專家）
- **專案與基準版本**：`com.hmy0901.yuacallrecorder`（現況程式碼 `v0.1.0-alpha.1` / `versionCode = 10001`；目標規劃 `v0.1.0-alpha.2`）
- **目標平台與 SDK**：Android 14 / 15 / 16（API 34–36；`compileSdk = 36`、`targetSdk = 36`、`minSdk = 31`；優先目標裝置 Samsung Galaxy S25 Ultra）
- **查核日期**：2026-12-30
- **獨立性聲明**：本報告與研究員 B（三星原廠錄影研究）完全獨立進行，未閱讀任何 `docs/research/alpha2-b-*` 檔案；本報告為研究員 A 唯一輸出檔案，未修改專案程式碼或其他文件。
- **合規紅線（嚴格遵守）**：免 Root、免 ADB、免 Shizuku、不降 `targetSdk`、不建議靜默 FGS、不使用無障礙服務代點或錄音繞道、不呼叫 hidden API、不反射私有權限、不注入/Hook 目標 App、不修改系統設定、不冒充系統 App 或偽裝 `CallStyle`。

---

## 0. 證據等級與狀態分類定義

### 0.1 證據等級（Evidence Level）

| 代碼 | 定義 | 說明與效力 |
| :---: | :--- | :--- |
| **E1-DOC** | 官方公開規格文件（`developer.android.com`） | 代表 Android **公開 API 契約（Public API Contract）** 與相容性承諾，可作為長期合規依據。 |
| **E1-AOSP** | AOSP 原始碼逐行核實（`android.googlesource.com`，`android14-release` / `android15-release` / `android16-release` / `main`） | 證實現行 AOSP **內部框架實作行為（Internal Implementation Behavior）**；但**不構成公開 API 長期保證**，未來 QPR/新版 Android 或 OEM（如 Samsung One UI）均可能變更。 |
| **E2-CODE** | YuaCallRecorder `v0.1.0-alpha.1` 本機原始碼唯讀靜態審計 | 精確定位現行 App 實作缺陷、競態條件與診斷回報盲區。 |
| **E3-USER** | `v0.1.0-alpha.1` 使用者實機口頭回饋（尚缺 `manifest.json` 與逐軌數據） | 僅作現象線索，**不可**作為已通過技術驗證（`VERIFIED`）的充分證據。 |
| **E4-DEV** | 尚缺目標實機（Samsung Galaxy S25 Ultra / One UI 7–8）受控實測 | 必須由最小實機驗證步驟產出量化證據後方可升格。 |

### 0.2 路線狀態枚舉（統一標準）

- **`VERIFIED`**：公開規格與實機量化數據皆已證實成立。
- **`IMPLEMENTABLE_UNVERIFIED`**：合規公開 API（或現行 AOSP 內部行為）可實作，但尚未在目標實機（S25 Ultra / Android 15–16 One UI）完成量化驗證，或非公開 API 明文長期承諾。
- **`BLOCKED`**：Android 官方公開規範與/或 AOSP 框架安全檢查明文阻斷，在免 Root、免特權第三方 App 前提下無法達成。
- **`NOT_APPLICABLE`**：不適用於本專案目標或合規邊界之外。

---

## 1. 執行摘要（Executive Summary）

對應 `v0.1.0-alpha.1` 四項實機回饋（1. 一般媒體控制組正常；2. 手動 LINE 錄音未成功且無明細；3. 每次重複跳出授權視窗極為煩人；4. LINE 來電未自動錄音），本研究經由官方文件（`developer.android.com`）與 AOSP Android 14 / 15 / 16 / `main` 四分支原始碼逐行核實，以及 `DiagnosticCaptureService.kt` 等現況程式碼審計，得出五項核心結論：

1. **【路線 D 核心突破與邊界】同一個 live `MediaProjection`（絕不呼叫 `createVirtualDisplay()`）在現行 AOSP 14/15/16 內部確實可反覆建立／停止／釋放／重建純音訊 `AudioRecord + AudioPlaybackCaptureConfiguration`，但這屬於「AOSP 內部實作行為（`E1-AOSP`）」，而「非公開 API 明文承諾（`E1-DOC`）」**：
   - AOSP `MediaProjectionManagerService.MediaProjection.isValid()`（檢查 5 分鐘逾時、`mCountStarts <= 1`、`mVirtualDisplayId == INVALID_DISPLAY`）**僅在 `DisplayManagerService` 建立 `VirtualDisplay` 時被呼叫**。
   - 跨 Android 14 / 15 / 16 / `main`，`AudioRecord.Builder.buildAudioPlaybackCaptureRecord()` → `AudioService.registerAudioPolicy()` → `AudioService.canProjectAudio()` **只檢查 `isCurrentProjection(projection)` 與 `projection.canProjectAudio()`**，不呼叫 `isValid()`、不檢查 5 分鐘逾時，且 `AudioRecord.release()` 僅非同步註銷該次 `AudioPolicy`、**不會呼叫 `mProjection.stop()`**。
   - 因此，**「單次授權 → 可見零採集待命 → 多次手動/點擊通知啟停純音訊錄製（保留同一 live `MediaProjection`）」在 AOSP 邏輯上可行（狀態：`IMPLEMENTABLE_UNVERIFIED`）**，但必須在 UI 與架構上隨時處理 `onStop()` 退化重授，不可假設跨 OEM / 未來 Android 17+ 永久不變。
2. **【關鍵解耦警語】路線 D（可見待命減少彈窗）只能解決「痛點 #3（重複彈窗）」，**完全無法解除**路線 A 對 LINE VoIP 通話音訊的平台阻斷**：
   - 就算待命工作階段零彈窗啟動 `AudioPlaybackCapture`，AOSP `AudioService.java` 與 `AudioPolicyMix.cpp` 仍強制封鎖 `USAGE_VOICE_COMMUNICATION`（缺系統權限 `CAPTURE_VOICE_COMMUNICATION_OUTPUT` 拋例外，或底層直接過濾為零）；`AudioPolicyService.cpp` 在 `MODE_IN_COMMUNICATION` 期間仍優先保護通話方、將第三方 `AudioSource.MIC` 靜默塞零（`isClientSilenced() == true`）。
   - 兩條路線必須在產品決策上嚴格解耦，不得將「免重複跳窗」誤導為「已可錄 LINE 雙向通話」。
3. **【零音訊採集待命與通知一鍵升級麥克風之合法性】**：
   - 待命期間只持有 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`（不建立 `VirtualDisplay`、不開麥克風、不建 `AudioRecord`、不做 pre-roll/環形緩衝）**在技術上完全合法且零音訊採集**（不亮綠色麥克風隱私點），但在 Android 16（啟用 `statusBarShowAudioOnlyProjectionChip` 時）SystemUI 會立即顯示純音訊狀態列晶片，且必須呈現持續透明的 FGS 通知供一鍵「開始錄音」與「結束待命」。
   - 依官方 `restrictions-bg-start` 規範，**使用者主動點擊通知按鈕（Notification action `PendingIntent`）屬於 while-in-use 權限（`RECORD_AUDIO`）明確豁免項目**；因此待命中可由使用者點通知「開始錄音」合法升級 FGS 加入 `FOREGROUND_SERVICE_TYPE_MICROPHONE`，無須重新跳出 `MediaProjection` 視窗，但不可由背景（如 `NotificationListenerService`）不經點擊自動啟動。
4. **【Alpha.1 手動 LINE 錄音「未成功且無明細」之五大程式碼與平台根因】**：
   - 唯讀審計 `DiagnosticCaptureService.kt`、`MainActivity.kt`、`HomeScreen.kt`、`RecordingsScreen.kt` 發現五大高機率元兇：
     1. **Single App 授權競態（隱藏崩潰點）**：`MainActivity` 使用預設 `createScreenCaptureIntent()`（Android 14–16 預設選「單一應用程式」）；若使用者選「單一應用程式 → LINE」，AOSP `MediaProjectionAppSelectorActivity.kt` 會**先將 LINE 帶到前景再回傳 `RESULT_OK`**，使 `MainActivity` 退居背景，`DiagnosticCaptureService` 呼叫 `startForeground(MEDIA_PROJECTION | MICROPHONE)` 極可能因 `RECORD_AUDIO` while-in-use 檢查拋 `SecurityException`（且不寫入 `manifest.json`，零紀錄消失）。
     2. **平台 VoIP 雙重阻斷**：LINE 遠端採 `USAGE_VOICE_COMMUNICATION`（Playback 軌全零）＋ `MODE_IN_COMMUNICATION` 靜音第三方 `MIC`（Mic 軌 `isClientSilenced() == true` 全零）→ 雙軌全零（Level 4）。
     3. **內建播放器盲區（`MainActivity.kt#L514`）**：`DUAL_DIAGNOSTIC` 錄音點「播放」**永遠只播放 `mic.wav`**，App 內完全無法單獨播放 `playback.wav`！若僅 `mic.wav` 全零而 `playback.wav` 有聲，使用者只會聽到靜音。
     4. **診斷 UI 資訊斷層**：`RecordingsScreen` 不顯示逐軌 `signalStatus`、RMS/Peak、`zeroSampleRatio`、`isClientSilenced`、`audioModeObserved`、`commDeviceType` 與 `events`（靜音時 `failureCode` 顯示「無」）；`HomeScreen` 停機即隱藏即時指標且直接印出原始數字（如 `3`、`2`）。
     5. **錯誤文案與按鈕混淆**：`HomeScreen.kt#L74,L137` 錯誤宣稱 `PLAYBACK_ONLY` 不需 `RECORD_AUDIO`（與 `MainActivity`/`Service` 實作衝突），且「授權本次系統音訊擷取」與「開始診斷錄音」兩鈕皆直接觸發授權並立即開錄。
5. **【為何 LINE 來電未能自動錄音】**：
   - 在 Android 14–16 上，從背景 `NotificationListenerService`（NLS）自動啟動 `microphone` 或 `mediaProjection` FGS 屬平台 **`BLOCKED`**；此外 `LineCallNotificationListener.kt#L42-L66` 僅於同時滿足「啟用 NLS＋建立精確規則＋Android 14+ `Notification.CallStyle`＋`CALL_TYPE_INCOMING`＋單一 `Person`」時才發送**需手動點擊之提示通知**。若 LINE 通知未採標準 `CallStyle` 或規則未命中，連提示通知都不會出現。

---

## 2. 任務一：減少重複授權視窗（路線 D：可見待命工作階段）之合法邊界深度核實

### 2.1 核心問題：同一 live `MediaProjection`（不呼叫 `createVirtualDisplay()`）可否多次建立／停止／重建 `AudioRecord + AudioPlaybackCaptureConfiguration`？

本節嚴格區分 **「公開 API 契約（`E1-DOC`）」** 與 **「AOSP 內部實作行為（`E1-AOSP`）」**，避免工程團隊將 AOSP 現狀誤當成官方長期保證。

#### A. 公開 API 契約（Public API Contract｜證據等級：`E1-DOC`｜查核日期：2026-12-30）

| 規範來源（URL） | 適用版本 | 官方公開條文重點 | 對「多次純音訊 `AudioPlaybackCapture`」之明文態度 |
| :--- | :--- | :--- | :--- |
| [Media projection 指南](https://developer.android.com/media/grow/media-projection)（最後更新 2026-12-23） | Android 14–16（API 34–36） | 「Your app must request user consent before each media projection session. **A session is a single call to `createVirtualDisplay()`. A `MediaProjection` token must be used only once to make the call.**」列舉拋 `SecurityException` 之兩情境：(1) 重複將 `createScreenCaptureIntent()` 之 `Intent` 傳入 `getMediaProjection()`；(2) 對同一 `MediaProjection` 實例呼叫 `createVirtualDisplay()` 超過一次。 | **未明文允許，亦未明文禁止**對同一存活實例多次建立純音訊 `AudioPlaybackCaptureConfiguration`；單次使用禁令條文明文綁定在 `getMediaProjection()` 與 `createVirtualDisplay()`。 |
| [Android 14 Behavior Changes](https://developer.android.com/about/versions/14/behavior-changes-14) | Android 14+（`targetSdk >= 34`） | 定義 `A single capture session is a single invocation on MediaProjection#createVirtualDisplay, and each MediaProjection instance must be used only once.` | 同上；異常契約僅定義於 `MediaProjection#createVirtualDisplay`。 |
| [`MediaProjection` API 參考](https://developer.android.com/reference/android/media/projection/MediaProjection)（最後更新 2026-12-17） | API 21–36 | `createVirtualDisplay()` 條列 4 項 `SecurityException` 條件與 1 項 `IllegalStateException`（未註冊 `Callback`）；`Callback.onStop()` 註明停止後不可再呼叫 `createVirtualDisplay()`。 | 未規範 `AudioPlaybackCaptureConfiguration` 呼叫次數。 |
| [Capture video and audio playback（`av-capture`）](https://developer.android.com/media/platform/av-capture)（最後更新 2026-12-24） | Android 10–16（API 29–36） | 「The `MediaProjection` API allows apps to acquire a `MediaProjection` token that gives them **one time access** to capture screen contents or audio.」並要求註冊 `MediaProjection.Callback`，於 `onStop()` 停止錄音。 | 措辭偏向「單次授權存取（one time access）」，**並未明文承諾**單一 token 可跨多段間歇性錄音長期重用。 |
| [`AudioPlaybackCaptureConfiguration` API 參考](https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration)（最後更新 2026-12-17） | API 29–36 | 僅規定 `Builder(MediaProjection)` 需傳入支援音訊投影之 `MediaProjection`，並列明 usage（`MEDIA`/`GAME`/`UNKNOWN`）、capture policy 與同 User Profile 限制。 | **無任何條文**禁止或保證對同一 live `MediaProjection` 多次呼叫 `Builder(mp).build()`。 |
| [`AudioRecord.Builder` API 參考](https://developer.android.com/reference/android/media/AudioRecord.Builder)（最後更新 2026-12-17） | API 29–36 | `setAudioPlaybackCaptureConfig()` 與 `build()` 僅標註 `@RequiresPermission(RECORD_AUDIO)` 與 `UnsupportedOperationException`（參數不相容、無權限或裝置不可用）。 | 無次數上限或單次 token 限制說明。 |

> **公開 API 契約總結（`E1-DOC`）**：公開文件**沒有明文禁止**在同一個未停止的 `MediaProjection` 實例上多次呼叫 `AudioPlaybackCaptureConfiguration.Builder(mp).build()` 與 `AudioRecord.Builder().setAudioPlaybackCaptureConfig(config).build()`，但**也沒有明文保證**這是受支援的長期契約。反之，**重複把舊 `resultData` 傳入 `getMediaProjection()`**、**呼叫 `createVirtualDisplay()` 超過一次**、或**於 `onStop()` 後繼續使用**均屬明文禁止。

---

#### B. AOSP 內部實作行為逐行核實（Android 14 / 15 / 16 / `main`｜證據等級：`E1-AOSP`｜查核日期：2026-12-30）

直接查閱 AOSP `frameworks/base` 四個分支（`android14-release`、`android15-release`、`android16-release`、`main`）原始碼後，完整呼叫鏈路如下：

```text
[1] 使用者同意 createScreenCaptureIntent()
    └─ MediaProjectionManagerService.createProjectionInternal()
       建立 server 端 MediaProjection 實例：
       mCreateTimeMillis = uptimeMillis()
       mTimeoutMillis    = 5 分鐘 (Duration.ofMinutes(5))
       mCountStarts      = 0
       mVirtualDisplayId = INVALID_DISPLAY (-1)

[2] App 啟動 FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION FGS
    └─ App 僅呼叫一次 MediaProjectionManager.getMediaProjection(resultCode, resultData)
       └─ new MediaProjection(context, impl)  [MediaProjection.java]
          └─ mImpl.start(new MediaProjectionCallback())  [MediaProjectionManagerService.java]
             ├─ 驗證 hasRunningForegroundService(uid, FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
             ├─ startProjectionLocked(this) → 設為全域唯一 mProjectionToken / mProjectionGrant
             ├─ dispatchStart(this) → 通知 SystemUI（Android 16 啟用純音訊晶片旗標時即顯示晶片）
             └─ mCountStarts++ (變為 1)   ← ※ 不檢查 isValid()，不檢查 mTimeoutMillis！

[3] App 立即呼叫 mediaProjection.registerCallback(cb, handler)
    └─ 進入「零音訊採集可見待命」（不呼叫 createVirtualDisplay()，故 mVirtualDisplayId 恆為 INVALID_DISPLAY）

[4] 第 N 次啟動純音訊擷取（N = 1, 2, 3, ...，即使已過 5 分鐘）：
    ├─ AudioPlaybackCaptureConfiguration.Builder(mp)  [AudioPlaybackCaptureConfiguration.java]
    │  └─ 僅呼叫 projection.getProjection().canProjectAudio() → TYPE_SCREEN_CAPTURE 回傳 true
    └─ AudioRecord.Builder().setAudioPlaybackCaptureConfig(config).build()  [AudioRecord.java]
       └─ buildAudioPlaybackCaptureRecord()
          ├─ 建立全新 AudioMix (ROUTE_FLAG_LOOP_BACK | ROUTE_FLAG_RENDER)
          ├─ 建立全新 AudioPolicy (全新 IAudioPolicyCallback Binder token)，setMediaProjection(mp)
          ├─ AudioManager.registerAudioPolicyStatic(audioPolicy)
          │  └─ AudioService.registerAudioPolicy() → isPolicyRegisterAllowed() → canProjectAudio(projection)
          │     ├─ (a) projectionService.isCurrentProjection(projection)  ← 只驗 mProjectionToken.equals(token)！
          │     ├─ (b) projection.canProjectAudio()                       ← 只驗 mType！
          │     └─ ※ 完全不呼叫 projection.isValid()！不驗 5 分鐘逾時！不增 mCountStarts！
          ├─ new AudioPolicyProxy(...)
          │  ├─ 向 mProjection 註冊內部 UnregisterOnStopCallback
          │  └─ connectMixes() 註冊至原生 AudioPolicyMixCollection
          ├─ audioPolicy.createAudioRecordSink(audioMix) → 內部源 AUDIO_SOURCE_REMOTE_SUBMIX
          └─ record.unregisterAudioPolicyOnRelease(audioPolicy)

[5] 第 N 次錄音結束：App 呼叫 audioRecord.stop() + audioRecord.release()（不呼叫 mediaProjection.stop()）
    └─ AudioRecord.release()  [AudioRecord.java]
       └─ AudioManager.unregisterAudioPolicyAsyncStatic(mAudioCapturePolicy)  [oneway 非同步]
          └─ AudioService.AudioPolicyProxy.release()
             ├─ mProjection.unregisterCallback(mProjectionCallback)
             ├─ removeMixes() 移除原生 loopback mix
             └─ ※ 不呼叫 mProjection.stop()！mProjectionGrant 保持存活（isCurrentProjection == true）！
```

**關鍵 AOSP 原始碼逐檔佐證（均於 2026-12-30 直接檢核）**：

| AOSP 檔案與符號 | 核實分支 | 關鍵實作事實 | 原始碼參考 URL |
| :--- | :--- | :--- | :--- |
| `MediaProjectionManagerService.java` → `MediaProjection.isValid()` | `android14-release`、`android15-release`、`android16-release`、`main` | 僅在 `isValid()` 內檢查 `!hasTimedOut`（5 分鐘）`&& (mCountStarts <= 1) && (mVirtualDisplayId == INVALID_DISPLAY)`，違規時呼叫 `mProjectionGrant.stop(STOP_ERROR)` 並拋 `SecurityException`。 | https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/media/projection/MediaProjectionManagerService.java |
| `DisplayManagerService.java` → `createVirtualDisplayInternal()` | `main` | 全系統檢查 `projection.isValid()` 的呼叫點位於建立 `VirtualDisplay` 流程（約 L1845）；純音訊路徑不經此處。 | https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/display/DisplayManagerService.java |
| `AudioPlaybackCaptureConfiguration.java` → `Builder(MediaProjection)` | `main` | 僅呼叫 `projection.getProjection().canProjectAudio()`，無狀態鎖定或單次標記。 | https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/media/java/android/media/AudioPlaybackCaptureConfiguration.java |
| `AudioRecord.java` → `buildAudioPlaybackCaptureRecord()` & `release()` | `main` | `build()` 每次新建 `AudioPolicy` 並呼叫 `registerAudioPolicyStatic()`；`release()` 呼叫 `unregisterAudioPolicyAsyncStatic()` 釋放該次 policy，不觸碰 `MediaProjection.stop()`。 | https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/media/java/android/media/AudioRecord.java |
| `AudioService.java` → `canProjectAudio()` & `AudioPolicyProxy.release()` | `android14-release`、`android15-release`、`android16-release`、`main` | 四個分支完全一致：`canProjectAudio()` 僅驗 `isCurrentProjection(projection)` 與 `projection.canProjectAudio()`；`AudioPolicyProxy.release()` 僅 `unregisterCallback` 與移除 mixes。 | https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/audio/AudioService.java |

**工程實作細節注意**：
- **非同步註銷競態**：`AudioRecord.release()` 走的是 `oneway` 非同步 `unregisterAudioPolicyAsyncStatic()`。雖然每次新建 `AudioPolicyProxy` 都會配發新遞增編號（`mAudioPolicyCounter++`）與獨立 `mDeviceAddress`，一般不會在 `AudioPolicyMixCollection::registerMix()` 衝突，但兩次啟停之間仍應避免毫秒級連點並於實機驗證快速 stop → start（例如間隔 200ms 與 2s）。
- **單一實例絕不可同時「既做純音訊待命又做 `createVirtualDisplay()`」**：一旦呼叫 `createVirtualDisplay()`，除第 2 次呼叫必拋 `SecurityException` 外，`mVirtualDisplayId` 也不再是 `INVALID_DISPLAY`，會立刻喪失 `MediaProjectionStopController` 鎖屏豁免並受 5 分鐘 `isValid()` 檢查約束。

---

### 2.2 零音訊採集可見待命（Zero-Capture Visible Standby）之合法性與合規分析

設想模式：使用者於前景主動點擊「開啟可見待命」→ 完成一次 `MediaProjection` 授權 → 啟動 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`（**不加 `MICROPHONE`**）→ 取得 live `MediaProjection` 並立即 `registerCallback()` → **待命期間完全不建立 `AudioRecord`、不開啟麥克風、不讀 PCM、不做 pre-roll / 環形緩衝、不建立 `VirtualDisplay`**。

| 檢核面向 | 評估結果 | 依據與細節 | 證據等級 |
| :--- | :--- | :--- | :---: |
| **技術合法性（AOSP FGS + MediaProjection）** | **合法** | 只要 UID 持續持有 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` FGS 且未收到 `onStop()`，`MediaProjectionManagerService.handleForegroundServicesChanged()` 會維持該 token 有效；`mediaProjection` FGS 截至 Android 16 **無 6 小時硬性 timeout**（6 小時限制僅套用 `dataSync` 與 `mediaProcessing`）。 | `E1-DOC` / `E1-AOSP` |
| **隱私與零採集保證** | **完全符合零採集** | 待命期間不呼叫 `AudioRecord`、不觸發 `OP_RECORD_AUDIO`（不會亮綠色麥克風隱私點）、不觸發 `OP_RECORD_AUDIO_OUTPUT`、記憶體內零音訊樣本（無 pre-roll）。 | `E1-AOSP` |
| **使用者可見性與系統指示器** | **強制高度可見** | 1. App 端必顯示 `FOREGROUND_SERVICE_IMMEDIATE` 持續通知（清楚寫明「待命準備中・目前未採集任何音訊」，提供「開始錄音」「結束待命」兩鈕）。<br>2. **Android 16 SystemUI 重要新行為**：查核 `android16-release` 與 `main` 之 `MediaProjectionManagerRepository.kt`（L160–L171）與 `MediaProjectionChipInteractor.kt`（L68–L78），啟用 `Flags.statusBarShowAudioOnlyProjectionChip()` 後，即便**無 `VirtualDisplay`**，只要呼叫 `getMediaProjection()` 觸發 `OnStart`，SystemUI 即刻進入 `MediaProjectionState.Projecting.NoScreen` 並在狀態列顯示 **純音訊投影晶片（`ContentType.Audio`）**，使用者隨時可點晶片中止待命！ | `E1-AOSP` / `E4-DEV` |
| **由待命合法進入錄音（含麥克風 `MICROPHONE` FGS 升級）** | **僅於使用者主動互動時合法** | 依 [Restrictions on starting a foreground service from the background](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)（查核 2026-12-30）：`RECORD_AUDIO` 為 while-in-use 權限，**禁止**從背景靜默升級啟動 `FOREGROUND_SERVICE_TYPE_MICROPHONE`（拋 `SecurityException`）。但官方明列 **「The service starts by interacting with a notification」** 與前景 Activity 為 while-in-use 明確豁免。故使用者點擊待命通知上的「開始錄音」動作鈕（或切回前景 App 按「開始錄音」），即可合法將 FGS 升級為 `MEDIA_PROJECTION \| MICROPHONE` 並以同一個 live `MediaProjection` 建立 `AudioRecord`；錄音結束時關閉 `AudioRecord` 並將 FGS 降回僅 `MEDIA_PROJECTION` 待命。**（此「通知按鈕原地升級再降回」流程於 One UI Android 15/16 需實機驗證！）** | `E1-DOC` / `E4-DEV` |
| **Google Play 政策與產品誠實度風險** | **有條件合規（須有界限）** | 依 [Foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types)，Play Console 審查要求 `mediaProjection` FGS 須對應使用者明確發起且持續預期之工作階段。設計上必須為**使用者手動開啟、具明確待命上限/閒置自動關閉選項（例如 30/60 分鐘或自訂）且隨時可一鍵關閉的「通話待命工作階段」**，絕不可做成開機自啟、無期限常駐背景掛機服務。 | `E1-DOC` |

---

### 2.3 終止 live `MediaProjection` 的完整事件清單與嚴禁重用清單

#### A. 所有會終止 live `MediaProjection`（觸發 `onStop()` 或失效）的事件（AOSP 全量盤點）

| 終止事件 | AOSP `StopReason` / 來源 | 純音訊待命（無 `VirtualDisplay`）是否受影響？ | 備註與證據等級 |
| :--- | :--- | :---: | :--- |
| **App 主動停止** | `STOP_HOST_APP`（`mediaProjection.stop()`） | **必定終止** | 使用者按「結束待命」時應主動呼叫。（`E1-DOC`） |
| **狀態列停止晶片 / 系統 UI 停止** | `STOP_PRIVACY_CHIP` / `STOP_USER` | **必定終止** | Android 15 QPR1+ 顯示晶片；Android 16 具純音訊晶片（`ContentType.Audio`）。（`E1-DOC` / `E1-AOSP`） |
| **其他 App 或系統錄影/投屏啟動投影** | `STOP_NEW_PROJECTION`（`startProjectionLocked()`） | **必定終止** | 系統全域僅容許單一 `mProjectionGrant` 槽位，開啟 Samsung 螢幕錄影、Smart View、Google Meet 分享畫面皆會立刻踢掉待命。（`E1-AOSP`） |
| **切換至無線顯示器路由** | `STOP_NEW_MEDIA_ROUTE`（`ROUTE_TYPE_REMOTE_DISPLAY`） | **必定終止** | `MediaRouterCallback.onRouteSelected()` 主動停掉投影。（`E1-AOSP`） |
| **失去 `mediaProjection` FGS** | `STOP_FOREGROUND_SERVICE_CHANGE` | **必定終止** | `handleForegroundServicesChanged()` 監控該 UID 若無任何運行中的 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` FGS 即強制停機。（`E1-AOSP`） |
| **螢幕鎖定（Keyguard locked）** | `STOP_REASON_KEYGUARD` → `STOP_DEVICE_LOCKED`（`MediaProjectionStopController.java`） | **AOSP 豁免但 OEM 未必豁免（高風險！）** | 查核 `android16-release` & `main` 之 `MediaProjectionStopController.java#L171`：`if (!forStart && projectionGrant.getVirtualDisplayId() == Display.INVALID_DISPLAY) return true;`（已啟動且無 `VirtualDisplay` 豁免）。**但此豁免非公開 API 承諾！**官方文件寫明 Android 15 QPR1+ 鎖屏自動停止投影；且**在已鎖屏狀態下禁止啟動**（`forStart == true` 不豁免）。Samsung One UI 7/8 是否移除該豁免列為**必測項目**。（`E1-DOC` / `E1-AOSP` / `E4-DEV`） |
| **電話掛斷（Android 16 防詐保護）** | `STOP_REASON_CALL_END`（`MediaProjectionStopController.java` + `Flags.stopMediaProjectionOnCallEnd()` / `showStopDialogPostCallEnd()`） | **AOSP 雙重豁免，但 OEM 需實測** | 僅當 `TelecomManager.isInCall()` 由真轉假、**且**投影是在該通電話開始**之後**建立（`createTime >= mLastCallStartTimeMillis`）、**且**具備 `VirtualDisplay` 時才會觸發停止或彈出結束確認框。純音訊待命（`INVALID_DISPLAY`）與「通話前已建立待命」在 AOSP 均豁免，但 One UI 行為仍須實機驗證。（`E1-AOSP` / `E4-DEV`） |
| **多使用者切換** | `STOP_USER_SWITCH`（`onUserSwitching`） | **必定終止** | 切換使用者或鎖定 Private Space 立即停止。（`E1-AOSP`） |
| **進程被系統回收 / 崩潰 / 使用者強制停止 / 撤銷權限** | `STOP_TARGET_REMOVED`（Binder `linkToDeath`） | **必定終止** | 三星 One UI「深度休眠／省電管理」若殺掉背景 FGS 進程，Binder 死亡立即終止投影。（`E1-AOSP`） |
| **裝置重開機** | 進程與系統服務重置 | **必定終止** | 記憶體 token 永久失效，且 Android 15 禁止 `BOOT_COMPLETED` 啟動 `mediaProjection` / `microphone` FGS。（`E1-DOC`） |

#### B. 絕對不可重用舊 Intent / Token 的情況（硬性合規紅線）

1. **絕對不可快取或重複使用 `createScreenCaptureIntent()` 回傳之 `resultData`（`Intent`）**：對同一 `resultData` 呼叫 `getMediaProjection()` 第 2 次在 Android 14+（`targetSdk >= 34`）屬明文違規，將遞增 `mCountStarts > 1` 並由系統封鎖或於驗證時拋 `SecurityException`。
2. **收到 `MediaProjection.Callback.onStop()` 之後絕對不可繼續沿用該實例**：一旦收到 `onStop()`，`isCurrentProjection()` 即為 `false`，再呼叫 `AudioRecord.Builder().setAudioPlaybackCaptureConfig(...).build()` 會因 `AudioService.canProjectAudio()` 失敗而拋出 `UnsupportedOperationException("Error: could not register audio policy")`；必須立即釋放並標記待命結束，下次需要時重走前端 `createScreenCaptureIntent()`。
3. **呼叫 `mediaProjection.stop()` 後、進程重啟後、重開機後、使用者切換後**：一律不可重用任何既有參照或 Parcel 資料，必須由使用者於前景重新互動授權。
4. **絕對不可對同一 `MediaProjection` 呼叫 `createVirtualDisplay()` 超過一次**（且在路線 D 純音訊待命中應**完全禁止呼叫 `createVirtualDisplay()`**）。

---

## 3. 任務二：Alpha.1 手動 LINE 錄音失敗排查與公開音訊 API 全盤核實

### 3.1 `v0.1.0-alpha.1` 程式碼唯讀審計（`E2-CODE`）

經唯讀檢視 [DiagnosticCaptureService.kt](../../app/src/main/java/com/hmy0901/yuacallrecorder/audio/DiagnosticCaptureService.kt)、[AudioDiagnosticsMonitor.kt](../../app/src/main/java/com/hmy0901/yuacallrecorder/audio/AudioDiagnosticsMonitor.kt)、[MainActivity.kt](../../app/src/main/java/com/hmy0901/yuacallrecorder/MainActivity.kt)、[HomeScreen.kt](../../app/src/main/java/com/hmy0901/yuacallrecorder/ui/screens/HomeScreen.kt)、[RecordingsScreen.kt](../../app/src/main/java/com/hmy0901/yuacallrecorder/ui/screens/RecordingsScreen.kt) 與 [LineCallNotificationListener.kt](../../app/src/main/java/com/hmy0901/yuacallrecorder/notifications/LineCallNotificationListener.kt)，逐項核對結果如下：

| 審計項目 | Alpha.1 現行實作位置 | 核對結果 | 關鍵問題與風險 |
| :--- | :--- | :---: | :--- |
| **啟動順序** | `MainActivity.kt#L166-L185`、`DiagnosticCaptureService.kt#L370-L499` | **部分正確（含重大競態隱患）** | 全螢幕路徑依序為：授權 → `startForeground()` → 檢查 `RECORD_AUDIO` → `getMediaProjection()` → 立即 `registerCallback()`，合乎 Android 14–16 規範。<br>**重大隱患（Single App 競態）**：`MainActivity.kt#L1060` 呼叫無參數 `createScreenCaptureIntent()`（預設「單一應用程式」）。查核 AOSP `MediaProjectionAppSelectorActivity.kt#L184-L193`：使用者選「單一應用程式 → LINE」時，系統會**先啟動 LINE 到前景並等其視窗就緒，才回傳 `RESULT_OK`**！此時 `MainActivity` 已退至背景，緊接著 `DiagnosticCaptureService.kt#L372` 請求 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION \| FOREGROUND_SERVICE_TYPE_MICROPHONE` 可能因 `RECORD_AUDIO` while-in-use 檢查拋 `SecurityException`（`START_FOREGROUND_FAILED`），而且**完全不寫入 `manifest.json`**！ |
| **FGS Type 與 Manifest** | `AndroidManifest.xml#L42-L46`、`DiagnosticCaptureService.kt#L1285-L1290` | **正確** | 宣告 `mediaProjection\|microphone` 及對應權限；依 `CaptureMode` 傳遞精確子集；設定 `FOREGROUND_SERVICE_IMMEDIATE`、`setDeleteIntent()`、不偽裝 `CallStyle`、覆寫雙版本 `onTimeout()`。 |
| **`AudioPlaybackCaptureConfiguration`** | `DiagnosticCaptureService.kt#L687-L692` | **核心正確，診斷可加強** | 已正確呼叫 `addMatchingUsage(USAGE_MEDIA)`、`addMatchingUsage(USAGE_GAME)`、`addMatchingUsage(USAGE_UNKNOWN)` 並呼叫 `excludeUid(Process.myUid())` 排除自身 UID；未違規加入 `USAGE_VOICE_COMMUNICATION`。<br>**可補強處**：(1) 未呼叫 `AudioRecord.Builder.setContext(this)`（API 31+ 建議傳遞 `AttributionSource`）；(2) 未將 `playbackTrack.audioRecord.audioSessionId` 納入 `AudioDiagnosticsMonitor` 觀察或記錄 `getRoutedDevice()`；(3) 捕捉例外僅記 `t.javaClass.simpleName`，丟失安全診斷資訊（如是否為 `could not register audio policy`）。 |
| **`AudioRecord`：`MIC` vs `VOICE_COMMUNICATION`** | `DiagnosticCaptureService.kt#L588-L599` | **預設安全，缺受控對照入口** | 預設嚴格使用 `MediaRecorder.AudioSource.MIC`（未預設使用具破壞通話風險之 `VOICE_COMMUNICATION`）。<br>**缺口**：UI 未提供受警示保護的來源對照入口（如 `MIC` vs `VOICE_RECOGNITION` vs `UNPROCESSED`），亦未記錄 `AudioRecord.getRoutedDevice()` 與 `activeRecordingConfiguration` 的 `effects` / `clientEffects`。 |
| **錯誤／靜音／失敗回報是否足夠** | `MainActivity.kt#L506-L540`、`HomeScreen.kt#L74-L185`、`RecordingsScreen.kt#L105-L180` | **明顯不足（五大診斷盲區）** | 1. **內建播放器永遠只播 `mic.wav`**（`MainActivity.kt#L514`）：在 `DUAL_DIAGNOSTIC` 中只要 `mic.wav > 44B` 就播 `mic.wav`，無法在 App 內播放 `playback.wav`！若 `mic.wav` 被靜音全零而 `playback.wav` 有聲，使用者點播放只聽見靜音。<br>2. **紀錄頁不顯示逐軌診斷數據**（`RecordingsScreen.kt#L113-L125`）：只印 `failureCode`（靜音時為「無」），未呈現 Mic/Playback 各自之 `signalStatus`、RMS/Peak、`zeroSampleRatio`、`isClientSilencedEverTrue`、`audioModeObserved`、`commDeviceType`、`activePlaybackUsages` 與 `events` 時間軸。<br>3. **`START_FOREGROUND_FAILED` 零紀錄且狀態文字誤導**：`MainActivity.kt#L176` 先顯示「已啟動診斷服務」，若 Service 端 `startForeground()` 失敗直接 `stopSelf()`，不寫 `manifest.json`，使用者只覺「沒錄到」。<br>4. **即時診斷停機即消失＋印原始整數**（`HomeScreen.kt#L165-L166`）：直接印 `audioMode?.toString()`（如 `3`）而非 `MODE_IN_COMMUNICATION`。<br>5. **`PLAYBACK_ONLY` 權限文案矛盾**（`HomeScreen.kt#L74,L137` vs `MainActivity.kt#L1068`）：UI 誤稱 `PLAYBACK_ONLY` 不需麥克風權限，但實際 `MainActivity` 與 `DiagnosticCaptureService` 均強制檢查 `RECORD_AUDIO`（註：Android 14/15 `ServiceUtilities.cpp` 確實對 `REMOTE_SUBMIX` 檢查 `RECORD_AUDIO`，Android 16 才改為 `isRecordOpRequired == false` 走 `OP_RECORD_AUDIO_OUTPUT`，但公開 `av-capture` 契約仍要求 `RECORD_AUDIO`，故應修正 UI 文案為「所有模式均需 `RECORD_AUDIO`」）。 |
| **為何 LINE 來電未自動錄音** | `LineCallNotificationListener.kt#L27-L69` | **合規邊界＋過濾條件嚴苛** | 1. Android 14–16 禁止從 NLS 背景自動啟動 `microphone`/`mediaProjection` FGS（`BLOCKED`）。<br>2. `LineCallNotificationListener` 刻意只發送「需手動點擊之提示通知」，且嚴格要求同時滿足：開啟 NLS＋開啟候選提示＋精確聯絡人規則＋`EXTRA_TEMPLATE == CallStyle`＋`EXTRA_CALL_TYPE == CALL_TYPE_INCOMING`＋單一 `Person`。任一條件不符（特別是 LINE 未必採標準 `CallStyle` 或 `CALL_TYPE_INCOMING`）即完全靜默不提示。 |

---

### 3.2 Alpha.1「手動 LINE 錄音未成功」五大可能根因推演（對應目前缺失之診斷明細）

由於使用者回報尚無 `manifest.json` 診斷明細，結合上述程式碼審計與 AOSP 原始碼，手動 LINE 錄音「未成功」極可能落入以下五種情境之一（或疊加）：

1. **情境 A（最可能 — 平台雙重阻斷，Level 4 雙軌全零）**：
   - **遠端 `playback.wav` 全零**：LINE 語音通話採用 `USAGE_VOICE_COMMUNICATION`（或設定 `allowAudioPlaybackCapture="false"` / `ALLOW_CAPTURE_BY_SYSTEM` / `NONE`），在 AOSP `AudioPolicyMix.cpp#L430-L448` 被強制排除於 `LOOP_BACK | RENDER` 混音之外。
   - **本地 `mic.wav` 全零**：LINE 通話將音訊模式切至 `MODE_IN_COMMUNICATION` 並開啟 `AudioSource.VOICE_COMMUNICATION`（隱私敏感 `AUDIO_FLAG_CAPTURE_PRIVATE`）。依 AOSP `AudioPolicyService.cpp#L968-L1088`，`AudioSource.MIC` 同時輸給 `isSensitiveActive` 與 `isInCommunication` 仲裁規則，被框架靜默塞零（`isClientSilenced() == true`）。
2. **情境 B（啟動即失敗且無痕 — Single App 授權切換致 `START_FOREGROUND_FAILED`）**：
   - 若使用者於 `MediaProjection` 視窗保留 Android 14–16 預設的「單一應用程式」並選 LINE，`MediaProjectionAppSelectorActivity` 先把 LINE 拉到頂層，再回傳結果給已退至背景的 `MainActivity`，導致 `DiagnosticCaptureService` 啟動 `FOREGROUND_SERVICE_TYPE_MICROPHONE` 時觸發 while-in-use `SecurityException` 而直接 `stopSelf()`，沒有留下任何錄音項目。
3. **情境 C（單方有聲但使用者認定「未成功」— Level 2 + 內建播放器盲區）**：
   - 若 One UI 容許本地 `MIC` 但遠端無聲（`Level 2-Local`），使用者回放只聽到自己聲音而認定「LINE 錄音失敗」；或者若遠端意外有聲但本地 `MIC` 被靜音（`Level 2-Remote`），因 `MainActivity.kt#L514` 永遠只播 `mic.wav`，使用者點播放只聽見全靜音！
4. **情境 D（投影提前終止 — `PROJECTION_STOPPED` 連帶中止整場）**：
   - 開始錄音後切回 LINE 通話，若貼耳息屏／鎖屏（OEM 終止無螢幕投影）或誤觸狀態列停止晶片，`MediaProjection.Callback.onStop()` 會直接呼叫 `requestShutdown(PROJECTION_STOPPED)`（`DiagnosticCaptureService.kt#L495`），將整場（含 `micTrack`）立刻中止，可能只留下 0–2 秒的 `partial` 檔。
5. **情境 E（授權流程混亂／取消或空間寫檔失敗）**：
   - 誤按「授權本次系統音訊擷取」與「開始診斷錄音」造成重複跳窗取消，或儲存空間不足 `MIN_RESERVE_BYTES + 60s`（約 69 MiB）導致 `INSUFFICIENT_STORAGE`。

---

### 3.3 Android 公開音訊 API 候選全盤評核（合法候選 vs 框架阻斷不可行）

| API / 技術候選 | 權限與前提 | 合法性 / 狀態 | AOSP 機制與對 LINE 通話之實際能力邊界 | 來源與證據等級 |
| :--- | :--- | :---: | :--- | :--- |
| **`AudioPlaybackCaptureConfiguration`**（`USAGE_MEDIA \| GAME \| UNKNOWN`，`excludeUid(myUid)`） | `RECORD_AUDIO` + live `MediaProjection` + `mediaProjection` FGS + 同 User Profile | 媒體：`IMPLEMENTABLE_UNVERIFIED`（控制組）；<br>LINE VoIP 遠端：**`BLOCKED`**（規則層） / 邊緣假設 `IMPLEMENTABLE_UNVERIFIED` | 唯一免 Root 公開內部播放擷取 API。AOSP `AudioPolicyService.cpp#L1092-L1094` 中 `AUDIO_SOURCE_REMOTE_SUBMIX` 屬 `isVirtualSource`，**不受**一般麥克風併發靜音影響；但 `AudioPolicyMix.cpp#L430-L448` 嚴格禁止擷取 `USAGE_VOICE_COMMUNICATION`、`ALLOW_CAPTURE_BY_SYSTEM`/`NONE` 及 manifest `false`。只有當 LINE 實機未使用 `VOICE_COMMUNICATION` 且未設禁止政策（極低機率）才可能擷取到遠端。 | [av-capture](https://developer.android.com/media/platform/av-capture)<br>`AudioPolicyMix.cpp`<br>`E1-DOC` / `E1-AOSP` |
| **`AudioRecord` + `AudioSource.MIC` / `DEFAULT`**（預設本地軌） | `RECORD_AUDIO` + `microphone` FGS | 無通話：`IMPLEMENTABLE_UNVERIFIED`；<br>LINE `MODE_IN_COMMUNICATION` 期間：**`BLOCKED`**（AOSP 規則） / OEM 差異 `IMPLEMENTABLE_UNVERIFIED` | 合法公開 API。在 AOSP `AudioPolicyService.cpp#L1035-L1088` 中，兩個一般 App 永遠不可同時收麥克風；只要存在 `isSensitiveActive`（如 LINE 開 `VOICE_COMMUNICATION`）或 `isInCommunication`，非特權 `MIC` 即遭靜音（`isClientSilenced() == true`，回傳全零 PCM）。 | [Sharing audio input](https://developer.android.com/media/platform/sharing-audio-input)<br>`AudioPolicyService.cpp`<br>`E1-DOC` / `E1-AOSP` |
| **`AudioRecord` + `VOICE_RECOGNITION` / `UNPROCESSED` / `VOICE_PERFORMANCE`** | `RECORD_AUDIO` + `microphone` FGS | 與 `MIC` 同（標準 AOSP **`BLOCKED`**；OEM 對照 `IMPLEMENTABLE_UNVERIFIED`） | 皆為非隱私敏感公開來源。在 AOSP 併發仲裁與 `MIC` 相同（會輸給通話方）；差異在於 DSP 前處理（AEC/NS/AGC 開關），僅適合在「確認未被靜音」時作音質/回音對照。 | [MediaRecorder.AudioSource](https://developer.android.com/reference/android/media/MediaRecorder.AudioSource)<br>`E1-DOC` |
| **`AudioRecord` + `VOICE_COMMUNICATION` / `CAMCORDER`**（受警示保護之實驗對照，**禁作預設**） | `RECORD_AUDIO` + `microphone` FGS | **`BLOCKED`**（對無損雙向錄音不可行；僅可作受控破壞性診斷驗證） | 預設帶 `AUDIO_FLAG_CAPTURE_PRIVATE`。查核 `AudioPolicyService.cpp#L971-L1068`：若 LINE 直接持有 `mPhoneStateOwnerUid`，LINE 仍勝出；**但註解 `TODO: b/339112720` 揭露若 VoIP App 透過 Telecom 管理通話使 `mPhoneStateOwnerUid == AID_SYSTEM`，則後啟動的 `VOICE_COMMUNICATION` 會反向搶走並靜音 LINE 麥克風，導致對方完全聽不見本地語音！**絕不可作為正式模式。 | `AudioPolicyService.cpp#L1055-L1068`<br>[Sharing audio input](https://developer.android.com/media/platform/sharing-audio-input)<br>`E1-DOC` / `E1-AOSP` |
| **擴音聲學耦合（Speakerphone + `MIC`）** | 同 `MIC` | 若 `MIC` 未被靜音則屬 **Level 3（誠實降級）**；若 `MIC` 亦遭靜音則 **`BLOCKED`** | 若實機確認 `playback.wav` 無遠端而擴音下 `mic.wav` 錄到空氣耦合遠端語音，必須嚴格標示為 **Level 3（擴音環境收音）**，嚴禁冒充 Level 1 雙向數位音訊。 | `E1-DOC` / `E4-DEV` |
| **被動環境診斷 API**（`OnModeChangedListener`、`OnCommunicationDeviceChangedListener`、`AudioPlaybackCallback`、`AudioRecordingCallback`、`AudioRecord.getRoutedDevice()`） | 無特殊特權（Android 12+ 公開 API） | **`IMPLEMENTABLE_UNVERIFIED`**（已部分實作，待補 UI 與摘要） | 專用於釐清失敗原因（不請求 Audio Focus、不錄音）。注意：非特權 App 取得之 `AudioPlaybackConfiguration` / `AudioRecordingConfiguration` 已匿名化（剝離 UID/PID，`ALLOW_CAPTURE_BY_SYSTEM` 映射為 `NONE`），且不得呼叫 API 36 棄用之 `getAudioDeviceInfo()`（應改用 API 34+ `getAudioDeviceInfos()`）。 | [AudioPlaybackConfiguration](https://developer.android.com/reference/android/media/AudioPlaybackConfiguration)<br>`E1-DOC` |
| **`AudioPlaybackCaptureConfiguration.addMatchingUsage(USAGE_VOICE_COMMUNICATION)`** | 系統特權 `CAPTURE_VOICE_COMMUNICATION_OUTPUT` | **`BLOCKED`** | `AudioService.java#L13524-L13530` 強制檢查系統權限，第三方 App 呼叫 `AudioRecord.Builder.build()` 直接拋 `UnsupportedOperationException("Error: could not register audio policy")`。 | `AudioService.java`<br>`E1-DOC` / `E1-AOSP` |
| **`AudioSource.VOICE_CALL` / `VOICE_DOWNLINK` / `VOICE_UPLINK` / `REMOTE_SUBMIX`（直接建立）** | 系統特權 `CAPTURE_AUDIO_OUTPUT` | **`BLOCKED`** | 官方明文「Not for use by third-party applications.」；直接建立必拋 `UnsupportedOperationException`。另 `VOICE_RECALL` 常數在公開 SDK 不存在。 | [Manifest.permission](https://developer.android.com/reference/android/Manifest.permission)<br>`E1-DOC` |
| **`AudioRecord.Builder.setCallRedirectionMode()` / `AudioManager.registerAudioPolicy()`** | `@hide` / `@SystemApi` + `CALL_AUDIO_INTERCEPTION` / `MODIFY_AUDIO_ROUTING` | **`BLOCKED`** | 非公開 API 且需系統簽章特權權限，嚴禁反射或呼叫。 | `AudioRecord.java#L815-L868`<br>`E1-AOSP` |
| **Telecom API（`InCallService` / `CallRedirectionService` / `CallScreeningService`）** | 需預設電話角色或僅供電信路由控制 | **`NOT_APPLICABLE`** / **`BLOCKED`** | 不提供第三方 App 存取原始通話音訊 PCM 串流，且 LINE VoIP 非可由第三方接管音訊之電信通話。 | [Telecom](https://developer.android.com/develop/connectivity/telecom)<br>`E1-DOC` |
| **`android.media.audiofx.Visualizer`（全域 `sessionId = 0`）** | `RECORD_AUDIO`（且 `sessionId = 0` 跨 App 具嚴格限制） | **`BLOCKED`** / **`NOT_APPLICABLE`** | 設計為低解析度 8-bit 波形/FFT 視覺化（非保真音訊錄製 API），且 Android 9+ 對全域輸出混音與通話路徑存取受限／不保證覆蓋通訊串流。 | [Visualizer](https://developer.android.com/reference/android/media/audiofx/Visualizer)<br>`E1-DOC` |
| **禁止越界清單**（靜默 FGS、無障礙代點或無障礙錄音、降 `targetSdk`、hidden API、反射私有權限、注入、系統修改、冒充系統 App / `CallStyle`） | 違反平台與專案紅線 | **`BLOCKED`（合規永久禁止）** | Google Play 2026-08-31 起強制 `targetSdk >= 36`，且任何繞過授權或無障礙濫用均違反專案合規紅線。 | [Play Target SDK](https://developer.android.com/google/play/requirements/target-sdk)<br>`E1-DOC` |

---

## 4. 任務三：路線 A / 路線 D 綜合狀態評估、反例、風險與最小實機驗證步驟

### 4.1 路線 A 與路線 D 狀態總評表

| 路線 / 子項 | 評估狀態 | 核心依據 | 證據等級 |
| :--- | :---: | :--- | :---: |
| **路線 A（整體）：Android 公開 API 實現 LINE 雙向數位錄音（Level 1）** | **`BLOCKED`**（規則層）；實機最終歸因診斷為 **`IMPLEMENTABLE_UNVERIFIED`** | AOSP 雙重硬阻斷（`AudioPolicyMix` 封鎖 `USAGE_VOICE_COMMUNICATION` + `AudioPolicyService` 於 `MODE_IN_COMMUNICATION` 靜音第三方 `MIC`）。需先修復 Alpha.1 診斷盲區，以實機數據確認 S25 Ultra / One UI 與現行 LINE 是否完全落入此阻斷。 | `E1-DOC` / `E1-AOSP` / `E4-DEV` |
| ├ A1：無通話一般媒體控制組（`USAGE_MEDIA` + `MIC`） | **`IMPLEMENTABLE_UNVERIFIED`** | 使用者回饋「看起來正常」，待補收 `manifest.json` 量化指標後方可升級 `VERIFIED`。 | `E1-DOC` / `E3-USER` |
| ├ A2：公開 `AudioPlaybackCapture` 擷取 LINE 遠端下行 | **`BLOCKED`**（若 LINE 用 `USAGE_VOICE_COMMUNICATION` 或 opt-out） | `AudioService.java` + `AudioPolicyMix.cpp` 雙重封鎖；僅剩「LINE 意外採非通訊 usage」之極低機率邊緣假設待實機排雷。 | `E1-DOC` / `E1-AOSP` |
| ├ A3：LINE 通話中併發錄製本地 `MIC` | **`BLOCKED`**（標準 AOSP） | `AudioPolicyService.cpp` 必靜音非特權 `MIC`；改用 `VOICE_COMMUNICATION` 恐靜音 LINE 本身。One UI 客製差異待實測。 | `E1-DOC` / `E1-AOSP` |
| └ A4：NLS 偵測 LINE 來電並背景自動錄音 | **`BLOCKED`**（自動啟動）；點通知開前景提示為 **`IMPLEMENTABLE_UNVERIFIED`** | `RECORD_AUDIO` while-in-use 禁背景啟動、`MediaProjection` 需互動授權；且須實測 LINE 通知是否採 `CallStyle`。 | `E1-DOC` / `E2-CODE` |
| **路線 D（整體）：單次授權 → 零採集可見待命 → 同一 live `MediaProjection` 多次純音訊 `AudioPlaybackCapture`** | **`IMPLEMENTABLE_UNVERIFIED`** | AOSP 14/15/16 原始碼證實內部路徑可行，但非公開 API 明文長期承諾；高度依賴 S25 Ultra / One UI 實測結果；**且無法解決路線 A 的 LINE VoIP 音訊阻斷**。 | `E1-AOSP` / `E4-DEV` |
| ├ D1：無 `VirtualDisplay` 下同實例反覆建／停／釋放／重建 `AudioRecord`（含跨 > 5 分鐘） | **`IMPLEMENTABLE_UNVERIFIED`** | `AudioService.canProjectAudio()` 僅驗 `isCurrentProjection` + `canProjectAudio()`，不呼叫 `isValid()`。 | `E1-AOSP` / `E4-DEV` |
| ├ D2：零音訊採集可見待命（僅 `mediaProjection` FGS，不開麥克風、無 pre-roll） | **`IMPLEMENTABLE_UNVERIFIED`** | 技術合規零採集；Android 16 顯示純音訊狀態列晶片；需測 One UI 省電與晶片行為。 | `E1-DOC` / `E1-AOSP` |
| ├ D3：待命中點通知按鈕原地升級加入 `microphone` FGS 開錄（免跳投影窗） | **`IMPLEMENTABLE_UNVERIFIED`** | 符合官方 while-in-use「互動通知豁免」，待 S25 Ultra 實測升級與錄畢降回不拋例外。 | `E1-DOC` / `E4-DEV` |
| ├ D4：待命狀態跨鎖屏／貼耳息屏／通話結束存活 | **`IMPLEMENTABLE_UNVERIFIED`** | AOSP `MediaProjectionStopController` 對 `INVALID_DISPLAY` 有內部豁免，但非公開承諾，OEM 隨時可能觸發 `onStop()`。 | `E1-AOSP` / `E4-DEV` |
| └ D5：快取 `Intent` 重呼叫 `getMediaProjection()`、`onStop()` 後沿用、或重複 `createVirtualDisplay()` | **`BLOCKED`** | Android 14+ 強制封鎖並拋 `SecurityException` / `UnsupportedOperationException`。 | `E1-DOC` / `E1-AOSP` |

---

### 4.2 關鍵反例與風險矩陣（Counterexamples & Risks）

| 風險 / 反例 | 觸發情境 | 影響程度 | 必須採取的防護措施 |
| :--- | :--- | :---: | :--- |
| **反例 1：OEM（One UI）移除無 `VirtualDisplay` 鎖屏豁免** | 待命中手機自動鎖屏或通話時按電源鍵鎖屏 | **高** | 架構上**絕不可假設待命跨鎖屏不中斷**；必監聽 `onStop()`，一旦觸發立即更新待命狀態與通知為「待命已由系統結束（鎖屏／晶片），需重新授權」。 |
| **反例 2：未來 Android 17+ / QPR 收緊 `AudioService.canProjectAudio()`** | 系統更新改為在 `AudioService` 呼叫 `projection.isValid()` 或強制單次 `AudioRecord` | **高** | 路線 D 必須設計成**可無痛退回（Graceful Fallback）**至單次授權模式：若第 2 次 `AudioRecord.Builder.build()` 拋 `UnsupportedOperationException` / `SecurityException`，立刻偵測、停止舊 `MediaProjection` 並引導使用者重新授權，不卡死。 |
| **反例 3：全域單槽位 `MediaProjection` 搶佔** | 待命中開啟 Samsung 內建螢幕錄影、Smart View、視訊會議分享畫面 | **中** | `STOP_NEW_PROJECTION` 會靜默切斷待命；收到 `onStop()` 後主動標記明確終止原因。 |
| **反例 4：使用者選「單一應用程式」授權導致背景啟動 `microphone` FGS 崩潰** | 預設 `createScreenCaptureIntent()` 選「單一應用程式 → LINE」 | **高（Alpha.1 現存）** | 1. 改採**兩段式／純音訊待命**：首次開啟待命只啟動 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`（不要求同時在背景啟動 `MICROPHONE`）；或對全螢幕診斷評估說明引導。<br>2. 注意：即使傳入 `MediaProjectionConfig.createConfigForDefaultDisplay()`，官方明文警告 OEM 可覆寫 opt-out，因此**服務端必須承受回傳時 Activity 已退至背景的情境**（先以 `MEDIA_PROJECTION` 進前景，再由前景畫面或通知互動按鈕升級 `MICROPHONE`）。 |
| **反例 5：將路線 D 誤宣傳為「解決 LINE 自動雙向錄音」** | 路線 D 成功減少彈窗，但 LINE 遠端與本地仍為全零 | **極高（產品信任風險）** | 必須在 UI 與文件中把「待命免重複授權（路線 D）」與「LINE 音訊是否可被公開 API 擷取（路線 A）」分開呈現，並以三道防偽關卡（耳機隔離、獨立雙軌、通話無損）嚴格把關。 |
| **反例 6：Android 16 純音訊狀態列晶片與電量觀感** | 待命期間狀態列常駐系統投影晶片＋FGS 通知 | **中** | 誠實告知使用者「待命期間系統狀態列會顯示投影圖示，但本 App 未採集任何音訊」，並提供「自動結束待命計時器（如 15/30/60 分鐘）」。 |

---

### 4.3 最小實機驗證步驟（針對 Samsung Galaxy S25 Ultra / Android 15–16 One UI）

> 執行前提：雙方知情同意、非敏感固定片語（本地「蘋果本地測試七號」、遠端「香蕉遠端測試九號」）、**先補齊 Alpha.2 診斷顯示與獨立雙軌播放後執行**，並匯出每筆測試的診斷 ZIP（含 `manifest.json`、`mic.wav`、`playback.wav`）。

#### 實驗組 1：解開 Alpha.1「手動 LINE 錄音未成功」之謎（最小 4 步對照，約 10 分鐘）

1. **M1（媒體控制組基準，必過）**：
   - 無通話狀態，開 YouTube/本機播放器播語音媒體（`USAGE_MEDIA`），以 `DUAL_DIAGNOSTIC`（選「整個螢幕」）錄 10 秒並講本地片語。
   - **檢查**：`playback.wav` 與 `mic.wav` 兩軌各自有聲、RMS > -40 dBFS、`audioMode == MODE_NORMAL`、`isClientSilenced == false`。
2. **M2（授權選項對照 — 驗證 Single App 競態）**：
   - 依序以 `DUAL_DIAGNOSTIC` 分別測試：(a) 選「整個螢幕」啟動；(b) 選「單一應用程式 → LINE」啟動。
   - **觀察**：(b) 是否觸發 `START_FOREGROUND_FAILED:SecurityException`？是否因 AppSelector 先跳 LINE 導致 `MICROPHONE` while-in-use 失敗？
3. **M3（LINE 通話耳機隔離雙軌歸因 — 核心診斷）**：
   - 戴上有線或藍牙耳機（確保擴音關閉），撥通 LINE 測試通話。
   - 依序以「整個螢幕」啟動 `PLAYBACK_ONLY`、`MIC_ONLY`、`DUAL_DIAGNOSTIC` 各錄 15 秒（涵蓋本地獨講 5s → 遠端獨講 5s → 靜默 5s）。
   - **逐軌紀錄 6 個關鍵數字**：
     1. `audioModeObserved`（預期 `MODE_IN_COMMUNICATION` = 3）與 `communicationDeviceType`
     2. `activePlaybackUsages`（確認是否出現 `2` 即 `USAGE_VOICE_COMMUNICATION`）與 `activePlaybackCapturePolicies`
     3. `playback.wav`：獨立播放有無遠端片語？`rmsDbfs` / `peakDbfs` / `zeroSampleRatio` / `errorCode`
     4. `mic.wav`：獨立播放有無本地片語？`rmsDbfs` / `peakDbfs` / `zeroSampleRatio` / `clientSilencedEverTrue`
     5. `terminationReason`（確認是否正常 `USER_STOPPED` 或遭 `PROJECTION_STOPPED` 提早終止）
     6. 對端確認：通話中是否全程清晰聽見本地聲音？
4. **M4（擴音 Level 3 區辨對照，僅當 M3 `mic.wav` 未被靜音時執行）**：
   - 改切擴音模式重跑 `DUAL_DIAGNOSTIC`，若僅 `mic.wav` 錄到遠端而 `playback.wav` 全零，即可確鑿歸類為 **Level 3（擴音聲學耦合）**。

#### 實驗組 2：驗證路線 D「單次授權・可見待命・多次純音訊 `AudioPlaybackCapture`」（最小 5 步，約 15 分鐘）

1. **D-Test 1（連續多次啟停，無 `VirtualDisplay`）**：
   - 授權一次進入可見待命（僅 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`，零採集），**不呼叫 `createVirtualDisplay()`**。
   - 在一般媒體播放下，透過同一 live `MediaProjection` 連續執行 **3 輪**「建立 `AudioPlaybackCapture` + `AudioRecord` → 錄 10 秒 → `stop()` + `release()`（保留 `MediaProjection`）→ 間隔 3 秒 → 下一輪」。
   - **驗收**：3 輪皆**無系統彈窗**、不拋 `SecurityException` / `UnsupportedOperationException`，3 份獨立 `playback.wav` 皆含清晰媒體訊號。
2. **D-Test 2（跨越 5 分鐘 `mDefaultTimeoutMillis` 邊界）**：
   - 維持同一待命靜置 **6 分鐘**（超過 AOSP `mDefaultTimeoutMillis = 5 min`），不中斷 FGS，第 6 分鐘後啟動第 4 輪純音訊擷取。
   - **驗收**：確認 AOSP `canProjectAudio()` 不驗 `isValid()` 在 S25 Ultra 上同樣成立，第 4 輪仍可成功錄音。
3. **D-Test 3（待命中點通知按鈕升級 `MICROPHONE` FGS）**：
   - 待命期間（僅 `MEDIA_PROJECTION`）切到其他 App（例如桌面或瀏覽器），檢查狀態列無綠色麥克風點（並記錄 One UI 是否顯示純音訊投影晶片）。
   - 下拉通知列，點擊待命通知上的「開始雙軌錄音」按鈕（不開主畫面）。
   - **驗收**：確認通知互動豁免能否於 S25 Ultra 成功將 FGS 升級為 `MEDIA_PROJECTION | MICROPHONE` 並同時錄得 Mic + Playback；按「停止錄音」後是否安全降回僅 `MEDIA_PROJECTION` 待命且綠色麥克風點熄滅。
4. **D-Test 4（鎖屏、貼耳息屏與狀態列晶片壓力測試）**：
   - 待命中分別測：(a) 鎖屏 1 分鐘後解鎖再起錄；(b) 通話貼耳距離感測器息屏（未上鎖）；(c) 點擊系統狀態列投影晶片（若有顯示）。
   - **驗收**：精確記錄哪幾種操作觸發 `MediaProjection.Callback.onStop()`，驗證 UI 是否即時切回「待命已結束，需重新授權」且不報假成功。
5. **D-Test 5（Single App vs Entire Screen 音訊範圍確認）**：
   - 授權時選「單一應用程式」vs「整個螢幕」建立純音訊待命，測試切換至其他媒體 App 時 `AudioPlaybackCapture` 是否仍收到音訊或遭 One UI 過濾/中止。

---

## 5. 給 P1（Alpha.2 實作與架構）的具體建議

1. **優先修補 Alpha.1 五大診斷盲區（最高優先，先於或併行於路線 D）**：
   - **獨立雙軌播放**：在 `RecordingsScreen` 提供「播放 Mic 軌」與「播放 Playback 軌」兩顆獨立按鈕（立刻修復 `MainActivity.kt#L514` 永遠只播 `mic.wav` 的盲區）。
   - **App 內完整診斷詳情卡＋一鍵複製無 PII 摘要**：在每筆錄音卡片展開顯示 Mic / Playback 各自之 `signalStatus`、RMS/Peak、`zeroSampleRatio`、`isClientSilencedEverTrue`、`errorCode`，以及 `audioModeObserved`（文字名稱）、`communicationDeviceType`（文字名稱）、`activePlaybackUsages` 摘要與 `events` 時間軸；並將 `START_FOREGROUND_FAILED` 等啟動期失敗同步寫入失敗診斷紀錄，避免零痕跡消失。
   - **修正 `HomeScreen` 矛盾與誤導**：移除 `HomeScreen.kt#L74` 錯誤文案（統一說明 `AudioPlaybackCapture` 依法需 `RECORD_AUDIO`），合併重疊的「授權」與「開始」按鈕，停機後保留「最近一次診斷結果摘要卡」，並把 `audioMode` / `commDeviceType` 轉為可讀文字名稱。
   - **消除 Single App 啟動期 `MICROPHONE` 競態**：`DiagnosticCaptureService` 收到授權結果啟動時，先只以 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` 進入前景，避免在 `MediaProjectionAppSelectorActivity` 已切走前景時請求 `MICROPHONE` 立即崩潰；並補上 `AudioRecord.Builder.setContext(this)` 與記錄 `getRoutedDevice()`。
2. **將路線 D 實作為「受控、透明、可自動退化的『可見待命實驗模式』」**：
   - 獨立實作 `StandbySession` 狀態機：`IDLE` → `STANDBY_ZERO_CAPTURE`（僅 `MEDIA_PROJECTION` FGS＋live `MediaProjection`＋`Callback`，零 `AudioRecord`、零麥克風、無 pre-roll，附閒置自動逾時如 30 分鐘與狀態列/通知一鍵結束）→ `CAPTURING`（透過前景按鈕或通知按鈕互動觸發，建立當次 `AudioRecord`；若含麥克風則藉通知互動豁免升級加掛 `MICROPHONE` FGS）→ 停止錄音僅 `stop()+release()` 當次 `AudioRecord` 並降回 `STANDBY_ZERO_CAPTURE`。
   - **強制自動退化機制**：任一時刻收到 `onStop()` 或重建 `AudioRecord` 拋出 `UnsupportedOperationException`/`SecurityException`，立即釋放 `MediaProjection`、切回 `IDLE`，並以清楚中文顯示系統中止原因（例如「系統因鎖屏／狀態列停止／其他投影終止了待命，下次錄音需重新授權」）。
   - **絕不呼叫 `createVirtualDisplay()`**、絕不快取重用 `resultData` `Intent`。
3. **LINE 來電通知診斷先行（不承諾背景自動錄音）**：
   - 保留 `LineCallNotificationListener`「僅提示、不背景自啟」之合規底線；可增加「僅記結構旗標、零個資／零文字內容」的診斷檢視器（只記錄 `category`、`hasCallStyle`、`callType`、`hasPerson`、`peopleCount`、是否為 group summary），以實機確認 LINE 來電通知格式為何未命中現行條件，再決定是否放寬為 `CATEGORY_CALL` 通用手動提示（仍嚴格不碰個資原文、不自動啟動錄音）。
4. **誠實標示邊界**：在 Alpha.2 UI 明確區分「減少授權彈窗（可見待命實驗）」與「LINE 雙向數位錄音（目前仍受 Android 平台限制、尚未實機證實）」，切勿合併承諾。

---

## 6. 官方文件與 AOSP 參考來源總表（統一查核日期：2026-12-30）

| 編號 | 來源名稱 | URL | 適用平台 / 版本 | 證據等級 |
| :---: | :--- | :--- | :--- | :---: |
| R01 | Android Developers — Media projection 開發指南（更新 2026-12-23） | https://developer.android.com/media/grow/media-projection | Android 5–16（重點 API 34–36） | `E1-DOC` |
| R02 | Android Developers — Capture video and audio playback（`av-capture`，更新 2026-12-24） | https://developer.android.com/media/platform/av-capture | Android 10–16（API 29–36） | `E1-DOC` |
| R03 | Android Developers — Sharing audio input | https://developer.android.com/media/platform/sharing-audio-input | Android 10–16（API 29–36） | `E1-DOC` |
| R04 | Android API Reference — `MediaProjection`（更新 2026-12-17） | https://developer.android.com/reference/android/media/projection/MediaProjection | API 21–36 | `E1-DOC` |
| R05 | Android API Reference — `MediaProjectionManager` | https://developer.android.com/reference/android/media/projection/MediaProjectionManager | API 21–36 | `E1-DOC` |
| R06 | Android API Reference — `AudioPlaybackCaptureConfiguration`（更新 2026-12-17） | https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration | API 29–36 | `E1-DOC` |
| R07 | Android API Reference — `AudioRecord.Builder`（更新 2026-12-17） | https://developer.android.com/reference/android/media/AudioRecord.Builder | API 23–36 | `E1-DOC` |
| R08 | Android API Reference — `MediaRecorder.AudioSource` | https://developer.android.com/reference/android/media/MediaRecorder.AudioSource | API 1–36 | `E1-DOC` |
| R09 | Android API Reference — `Manifest.permission` | https://developer.android.com/reference/android/Manifest.permission | API 1–36 | `E1-DOC` |
| R10 | Android Developers — Foreground service types（更新 2026-12-24） | https://developer.android.com/develop/background-work/services/fgs/service-types | Android 14–16（API 34–36） | `E1-DOC` |
| R11 | Android Developers — Restrictions on starting a foreground service from the background（更新 2026-12-24） | https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start | Android 12–16（API 31–36） | `E1-DOC` |
| R12 | Android Developers — Foreground service timeouts | https://developer.android.com/develop/background-work/services/fgs/timeout | Android 14–16（API 34–36） | `E1-DOC` |
| R13 | Android Developers — Behavior changes: Apps targeting Android 14 / 15 / 16 & All apps | https://developer.android.com/about/versions/14/behavior-changes-14 <br> https://developer.android.com/about/versions/15/behavior-changes-all <br> https://developer.android.com/about/versions/15/behavior-changes-15 <br> https://developer.android.com/about/versions/16/behavior-changes-all <br> https://developer.android.com/about/versions/16/behavior-changes-16 | Android 14–16（API 34–36） | `E1-DOC` |
| R14 | Google Play Target API Level 規範 | https://developer.android.com/google/play/requirements/target-sdk | API 35–36（2026-08-31 起 API 36） | `E1-DOC` |
| R15 | AOSP `MediaProjection.java` & `MediaProjectionManager.java` | https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/media/java/android/media/projection/MediaProjection.java <br> https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/media/java/android/media/projection/MediaProjectionManager.java | AOSP `main`（對應 API 34–36） | `E1-AOSP` |
| R16 | AOSP `MediaProjectionManagerService.java`（已跨 14/15/16/main 四分支核對） | https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/media/projection/MediaProjectionManagerService.java | `android14/15/16-release`, `main` | `E1-AOSP` |
| R17 | AOSP `MediaProjectionStopController.java`（`STOP_REASON_KEYGUARD` / `STOP_REASON_CALL_END` / `INVALID_DISPLAY` 豁免） | https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/media/projection/MediaProjectionStopController.java | `android15-qpr2`, `android16-release`, `main` | `E1-AOSP` |
| R18 | AOSP `DisplayManagerService.java`（`projection.isValid()` 呼叫點） | https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/display/DisplayManagerService.java | AOSP `main` | `E1-AOSP` |
| R19 | AOSP `AudioPlaybackCaptureConfiguration.java`、`AudioRecord.java`、`AudioPolicy.java` | https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/media/java/android/media/AudioPlaybackCaptureConfiguration.java <br> https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/media/java/android/media/AudioRecord.java <br> https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/media/java/android/media/audiopolicy/AudioPolicy.java | AOSP `main` | `E1-AOSP` |
| R20 | AOSP `AudioService.java`（`registerAudioPolicy` / `canProjectAudio` / `AudioPolicyProxy.release`，已跨 14/15/16/main 核對） | https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/audio/AudioService.java | `android14/15/16-release`, `main` | `E1-AOSP` |
| R21 | AOSP `AudioPolicyMix.cpp`、`AudioPolicyService.cpp`、`AudioPolicyInterfaceImpl.cpp`、`ServiceUtilities.cpp` | https://android.googlesource.com/platform/frameworks/av/+/refs/heads/main/services/audiopolicy/common/managerdefinitions/src/AudioPolicyMix.cpp <br> https://android.googlesource.com/platform/frameworks/av/+/refs/heads/main/services/audiopolicy/service/AudioPolicyService.cpp <br> https://android.googlesource.com/platform/frameworks/av/+/refs/heads/main/services/audiopolicy/service/AudioPolicyInterfaceImpl.cpp <br> https://android.googlesource.com/platform/frameworks/av/+/refs/heads/main/media/utils/ServiceUtilities.cpp | `android14/15/16-release`, `main` | `E1-AOSP` |
| R22 | AOSP SystemUI `MediaProjectionManagerRepository.kt`、`MediaProjectionChipInteractor.kt`、`MediaProjectionPermissionActivity.java`、`MediaProjectionAppSelectorActivity.kt` | https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/packages/SystemUI/src/com/android/systemui/mediaprojection/data/repository/MediaProjectionManagerRepository.kt <br> https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/packages/SystemUI/src/com/android/systemui/statusbar/chips/mediaprojection/domain/interactor/MediaProjectionChipInteractor.kt <br> https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/packages/SystemUI/src/com/android/systemui/mediaprojection/appselector/MediaProjectionAppSelectorActivity.kt | `android15/16-release`, `main` | `E1-AOSP` |
