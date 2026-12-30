# YuaCallRecorder v0.1.0-alpha.2 — P0 研究總結、交叉審查與路線決策

- **查核日期**：2026-12-30（Asia/Taipei）
- **目標裝置**：Samsung Galaxy S25 Ultra（One UI 7 / 8，Android 15 / 16）
- **合規紅線**：免 Root、免 ADB、免 Shizuku、不降 `targetSdk`（維持 36）、不使用 hidden API / 反射 / 注入 / 無障礙代點、不背景靜默啟動 FGS、不常駐讀取麥克風或預錄（zero pre-roll）。
- **分項研究報告**（A 與 B 於獨立研究階段彼此隔離，再執行交叉審查）：
  - [P0-A：Android 公開音訊、MediaProjection 與可見待命](research/alpha2-a-android-standby.md)
  - [P0-B：三星原廠螢幕錄影、公開介面與本地匯入](research/alpha2-b-samsung-recorder.md)
  - [P0-C：NLS 匿名原因碼、當次同意與精簡 UX](research/alpha2-c-rules-consent-ux.md)
  - [P0-D：開源方案授權、測試矩陣與發布風險](research/alpha2-d-oss-tests.md)

---

## 1. 四條路線最終決策矩陣

| 路線 | 說明 | 最終狀態判定 | 核心證據與限制 |
| :---: | :--- | :---: | :--- |
| **路線 A** | 公開純音訊 API（`AudioPlaybackCapture` + `AudioRecord`）取得 LINE Level 1 真正雙向數位音訊 | **`BLOCKED`** | 官方規範與 AOSP `AudioService.java` / `AudioPolicyMix.cpp` 封鎖 `USAGE_VOICE_COMMUNICATION`；`AudioPolicyService.cpp` 於 `MODE_IN_COMMUNICATION` 下優先保護通話方、靜音第三方 `MIC`（`isClientSilenced() == true`）。Alpha.2 仍保留並修復診斷/雙軌獨立播放/錯誤回報，供實機最終驗證失敗根因。 |
| **路線 B** | 一般第三方 App 呼叫三星原廠螢幕錄影／通話錄音官方公開介面（具授權 UI） | **`BLOCKED`** | 查核 Samsung Developers、Knox SDK（`signature`/DO/PO 管理政策）、Android 公開 Intent/API，均無符合「一般第三方可呼叫 + 逐次授權 UI + S25 Ultra LINE 音訊契約」的公開介面。不實作未公開或受保護元件調用。 |
| **路線 C** | 使用者手動啟動三星原廠錄影 → 選取或分享單一 MP4 → App 本地 `MediaExtractor` + `MediaMuxer` 無重編碼 AAC→M4A | **`IMPLEMENTABLE_UNVERIFIED`** | 公開 API 完整、零新增原生依賴、與 `AGPL-3.0-only` 相容、免相簿/儲存權限。標示 **「三星錄影匯入／混合音軌」**，絕不冒充 Level 1 雙向數位軌。待 S25 Ultra 原始 MP4 端到端驗收。 |
| **路線 D** | 在單一存活（live）且使用者已授權的 `MediaProjection`（不呼叫 `createVirtualDisplay()`）內維持「零採集可見待命」，減少重複系統彈窗 | **`IMPLEMENTABLE_UNVERIFIED`** | 跨 AOSP 14/15/16/`main` 核實：`AudioService.canProjectAudio()` 僅檢查 `isCurrentProjection()` 與 `projection.canProjectAudio()`（不走 `VirtualDisplay` 之 5 分鐘逾時 `isValid()`），且 `AudioRecord.release()` 不停用投影。但屬 **AOSP 內部實作行為（`E1-AOSP`）而非公開 API 長期承諾（`E1-DOC`）**，待 S25 Ultra One UI 7/8 實測鎖屏、狀態列晶片與 >5 分鐘待命再錄。 |

> **註**：使用者回報「S25 Ultra 三星原廠螢幕錄影可錄下 LINE 自己與對方聲音」為 **初步實機觀察（`VERIFIED`，限當次通話）**；由於尚未記錄音源選項、路由與原始 MP4 音軌結構，尚不能外推為分離數位雙軌或一般第三方 App 同等能力。

---

## 2. Alpha.1 實機觀察根因對照

