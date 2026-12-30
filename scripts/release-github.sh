#!/usr/bin/env bash
# YuaCallRecorder 安全發布腳本
# 預設為 --dry-run：完整檢查、建置、驗證並整理 dist/ 產物，但「絕不」建立 tag、推送或上傳。
# 只有明確傳入 --publish 且安全門檻全部通過時，才會建立 annotated tag 並呼叫 gh release create。
# 本腳本不修改全域設定、不使用 sudo，且絕不輸出任何密碼、金鑰或簽章設定內容。

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "${REPO_ROOT}"

# 預設工具鏈路徑；允許以環境變數覆寫（與 scripts/verify-build.sh 一致）。
export JAVA_HOME="${JAVA_HOME:-/data/tools/jdk17}"
export ANDROID_HOME="${ANDROID_HOME:-/data/tools/android-sdk}"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME}}"
export PATH="${JAVA_HOME}/bin:${PATH}"

PACKAGE_NAME="com.hmy0901.yuacallrecorder"
DEFAULT_REPO="hmy0901/YuaCallRecorder"
EXPECTED_APK="app/build/outputs/apk/release/app-release.apk"

PUBLISH=0
SKIP_BUILD=0
VERSION=""
VERSION_CODE=""
SIGNING_PROPS="${YUACALL_RELEASE_SIGNING_PROPS:-}"
REPO="${DEFAULT_REPO}"
FORCE_PRERELEASE=0

usage() {
  cat <<'EOF'
用法：
  scripts/release-github.sh --version <semver> --version-code <int> [選項]

模式（預設安全）：
  --dry-run                 只檢查、建置、驗證並產生 dist/ 產物；不建立 tag、不推送、不上傳（預設）
  --publish                 明確發布模式：通過所有安全門檻與 gh auth status 後建立 annotated tag 並上傳 GitHub Release
  --skip-build              僅限 --dry-run：跳過 Gradle，直接驗證既有 Release APK 產物

必要參數：
  --version <semver>        版本名稱，例如 0.1.0-alpha.1（須與 app/build.gradle.kts 的 versionName 一致）
  --version-code <int>      版本代碼，例如 10001（須與 app/build.gradle.kts 的 versionCode 一致）

選項：
  --signing-props <path>    Release 簽章 properties 路徑（亦可使用環境變數 YUACALL_RELEASE_SIGNING_PROPS）
                            或使用環境變數 YUACALL_RELEASE_STORE_FILE / YUACALL_RELEASE_STORE_PASSWORD /
                            YUACALL_RELEASE_KEY_ALIAS / YUACALL_RELEASE_KEY_PASSWORD；內容絕不顯示。
  --repo <owner/repo>       GitHub 倉庫，預設 hmy0901/YuaCallRecorder
  --prerelease              預發布旗標；實際仍依 SemVer 是否含 prerelease 自動判定（穩定版不可強制）
  -h, --help                顯示此說明

安全門檻（任一失敗即 exit 1）：
  1. Git 工作樹乾淨
  2. tag v<version> 與 app/build.gradle.kts 的 versionName / versionCode 一致
  3. LICENSE 存在且非空
  4. dist/ 與敏感檔案未被 git 追蹤
  5. ./gradlew --no-daemon testDebugUnitTest lintDebug assembleRelease
  6. 以 apksigner / aapt2 / unzip 驗證 APK、非 debuggable、ABI、大小、SHA-256、憑證 DER SHA-256
  7. 輸出 dist/release-v<version>/ 的 APK、SHA256SUMS.txt、update-manifest.json
  8. 只有 --publish 且 gh auth status 正常時才建立 annotated tag 與 gh release create（拒絕覆寫既有 release/tag）
EOF
}

fail() {
  echo "錯誤：$*" >&2
  exit 1
}

