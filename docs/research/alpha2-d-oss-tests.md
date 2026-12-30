# YuaCallRecorder v0.1.0-alpha.2 P0 研究報告 D
## 開源方案授權調研、Alpha.1 測試盤點、Q0–Q8 精簡實測與發布風險

- **角色**：P0 研究員 D（開源方案授權調研、測試矩陣與發布風險）
- **研究基準**：本機唯讀檢閱 `docs/DEVICE-TEST.zh-TW.md`、`app/build.gradle.kts`、`gradle/libs.versions.toml`、`app/src/main/AndroidManifest.xml`、`app/src/main/java/` 現有原始碼與 `scripts/release-github.sh`；外部套件資訊僅以唯讀 `curl` 查詢公開 GitHub API 核對（查詢日：2026-12-30）。
- **輸出邊界**：本報告僅寫入 `docs/research/alpha2-d-oss-tests.md`；未修改其他檔案、未執行 git commit、未更改全域設定、未使用 sudo。本報告不構成法律意見。
- **誠實標示**：標記「待核實」者表示本次未取得足夠公開證據或未實機驗證；所有實機項目仍應依 `DEVICE-TEST.zh-TW.md` 標記「待實機驗證」。

---

## 0. 執行摘要

1. **授權與方案結論**：本專案為 `AGPL-3.0-only`。Android 平台公開 API（AOSP `MediaExtractor`、`MediaMuxer`、`AudioRecord`、`AudioPlaybackCapture`、`MediaProjection`）及 Apache-2.0 的 AndroidX / AOSP 參考程式碼可與 `AGPL-3.0-only` 相容（需保留 Apache 授權與 NOTICE）；FFmpeg / FFmpeg-Kit 等原生方案有 LGPL/GPL 建置選項、體積、16 KB page size、授權通知與維護風險，且 `ffmpeg-kit` 已 archived，**不建議納入 Alpha.2**。
2. **MP4→M4A 結論**：優先採用 Android SDK 內建 **`MediaExtractor` + `MediaMuxer`**，只複製既有 AAC 音軌、不重新編碼、不新增原生依賴、不新增 runtime 權限（以 SAF 選檔與匯出）。無音軌、非支援編碼、DRM、損壞檔或 mux 失敗時，必須回報明確原因碼，不得假成功。
3. **零額外原生依賴優勢（已量測 Alpha.1 實際 APK）**：
   - Release APK 大小：`41,975,186 bytes`（約 40.03 MiB）；現有 `.so` 只有 `libandroidx.graphics.path.so` 4 個 ABI，共 `37,392 bytes`（未壓縮），大部分體積來自 `classes.dex`（31,646,816 bytes）與 `classes2.dex`（9,764,012 bytes）。
   - 現有 APK 以 build-tools `36.0.0` 執行 `zipalign -c -P 16 -v 4`：**exit 0、Verification successful**；4 個 `.so` 的 ELF `PT_LOAD` 對齊皆為 `0x4000`（16 KB）。Alpha.2 維持零額外原生依賴即可延續此狀態；若引入 FFmpeg 類方案，需重新處理多 ABI、ELF 16 KB 對齊、APK 未壓縮 `.so` 對齊、授權 NOTICE 與來源提供義務。
4. **Alpha.1 測試盤點**：現行 `docs/DEVICE-TEST.zh-TW.md` 已完整包含 **H01–H13（13 項）與 U01–U10（10 項）**，另含 N01–N11、L01–L05、S01–S09、三道防偽關卡與五級判定矩陣；本報告提出不刪減原項目的 **Q0–Q8 快速實測映射**，第一輪優先 **Q1–Q4 + Q7**，可在約 7–8 分鐘完成核心流程。
5. **最關鍵發布風險**：
   - **公開歷史隔離**：本機 `main`（`de3aa2f`）與 `origin/main`（`bec2ec4`）**沒有共同祖先**（`git merge-base` 無輸出），本機 `main` 比公開初始提交多 27 個 commit。Alpha.2 **必須從 `origin/main`（`bec2ec4`）另起公開分支**，絕不可 push 本機 `main`、也絕不可把以本機 `main` 為 HEAD 的 tag 推到 origin（tag 會帶出其完整私人祖先鏈）。發布腳本目前只推 `refs/tags/<tag>`，若 HEAD 錯誤仍會一次性外洩舊歷史，必須加人工與自動門檻。
   - **OTA 原地升級**：Alpha.2 必須維持 `applicationId = com.hmy0901.yuacallrecorder`、`versionCode = 10002`、`versionName = 0.1.0-alpha.2`、同一把正式簽章金鑰，且 `PINNED_RELEASE_SIGNER_SHA256` 不得改動；同一簽章 pin 為 `ec8ee8c672a231c49617b31076e0f287f7e0a44f421a3282bd07ca4c6bafd15d`。另 `UpdatePanelState` 目前有硬編碼 `0.1.0-alpha.1` / `10001`，Alpha.2 需改由 `BuildConfig` 或同步更新。
   - **匿名診斷匯出**：現有 `ExportManager.Format.DiagnosticZip` 會直接封裝原始 `manifest.json` 與 WAV，**不等於匿名報告**；必須提供獨立的 allowlist 匿名報告格式，禁止輸出 `displayTitle`、`ruleId`、`sessionId`、精確 UTC 時間、`sha256`、原始音訊、通知/聯絡人欄位與任何檔案路徑等（詳見 3.3）。
   - **App 圖示**：Lint `MissingApplicationIcon` 為 1 筆 Warning；Alpha.2 應加入原創 adaptive icon，且**不得**使用 LINE 商標、綠色對話泡泡或字樣仿作。

---

# 1. 合法開源方案與授權相容性調研

## 1.1 評估基準與排除紅線

- 專案授權：`AGPL-3.0-only`（根目錄 `LICENSE`）。
- 技術前提：`minSdk = 31`、`compileSdk = 36`、`targetSdk = 36`，免 Root、免 ADB 注入、免 Shizuku、不濫用無障礙服務、不呼叫隱藏 API、不注入 LINE、不修改系統設定繞過授權。
- 不納入：來源不明 APK、宣稱繞過 Android 隱私/系統限制的專案、要求 Root / Shizuku / 無障礙通話錄音 / Xposed / 系統簽章 / 隱藏 API / `VOICE_CALL` 特權的方案。
- 評估欄位：公開倉庫 URL、授權、活躍度、是否需提權、與 `AGPL-3.0-only` 相容性、APK/16 KB/簽章影響、適用結論。
- 核實方式：GitHub API 欄位（`license.spdx_id`、`archived`、`pushed_at`）為 2026-12-30 本機查詢結果；AOSP 鏡像因混合授權顯示 `NOASSERTION`，其 AOSP 主要授權為 Apache-2.0，個別檔案仍應保留原 NOTICE 並逐檔核對。

## 1.2 音訊錄製、MediaProjection / AudioPlaybackCapture 前景服務方案

| 方案 / 公開來源 | 授權（核實） | 活躍度（API，2026-12-30） | 是否需提權 | 與 `AGPL-3.0-only` 相容 | 用途與評論 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Android SDK 公開 API**：`AudioRecord`、`AudioPlaybackCaptureConfiguration`、`MediaProjection`、`MediaProjectionManager`、前景服務 `mediaProjection\|microphone`（本專案現行做法） | Android 平台 API；AOSP 主要 Apache-2.0（個別 NOTICE 待逐檔核對） | 平台持續維護；本機已使用 API 31–36 | 一般 App 不需 Root/ADB/Shizuku；需執行期 `RECORD_AUDIO`、`POST_NOTIFICATIONS` 與每次會話的系統 `MediaProjection` 同意 | 相容（不引入第三方 copyleft；Android 平台本身非納入專案散布的獨立作品） | **建議維持**。唯一符合「免 Root、免 ADB、免 Shizuku、公開 API」的合規路徑；平台限制（`USAGE_VOICE_COMMUNICATION` 不可擷取等）屬設計邊界，不是靠授權或第三方庫可繞過。 |
| **AOSP `frameworks/base`**（含 `MediaProjection`、`AudioPlaybackCapture`、SystemUI 螢幕錄影參考）<br>https://android.googlesource.com/platform/frameworks/base/<br>https://github.com/aosp-mirror/platform_frameworks_base | Apache-2.0（AOSP 主要授權；GitHub API 回報 `NOASSERTION`，因含多份 NOTICE；個別檔案待核對） | AOSP 持續維護；GitHub 鏡像 `archived=true`（最後 push 2025-11-12，僅鏡像快照） | 參考實作不需提權；但 SystemUI 本身是系統元件，第三方 App **不可**假設享有系統權限 | 相容（Apache-2.0 與 GPLv3/AGPLv3 單向相容；需保留授權與 NOTICE） | 可作為 API 行為與前景服務生命週期的權威參考；不建議整段複製 SystemUI 程式碼，僅取公開 API 模式。 |
| **AndroidX Media3**<br>https://github.com/androidx/media | Apache-2.0 | Active（`archived=false`，`pushed_at=2026-12-29`） | 否（一般 App runtime 權限與平台 API 相同） | 相容（Apache-2.0） | 媒體播放/轉換框架；若只用 `MediaExtractor`/`MediaMuxer`，無需引入 Media3。若要使用 `Transformer` 等需額外評估 dex/資源體積與是否重新編碼，Alpha.2 不建議增加依賴。 |
| **scrcpy**<br>https://github.com/Genymobile/scrcpy | Apache-2.0 | Active（`archived=false`，`pushed_at=2026-12-27`） | 桌機端需 Android **ADB/USB 偵錯**（非 Root）；手機端 server 由 adb 啟動，**不符合本專案「免 ADB、可獨立安裝 APK」runtime 邊界** | 相容（Apache-2.0；若引用程式碼需保留 NOTICE） | 可作 `MediaProjection` + `AudioPlaybackCapture`（Android 11+）行為參考；**不可**作為 App 內嵌 runtime 方案。 |
| **android/media-samples**<br>https://github.com/android/media-samples | Apache-2.0 | Active（`archived=false`，`pushed_at=2026-11-03`） | 否 | 相容（Apache-2.0） | 官方媒體範例集合；本次檢查其根目錄未見名為 AudioPlaybackCapture 的專案，不能假設有可直接沿用的完整 sample（待核實具體目錄）。 |
| **（排除）Root / Shizuku / 無障礙 / 隱藏 API / 來源不明 APK** | 多為不明或非公開 | — | 是（部分需 Root/特權或濫用無障礙） | 不相容或無法核實 | 依任務紅線與 README 合規聲明一律排除；亦不列入參考實作。 |

