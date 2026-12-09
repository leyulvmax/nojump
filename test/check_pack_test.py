#!/usr/bin/env python3
"""scripts/check_pack.py 的判据测试。

为什么单独有这么一份：这个脚本是「谁能把规则写进 main」的最后一道闸，
但它不在 JVM 单测的覆盖范围里 —— 以前只靠手工拿 issue 事件跑一遍，改坏了
（比如把同名覆盖的判断写反）也没人知道。这里把每种入口情况固定成用例：
认标记不认标签、同名包不许陌生人覆盖、同一账号每天的新增上限。

每个用例在独立临时目录里跑，互不影响；不联网、不碰仓库。
"""
import importlib.util
import json
import os
import shutil
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.normpath(os.path.join(HERE, "..", "scripts", "check_pack.py"))
TODAY = "2026-12-09"

fails = []
passed = 0


def rule(**kw):
    r = {
        "src": "cn.wenyu.bodian",
        "dst": "com.tencent.mm",
        "host": "*",
        "act": "com.tencent.mm.ui.LauncherUI",
        "allow": False,
    }
    r.update(kw)
    return r


def pack(name="测试包", rules=None):
    return {
        "format": "nojump-pack",
        "schema": 1,
        "version": 8,
        "name": name,
        "rules": rules if rules is not None else [rule()],
    }


def load_module():
    spec = importlib.util.spec_from_file_location("check_pack_under_test", SCRIPT)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def run(p=None, login="alice", owner="leyulvmax", marker=True, labels=None,
        seeded=None, title=None):
    """跑一次 main()，返回 (是否成功, (id, 包内容, 清单))。"""
    p = p or pack()
    tmp = tempfile.mkdtemp(prefix="ckpack-")
    cwd = os.getcwd()
    old_env = {k: os.environ.get(k) for k in ("GITHUB_EVENT_PATH", "OUT", "TODAY")}
    try:
        os.makedirs(os.path.join(tmp, "rules", "packs"))
        for pid, old in (seeded or {}).items():
            with open(os.path.join(tmp, "rules", "packs", pid + ".json"),
                      "w", encoding="utf-8") as f:
                json.dump(old, f, ensure_ascii=False)
        body = ("" if not marker else "<!-- nojump-pack v1 -->\n\n") + \
            "由 NoJump 规则中心提交。\n\n```json\n" + \
            json.dumps(p, ensure_ascii=False) + "\n```\n"
        ev = {
            "issue": {
                "body": body,
                "number": 7,
                "title": title or ("规则包：" + p.get("name", "")),
                "user": {"login": login},
                "labels": [{"name": n} for n in (labels or [])],
            },
            "repository": {"owner": {"login": owner}},
        }
        ev_path = os.path.join(tmp, "ev.json")
        with open(ev_path, "w", encoding="utf-8") as f:
            json.dump(ev, f, ensure_ascii=False)
        out = os.path.join(tmp, "pack_id.txt")
        os.environ["GITHUB_EVENT_PATH"] = ev_path
        os.environ["OUT"] = out
        os.environ["TODAY"] = TODAY
        os.chdir(tmp)
        ok = True
        try:
            load_module().main()
        except SystemExit:
            ok = False
        except Exception as e:  # 崩了也算不通过，但要看清原因
            print("  异常：%r" % e)
            ok = False
        detail = ""
        if ok:
            try:
                with open(out, encoding="utf-8") as f:
                    pid = f.read().strip().splitlines()[0]
                with open("rules/packs/%s.json" % pid, encoding="utf-8") as f:
                    written = json.load(f)
                # 内容没变时脚本只回「no change」，不会重写清单：没清单就当空
                if os.path.exists("rules/index.json"):
                    with open("rules/index.json", encoding="utf-8") as f:
                        idx = json.load(f)
                else:
                    idx = {"packs": []}
                detail = (pid, written, idx)
            except Exception as e:
                print("  产物读不出来：%r" % e)
                ok = False
        return ok, detail
    finally:
        os.chdir(cwd)
        for k, v in old_env.items():
            if v is None:
                os.environ.pop(k, None)
            else:
                os.environ[k] = v
        shutil.rmtree(tmp, ignore_errors=True)


def check(name, cond, extra=""):
    global passed
    if cond:
        passed += 1
        print("ok   %s" % name)
    else:
        fails.append(name + ("（%s）" % extra if extra else ""))
        print("FAIL %s %s" % (name, extra))


def case(name, expect_ok, **kw):
    ok, detail = run(**kw)
    check(name, ok == expect_ok, "期望%s，实际%s" % ("成功" if expect_ok else "失败",
                                                 "成功" if ok else "失败"))
    return detail


def main():
    d = case("普通用户带标记提交：入库", True, login="alice")
    if d:
        pid, written, idx = d
        check("包文件里记了提交人登录名", written.get("by") == "alice", written.get("by"))
        check("清单里有这个包", [p.get("id") for p in idx["packs"]] == [pid])
        check("清单带 apps", idx["packs"][0].get("apps") == ["cn.wenyu.bodian"])

    case("没有标记也没有标签：不收", False, login="alice", marker=False)
    case("只有维护者打的标签：也收（兼容老 Issue）", True, login="alice",
         marker=False, labels=["rules-pack"])
    # 用 ASCII 名字，slug 就是名字本身，文件和用例手里的 key 保持一致
    t = "sharedpack"
    case("陌生人覆盖别人的同名包：拒绝", False, login="alice",
         p=pack(name=t), seeded={t: dict(pack(name=t), by="bob")})
    case("本人改自己的包：允许", True, login="bob",
         p=pack(name=t), seeded={t: dict(pack(name=t), by="bob",
                                         rules=[rule(act="com.a.b.C")])})
    case("维护者覆盖任何包：允许", True, login="leyulvmax",
         p=pack(name=t), seeded={t: dict(pack(name=t), by="bob")})
    case("老包没记提交人，陌生人改：拒绝", False, login="alice",
         p=pack(name=t), seeded={t: dict(pack(name=t), rules=[rule(act="com.a.b.C")])})
    case("老包没记提交人，维护者改：允许", True, login="leyulvmax",
         p=pack(name=t), seeded={t: dict(pack(name=t), rules=[rule(act="com.a.b.C")])})

    seeded = {}
    for i in range(8):
        seeded["p%d" % i] = dict(pack(name="p%d" % i), by="alice", updated=TODAY)
    case("同一天第 9 个包：拒绝", False, login="alice", seeded=seeded)
    case("维护者不受每日上限限制", True, login="leyulvmax", seeded=seeded)

    d = case("放行规则（allow=true）：收", True,
             p=pack(rules=[rule(allow=True)]))
    if d:
        pid, written, idx = d
        check("包里的 allow 原样保留", written["rules"][0].get("allow") is True)
        check("清单记了放行条数", idx["packs"][0].get("allowCount") == 1,
              idx["packs"][0].get("allowCount"))
    no_allow = rule()
    del no_allow["allow"]
    case("allow 缺字段：拒绝", False, p=pack(rules=[no_allow]))
    case("allow 写成字符串：拒绝", False, p=pack(rules=[rule(allow="false")]))
    case("整应用规则（act=*）：拒绝", False,
         p=pack(rules=[rule(act="*")]))
    case("空规则数组：拒绝", False, p=pack(rules=[]))
    case("按域名过滤（host 非 *）：拒绝", False,
         p=pack(rules=[rule(host="example.com")]))

    print("\n== check_pack：PASS %d / FAIL %d ==" % (passed, len(fails)))
    if fails:
        for f in fails:
            print("FAIL " + f)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
