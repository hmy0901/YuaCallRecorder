# YuaCallRecorder v0.1.0-alpha.1 建置與發布報告

- **專案名稱**：YuaCallRecorder（`com.hmy0901.yuacallrecorder`）
- **版本資訊**：`versionName = "0.1.0-alpha.1"`、`versionCode = 10001`（`v0.1.0-alpha.1` Prerelease）
- **授權條款**：`AGPL-3.0-only`（完整 SPDX 授權文本位於 [LICENSE](../LICENSE)）
- **建置日期**：2026-12-30
- **與官方無關聲明**：本專案與 LINE 官方（LY Corporation）無任何關聯。

---

## 1. 驗收狀態總表

| 驗收項目 | 狀態 | 說明 |
| :--- | :---: | :--- |
| 正式簽章 Release APK | **已通過** | RSA-4096 V2 簽章驗證通過，非 debuggable，universal ABI。 |
| 單元測試 | **已通過** | **103 / 103 通過**（0 失敗、0 錯誤、0 略過）。 |
| Lint 靜態分析 | **已通過** | `0 Fatal`、`0 Error`、`24 Warning`。 |
| Instrumentation 測試編譯 | **已通過** | `compileDebugAndroidTestKotlin` 編譯通過（無實機未執行）。 |
| App 內 GitHub Release OTA | **程式碼與 Mock 測試通過** | 實機下載、未知來源權限與原地升級 **待驗證**。 |
| 公開前歷史安全掃描 | **已通過** | 真實機密 **0 筆**；已依使用者確認自去識別化樹建立單一公開初始提交，本機開發歷史完整保留於本地。 |
| S25 Ultra 實機驗證 | **待驗證** | 無連接實機。 |
| LINE 雙向原始數位錄音 | **待驗證** | 受 Android 14–16 平台限制高度影響，不得宣稱已完成。 |
| 指定對象全自動錄音 | **待驗證（受平台限制）** | 僅支援點擊提示通知後由使用者手動確認與授權。 |

---

## 2. 單元測試明細（103 / 103 通過）

| 測試類別 | 測試數 | 失敗 | 錯誤 | 略過 |
| :--- | :---: | :---: | :---: | :---: |
| `PcmSignalAnalyzerTest` | 11 | 0 | 0 | 0 |
| `WavTrackWriterTest` | 5 | 0 | 0 | 0 |
| `CallNotificationMatcherTest` | 9 | 0 | 0 | 0 |
| `ContactRuleStoreTest` | 7 | 0 | 0 | 0 |
| `RecordingRepositoryTest` | 8 | 0 | 0 | 0 |
| `SemVerTest` | 5 | 0 | 0 | 0 |
| `UpdateManifestParserTest` | 8 | 0 | 0 | 0 |
| `ReleaseSelectorTest` | 6 | 0 | 0 | 0 |
| `GitHubReleaseClientTest` | 12 | 0 | 0 | 0 |
| `SafeApkDownloaderTest` | 13 | 0 | 0 | 0 |
| `UpdateThrottlePolicyTest` | 11 | 0 | 0 | 0 |
| `UpdateVerifierTest` | 8 | 0 | 0 | 0 |
| **總計** | **103** | **0** | **0** | **0** |

---

## 3. Release 產物與簽章驗證（`--dry-run` 已通過全部門檻）

- **資產目錄**：`dist/release-v0.1.0-alpha.1/`（已由 `.gitignore` 忽略，不提交 Git）
  - `YuaCallRecorder-0.1.0-alpha.1.apk`
  - `SHA256SUMS.txt`
  - `update-manifest.json`（`schemaVersion = 1`）
- **APK 大小**：`41,975,186 bytes`
- **APK SHA-256**：`724ca74138c0dbe53e32e6ec0d97ad056d90da21ff518107f30e9a00350ec98e`
- **簽章演算法**：RSA-4096、APK Signature Scheme v2（1 signer，`CN=YuaCallRecorder Release, O=hmy0901, C=TW`）
- **公開憑證 DER SHA-256 指紋**：`ec8ee8c672a231c49617b31076e0f287f7e0a44f421a3282bd07ca4c6bafd15d`（與 `BuildConfig.PINNED_RELEASE_SIGNER_SHA256` 完全一致）
- **ABI**：`arm64-v8a,armeabi-v7a,x86,x86_64`（universal；來自 `libandroidx.graphics.path.so`）
- **Debuggable**：否（正式簽章非偵錯套件）

> **注意**：`dist/release-v0.1.0-alpha.1/YuaCallRecorder-0.1.0-alpha.1.apk` 為正式簽章；若手機先前裝有 Debug 測試版，因簽章不同無法原地升級，請先透過 SAF 匯出備份錄音後再自行解除安裝 Debug 版並安裝正式版。

---

## 4. 公開前安全掃描摘要

- **真正機密（API Token、PAT、密碼、私鑰、keystore、`.apk`/`.aab`、真實錄音/log）**：**0 筆**。
- **敏感檔案樣式**：僅出現於 `.gitignore`、腳本檢查規則、測試案例與設計文件（無真實敏感檔提交）。
- **內部識別碼**：公開分支已完全去識別化（**0 命中**），已自去識別化快照建立單一初始公開提交；完整開發歷程僅保留於本機倉庫。

---

## 5. Lint 剩餘警告（24 Warning，0 Error / 0 Fatal）

- `AndroidGradlePluginVersion`：2
- `GradleDependency`：7
- `MissingApplicationIcon`：1（尚未建立專屬 App 圖示）
- `ObsoleteSdkInt`：1
- `UnusedResources`：2
- `UsableSpace`：1
- `UseKtx`：10
