# YuaCallRecorder v0.1.0-alpha.2 建置與發布報告

- **專案名稱**：YuaCallRecorder（`com.hmy0901.yuacallrecorder`）
- **版本資訊**：`versionName = "0.1.0-alpha.2"`、`versionCode = 10002`（Prerelease，沿用 Alpha.1 正式簽章支援原地 OTA 升級）
- **授權條款**：`AGPL-3.0-only`（詳見 [LICENSE](../LICENSE)）
- **建置日期**：2026-12-30
- **與官方無關聲明**：本專案與 LINE 官方（LY Corporation）及三星官方無任何關聯。

---

## 1. 分項驗收狀態表

| 驗收項目 | 狀態 | 說明 |
| :--- | :---: | :--- |
| 一般媒體錄音（控制組） | 初步實測（Alpha.1 回報正常） | Alpha.2 改進後待 `Q1` 複驗 |
| LINE 本地聲 | **待實機驗證** | `Q3` / `Q4` |
| LINE 遠端聲 | **待實機驗證** | `Q3` / `Q4`（路線 A 框架層 `BLOCKED`） |
| 真正雙向數位錄音（Level 1） | **待驗證 / 平台阻斷** | 需通過三道防偽關卡（耳機隔離、雙軌歸屬、通話無損） |
| 擴音聲學耦合（Level 3） | **待實機驗證** | 不得冒充 Level 1 |
| 三星原廠螢幕錄影可錄雙方 | 初步實測（使用者回報） | 尚未完成音源/路由/原始 MP4 音軌分析（`Q2`） |
| 三星影片單檔匯入提取（路線 C） | **`IMPLEMENTABLE_UNVERIFIED`** | 程式碼與 20 項單元測試通過，待 S25 Ultra 原始 MP4 驗收（`Q7`） |
| 指定來電／去電識別 | **待實機驗證** | 公開 `CallStyle` 僅能可靠判 incoming；已補零 PII 匿名原因碼計數（`Q5`） |
| 當次雙方同意後觸發 | **已實作（未實機）** | 明確區分「指定對象規則 ≠ 對方同意」，禁止背景靜默啟動 |
| 可見零採集待命（路線 D） | **`IMPLEMENTABLE_UNVERIFIED`** | AOSP 內部可行非公開承諾，待 S25 Ultra 鎖屏/晶片/>5 分鐘實測（`Q6`） |
| 減少重複授權視窗 | **已實作（未實機）** | 僅在同一存活投影有效期間免重跳，撤銷/鎖屏後必重新授權 |
| Alpha.1 → Alpha.2 原地 OTA 升級 | **待實機驗證** | 同套件名、同 RSA-4096 簽章 pin、版號 `10002 > 10001`；GitHub API 已驗證 |

---

## 2. 單元測試明細（135 / 135 通過）

| 測試類別 | 測試數 | 失敗 | 錯誤 | 略過 |
| :--- | :---: | :---: | :---: | :---: |
| `AnonymousDiagnosticsExporterTest` | 2 | 0 | 0 | 0 |
| `PcmSignalAnalyzerTest` | 11 | 0 | 0 | 0 |
| `StandbySessionPolicyTest` | 8 | 0 | 0 | 0 |
| `WavTrackWriterTest` | 5 | 0 | 0 | 0 |
| `NlsDiagnosticsLogicTest` | 2 | 0 | 0 | 0 |
| `CallNotificationMatcherTest` | 9 | 0 | 0 | 0 |
| `ContactRuleStoreTest` | 7 | 0 | 0 | 0 |
| `ImportedRecordingStoreTest` | 12 | 0 | 0 | 0 |
| `RecordingRepositoryTest` | 8 | 0 | 0 | 0 |
| `SamsungVideoAudioImporterTest` | 8 | 0 | 0 | 0 |
| `GitHubReleaseClientTest` | 12 | 0 | 0 | 0 |
| `ReleaseSelectorTest` | 6 | 0 | 0 | 0 |
| `SafeApkDownloaderTest` | 13 | 0 | 0 | 0 |
| `SemVerTest` | 5 | 0 | 0 | 0 |
| `UpdateManifestParserTest` | 8 | 0 | 0 | 0 |
| `UpdateThrottlePolicyTest` | 11 | 0 | 0 | 0 |
| `UpdateVerifierTest` | 8 | 0 | 0 | 0 |
| **總計** | **135** | **0** | **0** | **0** |

---

## 3. Release 產物、簽章與 Lint 結果

- **資產目錄**：`dist/release-v0.1.0-alpha.2/`（已列入 `.gitignore`）
  - `YuaCallRecorder-0.1.0-alpha.2.apk`
  - `SHA256SUMS.txt`
  - `update-manifest.json`（`schemaVersion = 1`）
- **APK 大小**：`42,206,910 bytes`
- **APK SHA-256**：`a064dc33e44f0da219930041743e851b213f5fc831fa4888a33938de293a6cd0`
- **簽章演算法**：RSA-4096、APK Signature Scheme v2（1 signer，`CN=YuaCallRecorder Release, O=hmy0901, C=TW`）
- **公開憑證 DER SHA-256 指紋**：`ec8ee8c672a231c49617b31076e0f287f7e0a44f421a3282bd07ca4c6bafd15d`（與 Alpha.1 完全相同，支援原地升級）
- **ABI**：`arm64-v8a,armeabi-v7a,x86,x86_64`（universal）
- **16 KB 對齊**：`zipalign -c -P 16 4` 通過
- **Lint**：`0 Fatal`、`0 Error`、`27 Warning`（`MissingApplicationIcon` 已消除；剩餘：`AndroidGradlePluginVersion`: 2、`GradleDependency`: 7、`ObsoleteSdkInt`: 3、`UnusedResources`: 2、`UsableSpace`: 1、`UseKtx`: 12）
