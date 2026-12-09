#!/usr/bin/env python3
"""按 rules/packs/ 里的实际文件重建 rules/index.json。

为什么需要这个：清单是「有哪些包」的唯一来源，App 只读它。只要它和目录不同步，
包就算入库了也看不见 —— 而这一步以前只靠 check_pack.py 顺手写一次，任何一次
写漏（并发 push 失败后重放、脚本异常、手工往仓库里拖文件）都会留下
「有 packs/xxx.json 但清单里没有」的状态。这种状态从外面看就是「提交了却没生效」，
只能靠翻 commit 才能发现。

设计原则是「只补不改」：
- 已经存在的条目原样保留（顺序、version、desc 都不动），避免每次跑都产生 diff；
- 只把目录里有、清单里没有的包补到最前面；
- 清单里有、目录里没有的条目直接删掉（那是被移除的包，留着会让 App 拉到 404）。
"""
import json
import os
import sys

PACKS = "rules/packs"
INDEX = "rules/index.json"
MAX_APPS = 40


def slug_apps(rules):
    """与 App 端 RulesRemote.appsOf 同口径：src 去重保序，最多 40 个。"""
    apps = []
    for r in rules:
        src = r.get("src")
        if isinstance(src, str) and src and src not in apps:
            apps.append(src)
        if len(apps) >= MAX_APPS:
            break
    return apps


def load_index():
    if not os.path.exists(INDEX):
        return {"schema": 1, "packs": []}
    with open(INDEX, encoding="utf-8") as f:
        idx = json.load(f)
    if not isinstance(idx.get("packs"), list):
        idx["packs"] = []
    return idx


def main():
    if not os.path.isdir(PACKS):
        print("没有 %s，跳过" % PACKS)
        return
    idx = load_index()
    known = {p.get("id"): p for p in idx["packs"] if isinstance(p, dict)}

    found = []
    for name in sorted(os.listdir(PACKS)):
        if not name.endswith(".json"):
            continue
        path = os.path.join(PACKS, name)
        pid = name[:-5]
        try:
            with open(path, encoding="utf-8") as f:
                pack = json.load(f)
            rules = pack.get("rules") or []
            if not isinstance(rules, list):
                rules = []
        except Exception as e:
            print("::warning::%s 读不出来，跳过：%s" % (path, e))
            continue

        found.append(pid)
        entry = known.get(pid)
        if entry is not None:
            # 已有条目：只对齐「文件里能算出来的事实」，不动 version / 顺序
            entry["count"] = len(rules)
            entry["name"] = entry.get("name") or pack.get("name") or pid
            entry["file"] = pack.get("file") or ("packs/%s.json" % pid)
            apps = slug_apps(rules)
            if apps:
                entry["apps"] = apps
            continue

        compiled = {
            "id": pid,
            "name": (pack.get("name") or pid).strip() or pid,
            "desc": (pack.get("desc") or "").strip(),
            "file": "packs/%s.json" % pid,
            "version": 1,
            "count": len(rules),
            "updatedAt": pack.get("updated") or "",
        }
        apps = slug_apps(rules)
        if apps:
            compiled["apps"] = apps
        # 缺的补到最前面：与 check_pack.py 的「新包在前」保持一致
        idx["packs"].insert(0, compiled)

    # 目录里已经不存在的包，从清单里去掉
    idx["packs"] = [p for p in idx["packs"]
                    if isinstance(p, dict) and p.get("id") in found]

    with open(INDEX, "w", encoding="utf-8") as f:
        json.dump(idx, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print("index: %d 个包（目录里 %d 个文件）" % (len(idx["packs"]), len(found)))


if __name__ == "__main__":
    main()