### 1.2.1 本專案現行擷取設計的合規要點（唯讀檢閱原始碼）

- `DiagnosticCaptureService` 使用公開 API：先 `ServiceCompat.startForeground()`，再取得 `MediaProjection` 並立即 `registerCallback()`；未使用 `VOICE_CALL`、`VOICE_DOWNLINK`、`REMOTE_SUBMIX`、`requestAudioFocus()`。
- `AudioPlaybackCaptureConfiguration` 只匹配 `USAGE_MEDIA`、`USAGE_GAME`、`USAGE_UNKNOWN`，並 `excludeUid(Process.myUid())`；不嘗試 `USAGE_VOICE_COMMUNICATION`。
- 麥克風來源預設 `MediaRecorder.AudioSource.MIC`，`VOICE_COMMUNICATION` 僅為使用者明確啟用的實驗選項；此設計避免主動破壞 LINE 通話。
- `AudioDiagnosticsMonitor` 只監聽公開 `AudioManager` callback，未呼叫 API 36 已棄用的 `AudioPlaybackConfiguration.getAudioDeviceInfo()`；不將匿名 `AudioPlaybackConfiguration` 單獨歸屬給 LINE。
- **待實機驗證**：S25 Ultra 上 LINE 遠端聲音是否屬於可擷取 usage/政策、通話中 `MIC` 是否為 `isClientSilenced()`、鎖屏/貼耳與投影停止行為，皆仍以 `DEVICE-TEST.zh-TW.md` 的 H01–H13 為準，不得在 Alpha.2 宣稱已達成 Level 1。

## 1.3 本機 MP4→M4A 音軌提取方案比較

需求：把本機已有的 MP4（例如 Samsung 內建螢幕錄影）中的音訊軌道，提取為 `.m4a`；不一定要重新編碼，優先無損、快速、零額外原生依賴、免儲存權限。

| 方案 / 公開來源 | 授權（核實） | 活躍度 | 是否需提權 | 與 `AGPL-3.0-only` 相容 | APK / 16 KB / 簽章與維護影響 | 結論 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **Android SDK `MediaExtractor` + `MediaMuxer`**（平台 API 31+） | Android 平台 API / AOSP 主要 Apache-2.0 | 平台持續維護 | 否；以 SAF `ACTION_OPEN_DOCUMENT` / `ACTION_CREATE_DOCUMENT` 選檔與匯出，不需 `READ/WRITE_EXTERNAL_STORAGE` 或媒體庫權限 | 相容 | **零新增依賴、零新增 `.so`、不改變 APK ABI/大小、不新增簽章或 NOTICE 義務**；現有 16 KB 對齊維持不變 | **Alpha.2 首選**。只複製既有 AAC 音軌，速度最快、品質無損；見 1.6 設計。 |
| **AndroidX Media3**（`Transformer` 等） | Apache-2.0 | Active（2026-12-29） | 否 | 相容 | 增加 dex/資源體積；若使用轉換流程可能重新編碼或引入更多設定；是否含 `.so` 需逐版本核實（待核實） | 非必要；Alpha.2 不引入，避免體積與行為複雜度。 |
| **mp4parser**<br>https://github.com/sannies/mp4parser | Apache-2.0 | 活躍度較低（`archived=false`，`pushed_at=2024-08-15`，屬維護/低活動） | 否 | 相容（Apache-2.0） | 純 Java MP4 讀寫，增加 dex；不提供明顯優於平台 API 的價值，且需自行維護版本與邊界案例 | 不建議；平台 API 已足夠且零依賴。 |
| **FFmpeg**<br>https://github.com/FFmpeg/FFmpeg | 主要為 LGPL-2.1-or-later 核心；若啟用 `--enable-gpl` 等可變 GPL-2.0-or-later；GitHub API 回報 `NOASSERTION`，**需依實際建置選項與 COPYING 逐項核實** | Active（`pushed_at=2026-12-30`） | 否（但需 NDK 建置與多 ABI 打包） | **有條件相容**：LGPL 需保留授權/源碼與可替換性；含 GPL 元件需符合 GPLv3/AGPLv3 相容路徑；若實際含 GPL-2.0-only 則不相容 | 大幅增加 APK（多 ABI `.so`）、需 NDK 與 16 KB 對齊、CVEs、授權 NOTICE 與源碼提供義務、ABI manifest 複雜化 | **不建議**。對「MP4→M4A 音軌複製」屬過度設計。 |
| **FFmpeg-Kit**<br>https://github.com/arthenica/ffmpeg-kit | LGPL-3.0 | **Archived**（`archived=true`；API 最後 push 2026-07-02） | 否 | 有條件相容（LGPL-3.0；需履行通知/源碼/可替換等義務） | 已停止維護、體積大、多 ABI、16 KB 對齊與建置風險高 | **排除**。 |

## 1.4 與 `AGPL-3.0-only` 的授權相容性原則

> 以下為工程授權核對整理，非法律意見；正式發布前若引入新依賴，應逐檔保留 LICENSE/NOTICE 並必要時諮詢法律意見。

| 授權類型 | 與 `AGPL-3.0-only` 相容性 | 注意事項 |
| :--- | :--- | :--- |
| Apache-2.0 | **相容** | 可納入 AGPLv3 專案；需保留著作權、Apache 授權文本、NOTICE 與修改聲明；不得移除專利授權/終止條款。本專案現有 AndroidX/Compose/Kotlin/coroutines 依賴為 Apache-2.0（實際 transitive 仍待發佈前核對）。 |
| MIT / BSD-2/3 | **相容** | 保留著作權與授權聲明。 |
| LGPL-2.1-or-later / LGPL-3.0 | **有條件相容** | 需符合動態連結/可替換與源碼提供等義務；APK 內嵌 `.so` 需特別處理，且增加 16 KB 與體積風險，建議避免。 |
| GPL-3.0（或 GPLv2-or-later 選擇 GPLv3） | **相容**（GPLv3 與 AGPLv3 可組合，整體維持 AGPLv3 的網路源碼義務） | 需保留完整源碼與授權；不得鎖死額外限制。 |
| GPL-2.0-only | **不相容** | 不可與 AGPLv3 組合；不得引入。 |
| 其他 AGPL-3.0-only | **相容** | 合併散布仍為 AGPL-3.0-only，需保留來源與網路提供源碼義務。 |
| 非商業/禁止改作/來源不明/自訂限制 | **不相容或待核實** | 一律不納入。 |

**本專案現況**：Alpha.2 建議不新增任何第三方 runtime 依賴；若只使用 Android SDK 平台 API 與既有 AndroidX 依賴，授權面變化最小，亦無新增 `.so` 或 ABI 風險。既有 `testImplementation(libs.org.json)` 僅測試用，不隨 APK 散布；若未來改為 runtime 依賴，需另行核對其非標準 JSON License 的相容性與散布義務。

## 1.5 「零額外原生依賴」對 APK 大小、16 KB page size 與簽章維護的優勢

### 1.5.1 本機 Alpha.1 實測基準

| 項目 | 實測值 | 說明 |
| :--- | :--- | :--- |
| Release APK 大小 | `41,975,186 bytes`（約 40.03 MiB） | `dist/release-v0.1.0-alpha.1/YuaCallRecorder-0.1.0-alpha.1.apk`，正式簽章 |
| APK 內 `.so` | `lib/arm64-v8a/libandroidx.graphics.path.so`、`armeabi-v7a`、`x86`、`x86_64` | 共 4 個 ABI、未壓縮合計 `37,392 bytes` |
| 主要體積來源 | `classes.dex` 31,646,816 bytes；`classes2.dex` 9,764,012 bytes；`resources.arsc` 425,400 bytes | 體積主要不是原生庫 |
| 16 KB APK 對齊檢查 | `zipalign -c -P 16 -v 4` → **exit 0 / Verification successful** | 使用 build-tools `36.0.0` |
| ELF 16 KB 對齊 | 4 個 `.so` 的 `PT_LOAD` 對齊皆 `0x4000`（16 KB） | `readelf -lW` 唯讀檢查 |
| 簽章 | RSA-4096 / APK Signature Scheme v2；憑證 DER SHA-256 `ec8ee8c672a231c49617b31076e0f287f7e0a44f421a3282bd07ca4c6bafd15d` | 與 `BuildConfig.PINNED_RELEASE_SIGNER_SHA256` 一致（依 `RELEASE-REPORT.zh-TW.md` 與 `app/build.gradle.kts`） |

### 1.5.2 不新增原生依賴的正向效果

1. **APK 大小與下載體驗**：避免加入 FFmpeg/FFmpeg-Kit 的多 ABI `.so`（體積會遠大於目前現有小 `.so`）；Alpha.2 下載體積與 Alpha.1 相近，降低 OTA 下載失敗、逾時、儲存不足與 `4096` 尺寸/完整性驗證壓力。
2. **16 KB page size**：Android 15+ 裝置逐步採 16 KB 記憶體頁；所有原生 `.so` 的 ELF LOAD 與 APK 內未壓縮 `.so` 都需 16 KB 對齊，否則可能安裝失敗或崩潰。維持零新增 `.so` 可沿用已驗證狀態；若導入任何新 `.so`，必須同時檢查 `readelf`/`llvm-objdump`、`zipalign -P 16` 與實機安裝，不能只看建置成功。
3. **簽章與 OTA 維護**：不必為不同 ABI 產生多份 APK 或改動 `update-manifest.json` 的 `abi` 欄位；`UpdateVerifier.verifyMetadataMatch()` 會比對 `manifest.abi` 與 APK 實際 `.so` ABI 集合，少一層錯配風險。簽章流程仍使用同一把 release key 與同一 pin，避免因依賴替換引入新授權/新簽章步驟。
4. **供應鏈與漏洞面**：不引入第三方原生解碼器/C 程式庫，減少 CVE、授權通知、源碼提供與 NDK 工具鏈維護成本。
5. **重現性與建置環境**：不需 NDK/CMake/預編譯 ABI；本機 JDK 17 + Android SDK 即可重現，降低 `libandroidx.graphics.path.so` 以外的新變數。

