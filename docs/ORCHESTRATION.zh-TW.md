# YuaCallRecorder 多智能體編排紀錄（公開去識別化版）

- **主控智能體（Coordinator）**：AGY Helium（Paseo 0.23.0 原生多智能體編排）
- **更新日期**：2026-12-30
- **安全性說明**：本公開文件已移除所有內部會話識別碼、工作區 ID、伺服器 ID、主機名稱、本機絕對路徑、API Token、憑證、密碼與簽章私鑰。

---

## 1. 角色分工

- **AGY Neon（`gemini-4-neon`, `xhigh` / `high`）**：Android 14–16 / AOSP 可行性與可見待命研究、音訊擷取服務、路線 D 零採集待命與單一 App 競態修復、`AnonymousDiagnosticsExporter`、OTA 節流/安裝器/通知與安全交叉審查。
- **Codex（`gpt-6.2-sol`, `xhigh` / `high`）**：三星原廠螢幕錄影/公開介面/匯入方案研究、儲存/規則/通知監聽/更新客戶端與下載器、路線 C `SamsungVideoAudioImporter` / `ImportedRecordingStore` 與單元測試、P0/P1 交叉審查。
- **Copilot（`auto`）**：NLS 隱私/同意/精簡 UX 規格、全繁中 Jetpack Compose Material 3 介面、OTA 更新卡片、`NlsDiagnostics` 匿名原因碼計數器、雙軌獨立播放與三星匯入 UI。
- **OpenCode（免費模型 `deepseek-v4.1-flash-free`, `high`）**：工具鏈與開源授權相容性調研、建置與安全發布腳本、原創 adaptive App 圖示、`ALPHA2-QUICK-TEST.zh-TW.md`、`DEVICE-TEST.zh-TW.md`（H01–H13、U01–U10）、`FEASIBILITY.zh-TW.md` 與公開前歷史掃描。

---

## 2. Alpha.2 執行摘要

1. **P0 獨立研究（A 與 B 隔離不互讀）與交叉審查**：
   - 定案路線 A/B 為 `BLOCKED`、路線 C/D 為 `IMPLEMENTABLE_UNVERIFIED`（[ALPHA2-RESEARCH.zh-TW.md](ALPHA2-RESEARCH.zh-TW.md)）。
   - 交叉審查補齊 `MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME == 4 == BUFFER_FLAG_END_OF_STREAM` 顯式旗標映射、單調 PTS 防護、四層狀態拆分（區分 NLS 無 FGS 與投影零採集待命）及 `createConfigForDefaultDisplay()` OEM 覆寫邊界。
2. **P1 四個獨立 Git worktree 平行實作（零合併衝突）**：
   - `feat/a2-standby-audio`（AGY Neon）：`DiagnosticCaptureService` 路線 D 可見待命 + `AnonymousDiagnosticsExporter` + 10 項測試。
   - `feat/a2-samsung-import`（Codex）：`SamsungVideoAudioImporter` + `ImportedRecordingStore` + 20 項測試。
   - `feat/a2-rules-ui`（Copilot）：`NlsDiagnostics` + 更新 `LineCallNotificationListener`、`MainUiState`、`ConsentScreen`、`HomeScreen`、`RecordingsScreen` + 2 項測試。
   - `feat/a2-docs-icon-tests`（OpenCode）：原創 adaptive launcher icon + `ALPHA2-QUICK-TEST.zh-TW.md` + 更新 `DEVICE-TEST.zh-TW.md` / `FEASIBILITY.zh-TW.md`。
3. **主控整合與驗證**：
   - 修復 2 處 1 行語法差異後一次通過全部 7 道發布門檻：**135 / 135 單元測試通過**、Lint `0 Fatal` / `0 Error` / `27 Warning`（`MissingApplicationIcon` 已消除）、`zipalign -P 16` 通過、正式簽章 Release APK 驗證通過。
