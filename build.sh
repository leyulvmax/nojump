#!/usr/bin/env bash
# 在原版「跳转拦截」的包结构上重打包：manifest / 资源 / xposed 元数据全部沿用，
# 只替换 classes.dex，另外改写包名、版本号、应用名、启动图标。
#
# 依赖：
#   JDK 8+（javac）、Android SDK build-tools 36.0.0、platform android-36、Python 3
#
# 用法：
#   ANDROID_SDK_ROOT=~/Android/Sdk BASE_APK=/path/to/base.apk bash build.sh
#
# 环境变量：
#   ANDROID_SDK_ROOT  SDK 根目录（默认 $ANDROID_HOME，再默认 ~/Android/Sdk）
#   BASE_APK          原版 base apk，用于取出 manifest / 资源 / xposed_init
#                     （默认 ../appjump_patched.apk；本仓库不附带该文件）
#   BUILD_TOOLS       build-tools 版本目录，默认 $SDK/build-tools/36.0.0
#   XP_JAR            Xposed API 桩，默认 libs/xp.jar
#   KEYSTORE          签名用 keystore，默认 ~/.android/debug.keystore
#   PYTHON            python 可执行文件，默认 python
set -e

# Git Bash 里 pwd 给的是 /c/... 形式，Windows 版 javac/d8 不认，换成盘符路径
wpath() { cygpath -m "$1" 2>/dev/null || printf '%s' "$1"; }
HERE="$(wpath "$(cd "$(dirname "$0")" && pwd)")"
export MSYS_NO_PATHCONV=1
# 发版只改这两个
VER_OLD="1.0.2"
VER_NEW="1.8.10"
SDK="$(wpath "${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}")"
BT="${BUILD_TOOLS:-$SDK/build-tools/36.0.0}"
AJAR="$SDK/platforms/android-36/android.jar"
ORIG="$(wpath "${BASE_APK:-$HERE/../appjump_patched.apk}")"
XP="$(wpath "${XP_JAR:-$HERE/libs/xp.jar}")"
KEYSTORE="$(wpath "${KEYSTORE:-$HOME/.android/debug.keystore}")"
PY="${PYTHON:-python}"
OUT="$HERE/build"

# Windows 上这些工具是 .bat/.exe，Linux/macOS 上是无后缀脚本，取第一个存在的
pick() { for c in "$@"; do [ -f "$c" ] && { printf '%s' "$c"; return 0; }; done; return 1; }
D8="$(pick "$BT/d8" "$BT/d8.bat")"
ZIPALIGN="$(pick "$BT/zipalign" "$BT/zipalign.exe")"
APKSIGNER="$(pick "$BT/apksigner" "$BT/apksigner.bat")"
for v in D8 ZIPALIGN APKSIGNER; do
  [ -n "${!v}" ] || { echo "build-tools 里找不到 $v（$BT）" >&2; exit 1; }
done

for f in "$AJAR" "$ORIG" "$XP"; do
  [ -f "$f" ] || { echo "缺少文件: $f" >&2; exit 1; }
done

rm -rf "$OUT/classes" "$OUT/dex"
mkdir -p "$OUT/classes" "$OUT/dex"

echo "[1/4] javac"
find "$HERE/src" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -nowarn \
  -bootclasspath "$AJAR" -classpath "$XP" \
  -d "$OUT/classes" @"$OUT/sources.txt"

echo "[2/4] d8"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
"$D8" --lib "$AJAR" --lib "$XP" --min-api 31 --release \
  --output "$OUT/dex" @"$OUT/classes.txt"

echo "[3/4] 重组 apk（改包名/版本号 + xposed 入口，其余沿用原包）"
HERE="$HERE" ORIG="$ORIG" VER_OLD="$VER_OLD" VER_NEW="$VER_NEW" "$PY" - <<'PYEOF'
import os, sys, zipfile
here = os.environ["HERE"]
orig_path = os.environ["ORIG"]
sys.path.insert(0, here)
from patch_manifest import patch, set_label, add_permission, add_meta_data, version_code, set_version_code
from patch_icon import patch_icon

PKG_OLD, PKG_NEW = "com.lzy.appjump", "com.lyl.nojump"
VER_OLD, VER_NEW = os.environ["VER_OLD"], os.environ["VER_NEW"]
APP_LABEL = "跳转拦截"