| Alpha.1 觀察 | 已查明程式碼 / 平台根因 | Alpha.2 修正方向 |
| :--- | :--- | :--- |
| 一般媒體錄音看起來正常 | 正向控制組通過（代表基本 `MediaProjection` + `AudioPlaybackCapture` 管線正常） | 保留並收斂為 `Q1` 快速對照 |
| 手動 LINE 錄音未成功（無明細） | ① 平台層雙重阻斷 VoIP ② 預設 `createScreenCaptureIntent()` 若選「單一應用程式 → LINE」，系統先切前景到 LINE 才回傳 `RESULT_OK`，導致啟動 `MICROPHONE` FGS 時易拋 `SecurityException` 且不寫 `manifest.json` ③ `MainActivity` 播放鈕在雙軌永遠只播 `mic.wav`，無法單播 `playback.wav` ④ 紀錄頁隱藏逐軌 `signalStatus`、RMS/Peak、`zeroSampleRatio`、`isClientSilenced` 與事件 ⑤ `HomeScreen` 誤寫 `PLAYBACK_ONLY` 不需 `RECORD_AUDIO` | 容許授權返回後先僅啟動 `MEDIA_PROJECTION` FGS；拆出「播放 Mic 軌」「播放 Playback 軌」；顯示完整零 PII 診斷明細與**可匯出匿名診斷報告 JSON**；持久化啟動失敗紀錄 |
| LINE 來電未能自動錄音 | ① Android 14–16 禁止 NLS 背景自動啟動 FGS ② `LineCallNotificationListener` 需同時通過 8 道嚴格條件（含 `candidate_prompt_enabled` 預設 `false`、API 34+、`CallStyle`、`CALL_TYPE_INCOMING`、`EXTRA_CALL_PERSON`、單人 `people list`、精確規則），且例外被空 `catch` 吞掉、未檢查候選通知頻道是否封鎖 | 新增 **零 PII 匿名原因碼計數器**、NLS 連線狀態回報、候選頻道狀態檢查、明確「當次雙方同意」確認頁 |
| 每次授權反覆跳窗很麻煩 | App 重複說明／重疊按鈕，且每次錄音都重新走 `createScreenCaptureIntent()` 與雙按鈕流程 | 實作 **路線 D 零採集可見待命**（僅持有 `MEDIA_PROJECTION` FGS，絕不開麥克風/無 pre-roll，附常駐「已授權待命／停止待命」通知）＋一次性設定精靈＋精簡 UI |
| 三星原廠錄影可錄雙方 | 未經原廠音源選項/路由/MP4 音軌分析，無法排除原廠特權系統擷取 vs 聲學耦合 vs 混合音軌 | 實作 **路線 C 三星錄影單檔匯入（AAC→M4A）** ＋ 5 分鐘 6 段對照指引 |

---

## 3. 交叉審查定案（必須落實於 Alpha.2 P1）

1. **四層狀態拆分**：① NLS 候選監聽（無 FGS）→ ② 投影零採集待命（僅 `MEDIA_PROJECTION` FGS，Android 16 會顯示狀態列純音訊晶片）→ ③ 候選提醒／當次各方同意確認（在前景點擊「已取得本次各方同意，確認開始」才升級 `MICROPHONE`）→ ④ 錄音中（高對比＋固定立即停止）。
2. **`MediaProjection` 單一 App 競態防護**：不可只依賴 `createConfigForDefaultDisplay()`（OEM 可覆寫），授權回傳後應允許 Activity 已退至背景：**先僅以 `MEDIA_PROJECTION` 啟動 FGS 並進入可見待命**，再由使用者於前景操作升級 `MICROPHONE` 並開始雙軌擷取。收到 `onStop()` 一律結束待命並標示「需重新授權」。
3. **路線 C（`MediaExtractor` + `MediaMuxer`）安全細節**：
   - `MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME` 與 `MediaCodec.BUFFER_FLAG_END_OF_STREAM` 數值皆為 `4`，**必須顯式映射 `SAMPLE_FLAG_SYNC -> BUFFER_FLAG_KEY_FRAME`**，拒收加密與未重組 partial frame，並檢查 `sampleTime` 單調遞增。
   - 自行開啟 `AssetFileDescriptor` 時遵守宣告的 offset/length；不可定位 pipe 才單檔分塊複製至私有暫存。
   - 不對單次即抽即存的 Photo Picker URI 呼叫 `takePersistableUriPermission()`。
   - 首版僅無損封裝 AAC（`audio/mp4a-latm`）→ M4A，不支援編碼（如 Opus/AC-3/PCM）誠實回報錯誤碼；多音軌由使用者手動選軌。
   - 標示來源為 **「三星錄影匯入／混合音軌」**，保存於 `noBackupFilesDir`，不自動刪原影片。
4. **匿名診斷報告獨立於 `DiagnosticZip`**：`DiagnosticZip` 含原始 WAV、`displayTitle`、`sessionId`、`ruleId` 與精確 UTC 時間，不得當作匿名報告。新增 **strict allowlist 匿名診斷 JSON 匯出**，不含任何音訊、姓名、通知文字、ruleId、sessionId 或路徑。
5. **修正 Alpha.1 硬編碼與文件落差**：`UpdatePanelState` 改讀 `BuildConfig.VERSION_NAME` / `VERSION_CODE`；修正 `DEVICE-TEST.zh-TW.md` S09 過時敘述；補上原創 adaptive App 圖示（消除 `MissingApplicationIcon`，不使用 LINE 品牌元素）。

---

## 4. 主要公開來源（2026-12-30）

- Android `MediaProjection` / `AudioPlaybackCaptureConfiguration` / Sharing Audio Input / `restrictions-bg-start` / `MediaExtractor` / `MediaMuxer` / `MediaCodec` / SAF / Photo Picker / `Notification.CallStyle`
- AOSP `AudioService.java`、`AudioPolicyMix.cpp`、`AudioPolicyService.cpp`、`MediaProjectionStopController.java`、`MediaProjectionManagerService.java`、`MediaExtractor.java`
- Samsung Galaxy S25 Ultra 支援頁、美國/台灣螢幕錄影指南、Knox SDK 參考文件
- （完整逐項 URL、版本與證據等級分列於四份 `docs/research/alpha2-*.md` 報告中。）
