# YuaCallRecorder 多智能體編排紀錄（公開去識別化版）

- **主控智能體（Coordinator）**：AGY Helium（Paseo 0.23.0 原生多智能體編排）
- **日期**：2026-12-30
- **安全性說明**：本公開文件已移除所有內部會話識別碼、工作區 ID、主機名稱、本機絕對路徑、API Token、憑證、密碼與簽章私鑰。

---

## 1. 編排方式與角色分工

使用 Paseo 0.23.0 的原生隔離 Git worktree 與跨模型協作，依任務難度與額度分配四類智能體平行開發，再由主控整合與交叉審查：

- **AGY Neon（`high` / `xhigh`）**：Android 14–16 平台/AOSP 可行性核實、音訊擷取與診斷服務（`audio/`）、OTA 節流/安裝器/低干擾通知（`update/`），以及 OTA 安全與生命週期交叉審查。
- **Codex（`gpt-6.2-sol`, `high`）**：Galaxy S25 Ultra / One UI 與 LINE VoIP 限制研究、儲存/規則/通知監聽/離線驗證器、GitHub Release API 客戶端/下載器/強化驗證器與單元測試，以及 P0/P1 整合交叉審查。
- **Copilot（`auto`）**：`NotificationListenerService` 與隱私同意/UX 規格、全繁體中文 Jetpack Compose Material 3 UI（含 App 內版本更新介面）。
- **OpenCode（免費模型 `deepseek-v4.1-flash-free`, `high`）**：工具鏈與儲存/更新設計、可重現建置與安全發布腳本、S25 Ultra 實機測試指南（H01–H13 + U01–U10）、Instrumentation Smoke Tests，以及公開前完整 Git 歷史安全掃描。

---

## 2. 階段成果摘要

### P0：技術可行性研究與三方交叉審查
- 四方平行查證 Android 14–16 `MediaProjection`、`AudioPlaybackCapture`、輸入仲裁、One UI 特權差異、LINE VoIP、`NotificationListenerService`、工具鏈與更新架構。
- 交叉審查修正了多項關鍵設計：禁止從 NLS 背景直接啟動 `microphone`/`mediaProjection` FGS、補上 Android 14+ `setOngoing(true)` 可滑除通知對策、將匿名 `AudioPlaybackConfiguration` 降為輔助證據、分離 `manifest.json` 檔案完成狀態與逐軌訊號狀態。
- 總結文件：`docs/FEASIBILITY.zh-TW.md`。

### P1：最小可驗證診斷原型（4 個獨立 Git worktree）
- `feat/audio-capture`（AGY Neon）：雙軌獨立 `AudioRecord`、五級防偽訊號分析器、`WavTrackWriter`（`.part` 原子寫入與復原）、`AudioDiagnosticsMonitor` 與 16 項單元測試。
- `feat/storage-rules-update`（Codex）：`RecordingRepository`、`ExportManager`、`ContactRuleStore`、`CallNotificationMatcher`、`LineCallNotificationListener`、`SemVer`、`UpdateVerifier` 與 29 項單元測試。
- `feat/ui-compose`（Copilot）：8 個全繁體中文 Compose Material 3 介面。
- `feat/docs-and-scripts`（OpenCode）：`scripts/verify-build.sh`、`docs/DEVICE-TEST.zh-TW.md`、`AppSmokeTest.kt`。
- 整合交叉審查抓出並修復：啟動復原競態、通知頻道關閉未阻擋錄音、Activity 重建遺失待處理請求。

### Release / OTA 階段（4 個獨立 Git worktree）
- `feat/ota-client-tests`（Codex）：`UpdateModels`、`UpdateManifestParser`、`ReleaseSelector`、`GitHubReleaseClient`、`SafeApkDownloader`、強化版 `UpdateVerifier`（含 ABI 與 manifest 一致性驗證）與 47 項新增 OTA 單元測試。
- `feat/ota-coordinator`（AGY Neon）：`UpdateThrottlePolicy`、`UpdatePreferences`、`UpdateInstaller`、`UpdateCheckNotifier` 與 11 項單元測試。
- `feat/ota-ui-zh`（Copilot）：`UpdateCard.kt` 與更新版 `SettingsAndAboutScreen.kt` / `MainUiState.kt`。
- `feat/release-scripts-docs`（OpenCode）：`scripts/release-github.sh`、`DEVICE-TEST.zh-TW.md` 追加 U01–U10、`UpdateInstallerSmokeTest.kt` 與公開前完整 Git 歷史安全掃描。
- 整合交叉審查抓出並修復：下載取消後 UI 狀態卡在 `DOWNLOADING`、安裝未知應用程式返回重建遺失狀態與已驗證 APK 需二次驗證、錄音開始即取消進行中下載、進度回呼節流、並發頻道切換取消舊檢查協程與防止重複通知。

---

## 3. 安全與成本邊界

- 全程未啟用任何額外付費 API、未修改帳號設定、未觸碰其他專案或全域設定。
- 所有平行程式修改皆透過獨立 Git worktree 隔離並由主控合併，全程零合併衝突。
- 正式簽章 keystore 僅於本機專案外安全目錄產生與讀取，從未提交至 Git 或輸出於日誌。
