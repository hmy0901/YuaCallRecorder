# YuaCallRecorder P0 技術可行性研究總結

- **專案**：YuaCallRecorder（`com.hmy0901.yuacallrecorder`）`v0.1.0-alpha.1`（`versionCode = 10001`）
- **目標裝置**：Samsung Galaxy S25 Ultra（優先，Android 15/16 / One UI 7+），免 Root、免 ADB、免 Shizuku、不注入 LINE、不呼叫隱藏 API、不濫用 `AccessibilityService`
- **查閱與整合日期**：2026-12-30
- **本機驗證狀態**：目前無連接 S25 Ultra 實機；本報告所有「實機行為」均標記為「**待實機驗證**」，不可視為已完成實機證實。

> **原始分項研究報告**：
> - [p0-neon-android-audio.md](research/p0-neon-android-audio.md)（AGY Neon `gemini-4-neon` xhigh）
> - [p0-codex-oem-line.md](research/p0-codex-oem-line.md)（Codex `gpt-6.2-sol` high）
> - [p0-copilot-notifications-ux.md](research/p0-copilot-notifications-ux.md)（Copilot `auto`）
> - [p0-opencode-toolchain-update.md](research/p0-opencode-toolchain-update.md)（OpenCode `opencode/deepseek-v4.1-flash-free` high）

---

## 1. 核心結論（經三方交叉審查定案）

在「免 Root、免 ADB、免系統特權、不使用無障礙服務、`targetSdk = 36`（Android 16）」的前提下：

1. **「一般第三方 App 穩定錄得 LINE 雙向原始數位音訊」目前無法承諾，高度可能遭 Android 平台層阻斷（`待實機驗證` / 規則層 `不可行`）。**
   - 依 Android 官方與 AOSP 原始碼（`AudioService.java`、`AudioPolicyMix.cpp`），`AudioPlaybackCaptureConfiguration` 僅允許擷取 `USAGE_MEDIA`、`USAGE_GAME`、`USAGE_UNKNOWN` 且三層政策交集為 `ALLOW_CAPTURE_BY_ALL` 的同 User Profile 串流。
   - 若 LINE 遠端通話音訊採用 `USAGE_VOICE_COMMUNICATION`、或宣告 `android:allowAudioPlaybackCapture="false"` / `ALLOW_CAPTURE_BY_SYSTEM` / `ALLOW_CAPTURE_BY_NONE`，第三方 App 無法數位擷取遠端下行語音（顯式加入 `USAGE_VOICE_COMMUNICATION` 會因欠缺 `CAPTURE_VOICE_COMMUNICATION_OUTPUT` 拋 `UnsupportedOperationException`；改用排除規則或僅列 `MEDIA/GAME/UNKNOWN` 時，該音軌會被過濾而不會混入 Playback 緩衝區）。
   - *交叉審查修正*：若同一混音中有其他合格媒體在播放，Playback 軌仍可能有聲音，因此不能把「遠端被排除」一概簡化為「必為全零」。判定須以**媒體控制組 + 低漏音路由 + 獨立 Playback 軌中的遠端指定片語**為準。
2. **LINE 通話期間的本地麥克風併發錄音受 Android 10+ 輸入仲裁限制。**
   - 在 `MODE_IN_COMMUNICATION` 期間，AOSP 優先保護通訊模式持有者；第三方 App 使用 `MIC` / `VOICE_RECOGNITION` / `UNPROCESSED` 可能持續運作卻收到全零 PCM（`isClientSilenced() == true`）。
   - *交叉審查修正*：不能直接將「兩個隱私敏感錄音中後啟動者優先」套用到活躍 VoIP 通話，因為通訊模式本身會介入仲裁。診斷原型預設應使用 `MIC` 並記錄自身 `isClientSilenced()`，避免強開 `VOICE_COMMUNICATION` 影響通話；若進行破壞性對照測試，須由使用者明確開啟並確認對端仍能聽見本地語音。