> 注意：上述「零額外原生依賴」建立在維持既有 Compose/AndroidX 依賴不新增原生庫的前提下；未來若升級 AndroidX 導致新增 `.so`，仍須重新執行 16 KB 與 ABI 檢查。

## 1.6 建議的 Alpha.2 MP4→M4A 最小設計（零新增依賴）

### 1.6.1 推薦流程

1. **選檔**：使用 SAF `ACTION_OPEN_DOCUMENT`（`audio/*` 或 `video/*`，可含 `video/mp4`）取得唯讀 `content://` URI；不要求 `READ_MEDIA_VIDEO`/`READ_EXTERNAL_STORAGE`。
2. **解析**：`MediaExtractor.setDataSource(context, uri, null)`；掃描軌道，尋找 MIME 為 `audio/mp4a-latm`（AAC）或至少 `audio/` 的音軌；若無音軌回報 `MP4_NO_AUDIO_TRACK`。
3. **只複製不轉碼**：
   - 建立 App 私有暫存 `.m4a.part`（`cacheDir` 或私有工作目錄，完成後刪除）。
   - `MediaMuxer(tempFile, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)`；`addTrack(audioFormat)` → `start()`。
   - 讀取音軌 sample：`readSampleData()` → `writeSampleData()`，保留 `sampleTime` 與 `sampleFlags`；跳過影片軌；必要時依 `maxInputSize` 動態配置 buffer。
   - `stop()`、`release()`，確認輸出大小 > 0 且可被 `MediaExtractor` 重新解析；原子改名為 `.m4a`。
4. **匯出**：以 SAF `ACTION_CREATE_DOCUMENT`（MIME `audio/mp4`、副檔名 `.m4a`）由使用者選位置；取消或失敗時刪除暫存檔、不留下半成品、不誤報成功。
5. **錯誤碼（匿名）**：`MP4_NO_AUDIO_TRACK`、`MP4_UNSUPPORTED_AUDIO_CODEC`、`MP4_DRM_PROTECTED`、`MP4_UNREADABLE_URI`、`M4A_MUX_FAILED`、`M4A_WRITE_FAILED`、`M4A_EXPORT_CANCELLED`、`M4A_OUTPUT_EMPTY`、`M4A_VERIFY_FAILED`。
6. **不支援時的誠實行為**：若來源不是 MP4/M4A 可複製的音訊（例如非 AAC、DRM、受保護內容、損壞容器），直接回報不支援，不靜默用其他編碼器轉檔，不假裝成功。

### 1.6.2 建議驗收案例（實機可與 Q8 合併抽查）

- Samsung 內建螢幕錄影 MP4（H.264/AAC）→ 產出可播放 `.m4a`，音訊時長與來源一致，影片軌被移除。
- 無音軌 MP4、只含非 AAC 音訊、損壞檔、取消 SAF、唯讀目的地、空間不足、同名檔，各自有正確結果且無殘留半成品。
- 匯出前後均不留原始音訊於公開位置；SAF 取消不建立空檔；分享仍只透過既有 `FileProvider` 受限路徑。

---

# 2. Alpha.1 測試盤點與 Alpha.2 Q0–Q8 精簡快速實測表

## 2.1 唯讀檢閱 `docs/DEVICE-TEST.zh-TW.md` 的完整性盤點

已唯讀確認現行文件包含：

| 區段 | 編號範圍 / 數量 | 狀態 |
| :--- | :--- | :--- |
| S25 Ultra 假設驗證清單 | **H01–H13，共 13 項** | 完整保留；全部仍標示「待實機驗證」 |
| 通知存取（NLS）與候選辨識 | N01–N11，共 11 項 | 完整 |
| 錄音中通知與生命週期 | L01–L05，共 5 項 | 完整 |
| 儲存、匯出、分享與刪除 | S01–S09，共 9 項 | 完整；**S09 敘述有 Alpha.1 不一致風險，見 2.1.1** |
| 三道防偽關卡 | 關卡一（耳機隔離）、關卡二（雙軌分離歸屬）、關卡三（通話無損性） | 完整 |
| 五級判定矩陣 | Level 1–5 + 組合摘要表 | 完整；全部待實機驗證 |
| OTA 更新與安裝實機驗收 | **U01–U10，共 10 項** | 完整保留；全部待實機驗證 |

**結論**：H01–H13 與 U01–U10 完整存在，共 23 個主編號；Alpha.2 **不得刪減或合併取代**，Q0–Q8 僅作為「5–10 分鐘初測快速入口」，完整驗收仍保留原 H/N/L/S/U 項目。

### 2.1.1 檢閱發現的文件不一致（Alpha.2 應修正，但本次未改檔）

1. **S09 與實際 manifest 不一致**：`DEVICE-TEST.zh-TW.md` 的 S09 寫「未連網（alpha.1 無 `INTERNET`）」，但現行 `app/src/main/AndroidManifest.xml` 已有 `INTERNET`（供 GitHub Release OTA）且 `README.md` 也說明 `INTERNET` 僅供 OTA。Alpha.2 應改為「確認 `INTERNET` 僅用於 GitHub Release 更新檢查/下載，`usesCleartextTraffic=false`，無錄音上傳、無追蹤/廣告端點、無外部儲存寫入權限」。
2. **版本標頭仍為 Alpha.1**：文件標題、適用版本、`versionCode = 10001`、前置環境表 App 版本仍寫 Alpha.1；Alpha.2 發布時應更新為 `0.1.0-alpha.2` / `10002`，並保留 Alpha.1→Alpha.2 升級對照。
3. **U01/U09 文案**：U01 目前寫「首個正式簽章 Alpha 版」；Alpha.2 應補充「從 Alpha.1 原地升級」與圖示/新功能說明，但不可改寫為已通過實機驗證。
4. **`UpdatePanelState` 硬編碼**：`MainUiState.kt` 的 `currentVersionName = "0.1.0-alpha.1"`、`currentVersionCode = 10001L`；Alpha.2 不改會造成設定頁版本顯示與實際 `BuildConfig` 不一致，Q7 會直接暴露。

## 2.2 Q0–Q8 總覽與時間預算

> 使用時機：日常快速初測/回報；不是取代完整 H01–H13 與 U01–U10。
> **固定非敏感語句**：本地獨講一律說「**蘋果本地七號**」；遠端獨講一律說「**香蕉遠端九號**」。每段獨講 **5–8 秒**；雙講雙方同時各說自己的固定語句 5–8 秒；靜默段雙方不說話 5–8 秒。
> **第一輪優先**：**Q1 → Q4 → Q7**（依序；Q7 可接在 Q1–Q4 後）+ 先做 Q0 準備。Q5、Q6、Q8 為第二輪可選抽查。

| 編號 | 優先 | 預估時間 | 主題 | 對應 Alpha.1 項目 | 主要產出 |
| :---: | :---: | :---: | :--- | :--- | :--- |
| **Q0** | 必做前置 | 30–45 秒 | 安全同意、版本/簽章/圖示與環境確認 | §1、§2、U01、U09（圖示檢查） | 環境與版本摘要（不含個資） |
| **Q1** | **第一輪** | 60 秒 | 媒體控制組：無通話 playback-only + mic-only | **H01** | 兩軌基準 RMS/Peak/zeroRatio、failureCode |
| **Q2** | **第一輪** | 75–90 秒 | 通話中 playback-only：遠端獨講 | **H03 + H02** | `playback.wav` 是否重現「香蕉遠端九號」、audioMode/route/onStop |
| **Q3** | **第一輪** | 75–90 秒 | 通話中 mic-only：本地獨講 + 通話無損 | **H04（部分 H05）** | `mic.wav`、「蘋果本地七號」、`isClientSilenced`、對端聽感 |
| **Q4** | **第一輪** | 110 秒 | 通話中 dual 四段：本地獨講→遠端獨講→雙講→靜默 | **H05 + H08/H09 + 三道防偽關卡核心** | 雙軌分離、四段結果、五級判定 |
| **Q5** | 第二輪可選 | 60–90 秒 | 耳機低漏音複測（有線/藍牙/LE/USB） | **H06 + H07 + 關卡一** | 耳機隔離、路由、遠端是否仍在 `playback.wav` |
| **Q6** | 第二輪可選 | 60–90 秒 | 生命週期/路由切換/鎖屏/投影停止 | **H09 + H12 + H13 + L01/L02** | `onStop()`、`terminationReason`、partial/failed、通知重發/停止 |
| **Q7** | **第一輪** | 60–75 秒 | Alpha.1→Alpha.2 OTA 原地升級與資料保留、圖示 | **U01/U02/U03/U06/U08/U10** | 版本 10002、簽章、更新驗證、錄音/規則/設定保留 |
| **Q8** | 第二輪可選 | 60–90 秒 | 匿名診斷報告匯出/隱私抽查 + MP4→M4A 抽查（若含新功能） | **S03/S08/S09 + N10** | 匿名報告無黑名單欄位、SAF/取消/刪除、M4A 結果 |

**時間控制**：Q0 + Q1 + Q2 + Q3 + Q4 + Q7 合計約 **7–8 分鐘**（Q4 的四段各 5–8 秒、加上切換與欄位記錄，預留 110 秒）；加上 Q5/Q6/Q8 其中一項仍可控制在 10 分鐘內，若三項全做則約 10–11 分鐘，建議分兩通或第二輪再補。

## 2.3 Q0–Q8 詳細操作卡

### Q0｜前置：安全同意、版本/簽章/圖示與環境（30–45 秒）

