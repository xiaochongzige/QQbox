#!/usr/bin/env bash
# 手机端源码 -> 母包 -> 注入 secv2 分片 -> 最终 APK 的一键构建入口。
# 以后每次 UI 改动都从本仓库源码开始，跑本脚本产出可安装 APK。
# 用法： bash build_mobile.sh [debug|release]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
AVBOX="$ROOT/AVBox"
JDK21="C:/Program Files/Eclipse Adoptium/jdk-21.0.13.10002-hotspot"
PY="C:/Users/Administrator/.workbuddy/binaries/python/versions/3.13.12/python.exe"
SDK="C:/Users/Administrator/.workbuddy/binaries/android-sdk"
VARIANT="${1:-release}"

echo "[1/4] 还原二进制资产（载体占位 + 图片 + wheels）"
"$PY" "$ROOT/restore_assets.py" >/dev/null

echo "[2/4] Gradle 编译 $VARIANT 母包"
cd "$AVBOX"
JAVA_HOME="$JDK21" ./gradlew ":app:assemble$(echo "$VARIANT" | sed 's/^./\U&/')" --offline --no-daemon -q
BASE="$AVBOX/app/build/outputs/apk/$VARIANT/AVBox_$VARIANT.apk"
[ -f "$BASE" ] || { echo "母包未生成: $BASE"; exit 2; }
echo "  母包: $BASE ($(wc -c <"$BASE") B)"

echo "[3/4] 上传母包到后台 apkgen 并注入分片（见 verify_async_build.py）"
echo "  跳过：注入步骤由后台完成，见脚本末尾说明。"

echo "[4/4] 完成母包编译；注入后再用 adb 安装到雷电模拟器。"
echo "FINAL_BASE=$BASE"