3. **Samsung 內建螢幕錄影與第三方 App 權限不同，不可外推。**
   - Samsung 美國支援頁明列電話、VoIP、視訊通話為螢幕錄影限制；2022 年 SOGI 手機王關於 S22 Ultra 錄到 LINE 語音的公開報導屬於 **Android 12 / One UI 4** 時期，缺乏分軌與低漏音對照，亦無法證明一般第三方 App 在 S25 Ultra（Android 15/16）具備相同能力。
4. **通知存取（`NotificationListenerService`）不能直接從背景自動啟動錄音。**
   - *交叉審查關鍵修正*：在 Android 14–16 上，`RECORD_AUDIO` 屬 while-in-use 權限，`NLS.onNotificationPosted()` 不在背景啟動豁免清單內（直接啟動 `microphone` FGS 會拋 `SecurityException` / `ForegroundServiceStartNotAllowedException`）；`MediaProjection` 更強制每次會話互動式系統授權（`createScreenCaptureIntent()`）。
   - **唯一合法且不崩潰的自動化邊界**：NLS 在背景比對使用者已設定且可靠命中的 LINE 通話候選通知後，**僅發送本 App 的高顯著度互動通知**；唯有**使用者主動點擊該通知**後，才開啟前景畫面引導授權與開始錄音。
5. **Android 14+ 持續通知與鎖屏生命週期限制必須正面處理。**
   - Android 14+ 即使設定 `setOngoing(true)`，解鎖狀態下使用者仍可滑除 FGS 通知；不得偽裝 `CallStyle` 規避。應使用 `FOREGROUND_SERVICE_IMMEDIATE` 避免延遲顯示，並實作 `setDeleteIntent()` 在錄音仍進行時立即重發通知或引導停止。
   - Android 15 QPR1+ 顯示狀態列大型 `MediaProjection` 停止晶片，且鎖屏會自動停止畫面投影。AOSP `MediaProjectionStopController.java` 對「無 `VirtualDisplay`」存在內部豁免，但非公開 API 承諾且受分支/旗標與 OEM 實作影響；**S25 Ultra 貼耳息屏與實際鎖定行為皆列為 `待實機驗證`**。

---

## 2. 證據矩陣與可行性分類