- **操作**：
  1. 確認雙方知情同意本次測試包含錄音與分析，且同意可隨時停止；**禁止說出真名、電話、地址、帳號、金融或健康資料**。
  2. 確認雙方記住固定語句：「**蘋果本地七號**」「**香蕉遠端九號**」；每段獨講 5–8 秒。
  3. 查看桌面/應用程式清單：Alpha.2 應有原創 App 圖示、名稱 `YuaCallRecorder`，不是空白圖示或 LINE 商標仿作。
  4. 記錄（僅代號/非敏感）：App 版本 `0.1.0-alpha.2`、versionCode `10002`、套件 `com.hmy0901.yuacallrecorder`、簽章顯示為正式簽章；Samsung 型號、Android/One UI、LINE 版本、目前路由（聽筒/擴音/耳機/藍牙）、`RECORD_AUDIO` 與 `POST_NOTIFICATIONS` 權限狀態。
  5. 確認無其他錄音/通話 App 同時佔用麥克風或投影；建議先準備有線/藍牙耳機（Q5 用，第一輪可先不戴）。
- **對應**：§1、§2、U01/U09、圖示檢查。  
- **通過**：版本/圖示/權限/簽章與預期一致；若版本錯誤或無圖示，先記錄但不阻擋 Q1–Q4 的錄音診斷。

### Q1｜H01 媒體控制組（第一輪，60 秒）

- **操作**：
  1. 無通話狀態，選 `僅播放擷取（playback-only）`，播放自有的 `USAGE_MEDIA` 測試音/音樂（非 LINE、非敏感內容）約 5 秒；開始→停止後確認 `playback.wav` 有非零訊號。
  2. 停止後選 `僅麥克風（mic-only）`，本地說「**蘋果本地七號**」5–8 秒；確認 `mic.wav` 有非零訊號。
  3. 查看兩軌 `signalStatus`、RMS、Peak、`zeroSampleRatio`、`isClientSilencedEverTrue`、`failureCode`、`terminationReason`。
- **對應**：H01。  
- **通過**：兩軌皆有 `active_signal` 且可重現測試內容；**若 Q1 失敗，後續 LINE 通話測試在該設定下記為「無法判定」，不可臆測 Line 音訊被排除**。  
- **匿名原因碼**：`MEDIA_CONTROL_PLAYBACK_SILENT`、`MEDIA_CONTROL_MIC_SILENT`、`PROJECTION_CONSENT_MISSING`、`PLAYBACK_INIT_REJECTED`、`MIC_INIT_REJECTED`。

### Q2｜H02/H03：通話中 playback-only 遠端獨講（第一輪，75–90 秒）

- **操作**：
  1. 建立 LINE 通話，確認對方能聽見本地、本地能聽見對方；記錄通話前後 `AudioManager.getMode()`（可由 manifest 的 `audioModeObserved`/事件確認）。
  2. 選 `playback-only`，系統投影授權後開始；本地保持靜默，遠端清楚說「**香蕉遠端九號**」5–8 秒。
  3. 停止；檢查 `playback.wav` 是否重現遠端語句（不是只有提示音/音樂）；記錄路由裝置類型（聽筒/擴音/耳機/藍牙）、`playback.wav` 的 RMS/Peak/zeroRatio、`failureCode`、以及是否出現 `PROJECTION_CALLBACK_ON_STOP`。
  4. **不要**在本步驟開啟雙講或本地說話，避免混淆歸屬。
- **對應**：H02、H03、關卡二（初步）。  
- **判定提示**：
  - `playback.wav` 有遠端語句且 `playback.signalStatus=active_signal` → 遠端可擷取（仍需 Q5 耳機隔離與 Q4 Level 1 完整條件）。
  - `playback.wav` 無遠端語句、只有 `mic.wav` 有文化耦合聲音 → 可能是 Level 3 擴音耦合，**不得**判為 Level 1；需 Q5 耳機複驗。
- **匿名原因碼**：`REMOTE_SIGNAL_ABSENT`、`REMOTE_API_REJECTED`、`REMOTE_POLICY_EXCLUDED`（若事件顯示 `USAGE_VOICE_COMMUNICATION` 或 policy 非 `ALLOW_CAPTURE_BY_ALL`，不得把原因寫成「LINE 一定拒絕」）、`REMOTE_ACOUSTIC_ONLY`、`PROJECTION_STOPPED`。

### Q3｜H04：通話中 mic-only 本地獨講與通話無損（第一輪，75–90 秒）

- **操作**：
  1. 通話中選 `mic-only`，本地說「**蘋果本地七號**」5–8 秒；遠端同時確認是否能清楚聽見本地且通話不中斷、不降音量。
  2. 停止；檢查 `mic.wav` 是否重現本地語句、RMS/Peak/zeroRatio、`clientSilencedSeen`/`clientSilencedEverTrue`、事件 `MIC_CLIENT_SILENCED_TRUE`、`audioModeObserved`、`communicationDeviceType`。
  3. 若本地麥克風無聲或對端聽不到本地，**立即停止**並記錄 `CALL_INTEGRITY_BROKEN`，不可繼續當成正常通話。
- **對應**：H04（部分 H05）、關卡三。  
- **通過**：`mic.wav` 可聽出「蘋果本地七號」，`clientSilencedEverTrue=false`，且對端確認通話無損。  
- **匿名原因碼**：`LOCAL_CLIENT_SILENCED`、`LOCAL_SIGNAL_ABSENT`、`LOCAL_API_REJECTED`、`CALL_INTEGRITY_BROKEN`。

### Q4｜H05 + H08/H09：通話中 dual 四段（第一輪，110 秒）

- **操作**（建議先以現有路由測；有耳機可優先戴耳機以降低擴音耦合，但需在紀錄註明路由）：
  1. 建立通話，選 `雙軌診斷（獨立音軌，dual）`；確認兩軌初始化與投影授權。
  2. **段 1 本地獨講**：遠端靜默；本地說「**蘋果本地七號**」5–8 秒。
  3. **段 2 遠端獨講**：本地靜默；遠端說「**香蕉遠端九號**」5–8 秒。
  4. **段 3 雙講**：雙方同時各說自己的固定語句，持續 5–8 秒。
  5. **段 4 靜默**：雙方不說話 5–8 秒（用於底噪/漏音基準）。
  6. 停止；記錄每軌 RMS/Peak、`zeroSampleRatio`、`startOffsetMs`、`isClientSilencedEverTrue`、`communicationDeviceType`、`headsetIsolatedDeclared`、`remotePeerConfirmedHeardLocal`、`verificationLevel`、`fileStatus`、`terminationReason`。
- **對應**：H05、H08、H09、關卡一/二/三核心。  
- **判定**：
  - 只有滿足「耳機隔離＋雙軌各自有指定片語＋非擴音路由＋`clientSilencedEverTrue=false`＋對端確認無損」才可填 Level 1 候選；否則是 Level 2/3/4/5 或「待確認（未完成耳機隔離對照）」。單次通話不可宣稱 Level 1，仍需 3 通獨立通話重複。
- **匿名原因碼**：`DUAL_TRACK_ONE_SIDE_ONLY`、`REMOTE_SIGNAL_ABSENT`、`LOCAL_SIGNAL_ABSENT`、`REMOTE_ACOUSTIC_ONLY`、`LOCAL_CLIENT_SILENCED`、`HEADSET_NOT_ISOLATED`（註：欄位為 `headsetIsolatedDeclared=false`）、`CALL_INTEGRITY_BROKEN`、`START_OFFSET_DRIFT`。

### Q5｜H06/H07：耳機低漏音複測（第二輪可選，60–90 秒）

- **操作**：使用有線耳機（`TYPE_WIRED_HEADSET`/`TYPE_WIRED_HEADPHONES`）、USB-C 或藍牙（Classic HFP/SCO、LE Audio）重做 Q2/Q3 的遠端/本地各 5–8 秒；確認擴音喇叭完全靜音，遠端聲音仍存在於 `playback.wav`（不是只存在於 `mic.wav`）。
- **對應**：H06、H07、關卡一。  
- **通過**：耳機隔離下遠端聲音仍可從 `playback.wav` 辨識；若戴上耳機後遠端消失，只能記為 Level 3 擴音耦合。  
- **匿名原因碼**：`HEADSET_ROUTE_UNSUPPORTED`、`REMOTE_SIGNAL_ABSENT_ON_HEADSET`、`BLUETOOTH_LE_NOT_NEGOTIATED`（標「未覆蓋」）、`REMOTE_ACOUSTIC_ONLY`。

### Q6｜H12/H13：生命週期、投影停止與路由切換（第二輪可選，60–90 秒）

- **操作**：通話中切換聽筒↔擴音（可行時接/拔耳機）；分別做「貼耳息屏」與「電源鍵鎖定」；從系統狀態列 MediaProjection 晶片停止投影；切回 LINE；觀察 FGS 通知是否重發/可立即停止、manifest 的 `onStop` 事件與 `fileStatus`/`terminationReason`。
- **對應**：H09、H12、H13、L01、L02。  
- **通過**：投影停止後不繼續寫入、不把中斷寫成 `complete`；通知不默默消失；切回 App 不再誤用舊 token；鎖屏/息屏行為照實記「待實機驗證」或「未覆蓋」。  
- **匿名原因碼**：`PROJECTION_STOPPED`、`PROJECTION_CALLBACK_ON_STOP`、`SERVICE_TIMEOUT`、`PERMISSION_REVOKED`、`SILENT_FAILURE_NOT_MARKED`（若 UI 誤報成功）。

### Q7｜U01/U02/U03/U06/U08/U10：Alpha.1→Alpha.2 OTA 原地升級與資料保留（第一輪，60–75 秒）