need_value() {
  local option="$1"
  local value="${2:-}"
  if [[ -z "${value}" || "${value}" == --* ]]; then
    fail "參數 ${option} 需要一個值"
  fi
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --dry-run)
      PUBLISH=0
      shift
      ;;
    --publish)
      PUBLISH=1
      shift
      ;;
    --skip-build)
      SKIP_BUILD=1
      shift
      ;;
    --version)
      need_value "$1" "${2:-}"
      VERSION="$2"
      shift 2
      ;;
    --version=*)
      VERSION="${1#--version=}"
      [[ -n "${VERSION}" ]] || fail "--version 不可為空"
      shift
      ;;
    --version-code)
      need_value "$1" "${2:-}"
      VERSION_CODE="$2"
      shift 2
      ;;
    --version-code=*)
      VERSION_CODE="${1#--version-code=}"
      [[ -n "${VERSION_CODE}" ]] || fail "--version-code 不可為空"
      shift
      ;;
    --signing-props)
      need_value "$1" "${2:-}"
      SIGNING_PROPS="$2"
      shift 2
      ;;
    --signing-props=*)
      SIGNING_PROPS="${1#--signing-props=}"
      [[ -n "${SIGNING_PROPS}" ]] || fail "--signing-props 不可為空"
      shift
      ;;
    --repo)
      need_value "$1" "${2:-}"
      REPO="$2"
      shift 2
      ;;
    --repo=*)
      REPO="${1#--repo=}"
      [[ -n "${REPO}" ]] || fail "--repo 不可為空"
      shift
      ;;
    --prerelease)
      FORCE_PRERELEASE=1
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      fail "未知參數：$1（使用 --help 查看說明）"
      ;;
  esac
done

[[ -n "${VERSION}" ]] || fail "必須指定 --version <semver>"
[[ -n "${VERSION_CODE}" ]] || fail "必須指定 --version-code <int>"

if [[ "${SKIP_BUILD}" == "1" && "${PUBLISH}" == "1" ]]; then
  fail "--skip-build 僅允許搭配 --dry-run，不可用於 --publish"
fi

if [[ ! "${VERSION_CODE}" =~ ^[1-9][0-9]*$ ]]; then
  fail "--version-code 必須是正整數"
fi
if (( VERSION_CODE > 2100000000 )); then
  fail "--version-code 超出 Android 允許範圍"
fi

if [[ ! "${REPO}" =~ ^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$ ]]; then
  fail "--repo 必須是 owner/repo 格式"
fi

# 嚴格 SemVer 2.0.0 基本格式（不含前導 v；tag 會自動加上 v）。
semver_re='^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(-[0-9A-Za-z-]+(\.[0-9A-Za-z-]+)*)?(\+[0-9A-Za-z-]+(\.[0-9A-Za-z-]+)*)?$'
if [[ ! "${VERSION}" =~ ${semver_re} ]]; then
  fail "--version 不是合法 SemVer（例如 0.1.0-alpha.1）"
fi

# 檢查 prerelease 識別碼不可有前導零（純數字識別碼）。
core_without_build="${VERSION%%+*}"
if [[ "${core_without_build}" == *-* ]]; then
  prerelease_identifiers="${core_without_build#*-}"
  IFS='.' read -r -a prerelease_parts <<< "${prerelease_identifiers}"
  for part in "${prerelease_parts[@]}"; do
    if [[ "${part}" =~ ^[0-9]+$ && "${part}" =~ ^0[0-9]+$ ]]; then
      fail "SemVer prerelease 純數字識別碼不可有前導零：${part}"
    fi
  done
  PRERELEASE="true"
else
  PRERELEASE="false"
fi

if [[ "${FORCE_PRERELEASE}" == "1" && "${PRERELEASE}" != "true" ]]; then
  fail "--prerelease 僅能依 SemVer 含 prerelease 自動判定；穩定版不可標記為 prerelease"
fi

TAG="v${VERSION}"
echo "=== YuaCallRecorder release-github ==="
echo "模式：$([[ "${PUBLISH}" == "1" ]] && echo "PUBLISH（會建立 tag 並上傳 GitHub Release）" || echo "DRY-RUN（安全預設，不會推送或上傳）")"
echo "版本：${VERSION}（versionCode=${VERSION_CODE}，tag=${TAG}，prerelease=${PRERELEASE}）"
echo "倉庫：${REPO}"
echo