| 技術項目 | 分類 | 適用 Android / API | 核心依據與限制 | 查閱日期 |
| :--- | :---: | :--- | :--- | :--- |
| Google Play `targetSdk >= 36` 基準 | `可行`（強制） | API 36（Android 16） | 2026-08-31 起新 App/更新須 target API 36；不可降版規避限制 | 2026-12-30 |
| `AudioPlaybackCapture` 擷取 `USAGE_MEDIA`/`GAME`/`UNKNOWN` | `可行` | API 29–36 | 需 `RECORD_AUDIO` + 單次 `MediaProjection` 授權 + 同 User Profile + 來源允許擷取 | 2026-12-30 |
| `AudioPlaybackCapture` 擷取 `USAGE_VOICE_COMMUNICATION` | `不可行` | API 29–36 | 顯式指定需 `CAPTURE_VOICE_COMMUNICATION_OUTPUT`（系統特權），否則被 `AudioPolicyMix` 過濾 | 2026-12-30 |
| `AudioPlaybackCapture` 擷取 `ALLOW_CAPTURE_BY_SYSTEM`/`NONE` 或 manifest `false` | `不可行` | API 29–36 | 三層政策取最嚴格交集，一般第三方無法擷取 | 2026-12-30 |
| 實機擷取 S25 Ultra 上 LINE 遠端通話音訊 | `待實機驗證` | Android 15/16 | 無公開證據證實 LINE 實際 usage / capture policy；高度預期受阻斷 | 2026-12-30 |
| `VOICE_CALL` / `VOICE_DOWNLINK` / `VOICE_UPLINK` / `REMOTE_SUBMIX` | `不可行` | API 4–36 | 全數強制要求系統權限 `CAPTURE_AUDIO_OUTPUT` | 2026-12-30 |
| `VOICE_RECALL` 常數 | `不可行`（不存在） | 全版本 | Android 公開 SDK `MediaRecorder.AudioSource` 無此常數 | 2026-12-30 |
| 與 LINE `MODE_IN_COMMUNICATION` 併發錄製本地麥克風 | `待實機驗證`（AOSP 預設 `不可行`） | API 29–36 | 依輸入共享規則，通話方優先，一般 App 可能遭 `isClientSilenced() == true` 靜音 | 2026-12-30 |
| `MediaProjection` 單次會話重授權與 FGS 嚴格順序 | `可行` | API 34–36 | 授權 → 啟動 `mediaProjection` FGS → `getMediaProjection()` → 立即 `registerCallback()`；禁止重用 token | 2026-12-30 |
| 純音訊 `MediaProjection`（無 `VirtualDisplay`）鎖屏存活 | `待實機驗證` | API 35 QPR1+ / 36 | AOSP 有內部豁免但非公開承諾；須於 S25 Ultra 分別測貼耳息屏與電源鍵鎖定 | 2026-12-30 |
| `foregroundServiceType="mediaProjection\|microphone"`（前景手動啟動） | `可行` | API 34–36 | 需對應權限、可見通知（`FOREGROUND_SERVICE_IMMEDIATE`）與即時停止入口；無 6 小時硬性 timeout | 2026-12-30 |
| 由 NLS 背景直接啟動 `microphone` / `mediaProjection` FGS | `不可行` | API 34–36 | `RECORD_AUDIO` 為 while-in-use 權限，投影需互動式同意；改用可點擊提示通知 | 2026-12-30 |
| `NotificationListenerService`（可選、使用者手動授權） | `可行`（限制高） | API 18–36 | `BIND_NOTIFICATION_LISTENER_SERVICE` 屬 service 宣告；LINE 欄位不保證穩定、Android 15 具 OTP 敏感內容遮蔽、`EXTRA_CALL_TYPE` 為 API 34+ | 2026-12-30 |
| `AudioPlaybackConfiguration` / `AudioRecordingConfiguration` 監測 | `可行`（輔助證據） | API 24/26–36 | 匿名化後剝離 UID/PID/playerType，且 `ALLOW_CAPTURE_BY_SYSTEM` 映射為 `NONE`；不可單獨歸屬 LINE；禁用 API 36 棄用之 `getAudioDeviceInfo()` | 2026-12-30 |
| `noBackupFilesDir` + `dataExtractionRules` + SAF 匯出 + `FileProvider` 暫存分享 | `可行` | API 31–36 | 零外部儲存權限；注意 `ACTION_CREATE_DOCUMENT` 同名會建新檔、寫入失敗可能留不完整副本 | 2026-12-30 |

---

## 3. 五級錄音結果嚴格分類與防偽判準

診斷原型與後續所有測試報告必須統一採用以下 5 級分類，**嚴禁以 Level 3（擴音環境收音）冒充 Level 1（真正雙向數位音訊）**：

| 等級 | 名稱 | 嚴格判定條件 |
| :---: | :--- | :--- |
| **Level 1** | 真正雙向數位音訊 | **低漏音路由（耳機）**＋**獨立雙軌歸屬**（`playback.wav` 含遠端指定片語且 `mic.wav` 含本地指定片語）＋**通話無損**（對端確認聽見本地語音），跨 3 通獨立通話可重複 |
| **Level 2** | 單方數位音訊 | 僅本地（`2-Local`）或僅遠端（`2-Remote`）具清晰語音，另一方無有效訊號 |
| **Level 3** | 麥克風環境收音（擴音耦合） | `playback.wav` 無遠端語音，僅在擴音模式下由 `mic.wav` 經空氣耦合收錄遠端聲音；耳機隔離測試下遠端聲音消失即鐵證 |
| **Level 4** | 靜音 / 零資料 | API 成功運作，但讀回全零或極低能量（`< -85 dBFS`）PCM，無有效目標語音（標記如 `ALL_ZERO_PCM` / `NO_REMOTE_SIGNAL`，不臆測未證實內部旗標） |
| **Level 5** | 不支援 / API 拒絕 | 初始化、`startForeground()`、`getMediaProjection()` 或 `startRecording()` 拋出例外或 `STATE_UNINITIALIZED` |