- **前置**：手機已安裝**正式簽章 Alpha.1**（`10001`），至少有 1 筆測試錄音（含 `manifest.json`、兩軌 WAV）、1 條指定對象規則、非預設設定、至少 1 筆診斷事件；先記下這些資料是否存在（不要上傳真實內容）。
- **操作**：
  1. 開啟 Alpha.1，於設定與關於確認 Preview 頻道；按「立即檢查更新」，應看到 `0.1.0-alpha.2`（`10002`，prerelease）與正確的 APK 大小/摘要（由 GitHub Release 提供）。
  2. 依正常 UI 下載→等待 SHA-256/簽章/套件/versionCode 驗證→按安裝→若有「允許安裝未知應用程式」引導則前往系統設定開啟→返回確認→於 Android 系統安裝器由使用者確認安裝。
  3. 升級後檢查：版本顯示 `0.1.0-alpha.2` / `10002`、套件相同、簽章為同把正式簽章；桌面出現原創 App 圖示；既有錄音可播放/匯出；規則、設定、診斷事件仍存在；未要求清除資料或重新登入。
  4. 再按檢查更新應顯示已最新（或無更高版本），不重複安裝；確認 `allowBackup=false` 與 `dataExtractionRules` 未變。
- **對應**：U01、U02、U03、U06、U08、U10；UI 版本字串需與 `BuildConfig` 一致。  
- **通過**：原地升級成功且資料完整；若簽章不同、versionCode 非 10002、manifest 摘要不符或安裝流程跳出權限授予失敗，記下匿名原因碼但不繞過系統安裝器。  
- **匿名原因碼**：`OTA_MANIFEST_UNAVAILABLE`、`OTA_NO_ELIGIBLE_RELEASE`、`OTA_DOWNLOAD_TIMEOUT`、`OTA_SHA256_MISMATCH`、`OTA_SIGNER_MISMATCH`、`OTA_VERSION_CODE_REJECTED`、`OTA_VERSION_NAME_MISMATCH`、`OTA_ABI_MISMATCH`、`OTA_INSTALL_PERMISSION_REQUIRED`、`OTA_INSTALL_CANCELLED`、`OTA_DATA_NOT_PRESERVED`。

### Q8｜S03/S08/S09 + 匿名診斷匯出 + MP4→M4A 抽查（第二輪可選，60–90 秒）

- **操作**：
  1. 從錄音紀錄選擇「匿名診斷報告」匯出（不是含原始 WAV 的完整診斷 ZIP）；用 SAF 存到自選位置並打開檢查 JSON：只含 allowlist 欄位，不含錄音檔、`displayTitle`、`ruleId`、`sessionId`、精確 UTC 時間、SHA-256、通知/聯絡人/檔案路徑等（詳見 3.3）。
  2. 另外抽查「匯出單軌 WAV」的取消、同名檔、失敗訊息；確認取消不建立空檔、不誤報成功；確認 App 無外部儲存寫入權限、無上傳錄音行為（`INTERNET` 僅供 OTA）。
  3. 若 Alpha.2 包含 MP4→M4A：以一段自製非敏感 MP4（可由 Samsung 內建螢幕錄影產生，不錄 LINE/個資）提取 `.m4a`，確認可播放、時長一致、無影片軌；另測取消 SAF 與無音軌檔的錯誤碼。
- **對應**：S03、S08、S09、N10；新功能 MP4→M4A 驗收案例。  
- **匿名原因碼**：`ANON_REPORT_BLACKLIST_LEAK`（若出現黑名單欄位即失敗）、`EXPORT_CANCELLED`、`EXPORT_WRITE_FAILED`、`MP4_NO_AUDIO_TRACK`、`MP4_UNSUPPORTED_AUDIO_CODEC`、`M4A_MUX_FAILED`、`M4A_EXPORT_CANCELLED`。

## 2.4 使用者 5 項實機回饋 → 可觀察診斷欄位與匿名原因碼

> **資料邊界說明**：工作區現有檔案中未找到「使用者 5 項實機回饋」的原文逐字紀錄。以下依 Alpha.1 已知限制、Alpha.2 交付內容與現有程式可觀察欄位整理為 F1–F5 五個高機率主題；若上游有原文，請以語意對應同一列。若第 5 項原文是 OTA/更新安裝，請直接對應 3.1 與 Q7 的 `OTA_*` 原因碼（該主題仍已納入第一輪強制測試）。

| 編號 | 回饋主題（Alpha.1 實機可能情境） | 可觀察診斷欄位（現有 / 待新增） | 匿名原因碼 | 判讀與不可宣稱事項 |
| :--- | :--- | :--- | :--- | :--- |
| **F1** | **安裝後桌面找不到 App／沒有專屬圖示，或版本難辨識** | 現有/發布：`appVersion`、`buildType`、`versionCode`、`versionName`、manifest `android:icon`/`roundIcon`、Lint `MissingApplicationIcon`、`BuildConfig.VERSION_NAME`；Alpha.2 Q0/Q7 | `APP_ICON_MISSING`（QA/靜態檢查碼）；`VERSION_DISPLAY_MISMATCH` | 這是 UI/封裝問題，不是錄音 API 失敗；不得用 LINE 商標補圖。修復後 Lint 應不再有 `MissingApplicationIcon`，Q0/Q7 需確認圖示與版本。 |
| **F2** | **通話錄音只有單邊／遠端聲音沒有出現在 `playback.wav`** | 現有：`tracks[PLAYBACK].signalStatus`（`no_remote_signal`/`active_signal`/`api_rejected`/`unavailable`）、`errorCode`、`metrics.rmsDbfs`、`peakDbfs`、`zeroSampleRatio`、`allZeroFrameRatio`、`digitalSilenceFloorRatio`、`audioModeObserved`、`communicationDeviceType`、`verificationLevel`（`level_2_local_only`/`level_3_acoustic_coupling`/`level_4_silence_or_zero`/`level_5_api_rejected`/`unknown_needs_headset_check`）；事件 `PLAYBACK_CONFIG_CHANGED`（`usages`/`policies`）、`PROJECTION_CALLBACK_ON_STOP` | `REMOTE_SIGNAL_ABSENT`、`REMOTE_API_REJECTED`、`REMOTE_POLICY_EXCLUDED`、`REMOTE_ACOUSTIC_ONLY`、`REMOTE_TRACK_UNAVAILABLE`、`PROJECTION_STOPPED` | `playback.wav` 全零不代表 LINE 一定禁用第三方；也可能是 `USAGE_VOICE_COMMUNICATION`/capture policy/路由/投影停止。若只有 `mic.wav` 有遠端聲音且路由是擴音，只能判 Level 3，不能稱雙向數位錄音。 |
| **F3** | **通話中本地麥克風無聲、被系統靜音，或對方聽不到本地** | 現有：`tracks[MIC].signalStatus`（`silence_or_zero`/`active_signal`/`api_rejected`）、`metrics.clientSilencedSeen`、`clientSilencedEverTrue`、`rmsDbfs`、`peakDbfs`、`zeroSampleRatio`、`maxConsecutiveZeroMs`、`errorCode`、事件 `MIC_CLIENT_SILENCED_TRUE`、`AUDIO_MODE_CHANGED`、`COMM_DEVICE_CHANGED`、`remotePeerConfirmedHeardLocal`、`terminationReason` | `LOCAL_CLIENT_SILENCED`、`LOCAL_SIGNAL_ABSENT`、`LOCAL_API_REJECTED`、`CALL_INTEGRITY_BROKEN` | `clientSilencedEverTrue=true` 證實系統回報本 App 被靜音；`remotePeerConfirmedHeardLocal=false` 表示通話無損性未通過或已破壞，兩者不可混為一談。不得建議使用者 Root/Shizuku/無障礙繞過。 |
| **F4** | **指定對象／通話候選通知沒有提示、或期待自動開始錄音** | 現有：`CallCandidate.reasonCode`（`UNKNOWN_DIRECTION`、`MISSING_OR_MASKED_IDENTITY`、`MULTIPLE_RULES`、`NO_EXACT_IDENTITY`、`DIRECTION_DISABLED`、`EXACT_RULE`）、`CandidateConfidence`、NLS 權限/通知權限狀態、`ruleId`（**僅存在與否，不匯出原文**）；待新增：匿名候選統計（收到 LINE 通知數、符合 `CATEGORY_CALL`/CallStyle 數、被遮罩數、提示數，**不存原文/姓名/key**） | `NLS_PERMISSION_MISSING`、`CALL_NOTIFICATION_UNSEEN`、`RULE_IDENTITY_MASKED`、`RULE_AMBIGUOUS`、`RULE_NO_EXACT_MATCH`、`RULE_DIRECTION_DISABLED`、`RULE_EXACT_MATCH_PROMPTED`、`POLICY_MANUAL_TAP_REQUIRED` | Android 14–16 的 while-in-use 限制與 `MediaProjection` 互動授權下，「通知自動背景啟動錄音」不是可實作承諾；合法邊界是「提示通知→使用者點擊→前景授權→手動開始」。`POLICY_MANUAL_TAP_REQUIRED` 是設計邊界，不是 App crash。 |
| **F5** | **想把本機既有 MP4（例如螢幕錄影）轉成 M4A／找不到本機提取音軌入口** | 現有：無（Alpha.1 尚未有 MP4→M4A UI）；Alpha.2 待新增匿名欄位：`sourceMimeClass`（`video/mp4`/其他）、`hasAudioTrack`、`audioCodecClass`（`aac`/其他/不可讀）、`inputDurationMs`、`outputDurationMs`、`copiedSampleCount`、`outputBytes`、`extractResult`、`errorCode` | `MP4_NO_AUDIO_TRACK`、`MP4_UNSUPPORTED_AUDIO_CODEC`、`MP4_DRM_PROTECTED`、`MP4_UNREADABLE_URI`、`M4A_MUX_FAILED`、`M4A_WRITE_FAILED`、`M4A_EXPORT_CANCELLED`、`M4A_OUTPUT_EMPTY`、`M4A_VERIFY_FAILED` | 只承諾「本機、使用者主動選檔、無上傳、AAC 音軌無損複製」；不可承諾所有 MP4 編碼/DRM 皆可提取；失敗時保留原檔、不建立假成功檔。 |

### 2.4.1 補充對照：若原回饋包含 NLS 受限設定、OTA 或隱私匯出

