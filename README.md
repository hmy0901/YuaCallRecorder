# YuaCallRecorder

免 Root、免 ADB、免 Shizuku 的 **LINE 通話錄音研究與合法診斷原型**（原生 Kotlin + Jetpack Compose，優先針對 Samsung Galaxy S25 Ultra，全繁體中文介面）。

> **重要聲明**
> - **授權條款**：GNU Affero General Public License v3.0 only（`AGPL-3.0-only`，詳見 [LICENSE](LICENSE)）。
> - **與官方無關**：本專案為獨立研究與開發專案，與 LINE 官方（LY Corporation）無任何關聯或背書關係。
> - **功能驗證狀態**：目前版本 **`0.1.0-alpha.1`（`versionCode = 10001`）** 屬於**技術診斷驗證版**，**尚未在 Samsung Galaxy S25 Ultra 實機驗證**，也**尚未證實**一般第三方 App 能否在 Android 14–16 上穩定錄得 LINE 通話的真正雙向數位音訊，或實現指定對象全自動錄音。請勿將本原型視為已完成或正式可用的 LINE 通話錄音工具。

## 現有狀態總覽

| 驗收維度 | 狀態 |
| :--- | :--- |
| 多智能體編排與交叉審查 | **已完成**（詳見 [ORCHESTRATION.zh-TW.md](docs/ORCHESTRATION.zh-TW.md)） |
| 程式可建置與單元測試 | **已完成**（JDK 17 / AGP 8.10.1 / Kotlin 2.1.21，103/103 單元測試通過、Lint 0 Error、Debug 與正式簽章 Release APK 驗證通過） |
| App 內 GitHub Release OTA 更新 | **已完成（程式碼與 mock 測試）**，實機下載/安裝與原地升級 **待驗證** |
| S25 Ultra 實機驗證 | **待驗證**（無連接實機） |
| LINE 雙向原始數位音訊 | **待驗證**（平台層受 `USAGE_VOICE_COMMUNICATION` 與併發靜音政策高度限制，詳見 [FEASIBILITY.zh-TW.md](docs/FEASIBILITY.zh-TW.md)） |
| 指定對象自動錄音 | **待驗證 / 平台不支援背景靜默啟動**（Android 14–16 僅允許點擊提示通知後由使用者手動確認啟動） |

## 專案結構

- `app/src/main/java/com/hmy0901/yuacallrecorder/model/`：共用資料契約（`Models.kt`）
- `app/src/main/java/com/hmy0901/yuacallrecorder/audio/`：`PcmSignalAnalyzer`、`WavTrackWriter`、`AudioDiagnosticsMonitor`、`DiagnosticCaptureService`
- `app/src/main/java/com/hmy0901/yuacallrecorder/storage/`：`RecordingRepository`（`noBackupFilesDir` 原子寫入與啟動復原）、`ExportManager`（SAF 匯出與 `FileProvider` 暫存分享）
- `app/src/main/java/com/hmy0901/yuacallrecorder/rules/`：`ContactRuleStore`、`CallNotificationMatcher`
- `app/src/main/java/com/hmy0901/yuacallrecorder/notifications/`：`LineCallNotificationListener`（選用、僅發送可點擊提示通知，絕不背景自動錄音）
- `app/src/main/java/com/hmy0901/yuacallrecorder/update/`：`SemVer`、`UpdateModels`、`UpdateManifestParser`、`ReleaseSelector`、`GitHubReleaseClient`、`SafeApkDownloader`、`UpdateVerifier`、`UpdateThrottlePolicy`、`UpdatePreferences`、`UpdateInstaller`、`UpdateCheckNotifier`
- `app/src/main/java/com/hmy0901/yuacallrecorder/ui/`：全繁體中文 Jetpack Compose Material 3 介面（含 `UpdateCard`）
- `scripts/verify-build.sh`：本機建置、單元測試、Lint 與 Debug APK 驗證腳本
- `scripts/release-github.sh`：未來版本安全發布腳本（支援 `--dry-run` / `--publish`）

## GitHub Release OTA 更新

- 固定公開來源：`https://api.github.com/repos/hmy0901/YuaCallRecorder/releases`（免 Token、免登入）。
- 支援 **Stable（正式版）** 與 **Preview（預覽版）** 頻道；Alpha 版預設 Preview，切換頻道絕不降版。
- 預設開啟冷啟動 **24 小時節流**自動檢查，並提供手動立即檢查；**通話或錄音期間絕不彈出、下載或安裝**。
- 僅接受 HTTPS 與 GitHub / GitHub CDN 白名單轉址；下載後驗證位元組數、SHA-256、包名、versionCode/versionName、ABI 相容性，以及 APK 簽章憑證與本機信任 pin 及已安裝 App 一致後，才交由 Android 系統安裝器並由使用者確認安裝。

## 隱私與安全邊界

- **預設本機私有儲存**：錄音與中繼資料僅存於 `noBackupFilesDir/recordings/<uuid>/`，指定對象規則獨立存於 `noBackupFilesDir/automation/rules.json`，並關閉雲端備份與裝置轉移（`allowBackup="false"`、`fullBackupContent="false"`、`dataExtractionRules`）。
- **不隱藏錄音狀態**：強制要求麥克風權限、通知權限與通知頻道啟用後才允許啟動錄音；持續顯示前景通知與「立即停止」操作。
- **零追蹤、零廣告、不上傳錄音**：`INTERNET` 權限僅供 GitHub Release 更新檢查與下載（`usesCleartextTraffic="false"`）。
- **合規紅線**：不使用 Root、ADB、Shizuku、隱藏 API、無障礙服務或注入 LINE。請確認您已遵守當地法規並取得通話各方適當同意。

## 本機建置與驗證

前置需求：JDK 17、Android SDK（platform `android-36` 與 build-tools）。

```bash
JAVA_HOME=/path/to/jdk17 \
ANDROID_HOME=/path/to/android-sdk \
./scripts/verify-build.sh
```

正式簽章 Release APK 請透過外部設定檔 `YUACALL_RELEASE_SIGNING_PROPS` 或 `YUACALL_RELEASE_*` 環境變數提供簽章資訊，切勿將密碼或 keystore 提交至 Git。

> **從 Debug 測試版切換至正式簽章版提醒**：兩者簽章憑證不同，Android 無法原地覆蓋升級；首次改裝正式簽章版前，請先透過 App 內 SAF 匯出並備份重要錄音。

## 相關文件

- [P0 技術可行性研究總結](docs/FEASIBILITY.zh-TW.md)
- [多智能體編排紀錄（去識別化）](docs/ORCHESTRATION.zh-TW.md)
- [Samsung Galaxy S25 Ultra 實機測試指南（H01–H13 + U01–U10）](docs/DEVICE-TEST.zh-TW.md)
- [版本建置與發布報告](docs/RELEASE-REPORT.zh-TW.md)