---

## 4. P1 最小可驗證原型推薦方案

基於上述證據，P1 **不應假裝已完成正式 LINE 自動雙向錄音工具**，而應實作誠實、透明、可量測、安全的 **YuaCallRecorder `0.1.0-alpha.1` 診斷原型**：

1. **工具鏈組合**：JDK 17（`/data/tools/jdk17`）、Gradle Wrapper `8.11.1`、AGP `8.10.1`、Kotlin `2.1.21`、Compose Compiler `2.1.21`、Compose BOM `2025.05.00`、`compileSdk = 36`、`targetSdk = 36`、`minSdk = 31`（純 Kotlin，無 NDK/原生 `.so`）。
   - *交叉審查備註*：Kotlin `2.1.21` 搭配 AGP `8.10.1` 在實務快取中可用，但官方 JetBrains 支援矩陣較保守，建置時需留意實際警告並保留升級至 AGP `8.13.2` + Gradle `8.14.4` + Kotlin `2.2.10` 之備援路徑。
2. **權限與透明同意設計**：
   - 首次啟動明確同意（法規與雙方同意提醒、預設本機私有不上傳、唯一連網保留給未來手動更新檢查且本原型預設不主動連線、明確標示「**未驗證雙向原始音訊**」）。
   - P1 強制取得 `RECORD_AUDIO` 與 `POST_NOTIFICATIONS` 後才允許開始錄音（確保通知抽屜持續可見與一鍵「立即停止」）；`NotificationListenerService` 宣告於 `<service android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE">`，完全可選、預設關閉，且僅於使用者點擊通知後開啟前景錄音流程。
   - 錄音通知使用 `FOREGROUND_SERVICE_IMMEDIATE` 與 `setDeleteIntent()`（被滑除時重發通知），嚴禁偽裝 `CallStyle`。
3. **雙軌分離診斷管線**：
   - 支援 `MIC_ONLY`、`PLAYBACK_ONLY`、`DUAL_DIAGNOSTIC` 三種模式，**預設不呼叫 `requestAudioFocus()`**，預設麥克風來源為 `MIC`（`VOICE_COMMUNICATION` 不作為預設）。
   - 獨立寫入 `mic.wav` 與 `playback.wav`（`.part` 寫入 → 週期回填 header → `fsync` → 原子 rename），格式依 `AudioRecord` 實際交付格式寫入；對齊優先採用 `AudioRecord.getTimestamp(TIMEBASE_MONOTONIC)`，回退至 `SystemClock.elapsedRealtimeNanos()`。
   - 內建訊號分析器計算 RMS（dBFS）、Peak（dBFS）、`zeroSampleRatio`、`allZeroFrameRatio`、`maxConsecutiveZeroMs`、`isClientSilenced` 與五級判定建議。
4. **私有儲存與隱私邊界**：
   - 錄音與診斷中繼資料存於 `noBackupFilesDir/recordings/<uuid>/`（`manifest.json` 區分檔案狀態 `complete`/`partial`/`failed`、逐軌訊號狀態與終止原因，絕不含聯絡人姓名/通知原文/聊天內容）。
   - 聯絡人規則獨立存於 `noBackupFilesDir/automation/rules.json`，僅以不透明 `ruleId` 與UI關聯；設定 `allowBackup="false"`、`fullBackupContent="false"` 及 `dataExtractionRules` 雙層排除。
   - SAF `ACTION_CREATE_DOCUMENT` 匯出（單軌 WAV 或診斷 ZIP）；`FileProvider` 僅暴露 `cacheDir/exports/` 與 `cacheDir/updates/`；刪除需二次確認且失敗時保留項目。
