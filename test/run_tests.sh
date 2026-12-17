#!/usr/bin/env bash
# 纯 JVM 单测运行器。
#
# 为什么需要它：项目里 8 个测试类没有统一入口，之前每次都要手敲 javac 参数；
# 而且 test/ 下 5 个测试位于 com.lyl.nojump.core 包里、3 个在默认包，类名写法不同，
# 漏一个就少跑一项。这个脚本把「编译 + 逐个运行 + 汇总」固定下来。
#
# 局限（必须知道，别把通过当全覆盖）：
# - 只跑纯逻辑，不启动 Android、不触碰真机。凡是运行期真的用到 android.* 实现的路径
#   （例如 ReqCopyTest 需要真实的 android.content.Intent 实例）在 JVM 下会失败或跳过，
#   这类失败是环境限制，不是产品缺陷 —— 见脚本末尾的 KNOWN_ENV_LIMITED。
# - 编译期用 android-36/android.jar，运行期用 test/jsonstub 里的 org.json 最小实现，
#   两边 JSON 语义已对齐（都支持 put/opt/toString/解析），不会出现「编译用真库、运行用空壳」。
#
# 用法：bash test/run_tests.sh          # 全跑
#       bash test/run_tests.sh RuleTest  # 只跑一个
set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
# Git Bash 的 pwd 给 /c/... ，Windows 版 javac 不认，统一换成盘符路径
wpath() { cygpath -m "$1" 2>/dev/null || printf '%s' "$1"; }
HERE="$(wpath "$HERE")"
ROOT="$(wpath "$ROOT")"
SDK="$(wpath "${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}")"
AJAR="$SDK/platforms/android-36/android.jar"
XP=""
for c in "$ROOT/libs/xp.jar" "$ROOT/../gitee/libs/xp.jar"; do
    [ -f "$c" ] && { XP="$(wpath "$c")"; break; }
done

if [ ! -f "$AJAR" ]; then
    echo "缺少 android.jar：$AJAR" >&2
    exit 2
fi
if [ -z "$XP" ]; then
    echo "缺少 Xposed API 桩 libs/xp.jar" >&2
    exit 2
fi

OUT="$HERE/bin"
LOG="$HERE/logs"
rm -rf "$OUT" "$LOG"
mkdir -p "$OUT" "$LOG"

find "$ROOT/src" -name '*.java' > "$HERE/.srcs"
find "$HERE" -maxdepth 1 -name '*.java' >> "$HERE/.srcs"

echo "== 编译（src + test，org.json 走 test/jsonstub）=="
# javac 的中文诊断在 Git Bash 里是 GBK 字节，直接管道给 grep 会被当成二进制、还会误判退出码，
# 所以先落盘再判断，失败时转码后打印。
javac -encoding UTF-8 -source 8 -target 8 -nowarn \
    -bootclasspath "$AJAR" -classpath "$XP" \
    -sourcepath "$HERE/jsonstub;$ROOT/src" \
    -d "$OUT" "@$HERE/.srcs" > "$LOG/compile.log" 2>&1
jc=$?
if [ "$jc" -ne 0 ]; then
    echo "编译失败（javac rc=$jc）："
    (iconv -f GBK -t UTF-8 "$LOG/compile.log" 2>/dev/null || cat "$LOG/compile.log") | head -40
    exit 2
fi
rm -f "$HERE/.srcs"

# 第二遍：只编 android 桩，输出到单独目录。
# 不能和上面一起编 —— 一旦同一次命令行里出现 android/content/Intent.java，javac 会拿这份
# 源文件当 android.content.Intent 的定义，src 里 Chooser/Engine 那些 getAction/getType 就全找不到了。
STUB="$OUT/stub"
mkdir -p "$STUB"
if [ -d "$HERE/androidstub" ]; then
    find "$HERE/androidstub" -name '*.java' > "$HERE/.stubs"
    javac -encoding UTF-8 -source 8 -target 8 -nowarn -d "$STUB" "@$HERE/.stubs" \
        > "$LOG/stub.log" 2>&1
    if [ $? -ne 0 ]; then
        echo "android 桩编译失败："
        (iconv -f GBK -t UTF-8 "$LOG/stub.log" 2>/dev/null || cat "$LOG/stub.log") | head -20
        exit 2
    fi
    rm -f "$HERE/.stubs"
fi

