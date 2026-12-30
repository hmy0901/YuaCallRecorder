# YuaCallRecorder

免 Root、免 ADB、免 Shizuku 的 **LINE 通話錄音研究與合法診斷原型**（原生 Kotlin + Jetpack Compose，優先針對 Samsung Galaxy S25 Ultra，全繁體中文介面）。

> **重要聲明**
> - **授權條款**：GNU Affero General Public License v3.0 only（`AGPL-3.0-only`，詳見 [LICENSE](LICENSE)）。
> - **與官方無關**：本專案為獨立研究與開發專案，與 LINE 官方（LY Corporation）或三星官方無任何關聯或背書關係。
> - **功能驗證狀態**：目前版本 **`0.1.0-alpha.2`（`versionCode = 10002`）** 屬於**技術診斷與體驗改進預覽版（Alpha Prerelease）**。**LINE 雙向原始數位錄音與指定對象全自動錄音皆尚未實機證實**；請勿將本版本視為已完成或正式可用的 LINE 通話錄音工具。

## 快速測試入口

初次測試請直接閱讀 [**5–10 分鐘最小實機測試指南（Q0–Q8）**](docs/ALPHA2-QUICK-TEST.zh-TW.md)（App 首頁亦內建「簡短實機測試」按鈕）。完整驗收矩陣請見 [DEVICE-TEST.zh-TW.md](docs/DEVICE-TEST.zh-TW.md)。

## 四條路線狀態總覽

| 路線 | 說明 | 狀態 |
| :---: | :--- | :---: |
| **路線 A** | 公開純音訊 API 取得 LINE Level 1 真正雙向數位音訊 | **`BLOCKED`**（框架層雙重封鎖；保留診斷與獨立播放供實機驗證） |
| **路線 B** | 一般第三方 App 呼叫三星原廠螢幕錄影／通話錄音公開介面 | **`BLOCKED`**（查無符合條件之公開第三方契約） |
| **路線 C** | 手動三星原廠錄影 → 選取／分享單一 MP4 → 本地無重編碼 AAC→M4A 匯入 | **`IMPLEMENTABLE_UNVERIFIED`**（標示「三星錄影匯入／混合音軌」，待 S25 Ultra 原始 MP4 驗收） |
| **路線 D** | 同一 live `MediaProjection` 零採集可見待命（減少重複授權視窗） | **`IMPLEMENTABLE_UNVERIFIED`**（屬 AOSP 內部行為非公開長期承諾，待 S25 Ultra 實測） |

## 本版重點（v0.1.0-alpha.2）

- **路線 D 可見零採集待命**：授權一次 `MediaProjection` 後可維持「已授權待命（未採集音訊）」常駐通知（絕不開麥克風、無 pre-roll、無環形緩衝），前景確認同意後複用存活投影減少重複跳窗；停止待命、鎖屏或狀態列晶片觸發 `onStop()` 即轉為「需重新授權」。
- **路線 C 三星錄影單檔匯入**：支援 SAF 單檔選取與 `ACTION_SEND video/*` 單檔分享，僅使用 Android 內建 `MediaExtractor` + `MediaMuxer` 無重編碼封裝 AAC→M4A（嚴格顯式映射樣本旗標、拒收加密與 partial frame、單調 PTS 防護），保留原影片並固定標示「三星錄影匯入／混合音軌」。
- **Alpha.1 問題修復**：修復單一 App 授權切前景導致 `MICROPHONE` FGS `SecurityException` 競態、拆出「播放 Mic 軌」「播放 Playback 軌」獨立按鈕、新增 **NLS 零 PII 匿名原因碼計數器**與連線/頻道狀態、新增 **strict allowlist 匿名診斷 JSON 複製/匯出**、修正 `UpdatePanelState` 版號硬編碼並補上原創 adaptive App 圖示。
- **保留既有 OTA 更新**：固定公開來源 `https://api.github.com/repos/hmy0901/YuaCallRecorder/releases`，支援 Preview/Stable、24 小時節流、HTTPS 與白名單轉址、SHA-256 + 簽章憑證 pin 雙重驗證；**Alpha.2 可直接從 Alpha.1 原地 OTA 升級**（相同正式簽章）。

## 隱私與安全邊界

- **預設本機私有儲存**：錄音、匯入音檔與指定對象規則皆存放於 `noBackupFilesDir`，關閉雲端備份與裝置轉移（`allowBackup="false"`、`fullBackupContent="false"`、`dataExtractionRules`）。
- **不隱藏狀態**：強制要求麥克風權限、通知權限與通知頻道開啟後才允許錄音；待命與錄音皆顯示持續通知與停止操作；指定對象規則 ≠ 對方同意，每次通話仍須當次確認各方同意。
- **零追蹤、零廣告、不上傳錄音**：`INTERNET` 權限僅供 GitHub Release 更新檢查與下載（`usesCleartextTraffic="false"`）。

## 相關文件

- [Alpha.2 P0 研究總結與路線決策](docs/ALPHA2-RESEARCH.zh-TW.md)
- [5–10 分鐘最小實機測試指南（Q0–Q8）](docs/ALPHA2-QUICK-TEST.zh-TW.md)
- [P0 技術可行性研究總結](docs/FEASIBILITY.zh-TW.md)
- [完整實機測試指南（H01–H13 + U01–U10）](docs/DEVICE-TEST.zh-TW.md)
- [多智能體編排紀錄（去識別化）](docs/ORCHESTRATION.zh-TW.md)
- [版本建置與發布報告](docs/RELEASE-REPORT.zh-TW.md)