# ---------------------------------------------------------------------------
# 安全門檻 1：Git 工作樹必須乾淨
# ---------------------------------------------------------------------------
echo "=== 門檻 1：檢查 Git 工作樹 ==="
if [[ -n "$(git status --porcelain --untracked-files=normal)" ]]; then
  echo "以下為未提交變更／未追蹤檔案：" >&2
  git status --short >&2
  fail "Git 工作樹不乾淨，拒絕發布"
fi
echo "通過：Git 工作樹乾淨。"
echo

# ---------------------------------------------------------------------------
# 安全門檻 2：tag v<version> 與 app/build.gradle.kts 的 versionName / versionCode 一致
# ---------------------------------------------------------------------------
echo "=== 門檻 2：檢查版本與 tag 一致性 ==="
if [[ ! -f "app/build.gradle.kts" ]]; then
  fail "找不到 app/build.gradle.kts"
fi
GRADLE_VERSION_NAME="$(sed -nE 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/p' app/build.gradle.kts | head -n 1)"
GRADLE_VERSION_CODE="$(sed -nE 's/^[[:space:]]*versionCode[[:space:]]*=[[:space:]]*([0-9]+).*/\1/p' app/build.gradle.kts | head -n 1)"
if [[ -z "${GRADLE_VERSION_NAME}" || -z "${GRADLE_VERSION_CODE}" ]]; then
  fail "無法從 app/build.gradle.kts 解析 versionName / versionCode"
fi
if [[ "${GRADLE_VERSION_NAME}" != "${VERSION}" ]]; then
  fail "app/build.gradle.kts 的 versionName（${GRADLE_VERSION_NAME}）與 --version（${VERSION}）不一致"
fi
if [[ "${GRADLE_VERSION_CODE}" != "${VERSION_CODE}" ]]; then
  fail "app/build.gradle.kts 的 versionCode（${GRADLE_VERSION_CODE}）與 --version-code（${VERSION_CODE}）不一致"
fi

if git rev-parse -q --verify "refs/tags/${TAG}" >/dev/null 2>&1; then
  TAG_COMMIT="$(git rev-list -n 1 "refs/tags/${TAG}")"
  HEAD_COMMIT="$(git rev-parse HEAD)"
  if [[ "${TAG_COMMIT}" != "${HEAD_COMMIT}" ]]; then
    fail "tag ${TAG} 已存在但指向不同 commit，拒絕發布"
  fi
  if [[ "${PUBLISH}" == "1" ]]; then
    fail "tag ${TAG} 已存在，拒絕覆寫"
  fi
  echo "通過：tag ${TAG} 已存在且指向目前 HEAD（dry-run 不變更）。"
else
  echo "通過：tag ${TAG} 尚未建立；版本與 build.gradle.kts 一致（publish 模式才會建立 annotated tag）。"
fi
echo

# ---------------------------------------------------------------------------
# 安全門檻 3：LICENSE 存在且非空
# ---------------------------------------------------------------------------
echo "=== 門檻 3：檢查 LICENSE ==="
if [[ ! -f "LICENSE" || ! -s "LICENSE" ]]; then
  fail "LICENSE 不存在或為空；依授權前置條件拒絕發布"
fi
if ! grep -q '[^[:space:]]' LICENSE; then
  fail "LICENSE 僅含空白字元；拒絕發布"
fi
echo "通過：LICENSE 存在且非空。"
echo

# ---------------------------------------------------------------------------
# 安全門檻 4：dist/ 與敏感檔案未被 git 追蹤
# ---------------------------------------------------------------------------
echo "=== 門檻 4：檢查 dist/ 與敏感檔案未被 git 追蹤 ==="
TRACKED_SENSITIVE="$(git ls-files | grep -E '(^|/)dist/|(^|/)(local|signing|keystore)\.properties$|(^|/)\.env(\.|$)|\.(apk|aab|jks|keystore|pem|p12|key)$' || true)"
if [[ -n "${TRACKED_SENSITIVE}" ]]; then
  echo "以下敏感路徑被 git 追蹤：" >&2
  echo "${TRACKED_SENSITIVE}" >&2
  fail "偵測到被追蹤的 dist/ 或敏感檔案，拒絕發布"