# 类名与所在包（默认包的三个没有前缀）
ALL_TESTS="
com.lyl.nojump.core.AlipayTest
com.lyl.nojump.core.AppBrandRuleTest
com.lyl.nojump.core.CircuitBreakerTest
com.lyl.nojump.core.DiagBusTest
EngineFlowTest
com.lyl.nojump.core.FaultTest
com.lyl.nojump.core.HealthTest
com.lyl.nojump.core.HookCompatTest
HookFrameTest
FlowTest
GitHubAuthTest
ImportTest
MirrorMergeTest
RulesRemoteTest
PackCondTest
PackMetaTest
PackPathTest
PackSpecTest
PackStatsTest
PackStoreTest
PackTxnTest
ReqCopyTest
RuleAuditTest
RuleTest
com.lyl.nojump.core.TokenRegistryTest
com.lyl.nojump.core.UpdatePickerTest
WeChatJumpTest
"

# 已知在 JVM 下跑不完：依赖真实 android.content.Intent 实例（new Intent / 类型转换）。
# 这些只在真机或带 android 桩的环境里才可能全绿，报告里要单独标注，别当成通过。
# 以前这两个依赖真实 android.content.Intent 实例，在 JVM 下跑不完，只能标「环境受限」。
# 现在 test/androidstub 提供了最小 Intent 桩（第二遍单独编译，见下方），它们已经是真跑真断言，
# 不允许再靠这个名单「豁免」失败 —— 留空即可。
KNOWN_ENV_LIMITED=""

TESTS="${1:-}"
pass=0; fail=0; limited=0
summary=""

for t in $ALL_TESTS; do
    if [ -n "$TESTS" ] && [ "${t##*.}" != "$TESTS" ] && [ "$t" != "$TESTS" ]; then
        continue
    fi
    name="${t##*.}"
    log="$LOG/$name.log"
    timeout 90 java -cp "$OUT;$STUB;$HERE/jsonstub" "$t" > "$log" 2>&1
    rc=$?
    nfail=$(grep -c '^FAIL' "$log" 2>/dev/null || true)
    last=$(tail -1 "$log" | tr -d '\r' | cut -c1-60)
    case " $KNOWN_ENV_LIMITED " in
        *" $t "*)
            if [ "$rc" -ne 0 ] || [ "$nfail" -ne 0 ]; then
                limited=$((limited + 1)); mark="ENV-LIMITED"; else
                pass=$((pass + 1)); mark="PASS"; fi
            ;;
        *)
            if [ "$rc" -ne 0 ] || [ "$nfail" -ne 0 ]; then
                fail=$((fail + 1)); mark="FAIL"; else
                pass=$((pass + 1)); mark="PASS"; fi
            ;;
    esac
    printf '%-11s %-40s %s\n' "$mark" "$t" "$last"
    summary="$summary$mark $t: $last"$'\n'
done

# 仓库侧脚本不归 javac 管，但它是「谁能把规则写进 main」的最后一道闸：
# 认标记不认标签、同名包不许陌生人覆盖这些判断，改错了没人肉眼看得出来。
if [ -z "$TESTS" ] || [ "$TESTS" = "check_pack_test" ]; then
    plog="$LOG/check_pack_test.log"
    if python "$HERE/check_pack_test.py" > "$plog" 2>&1; then
        pass=$((pass + 1)); mark=PASS
    else
        fail=$((fail + 1)); mark=FAIL
    fi
    lastp=$(tail -1 "$plog" | tr -d '\r' | cut -c1-60)
    printf '%-11s %-40s %s\n' "$mark" check_pack_test "$lastp"
fi

# 赞 / 安装数的汇总脚本：同一份 stats.json 决定列表上显示什么，数错了没人看得出来
# （数字就是个数字），所以认卡、去重、顺序这三条要有离线断言。
if [ -z "$TESTS" ] || [ "$TESTS" = "stats_test" ]; then
    slog="$LOG/stats_test.log"
    if python "$HERE/stats_test.py" > "$slog" 2>&1; then
        pass=$((pass + 1)); mark=PASS
    else
        fail=$((fail + 1)); mark=FAIL
    fi
    lasts=$(tail -1 "$slog" | tr -d '\r' | cut -c1-60)
    printf '%-11s %-40s %s\n' "$mark" stats_test "$lasts"
fi

echo
echo "== 汇总：PASS $pass / FAIL $fail / ENV-LIMITED $limited =="
echo "日志：$LOG"
[ "$fail" -eq 0 ]