| 可能回饋 | 可觀察欄位 | 匿名原因碼 |
| :--- | :--- | :--- |
| Android 13+ 找不到「通知存取權」或顯示「受限制設定」 | `nlsEnabled`、系統設定頁可達性、`POST_NOTIFICATIONS`、`NotificationManager.areNotificationsEnabled()`、提示通知是否建立 | `NLS_PERMISSION_MISSING`、`NLS_RESTRICTED_SETTING`、`NOTIFICATION_PERMISSION_MISSING` |
| OTA 找不到更新／下載失敗／無法安裝未知來源 | 見 3.1：`updatePhase`、`availableVersionName/Code`、`downloadProgress`、`errorMessage`（僅 allowlist 碼）、`canRequestPackageInstalls()`、`verifiedUpdateSha256` 狀態（不匯出 hash 原文） | `OTA_*`（3.1 清單） |
| 匯出/分享後擔心個資 | `ExportManager.Format`、匿名報告 schema、黑名單檢查結果、SAF 結果、FileProvider URI 不落地 | `ANON_REPORT_BLACKLIST_LEAK`（失敗）、`ANON_REPORT_OK` |

### 2.4.2 匿名原因碼使用原則

1. **只輸出列舉碼**，不可把例外訊息、檔案 URI、套件原始通知文字、聯絡人欄位、`Throwable.stackTrace` 或 `failureCode` 任意字串直接放入報告。
2. 既有 `failureCode`/`errorCode` 需以 allowlist 對照；例如 `MIC_INIT_EX_SecurityException` 可保留「類別名」但更建議映射為 `LOCAL_API_REJECTED`，避免洩漏內部例外細節。
3. 原因碼與數值指標成對保存（例如 `REMOTE_SIGNAL_ABSENT` + `playback.zeroSampleRatio` + `playback.signalStatus`），才能區分「沒有聲音」與「API 拒絕」。
4. 單次結果不得取代 3 通獨立通話與完整 H01–H13/U01–U10。

---

# 3. Alpha.2 回歸與發布風險檢核清單

## 3.1 OTA 原地升級相容性（最高優先）

### 3.1.1 不可變更的信任與識別欄位

| 項目 | Alpha.2 要求 | 核實位置 / 風險 |
| :--- | :--- | :--- |
| `applicationId` / `namespace` | 維持 `com.hmy0901.yuacallrecorder` | `app/build.gradle.kts`；不可加 `.debug` suffix 或改名，否則 Android 視為不同 App 且 FileProvider authority 改變 |
| `versionCode` | **`10002`**（須 > 10001；不可重用） | `app/build.gradle.kts`；`UpdateVerifier.isPackageUpgrade()` / `verifyMetadataMatch()` 會拒絕 `<= installedVersionCode` |
| `versionName` | **`0.1.0-alpha.2`**（SemVer 須 > `0.1.0-alpha.1`） | `app/build.gradle.kts`；`SemVer` 以數值比較 alpha；`update-manifest.json` 的 `versionName` 與 tag `v0.1.0-alpha.2` 必須一致 |
| 簽章金鑰 | **沿用同一把 release 金鑰**，不可更換 | 憑證 DER SHA-256 必須仍為 `ec8ee8c672a231c49617b31076e0f287f7e0a44f421a3282bd07ca4c6bafd15d` |
| 內嵌 pin | `pinnedReleaseSignerSha256` 維持同值 | `app/build.gradle.kts`；若誤改，App 自己會拒絕 Alpha.2 或安裝器會因簽章不同失敗 |
| APK 狀態 | 非 debuggable、正式簽章、與 Alpha.1 相同簽章 | `scripts/release-github.sh` 驗證 `apksigner` / `aapt2`；`UpdateVerifier` 拒絕 `DEBUGGABLE_APK` |
| Release 中繼資料 | `tag=v0.1.0-alpha.2`、`prerelease=true`、`schemaVersion=1`、`apkSizeBytes`/`apkSha256` 與實際 APK 完全一致、`signerCertSha256` 同上 | `scripts/release-github.sh` 產生 `dist/release-v0.1.0-alpha.2/update-manifest.json`；不可手改或上傳不一致檔案 |
| `abi` | 若維持零新增原生庫，應仍為 Alpha.1 的 `arm64-v8a,armeabi-v7a,x86,x86_64`（依實際 APK `.so` 自動產生）；若新增/移除 `.so` 必須與 manifest 一致並重驗 16 KB | `UpdateManifestParser` 白名單 ABI；`UpdateVerifier.verifyMetadataMatch()` 比對 `declaredAbis == archive.nativeAbis` |
| 版本顯示 | 更新 `UpdatePanelState` 中 `currentVersionName`/`currentVersionCode` 或改由 `BuildConfig.VERSION_NAME`/`VERSION_CODE` 提供 | 目前 `MainUiState.kt` 硬編碼 Alpha.1；Q7 會看到錯誤版本 |

### 3.1.2 必須保留的 Alpha.1 本機資料

- **錄音**：`noBackupFilesDir/recordings/<uuid>/`（`manifest.json`、`mic.wav`、`playback.wav` 等）。Alpha.2 不可改目錄名稱、不可在升級啟動時清除或強制遷移覆寫；`RecordingRepository.readManifest()` 必須能讀取 Alpha.1 的 `schemaVersion = 2` manifest，新增欄位需可缺省。
- **指定對象規則**：`noBackupFilesDir/automation/rules.json`；`ruleId` 仍為不透明 UUID，升級後可讀取/切換/刪除。
- **設定與偏好**：consent 偏好、`notification_automation`（NLS 提示開關）、`UpdatePreferences`（頻道/自動檢查/上次檢查/重試）、通知頻道設定（相同 channel ID 若保留可沿用既有設定，不可在升級時誤刪）。若 Alpha.2 改 channel ID 需建立新頻道並保持舊行為相容。
- **診斷事件**：既有逐軌 metrics 與 events 應可繼續讀取/顯示；不可只讀新 schema 而丟棄舊錄音。
- **隱私邊界**：`allowBackup=false`、`fullBackupContent=false`、`dataExtractionRules` 排除不得放寬；`INTERNET` 僅供 GitHub Release OTA，不可新增上傳/分析 SDK；不得為升級而要求新外部儲存權限。
- **備份提醒**：Alpha.1 文件提醒 Debug→Release 需先匯出備份；Alpha.1→Alpha.2 若皆正式簽章則可原地升級。升級流程不可靜默安裝或繞過系統安裝器。

### 3.1.3 OTA 實機/回歸測試必查（與 Q7 對應）

- [ ] Alpha.1 正式簽章（10001）→ Alpha.2 正式簽章（10002）App 內檢查更新可發現 `v0.1.0-alpha.2`（Preview 頻道，`prerelease=true`）。
- [ ] 下載後 `SHA-256`、大小、簽章憑證 pin、`applicationId`、`versionName`、`versionCode`、非 debuggable、ABI 皆通過；任一失敗拒絕啟動安裝器並刪除暫存 APK。
- [ ] 「允許安裝未知應用程式」流程由系統設定引導，未授權不啟動安裝器；使用者明確確認後才開啟系統安裝器。
- [ ] 升級後版本顯示 10002 / `0.1.0-alpha.2`；桌面有原創圖示；既有錄音/規則/設定/診斷紀錄完整保留且可播放/匯出。
- [ ] 錄音進行中不檢查下載/不彈出/不安裝（U07）；取消下載清除 `.part`（U05）；降版/錯版/簽章不符被拒絕（U06）。
- [ ] 同一簽章 pin 在 Alpha.2 原始碼與 APK 驗證結果一致；`update-manifest.json` 與 `dist/` 不提交 Git（`.gitignore` 已忽略 `dist/` 與 `*.apk`）。
- [ ] 不重複安裝：升級後再次檢查應為已最新（或僅提供更高版本），不循環安裝同一版。

## 3.2 公開歷史隔離風險（最高優先）

### 3.2.1 本機唯讀實證（2026-12-30）

```text
main        = de3aa2f
origin/main = bec2ec4（tag v0.1.0-alpha.1、public-main）
git merge-base main origin/main → 無共同祖先（NO_MERGE_BASE）
origin/main..main  → 27 個 local-only commits
main..origin/main  → 1 個 public-only commit（bec2ec4）
```

**意涵**：目前工作區 HEAD 在本機 `main`（`de3aa2f`），它**不是**公開 `origin/main`（`bec2ec4`）的後代；若直接在任何以本機 `main` 為基礎的 commit 上建立 `v0.1.0-alpha.2` tag，`git push origin refs/tags/v0.1.0-alpha.2` 會連帶把 27 個舊 commit 及其歷史推上 GitHub，造成內部開發歷程/識別碼/路徑外洩。`scripts/release-github.sh` 目前只檢查工作樹乾淨與 tag 不存在，**沒有檢查祖先鏈**，不能假設它會阻止這件事。

### 3.2.2 強制流程

1. **不要** commit 或 push 本機 `main`，**不要** merge/rebase 本機 `main` 到公開分支；不要 push `public-main`/`main` 舊分支；不要把 `de3aa2f` 當作 Alpha.2 起點。
2. 以 `origin/main`（或本地 `public-main` = `bec2ec4`）建立**全新的公開工作分支/worktree**（例如 `release/alpha2-public` from `bec2ec4`）；將 Alpha.2 變更以新 commit 套用/重套（若要重用舊 commit，必須逐 commit cherry-pick 且確認其 parent 只在 `bec2ec4` 之後，不可把 merge commit 或私人 commit 一起帶入）。
3. 發布前必查：
   - `git merge-base --is-ancestor bec2ec4 HEAD` 必須成功（exit 0）。
   - `git rev-list --count origin/main..HEAD` 應等於本次新增的公開 commit 數（理想 1–數個），且 `git log --oneline origin/main..HEAD` 逐筆檢視無私人訊息。
   - `git rev-list HEAD` 的祖先中不得出現任何本機 `main` 舊 commit（例如 `git merge-base --is-ancestor de3aa2f HEAD` 必須失敗）。
   - `git status --porcelain` 乾淨、`dist/`/keystore/敏感檔未被追蹤、敏感字串掃描 0 筆。
   - 建議在 `scripts/release-github.sh` 未來加入上述祖先白名單/檢查（本次唯讀研究不修改腳本）。