fi

if [[ -n "${SIGNING_PROPS}" ]]; then
  if [[ ! -f "${SIGNING_PROPS}" || ! -r "${SIGNING_PROPS}" ]]; then
    fail "--signing-props 指定的檔案不存在或不可讀"
  fi
  SIGNING_PROPS="$(cd "$(dirname "${SIGNING_PROPS}")" && pwd)/$(basename "${SIGNING_PROPS}")"
  if git ls-files --error-unmatch -- "${SIGNING_PROPS}" >/dev/null 2>&1; then
    fail "簽章設定檔不得被 git 追蹤"
  fi
  export YUACALL_RELEASE_SIGNING_PROPS="${SIGNING_PROPS}"
  echo "已載入簽章設定檔路徑（內容不顯示）。"
elif [[ -n "${YUACALL_RELEASE_SIGNING_PROPS:-}" ]]; then
  if [[ ! -f "${YUACALL_RELEASE_SIGNING_PROPS}" || ! -r "${YUACALL_RELEASE_SIGNING_PROPS}" ]]; then
    fail "環境變數 YUACALL_RELEASE_SIGNING_PROPS 指定的檔案不存在或不可讀"
  fi
  if git ls-files --error-unmatch -- "${YUACALL_RELEASE_SIGNING_PROPS}" >/dev/null 2>&1; then
    fail "簽章設定檔不得被 git 追蹤"
  fi
  echo "已載入環境變數 YUACALL_RELEASE_SIGNING_PROPS（內容不顯示）。"
fi
echo "通過：dist/ 與敏感檔案未被 git 追蹤。"
echo

# ---------------------------------------------------------------------------
# 簽章設定檢查（只檢查存在性，絕不讀取或印出密碼內容）
# ---------------------------------------------------------------------------
SIGNING_READY=0
if [[ -n "${SIGNING_PROPS}" || -n "${YUACALL_RELEASE_SIGNING_PROPS:-}" ]]; then
  SIGNING_READY=1
elif [[ -n "${YUACALL_RELEASE_STORE_FILE:-}" && -n "${YUACALL_RELEASE_STORE_PASSWORD:-}" && -n "${YUACALL_RELEASE_KEY_ALIAS:-}" && -n "${YUACALL_RELEASE_KEY_PASSWORD:-}" ]]; then
  if [[ ! -f "${YUACALL_RELEASE_STORE_FILE}" || ! -r "${YUACALL_RELEASE_STORE_FILE}" ]]; then
    fail "YUACALL_RELEASE_STORE_FILE 指定的 keystore 不存在或不可讀"
  fi
  if git ls-files --error-unmatch -- "${YUACALL_RELEASE_STORE_FILE}" >/dev/null 2>&1; then
    fail "release keystore 不得被 git 追蹤"
  fi
  SIGNING_READY=1
  echo "已偵測到 YUACALL_RELEASE_* 環境變數簽章設定（內容不顯示）。"
fi

if [[ "${SKIP_BUILD}" != "1" && "${SIGNING_READY}" != "1" ]]; then
  fail "未提供 release 簽章設定（--signing-props 或 YUACALL_RELEASE_* 環境變數）；拒絕建置可發布 APK"
fi

# ---------------------------------------------------------------------------
# 安全門檻 5：執行單元測試、Lint 與 Release 建置
# ---------------------------------------------------------------------------
echo "=== 門檻 5：Gradle 建置與測試 ==="
if [[ "${SKIP_BUILD}" == "1" ]]; then
  echo "已指定 --skip-build（僅限 dry-run）：跳過 Gradle，改為驗證既有產物。"