5. **不建立遠端倉庫、不啟用自動下載更新**：
   - 本原型實作 SemVer 比較核心模組與單元測試，提供更新檢查架構設計與 SHA-256/憑證 pin 邏輯；在未取得使用者授權與正式 `<OWNER>/<REPO>` 前不連網查詢、不建立或推送任何倉庫。授權條款標記「**待使用者確認**」。

---

## 5. 關鍵參考來源（統一查閱日期：2026-12-30）

- Google Play Target API Level：https://developer.android.com/google/play/requirements/target-sdk
- `MediaProjection`：https://developer.android.com/media/grow/media-projection
- `AudioPlaybackCapture` / `av-capture`：https://developer.android.com/media/platform/av-capture
- `AudioPlaybackCaptureConfiguration`：https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration
- Sharing audio input：https://developer.android.com/media/platform/sharing-audio-input
- `MediaRecorder.AudioSource`：https://developer.android.com/reference/android/media/MediaRecorder.AudioSource
- `AudioRecord` / `AudioRecord.Builder`：https://developer.android.com/reference/android/media/AudioRecord
- Foreground Service 類型、啟動、背景限制、超時與變更：https://developer.android.com/develop/background-work/services/fgs/service-types
- `NotificationListenerService`：https://developer.android.com/reference/android/service/notification/NotificationListenerService
- `Notification.CallStyle`：https://developer.android.com/reference/android/app/Notification.CallStyle
- 通知執行期權限：https://developer.android.com/develop/ui/compose/notifications/notification-permission
- Android 14 / 15 / 16 行為變更：https://developer.android.com/about/versions/15/behavior-changes-all 、 https://developer.android.com/about/versions/16/behavior-changes-all
- Samsung Galaxy 螢幕錄影支援與限制：https://www.samsung.com/us/support/answer/ANS10001616/ 、 https://www.samsung.com/tw/support/mobile-devices/how-to-record-your-screen-on-your-samsung-galaxy-device/
- SOGI 手機王 S22 Ultra 歷史報導（Android 12 / One UI 4 時期）：https://www.sogi.com.tw/articles/line_samsung_oppo_realme/6258975
- LINE 支援中心：https://help.line.me/line/smartphone?contentId=20000267&lang=zh-Hant
- SAF 文件：https://developer.android.com/training/data-storage/shared/documents-files
- Kotlin Gradle 相容矩陣：https://kotlinlang.org/docs/gradle-configure-project.html
- AOSP `AudioService.java` / `AudioPolicyMix.cpp` / `AudioPolicyService.cpp` / `AudioPlaybackConfiguration.java` / `AudioRecordingConfiguration.java` / `MediaProjectionStopController.java`（完整連結見分項報告）

---

## 6. 未決問題（須待 S25 Ultra 實機與使用者決策）

1. **S25 Ultra 實機假設 H01–H13**（詳見 [DEVICE-TEST.zh-TW.md](DEVICE-TEST.zh-TW.md)）：LINE 遠端語音是否能進 Playback Capture、通話時 `MIC` 是否被靜音、四種音訊路由差異、貼耳息屏 vs 鎖屏、單一 App vs 全螢幕投影、Samsung 內建螢幕錄影對照。
2. **LINE 通知實際欄位與穩定性**：正式安裝套件 ID（候選 `jp.naver.line.android`）及不同語言/隱私設定下 `CallStyle`/`Person` 是否出現。
3. **產品授權條款**：待使用者明確選擇（目前未新增 `LICENSE`）。
4. **GitHub repo 與 release 簽章**：待使用者決定是否建立遠端 repo 及正式簽章金鑰管理策略。