4. 發布時只推 `refs/tags/v0.1.0-alpha.2`（由新公開 commit 建立 annotated tag）；**絕不**執行 `git push origin main`、`git push --all`、`git push --tags`（會把其他舊 tag/分支一起推）。推送後以 GitHub API 檢查 `v0.1.0-alpha.2` 的 commit parents 與 compare `v0.1.0-alpha.1...v0.1.0-alpha.2` 只含預期變更。
5. 本報告檔案本身也只在新的公開分支提交；不可把 `.git` 內舊 reflog、內部 agent 名稱/本機絕對路徑/工作區 ID 放入文件或 commit message；`docs/research/*` 需再次確認無內部識別碼。

## 3.3 匿名診斷報告匯出：必查隱私欄位黑名單

### 3.3.1 現況風險

- 目前 `ExportManager.Format.DiagnosticZip` 的內容是 `manifest.json` + 精選 WAV 檔（`tracks` 中未失敗者）。這是「完整診斷 ZIP」，**內含原始音訊**，且 `manifest.json` 目前包含：
  - `displayTitle`（可由使用者重新命名，可能含聯絡人姓名或其他個資）
  - `sessionId`（UUID，可跨檔案連結）
  - `startedAtUtc` / `endedAtUtc`（精確 UTC 時間）
  - `ruleId`（可對應到 `automation/rules.json` 的聯絡人規則，即使本身是 UUID 仍可連結）
  - `tracks[].sha256`（音訊指紋，可用於比對）
  - `events[].detail`（自由文字；目前多為數值，但如 `MIC_TRACK_INITIALIZED` 含 `sessionId=<audioSessionId>`，未來若加入例外訊息/URI 會洩漏）
- 因此 **不可** 把 `DiagnosticZip` 改名或直接當「匿名報告」上傳/分享；Alpha.2 應新增獨立格式（例如 `AnonymousDiagnosticReport` JSON，或 `.json`/不含音訊的 zip）並使用**白名單輸出**，不要用黑名單刪除（避免漏欄位）。

### 3.3.2 黑名單（任一出現即判定失敗 `ANON_REPORT_BLACKLIST_LEAK`）

**音訊與檔案內容**
- `mic.wav`、`playback.wav`、原始 MP4/M4A、任何音訊/影片位元組、`FileProvider` 暫存音訊、匯出目的地 URI、`cacheDir`/`noBackupFilesDir`/`/data/...` 路徑、檔名含使用者輸入。

**身分、聯絡人與通知**
- `displayTitle`、使用者重新命名文字、`displayAlias`、`exactKeyOrAlias`、`ruleId`、`rules.json` 全文、`ContactRule`、`Person.name`、`Person.key`、`Person.uri`、電話號碼、Email、`EXTRA_TITLE`/`EXTRA_TEXT`/`EXTRA_BIG_TEXT`/`EXTRA_MESSAGES`/`EXTRA_CALL_PERSON`/`EXTRA_PEOPLE_LIST`、LINE 聊天內容、通知原文、聯絡人名稱、模糊/遮罩前的原始識別值、`CallCandidate` 原文欄位（僅可保留 allowlist 的 `reasonCode`、方向、confidence 與匿名計數）。

**可連結識別與精確時間**
- `sessionId`、`ruleId`、`sha256`、精確 `startedAtUtc`/`endedAtUtc`（僅保留 `durationMs`；若需日期可僅保留粗略 `yyyy-MM` 或完全省略）、`audioSessionId`、`clientAudioSessionId`、`observedAtElapsedMs` 以外的 absolute timestamp、檔案 URI（含 document ID）、SAF 目的地 URI、UUID。

**裝置/網路/系統識別**
- IMEI/MEID、Android ID、Advertising ID、序列號（`Build.getSerial`）、SIM/電信商/電話號碼、MAC、BSSID、SSID、IP、網路類型細節、位置/GPS、帳號/登入資訊、已安裝 App 清單、剪貼簿、帳號 Email、`Build.FINGERPRINT`/`Build.SERIAL`、完整 `Settings` 值、`ContentResolver` 查詢結果、NotificationListener 原始事件。

**內部實作與秘密**
- 例外訊息/stack trace 原文（可能含路徑/URI/類別/第三方套件資訊）、`Throwable.toString()`、原始 `failureCode` 任意字串（需 allowlist）、`events[].detail` 自由文字（需重新格式化為數值 allowlist）、`lastError` 原文、keystore/密碼/token/環境變數、`local.properties`、本機絕對路徑、工作區/agent 識別碼、Git commit/內部歷史、`dev` 日誌中的 file path。

### 3.3.3 建議 allowlist（匿名報告可包含）

| 類別 | 可包含欄位（僅列舉/數值） |
| :--- | :--- |
| 版本與模式 | `schemaVersion`、`appVersion`、`buildType`、`captureMode`、`fileStatus`、`verificationLevel`、`terminationReason` |
| 時間與環境（粗粒度） | `durationMs`、`audioModeObserved`（整數/enum 名稱）、`communicationDeviceType`（整數/enum 名稱）；可選 `androidApiLevel`（或僅 `deviceFamily=Samsung`，需明示） |
| 通話判讀 | `headsetIsolatedDeclared`、`remotePeerConfirmedHeardLocal`、`failureCode`（allowlist 碼） |
| 逐軌（不含音訊） | `id`（MIC/PLAYBACK）、`source`（固定常數，不含路徑）、`encoding`、`sampleRateHz`、`channels`、`bitsPerSample`、`startOffsetMs`、`dataBytes`、`durationMs`、`fileStatus`、`signalStatus`、`errorCode`（allowlist） |
| 訊號指標 | `sampleCount`、`rmsDbfs`、`peakDbfs`、`maxAbsSample`、`zeroSampleRatio`、`allZeroFrameRatio`、`maxConsecutiveZeroMs`、`digitalSilenceFloorRatio`、`clientSilencedSeen`、`clientSilencedEverTrue` |
| 事件 | 僅 allowlist 的 `eventType` + 重新格式化後的數值欄位（例如 `elapsedMs`、`mode`、`deviceType`、`count`、`usages`、`policies`、`anySilenced`、`ownSilenced`）；**不可直接輸出原 `detail` 字串** |
| 候選統計（若新增） | 方向、confidence 列舉、reasonCode 列舉、匿名計數；**不可**包含 alias/personKey/原始通知 |
| 提取結果（若新增） | `extractResult`、`sourceMimeClass`、`audioCodecClass`、`hasAudioTrack`、`inputDurationMs`、`outputDurationMs`、`copiedSampleCount`、`outputBytes`、`errorCode`（allowlist） |

### 3.3.4 建議實作與測試

- 新增 serializer（例如 `AnonymousDiagnosticReport.serialize(manifest)`）只構造 allowlist JSON；不要 `JSONObject` 複製後刪欄位，避免新增欄位時漏刪。
- 匿名報告檔名固定為通用名稱（例如 `yua-diagnostic-anonymous.json`），不含 UUID/時間/姓名；匯出 UI 明確標示「不含錄音、名稱、規則、UUID、精確時間」；與「完整診斷 ZIP（含原始錄音）」清楚分離。
- 單元測試：對 `RecordingSessionManifest` 填入已知哨兵字串（如 `displayTitle="SENTINEL_NAME"`、`ruleId="SENTINEL_RULE"`、`sessionId="SENTINEL_UUID"`、`sha256="SENTINEL_HASH"`、`events.detail="SENTINEL_PATH"`）後序列化匿名報告，斷言輸出字串**完全不含**每個哨兵；另以 grep/JSON key allowlist 測試。
- 匿名報告不可自動上傳；分享僅在使用者明確操作後經 SAF/FileProvider 進行；不新增網路端點。

## 3.4 `MissingApplicationIcon` Lint 警告改善建議（不冒用 LINE 商標）

### 3.4.1 現況

- `app/build/reports/lint-results-debug.txt` 顯示：`AndroidManifest.xml:16 Warning: Should explicitly set android:icon, there is no default [MissingApplicationIcon]`。
- `AndroidManifest.xml` 的 `<application>` 目前沒有 `android:icon` / `android:roundIcon`，因此桌面可能顯示預設/空白圖示，且 Lint 有 1 筆 Warning。
- 目前 `res/` 只有 `values/strings.xml`、`values/themes.xml`、`xml/data_extraction_rules.xml`、`xml/file_paths.xml`，沒有任何 icon drawable/mipmap。

### 3.4.2 建議修正（最小、原創、合規）

1. 新增原創 vector foreground（例如 `res/drawable/ic_launcher_foreground.xml`）：以「兩條音軌波形/麥克風簡化幾何」或字母 `Y` 波形為主題；使用中性/自有配色（例如深藍綠或紫藍），**不得**使用 LINE 的綠色對話泡泡、`LINE` 字樣、LINE 官方商標或近似商標。
2. 新增背景色（`res/values/colors.xml` 或 drawable），建立 `res/mipmap-anydpi-v26/ic_launcher.xml` 與 `ic_launcher_round.xml`：
   ```xml
   <adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
       <background android:drawable="@color/ic_launcher_background" />
       <foreground android:drawable="@drawable/ic_launcher_foreground" />
   </adaptive-icon>
   ```
   `minSdk = 31` 已高於 API 26，adaptive icon 可直接使用；若擔心部分啟動器/工具相容，可再補傳統 mipmap PNG（非必須，但 Release 前以實機桌面與設定頁確認）。
3. 在 `AndroidManifest.xml` `<application>` 加入：
   - `android:icon="@mipmap/ic_launcher"`
   - `android:roundIcon="@mipmap/ic_launcher_round"`（可選但建議）