else
  if [[ ! -x "${JAVA_HOME}/bin/java" ]]; then
    fail "找不到可執行的 Java（${JAVA_HOME}/bin/java）"
  fi
  if [[ ! -d "${ANDROID_HOME}" ]]; then
    fail "找不到 Android SDK 目錄（${ANDROID_HOME}）"
  fi
  echo "執行：./gradlew --no-daemon testDebugUnitTest lintDebug assembleRelease"
  if ! ./gradlew --no-daemon testDebugUnitTest lintDebug assembleRelease; then
    fail "Gradle 建置、單元測試、Lint 或 Release 打包失敗"
  fi
fi
echo "通過：Gradle 階段完成。"
echo

# ---------------------------------------------------------------------------
# 安全門檻 6：驗證 Release APK
# ---------------------------------------------------------------------------
echo "=== 門檻 6：驗證 Release APK ==="
find_build_tool() {
  local tool_name="$1"
  local candidate=""
  if [[ -d "${ANDROID_HOME}/build-tools" ]]; then
    candidate="$(find "${ANDROID_HOME}/build-tools" -maxdepth 2 -type f -name "${tool_name}" 2>/dev/null | sort -V | tail -n 1 || true)"
  fi
  if [[ -n "${candidate}" && -x "${candidate}" ]]; then
    printf '%s' "${candidate}"
  fi
}

APKSIGNER="$(find_build_tool apksigner)"
AAPT2="$(find_build_tool aapt2)"
[[ -n "${APKSIGNER}" ]] || fail "找不到可用的 apksigner（ANDROID_HOME=${ANDROID_HOME}）"
command -v sha256sum >/dev/null 2>&1 || fail "找不到 sha256sum"
command -v unzip >/dev/null 2>&1 || fail "找不到 unzip"
command -v stat >/dev/null 2>&1 || fail "找不到 stat"

RELEASE_APK=""
if [[ -f "${EXPECTED_APK}" ]]; then
  RELEASE_APK="${EXPECTED_APK}"
else
  while IFS= read -r candidate; do
    if [[ -n "${candidate}" ]]; then
      RELEASE_APK="${candidate}"
    fi
  done < <(find "app/build/outputs/apk/release" -maxdepth 1 -type f -name '*.apk' ! -name '*-unsigned.apk' 2>/dev/null | sort)
fi
if [[ -z "${RELEASE_APK}" || ! -f "${RELEASE_APK}" || ! -s "${RELEASE_APK}" ]]; then
  if find "app/build/outputs/apk/release" -maxdepth 1 -type f -name '*-unsigned.apk' 2>/dev/null | grep -q .; then
    fail "只找到未簽章的 Release APK（*-unsigned.apk），拒絕發布"
  fi
  fail "找不到已簽章的 Release APK 產物"
fi
echo "Release APK：${RELEASE_APK}"

VERIFY_TMP="$(mktemp)"
BADGING_TMP="$(mktemp)"
trap 'rm -f "${VERIFY_TMP}" "${BADGING_TMP}"' EXIT

if ! "${APKSIGNER}" verify --verbose --print-certs "${RELEASE_APK}" >"${VERIFY_TMP}" 2>&1; then
  cat "${VERIFY_TMP}" >&2
  fail "apksigner verify --verbose --print-certs 失敗"
fi
cat "${VERIFY_TMP}"

CERT_DIGEST_LINES="$(grep -E '^[[:space:]]*(Signer #[0-9]+|V[0-9.]+ Signer:) certificate SHA-256 digest: [0-9a-fA-F]{64}$' "${VERIFY_TMP}" || true)"
CERT_SHA256="$(printf '%s\n' "${CERT_DIGEST_LINES}" | awk '{print $NF}' | tr 'A-F' 'a-f' | sort -u | tr '\n' ' ' | sed 's/[[:space:]]*$//')"
if [[ -z "${CERT_SHA256}" || "${CERT_SHA256}" == *" "* ]]; then
  fail "apksigner 輸出應恰有一個 signer 憑證 SHA-256 digest（DER，小寫 64 hex）"
