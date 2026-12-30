#!/usr/bin/env bash
# YuaCallRecorder 本機建置與靜態/單元測試驗證腳本（v0.1.0-alpha.1）
# 僅驗證本機編譯與單元測試，不進行實機通話音訊驗證。
# 本腳本不修改全域設定、不執行 sudo、不輸出任何密碼、金鑰或秘密。

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "${REPO_ROOT}"

# 預設工具鏈路徑；允許以環境變數覆寫。
export JAVA_HOME="${JAVA_HOME:-/data/tools/jdk17}"
export ANDROID_HOME="${ANDROID_HOME:-/data/tools/android-sdk}"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME}}"
export PATH="${JAVA_HOME}/bin:${PATH}"

APK_PATH="app/build/outputs/apk/debug/app-debug.apk"

echo "=== YuaCallRecorder verify-build ==="
echo "repo: ${REPO_ROOT}"
echo "JAVA_HOME: ${JAVA_HOME}"
echo "ANDROID_HOME: ${ANDROID_HOME}"
echo "提醒：此腳本僅驗證本機編譯與單元測試，尚未在實機驗證。"
echo

if [[ ! -x "${JAVA_HOME}/bin/java" ]]; then
  echo "錯誤：找不到可執行的 Java（${JAVA_HOME}/bin/java）。請確認 JDK 17 路徑或設定 JAVA_HOME。" >&2
  exit 1
fi

if [[ ! -d "${ANDROID_HOME}" ]]; then
  echo "錯誤：找不到 Android SDK 目錄（${ANDROID_HOME}）。請設定 ANDROID_HOME。" >&2
  exit 1
fi

echo "=== 執行 Gradle：testDebugUnitTest lintDebug assembleDebug ==="
./gradlew --no-daemon testDebugUnitTest lintDebug assembleDebug

echo
echo "=== 檢查 APK 產物 ==="
if [[ ! -f "${APK_PATH}" ]]; then
  echo "錯誤：找不到預期的 APK：${APK_PATH}" >&2
  echo "提醒：此腳本僅驗證本機編譯與單元測試，尚未在實機驗證。" >&2
  exit 1
fi

echo "APK: ${APK_PATH}"
echo "大小：$(stat -c '%s' "${APK_PATH}") bytes"
echo "SHA-256:"
sha256sum "${APK_PATH}"

APKSIGNER=""
BUILD_TOOLS_DIR="${ANDROID_HOME}/build-tools"
if [[ -d "${BUILD_TOOLS_DIR}" ]]; then
  while IFS= read -r candidate; do
    if [[ -n "${candidate}" ]]; then
      APKSIGNER="${candidate}"
    fi
  done < <(find "${BUILD_TOOLS_DIR}" -maxdepth 2 -type f -name apksigner 2>/dev/null | sort -V)
fi

echo
echo "=== 驗證 APK 簽章 ==="
if [[ -n "${APKSIGNER}" ]]; then
  echo "使用 apksigner：${APKSIGNER}"
  if ! "${APKSIGNER}" verify --print-certs "${APK_PATH}"; then
    echo "錯誤：apksigner 驗證失敗。" >&2
    exit 1
  fi
else
  echo "提示：在 ${BUILD_TOOLS_DIR} 中找不到可用的 apksigner，已誠實略過簽章驗證。"
fi

echo
echo "=== 完成 ==="
echo "提醒：本腳本僅驗證本機編譯與單元測試（testDebugUnitTest / lintDebug / assembleDebug），"
echo "      尚未在 S25 Ultra 等實機驗證通話錄音、通知、投影生命週期或任何音訊行為。"
echo "      實機測試請依 docs/DEVICE-TEST.zh-TW.md 執行並記錄。"
