#!/usr/bin/env python3
"""scripts/stats.py 的离线测试（不联网、不需要 token）。

只测纯函数：认卡、数数、聚合。网络那部分（建卡、写文件）靠真跑，没法在单测里覆盖。
重点是三条容易静默出错的：
1. 认卡只认正文里的 `<!-- nojump-stats:<id> -->`，别的 Issue 不能被算进来；
2. 同一个包有多张卡时取最早那张，且**不能**把两张的赞加起来（那会把数字翻倍）；
3. 输出的包顺序跟清单一致，App 列表才不会跳。
"""
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "scripts"))
import stats  # noqa: E402

FAIL = 0
N = 0


def eq(name, want, got):
    global FAIL, N
    N += 1
    if want != got:
        FAIL += 1
        print("FAIL %s: 期望 %r，实际 %r" % (name, want, got))


def issue(number, body, like=0, eyes=0):
    return {
        "number": number,
        "body": body,
        "reactions": {"+1": like, "eyes": eyes, "total_count": like + eyes},
    }


# ---- 认卡 ----
eq("正常标记", "91", stats.marker_id("<!-- nojump-stats:91 -->\n正文"))
eq("前有别的文字", "bodian-ads",
   stats.marker_id("说明\n<!-- nojump-stats:bodian-ads -->\n正文"))
eq("没有标记", None, stats.marker_id("普通 Issue，正文里没有标记"))
eq("不是注释", None, stats.marker_id("nojump-stats:91"))
eq("注释没闭合", None, stats.marker_id("<!-- nojump-stats:91"))
eq("id 为空", None, stats.marker_id("<!-- nojump-stats: -->"))
eq("body 为 None", None, stats.marker_id(None))
# 入库用的标记不能被误认成统计卡
eq("入库标记不算卡", None, stats.marker_id("<!-- nojump-pack v1 -->"))

# ---- 数数 ----
eq("正常计数", (3, 7), stats.counts(issue(1, "x", 3, 7)))
eq("没有 reactions 字段", (0, 0), stats.counts({"number": 1, "body": "x"}))
eq("reactions 缺某一种", (5, 0), stats.counts({"reactions": {"+1": 5}}))
eq("计数为 None", (0, 2), stats.counts({"reactions": {"+1": None, "eyes": 2}}))

# ---- 聚合 ----
packs = ["a", "b", "c"]
issues = [
    issue(10, "<!-- nojump-stats:b -->", 2, 4),
    issue(11, "<!-- nojump-stats:a -->", 9, 1),
    issue(12, "普通 bug 报告，没有标记", 100, 100),
]
agg, dup = stats.aggregate(packs, issues)
eq("只收有卡的包", ["a", "b"], list(agg.keys()))
eq("输出顺序跟清单一致", ["a", "b"], list(agg.keys()))
eq("a 的赞", 9, agg["a"]["likes"])
eq("a 的装", 1, agg["a"]["installs"])
eq("a 的卡号", 11, agg["a"]["issue"])
eq("没有重复卡", [], dup)

# 同一个包两张卡：取号小的，不累加
agg2, dup2 = stats.aggregate(
    ["a"],
    [issue(20, "<!-- nojump-stats:a -->", 5, 5),
     issue(21, "<!-- nojump-stats:a -->", 9, 9)])
eq("重复卡取最早那张", 20, agg2["a"]["issue"])
eq("重复卡不累加", 5, agg2["a"]["likes"])
eq("重复卡要报出来", [("a", 21)], dup2)

# 后到的卡号更小：仍然取小的（顺序无关）
agg3, dup3 = stats.aggregate(
    ["a"],
    [issue(30, "<!-- nojump-stats:a -->", 1, 0),
     issue(29, "<!-- nojump-stats:a -->", 8, 0)])
eq("后一张卡更早", 29, agg3["a"]["issue"])
eq("换成更早那张的计数", 8, agg3["a"]["likes"])
eq("旧卡进重复名单", [("a", 30)], dup3)

# 清单里没有的包（包被删了）不输出
agg4, _ = stats.aggregate(["a"], [issue(40, "<!-- nojump-stats:gone -->", 7, 7)])
eq("已删包不留条目", {}, agg4)

print("%d 项，%d 失败" % (N, FAIL))
sys.exit(1 if FAIL else 0)