4. 建議同時將通知 small icon 從系統 `android.R.drawable.ic_btn_speak_now` / `ic_dialog_info` 換成自有單色 vector（例如 `res/drawable/ic_stat_yua_recording.xml`），避免 OEM 圖示差異；但此非 `MissingApplicationIcon` 必要條件。
5. 驗收：
   - `./gradlew lintDebug` 不再出現 `MissingApplicationIcon`（原 24 warnings → 至少 23；其餘 23 筆可另行清理）。
   - 檢查 `aapt2 dump badging` / 桌面/設定頁圖示與 `roundIcon` 正常顯示。
   - 檢查 repo 內無 LINE logo/商標素材、無「LINE 官方」暗示；README/設定與關於頁仍保留「與 LINE 官方無關」聲明。
   - 不新增任何權限或原生依賴，不影響簽章 pin 與 APK 大小結構。

## 3.5 其他 Alpha.2 回歸風險與建議檢核

| 風險 | 說明 | 建議處理/驗收 |
| :--- | :--- | :--- |
| **文件版本殘留 Alpha.1** | `DEVICE-TEST`、`README`、`Models.kt` 註解、`UpdatePanelState` 預設值、`RELEASE-REPORT` 仍為 Alpha.1/10001 | 版本升級時同步更新；或 `UpdatePanelState` 改讀 `BuildConfig`；避免 Q0/Q7 對不上 |
| **S09 敘述過時** | 文件稱 Alpha.1 無 `INTERNET`，實際 manifest 有 `INTERNET` 供 OTA | 修改 S09 為「`INTERNET` 僅 OTA，禁止上傳錄音/追蹤」；維持 `usesCleartextTraffic=false` |
| **Android 15+ 鎖屏/投影生命週期** | 純音訊無 `VirtualDisplay` 的鎖屏豁免非公開 API 承諾；S25 Ultra 行為待實機 | Q6/H13 必測；`onStop()` 必須標記 `partial`/`failed`，不得寫成 complete |
| **通話中麥克風靜音** | `isClientSilenced()` 可能為 true、PCM 全零；`VOICE_COMMUNICATION` 實驗選項可能破壞通話 | Q3/Q4 必須同時記錄 `clientSilencedEverTrue`、RMS/Peak/zeroRatio 與對端聽感；破壞通話立即停止，不得列為可行方案 |
| **LINE 遠端擷取政策** | `USAGE_VOICE_COMMUNICATION`、`ALLOW_CAPTURE_BY_SYSTEM/NONE`/manifest false 會使 `playback.wav` 無遠端聲；也可能被誤判 | Q2/Q4/Q5 以低漏音耳機隔離與獨立 `playback.wav` 驗證；在報告中只寫「該條件未擷取到」，不臆測內部開關 |
| **音訊檔案狀態誠實性** | 失敗、全零、投影中止、寫入失敗不可標為成功；`manifest.json` schema 2 與 `WavTrackWriter` 原子寫入需維持 | 保留既有 `complete`/`partial`/`failed` 與逐軌 `signalStatus`；匿名報告不改變原 manifest 完整性 |
| **MP4→M4A 權限/邊界** | 不可為選檔新增外部儲存權限；不可輸出半成品或覆寫來源；DRM/非 AAC 必須拒絕 | 使用 SAF；Q8 驗收取消/無音軌/壞檔；增加單元/儀器測試（若可） |
| **Lint/依賴** | 現有 24 warnings（2 AndroidGradlePluginVersion、7 GradleDependency、1 MissingApplicationIcon、1 ObsoleteSdkInt、2 UnusedResources、1 UsableSpace、10 UseKtx） | 至少修 `MissingApplicationIcon`；其餘可視時間順手修（`UpdateInstaller.kt` ObsoleteSdkInt、unused strings、UsableSpace 建議等），但不要把大量依賴升級混入 Alpha.2 造成 OTA 風險 |
| **發布腳本祖先檢查** | 目前只推 tag，未驗證 tag 祖先是否只含公開 commit；也無敏感字串掃描門檻 | 發布前人工執行 3.2 檢查；未來建議把公開祖先/敏感掃描加入腳本，但本次不修改 |
| **測試覆蓋** | 現有 103 項單元測試；Alpha.2 新功能（MP4→M4A、匿名報告、icon/Lint）需補測試 | 新增單元測試：MP4 提取錯誤碼/safe filename、匿名報告哨兵測試、版本/OTA manifest 測試；實機依 Q0–Q8 + H/U 未刪減 |

## 3.6 Alpha.2 發布前 Gate 清單

- [ ] 版本：`versionName=0.1.0-alpha.2`、`versionCode=10002`、`applicationId=com.hmy0901.yuacallrecorder`、`targetSdk/compileSdk=36`、`minSdk=31` 維持；無 `applicationIdSuffix`。
- [ ] 簽章：同一 release keystore、同一 pin（`ec8ee8...d15d`）、APK 非 debuggable；`dist/` 與 keystore 不入 Git。
- [ ] 公開分支：從 `bec2ec4` 起點；`git merge-base --is-ancestor bec2ec4 HEAD` 成功；無本機 `main` 舊 commit；只推 `refs/tags/v0.1.0-alpha.2`。
- [ ] OTA 驗證：`dist/release-v0.1.0-alpha.2/update-manifest.json` 的 tag/versionName/versionCode/package/prerelease/大小/SHA-256/signer pin/ABI 全部一致且與實際 APK 相符；U01/U02/U03/U06/U08/U10（至少 Q7）通過或如實標記待實機。
- [ ] 資料保留：`noBackupFilesDir/recordings`、`automation/rules.json`、consent/update/notification prefs 升級後完整；舊 schema 2 manifest 可讀；`allowBackup=false`/`dataExtractionRules` 未放寬。
- [ ] 匿名報告：獨立 allowlist 格式、哨兵測試通過、不含 WAV/標題/規則/UUID/時間/hash/路徑/通知；`DiagnosticZip` 仍清楚標示含原始錄音。
- [ ] App 圖示：`android:icon`/`roundIcon` 已設、原創且不冒用 LINE 商標；Lint 無 `MissingApplicationIcon`。
- [ ] MP4→M4A（若納入）：零新增原生依賴；SAF 選檔/匯出；取消與錯誤不留下半成品；非 AAC/DRM/無音軌回報原因碼；無外部儲存權限。
- [ ] 文件：`DEVICE-TEST.zh-TW.md` 保留 H01–H13、U01–U10、N/L/S 全數，版本與 S09 更新；README/RELEASE-REPORT 誠實標示未實機驗證項目。
- [ ] 靜態/單元測試：`./gradlew testDebugUnitTest lintDebug` 通過；103+ 測試無失敗；Release APK 以 `apksigner verify`/`aapt2` 與 16 KB 對齊檢查通過。

---

## 4. 未核實事項與待補證據

1. **外部專案活躍度/授權**：本報告 GitHub API 查詢時間為 2026-12-30；`FFmpeg` 細部 GPL/LGPL 檔案與建置選項未逐一檢視，`aosp-mirror/platform_frameworks_base` 的個別 NOTICE 亦未逐檔核對，正式引用前需逐檔核實。
2. **LINE 在 S25 Ultra 的實際行為**：LINE 音訊 usage/capture policy、通話期間 `MIC` 是否被 `isClientSilenced()`、`MediaProjection` 鎖屏/狀態列停止行為皆**待實機驗證**；本報告不宣稱已達成 Level 1。
3. **Android 16 KB page size 官方條款細節**：本報告以本機 APK 實測（zipalign/ELF）與 Android 平台一般要求為主，未在本次重新抓取官方網頁；正式發布前建議再核對官方 page-size 指引。
4. **使用者 5 項實機回饋原文**：工作區未見原文，2.4 的 F1–F5 為依現有程式與 Alpha.2 範圍整理的主題映射；需由協調者以原文逐項核對（特別是 F5 是否為 MP4→M4A 或 OTA/NLS 受限設定，3.1 與 2.4.1 已備替代原因碼）。
5. **實機測試**：無連接 Samsung Galaxy S25 Ultra；Q0–Q8、H01–H13、U01–U10 全部仍是待實機驗證，不得以本報告或單元測試替代實機結果。

---

## 5. 主要參考來源

- 本機專案：`docs/DEVICE-TEST.zh-TW.md`、`docs/FEASIBILITY.zh-TW.md`、`docs/RELEASE-REPORT.zh-TW.md`、`docs/research/p0-opencode-toolchain-update.md`、`app/build.gradle.kts`、`gradle/libs.versions.toml`、`app/src/main/AndroidManifest.xml`、`app/src/main/java/com/hmy0901/yuacallrecorder/**`、`scripts/release-github.sh`、`dist/release-v0.1.0-alpha.1/`（唯讀量測）。
- Android 官方（外部連結，尚未於本次重新抓取，供後續核實）：`https://developer.android.com/media/platform/av-capture`、`https://developer.android.com/media/grow/media-projection`、`https://developer.android.com/reference/android/media/MediaExtractor`、`https://developer.android.com/reference/android/media/MediaMuxer`、`https://developer.android.com/guide/practices/page-sizes`。
- AOSP：`https://android.googlesource.com/platform/frameworks/base/`、`https://github.com/aosp-mirror/platform_frameworks_base`（Apache-2.0 為主；鏡像已 archived）。
- AndroidX Media3：`https://github.com/androidx/media`（Apache-2.0；Active）。
- scrcpy：`https://github.com/Genymobile/scrcpy`（Apache-2.0；Active；需 ADB）。
- android/media-samples：`https://github.com/android/media-samples`（Apache-2.0；Active）。
- mp4parser：`https://github.com/sannies/mp4parser`（Apache-2.0；低活動）。
- FFmpeg：`https://github.com/FFmpeg/FFmpeg`（LGPL/GPL 混合選項；Active；需核實建置授權）。
- FFmpeg-Kit：`https://github.com/arthenica/ffmpeg-kit`（LGPL-3.0；Archived）。
- 專案公開倉庫/遠端：`https://github.com/hmy0901/YuaCallRecorder`（`origin/main` = `bec2ec4`；本機 `main` 僅供唯讀風險比對，不可推送）。