out = os.path.join(here, "build", "unsigned.apk")
dst = os.path.join(here, "build", "dex", "classes.dex")

with zipfile.ZipFile(orig_path) as zi, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as zo:
    for it in zi.infolist():
        n = it.filename
        if n == "classes.dex" or n.startswith("META-INF/"):
            continue
        data = zi.read(n)
        if n == "AndroidManifest.xml":
            data, cnt = patch(data, [(PKG_OLD, PKG_NEW), (VER_OLD, VER_NEW)])
            data, lcnt = set_label(data, APP_LABEL)
            # versionCode 必须随版本递增，否则用户点 APK 会被系统当成「同版本」拒装
            vcode = version_code(VER_NEW)
            data, _ = set_version_code(data, vcode)
            # 检查更新要联网；这是本模块唯一的网络权限，且只在用户主动点的时候用
            data, pc = add_permission(data, "android.permission.INTERNET")
            # 推荐作用域：LSPosed 启用模块时自动勾选「系统框架」，用户不必自己去列表里找。
            # 值必须写 android —— LSPosed 对 legacy 模块会把 android/system 互换。
            data, mc = add_meta_data(data, "xposedscope", "android")
            print("  manifest: %d strings -> %s / %s, label=%s (%d 处), versionCode=%d, INTERNET+%d, xposedscope+%d"
                  % (cnt, PKG_NEW, VER_NEW, APP_LABEL, lcnt, vcode, pc, mc))
        elif n == "res/r2.xml":
            # 启动图标（108x108 矢量图）：圆角底 + 盾牌描边 + 贯穿斜带。
            # 颜色引用系统莫奈取色 @android:color/system_accent1_*：
            # 底用 100（浅色调）、图形用 600（同色系深色调），跟着壁纸自动变。
            data = patch_icon(
                data,
                ["M24,0H84A24,24 0 0 1 108,24V84A24,24 0 0 1 84,108"
                 "H24A24,24 0 0 1 0,84V24A24,24 0 0 1 24,0Z",
                 "M54,18L84,30V54C84,73 70,87 54,93C38,87 24,73 24,54V30Z"
                 "M54,28L33,38V54C33,67 43,77 54,83C65,77 75,67 75,54V38Z",
                 "M25.18,37.25L68.68,75.75L75.32,68.25L31.82,29.75Z"],
                ["ref:0x0106003a", "ref:0x0106003f", "ref:0x0106003f"],
            )
            print("  icon: res/r2.xml 已换成莫奈取色盾牌")
        elif n == "assets/xposed_init":
            data = data.decode("utf-8").replace(PKG_OLD, PKG_NEW).encode("utf-8")
            print("  xposed_init:", data.decode("utf-8").strip())
        elif n == "resources.arsc":
            # 资源表里的包名是定长 128 个 UTF-16 字符，原地换 + 补零
            old_b, new_b = PKG_OLD.encode("utf-16-le"), PKG_NEW.encode("utf-16-le")
            i = data.find(old_b)
            if i >= 0:
                data = data[:i] + new_b + b"\x00" * (len(old_b) - len(new_b)) + data[i + len(old_b):]
                print("  resources.arsc: 包名已改为", PKG_NEW)
        zo.writestr(it, data)
    # 捐赠页的收款二维码（可选，缺了就不显示那一块）
    qr = os.path.join(here, "assets", "donate_qr.png")
    if os.path.exists(qr):
        zi_info = zipfile.ZipInfo("assets/donate_qr.png", (2026, 1, 1, 0, 0, 0))
        zi_info.compress_type = zipfile.ZIP_DEFLATED
        zo.writestr(zi_info, open(qr, "rb").read())
        print("  donate_qr.png:", os.path.getsize(qr), "B")
    zo.write(dst, "classes.dex")
print("repacked:", os.path.getsize(out))
PYEOF

echo "[4/4] align + sign"
"$ZIPALIGN" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$APKSIGNER" sign \
  --ks "$KEYSTORE" \
  --ks-pass pass:android --key-pass pass:android --ks-key-alias androiddebugkey \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$HERE/nojump-${VER_NEW}.apk" "$OUT/aligned.apk"

"$APKSIGNER" verify --print-certs "$HERE/nojump-${VER_NEW}.apk" | head -3
ls -lh "$HERE/nojump-${VER_NEW}.apk"