fi
if [[ ! "${CERT_SHA256}" =~ ^[0-9a-f]{64}$ ]]; then
  fail "signer 憑證 SHA-256 格式不正確"
fi
echo "簽章憑證 DER SHA-256：${CERT_SHA256}"

if [[ -n "${AAPT2}" ]]; then
  if ! "${AAPT2}" dump badging "${RELEASE_APK}" >"${BADGING_TMP}" 2>&1; then
    fail "aapt2 dump badging 失敗"
  fi
  if grep -q '^application-debuggable' "${BADGING_TMP}"; then
    fail "Release APK 標記為 debuggable=true，拒絕發布"
  fi
  PACKAGE_LINE="$(grep -m 1 '^package:' "${BADGING_TMP}" || true)"
  if [[ -z "${PACKAGE_LINE}" ]]; then
    fail "aapt2 輸出找不到 package 資訊"
  fi
  case "${PACKAGE_LINE}" in
    *"name='${PACKAGE_NAME}'"*) ;;
    *) fail "APK packageName 與 ${PACKAGE_NAME} 不一致" ;;
  esac
  case "${PACKAGE_LINE}" in
    *"versionCode='${VERSION_CODE}'"*) ;;
    *) fail "APK versionCode 與 ${VERSION_CODE} 不一致" ;;
  esac
  case "${PACKAGE_LINE}" in
    *"versionName='${VERSION}'"*) ;;
    *) fail "APK versionName 與 ${VERSION} 不一致" ;;
  esac
  echo "aapt2：非 debuggable、packageName/versionCode/versionName 一致。"
else
  echo "提示：找不到可用的 aapt2，已依規格略過 badging 檢查（仍要求 apksigner 驗證通過）。"
fi

NATIVE_ABIS="$(unzip -l "${RELEASE_APK}" | awk '{print $NF}' | sed -n 's#^lib/\([^/]*\)/.*\.so$#\1#p' | sort -u | awk 'BEGIN{s=""} {s=(s=="")?$0:s","$0} END{print s}')"
if [[ -z "${NATIVE_ABIS}" ]]; then
  ABI="universal"
  echo "ABI：未包含 .so 原生函式庫 → universal"
else
  ABI="${NATIVE_ABIS}"
  echo "ABI：包含原生 .so → ${ABI}"
fi

APK_SIZE_BYTES="$(stat -c '%s' "${RELEASE_APK}")"
APK_SHA256="$(sha256sum "${RELEASE_APK}" | awk '{print $1}' | tr 'A-F' 'a-f')"
if [[ ! "${APK_SHA256}" =~ ^[0-9a-f]{64}$ ]]; then
  fail "無法計算合法的 APK SHA-256"
fi
echo "APK 大小：${APK_SIZE_BYTES} bytes"
echo "APK SHA-256：${APK_SHA256}"
echo "通過：Release APK 驗證完成。"
echo

# ---------------------------------------------------------------------------
# 安全門檻 7：整理 dist/release-v<version>/
# ---------------------------------------------------------------------------
echo "=== 門檻 7：輸出至 dist/release-${TAG}/ ==="
DIST_DIR="${REPO_ROOT}/dist/release-${TAG}"
APK_FILENAME="YuaCallRecorder-${VERSION}.apk"
mkdir -p "${DIST_DIR}"
cp -f "${RELEASE_APK}" "${DIST_DIR}/${APK_FILENAME}"

COPIED_SIZE="$(stat -c '%s' "${DIST_DIR}/${APK_FILENAME}")"
COPIED_SHA256="$(sha256sum "${DIST_DIR}/${APK_FILENAME}" | awk '{print $1}' | tr 'A-F' 'a-f')"
if [[ "${COPIED_SIZE}" != "${APK_SIZE_BYTES}" || "${COPIED_SHA256}" != "${APK_SHA256}" ]]; then
  fail "複製到 dist/ 後的 APK 大小或 SHA-256 不一致"
fi

