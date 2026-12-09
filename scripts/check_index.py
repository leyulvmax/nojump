#!/usr/bin/env python3
"""入库后的自查：清单里确实有这次提交的包。

workflow 里单独成一步而不是内联，是因为内联要写 heredoc，YAML 的缩进块会把
heredoc 的结束符搅乱；一个只会 exit(非零) 的小脚本反而更不容易写错。

退出码非 0 时，workflow 的「写仓库失败」分支会回一句人话，而不是照样回「已收录」。
"""
import json
import sys


def main():
    try:
        with open("pack_id.txt", encoding="utf-8") as f:
            pid = f.read().strip().splitlines()[0]
    except Exception as e:
        sys.exit("读不到 pack_id.txt：%s" % e)
    with open("rules/index.json", encoding="utf-8") as f:
        idx = json.load(f)
    ids = [p.get("id") for p in idx.get("packs", []) if isinstance(p, dict)]
    if pid not in ids:
        sys.exit("清单里没有 %s（现有 %s），不能当作收录成功" % (pid, ", ".join(ids)))
    print("index ok: %s" % pid)


if __name__ == "__main__":
    main()