---

## 7. Alpha.2 最新證據與路線更新（2026-12-30）

> 本節為 Alpha.2 增量更新，保留上述 P0 研究脈絡與 Alpha.1 歷史紀錄不變。完整分項報告、交叉審查與公開來源見 [ALPHA2-RESEARCH.zh-TW.md](ALPHA2-RESEARCH.zh-TW.md)（及 `docs/research/alpha2-a-android-standby.md`、`alpha2-b-samsung-recorder.md`、`alpha2-c-rules-consent-ux.md`、`alpha2-d-oss-tests.md`）。Alpha.2 快速實機測試見 [ALPHA2-QUICK-TEST.zh-TW.md](ALPHA2-QUICK-TEST.zh-TW.md)；完整測試矩陣更新見 [DEVICE-TEST.zh-TW.md](DEVICE-TEST.zh-TW.md) 第 9 節。

在 Alpha.2 目標裝置（S25 Ultra，One UI 7／8，Android 15／16）與合規紅線（免 Root／ADB／Shizuku、不降 `targetSdk = 36`、不使用 hidden API／反射／注入／無障礙代點、不背景靜默啟動 FGS、不常駐讀取麥克風或預錄），四條路線最終判定如下：

| 路線 | 說明 | Alpha.2 狀態 | 核心證據與限制 |
| :---: | :--- | :---: | :--- |
| **路線 A** | 公開純音訊 API（`AudioPlaybackCapture` + `AudioRecord`）取得 LINE Level 1 真正雙向數位音訊 | **`BLOCKED`** | 官方規範與 AOSP `AudioService.java`／`AudioPolicyMix.cpp` 封鎖 `USAGE_VOICE_COMMUNICATION`；`AudioPolicyService.cpp` 於 `MODE_IN_COMMUNICATION` 下優先保護通話方、可能靜音第三方 `MIC`（`isClientSilenced() == true`）。Alpha.2 保留並修復診斷、雙軌獨立播放與錯誤回報，供實機確認失敗根因，不再把此路線當作可承諾功能。 |
| **路線 B** | 一般第三方 App 呼叫三星原廠螢幕錄影／通話錄音官方公開介面（具逐次授權 UI） | **`BLOCKED`** | 查核 Samsung Developers、One UI、Galaxy Store、Knox SDK（`signature`／DO・PO 管理政策）與 Android 公開 Intent/API，查無同時符合「一般第三方可呼叫＋逐次授權 UI＋S25 Ultra LINE 音訊契約」的公開介面。不實作未公開或受保護元件調用；日後三星若公開正式契約再重開驗證。 |
| **路線 C** | 使用者手動啟動三星原廠錄影 → 選取或分享單一 MP4 → App 本地 `MediaExtractor` + `MediaMuxer` 無重編碼 AAC→M4A | **`IMPLEMENTABLE_UNVERIFIED`** | 公開 API 完整、零新增原生依賴、與 `AGPL-3.0-only` 相容、免相簿／外部儲存權限。成品一律標示 **「三星錄影匯入／混合音軌」**，絕不冒充 Level 1 雙向數位軌；原影片唯讀保留。已安排 P1 實作，尚待 S25 Ultra 原始 MP4 端到端驗收（多軌、非 AAC、取消、SAF 失敗等，見 DEVICE-TEST 9.2／C01–C08）。 |
| **路線 D** | 在單一存活且使用者已授權的 `MediaProjection`（不呼叫 `createVirtualDisplay()`）內維持「零採集可見待命」，減少重複系統彈窗 | **`IMPLEMENTABLE_UNVERIFIED`** | 跨 AOSP 14／15／16／`main` 核實：`AudioService.canProjectAudio()` 僅檢查 `isCurrentProjection()` 與 `projection.canProjectAudio()`，不走 `VirtualDisplay` 之 5 分鐘逾時 `isValid()`；`AudioRecord.release()` 亦不停用投影。已安排 P1 實作，尚待 S25 Ultra 實測鎖屏、狀態列晶片停止與亮屏待命 >5 分鐘再錄（見 DEVICE-TEST 9.1／D01–D06）。 |