PUBLISHED_AT="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"
cat > "${DIST_DIR}/update-manifest.json" <<EOF
{
  "schemaVersion": 1,
  "tag": "${TAG}",
  "versionName": "${VERSION}",
  "versionCode": ${VERSION_CODE},
  "packageName": "${PACKAGE_NAME}",
  "abi": "${ABI}",
  "prerelease": ${PRERELEASE},
  "publishedAt": "${PUBLISHED_AT}",
  "apkFileName": "${APK_FILENAME}",
  "apkSizeBytes": ${APK_SIZE_BYTES},
  "apkSha256": "${APK_SHA256}",
  "signerCertSha256": "${CERT_SHA256}"
}
EOF

if command -v python3 >/dev/null 2>&1; then
  if ! python3 -m json.tool "${DIST_DIR}/update-manifest.json" >/dev/null 2>&1; then
    fail "產生的 update-manifest.json 不是合法 JSON"
  fi
fi

printf '%s  %s\n' "${APK_SHA256}" "${APK_FILENAME}" > "${DIST_DIR}/SHA256SUMS.txt"

echo "產物目錄：${DIST_DIR}"
echo "  - ${APK_FILENAME}（${APK_SIZE_BYTES} bytes）"
echo "  - SHA256SUMS.txt"
echo "  - update-manifest.json"
echo "通過：dist/ 產物已建立（dist/ 已被 .gitignore 忽略）。"
echo

# ---------------------------------------------------------------------------
# 安全門檻 8：只有 --publish 且 gh auth status 正常才建立 tag / release
# ---------------------------------------------------------------------------
if [[ "${PUBLISH}" != "1" ]]; then
  echo "=== DRY-RUN 完成 ==="
  echo "未建立 tag、未推送、未呼叫 gh release create。"
  echo "確認無誤後，請明確加上 --publish 才會公開發布。"
  exit 0
fi

echo "=== 門檻 8：發布模式（annotated tag + GitHub Release） ==="
if ! command -v gh >/dev/null 2>&1; then
  fail "找不到 gh CLI，無法發布"
fi
if ! gh auth status --hostname github.com >/dev/null 2>&1; then
  fail "gh auth status 驗證失敗；請先完成 GitHub CLI 登入"
fi
if gh release view "${TAG}" --repo "${REPO}" >/dev/null 2>&1; then
  fail "GitHub Release ${TAG} 已存在，拒絕重複發布或覆寫"
fi
if ! git remote get-url origin >/dev/null 2>&1; then
  fail "找不到 git remote origin，無法推送 tag"
fi
if git ls-remote --exit-code --tags origin "refs/tags/${TAG}" >/dev/null 2>&1; then
  fail "遠端已存在 tag ${TAG}，拒絕覆寫"
fi
if git rev-parse -q --verify "refs/tags/${TAG}" >/dev/null 2>&1; then
  fail "本機已存在 tag ${TAG}，拒絕覆寫"
fi

git tag -a "${TAG}" -m "YuaCallRecorder ${TAG}"
if ! git push origin "refs/tags/${TAG}"; then
  fail "推送 annotated tag ${TAG} 失敗"
fi

RELEASE_ARGS=(
  release create "${TAG}"
  "${DIST_DIR}/${APK_FILENAME}"
  "${DIST_DIR}/SHA256SUMS.txt"
  "${DIST_DIR}/update-manifest.json"
  --repo "${REPO}"
  --title "YuaCallRecorder ${VERSION}"
  --notes "YuaCallRecorder ${VERSION}. Please verify the APK SHA-256 and signer certificate DER SHA-256 from update-manifest.json before installing."
  --verify-tag
)
if [[ "${PRERELEASE}" == "true" ]]; then
  RELEASE_ARGS+=(--prerelease)
fi

if ! gh "${RELEASE_ARGS[@]}"; then
  fail "gh release create 失敗（annotated tag ${TAG} 已推送）"
fi

echo "=== 發布完成 ==="
echo "Tag：${TAG}"
echo "Release：https://github.com/${REPO}/releases/tag/${TAG}"