### 7.1 `E1-AOSP` 與 `E1-DOC`：可見待命證據等級區別

路線 D 的可行性依據屬 **`E1-AOSP`（AOSP 內部實作行為）**，而非 **`E1-DOC`（Android 公開 SDK／官方文件長期承諾的契約）**：

- **`E1-AOSP`**：可從 AOSP 原始碼追蹤其實作路徑，例如 `AudioService.canProjectAudio()` 不檢查 `VirtualDisplay` 存活、`MediaProjectionStopController` 對無 `VirtualDisplay` 的內部豁免，以及 `AudioRecord.release()` 不終止投影。這支持「零採集可見待命可能可行」，但 OEM 可修改或分支差異可能改變行為，不能視為正式 API 保證。
- **`E1-DOC`**：公開文件並未承諾「無 `VirtualDisplay` 的投影可跨鎖屏或永久存活」或「單一授權可重複使用多輪錄音」。因此 Alpha.2 必須以**可見通知＋可停止待命＋收到 `onStop()` 即標示需重新授權**呈現，並把實機結果（含超過 5 分鐘、鎖屏、晶片停止）列為待驗收；不得在行銷或 UI 宣稱已永久免除系統授權。

### 7.2 三星原廠錄影使用者初步回饋與證據邊界

- **已知觀察**：使用者回報在自己的 Galaxy S25 Ultra 上，三星原廠螢幕錄影曾錄到 LINE 通話中自己與對方的聲音。此為 **`VERIFIED`（限當次使用者實機聽感）** 的第一手觀察。
- **證據邊界**：當時未記錄 One UI／韌體版本、出聲路由（耳機／聽筒／擴音）、三星錄影音源選項（「媒體」或「媒體與麥克風」），亦未查驗原始 MP4 的音軌數、聲道與編碼。因此：
  1. 尚不能判定聲音來自原廠特權系統擷取、LINE 播放符合某種擷取政策、麥克風聲學耦合，或混合音軌。
  2. 不能外推為分離的雙向數位軌，更不能外推為一般第三方 App 具備同等能力（路線 A 仍為 `BLOCKED`）。
  3. 需以 Alpha.2 的 5 分鐘 6 段對照（Q2／H10）與原始 MP4 逐音軌查驗（C08）補足證據；在完成前，僅能陳述「三星原廠錄影在該次實測可錄得雙方聲音」，不得宣稱其機制或 Level 1。

### 7.3 Alpha.2 伴隨修正與文件更新

- **匿名診斷報告分離**：新增獨立於 `DiagnosticZip` 的 strict allowlist 匿名診斷 JSON（不含音訊、姓名、通知原文、`ruleId`、`sessionId`、路徑等），供安全回報。
- **文件修正**：`DEVICE-TEST.zh-TW.md` 第 4.3 節 S09 已更新——本 App 自 Alpha.2 起含 `INTERNET` 權限，但僅用於公開 GitHub Release OTA 更新檢查與下載，錄音永不上傳且 `usesCleartextTraffic="false"`。
- **App 圖示**：補上原創 Adaptive App Icon（深海藍底＋雙軌聲波／圓盾麥克風，白與淺藍；含 `ic_launcher`、`ic_launcher_round` 與 Android 13+ `<monochrome>`），消除 `MissingApplicationIcon` Lint 警告，不使用任何 LINE 品牌元素。
- **版本與動態顯示**：基準提升至 `v0.1.0-alpha.2`（`versionCode = 10002`），更新 UI 改讀 `BuildConfig.VERSION_NAME`／`VERSION_CODE`，並以 Q0／A21 驗收 `10001 → 10002` 原地升級保留資料。
