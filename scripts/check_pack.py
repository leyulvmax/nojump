#!/usr/bin/env python3
"""校验 Issue 里贴进来的规则包，并把它落成 rules/packs/<id>.json + 更新 index。

设计上的三条硬要求（都是踩过的）：

1. **校验通过就直接入库**：workflow 不再开 PR 等人点合并。去掉的只是「人」，
   不是校验 —— 任何人都能提 Issue，不验格式就收，坏包会让所有人拉取失败。
   代价是陌生人有账号就能写，只能靠下面的判据 + 包级上限挡。
2. **判据只认「拦截」**：`allow` 必须为 false。放行规则一旦混进来，用户会被静默
   带去支付页还以为是软件正常行为。
3. **act 不收 `*`**：整应用规则不进包（与 App 端 PackSpec 的 ERR_ACT_WHOLE_APP 对齐）。
   两端的判据必须一致，否则会出现「提上去了但装不上」。
"""
import datetime
import json
import os
import re
import sys
import unicodedata

NAME = re.compile(r'^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$')
MAX_RULES = 100
# 与 App 端 RulesRemote.MAX_APPS 同口径：清单只是索引，不是全量应用列表
MAX_APPS = 40


def die(msg):
    print("::error::" + msg)
    sys.exit(1)


def body_of_event():
    path = os.environ.get("GITHUB_EVENT_PATH")
    if not path or not os.path.exists(path):
        die("找不到事件文件")
    with open(path, encoding="utf-8") as f:
        ev = json.load(f)
    issue = ev.get("issue") or {}
    return issue.get("body") or "", issue.get("number"), issue.get("title") or ""


def extract_pack(body):
    """取最后一个 ```json 代码块；没有围栏就尝试整篇。"""
    blocks = re.findall(r"```(?:json)?\s*\n(.*?)\n```", body, re.S)
    text = blocks[-1] if blocks else body
    text = text.strip()
    if not text.startswith("{"):
        # 表单里可能前后带别的字段，退一步：从第一个 { 到最后一个 }
        start, end = text.find("{"), text.rfind("}")
        if start < 0 or end <= start:
            die("没有找到 JSON：请把 App 复制的整段内容粘贴到「包内容」里")
        text = text[start:end + 1]
    try:
        return json.loads(text)
    except Exception as e:
        die("JSON 解析失败：%s" % e)


def check_act(act, dst):
    if not isinstance(act, str) or not act:
        return "页面为空"
    if act == "*":
        return "整应用规则（页面填 *）不能进包"
    if act.startswith("*"):
        return "页面通配符不能写在开头"
    if act.count("*") > 1:
        return "页面里有多个 *"
    if "*" in act:
        if not act.endswith("*"):
            return "页面通配只支持结尾的 *"
        if not NAME.match(act[:-1].rstrip(".")):
            return "通配写法不合规（只支持 com.x.* 这种整段）"
        return None
    if "." not in act:
        return "页面只写了类名，缺包名"
    if not NAME.match(act):
        return "页面不是合法类名"
    return None


def validate(pack):
    if not isinstance(pack, dict):
        die("顶层不是对象")
    if pack.get("format") != "nojump-pack":
        die("format 必须是 nojump-pack")
    if pack.get("schema") != 1:
        die("schema 必须是 1")
    if pack.get("version") != 8:
        die("version 必须是 8")
    rules = pack.get("rules")
    if not isinstance(rules, list):
        die("rules 必须是数组")
    if not (1 <= len(rules) <= MAX_RULES):
        die("条数必须在 1..%d 之间（现在 %d）" % (MAX_RULES, len(rules)))
    bad = []
    for i, r in enumerate(rules):
        if not isinstance(r, dict):
            bad.append("#%d 不是对象" % i)
            continue
        src, dst = r.get("src", ""), r.get("dst", "")
        if not isinstance(src, str) or not NAME.match(src):
            bad.append("#%d src 不是合法包名：%r" % (i, src))
            continue
        if not isinstance(dst, str) or not NAME.match(dst):
            bad.append("#%d dst 不是合法包名：%r" % (i, dst))
            continue
        if r.get("host", "*") != "*":
            bad.append("#%d host 只能是 *（按域名过滤的规则不进包）" % i)
            continue
        if r.get("allow") is not False:
            bad.append("#%d allow 必须是 false（包里只放拦截规则）" % i)
            continue
        why = check_act(r.get("act"), dst)
        if why:
            bad.append("#%d %s" % (i, why))
    if bad:
        die("有 %d 条不合规：\n%s" % (len(bad), "\n".join(bad[:10])))
    return rules


def slug(text):
    out = []
    for ch in text:
        if ch.isascii() and (ch.isalnum() or ch in "-_"):
            out.append(ch.lower())
        elif ch == " " and out and out[-1] != "-":
            out.append("-")
        if len(out) >= 32:
            break
    base = "".join(out)
    ascii_only = all(ord(c) < 128 for c in text)
    if not base or not ascii_only:
        # 与 App 端 RulesRemote.slug 同口径：非 ASCII 补短哈希
        h = 0
        for c in text:
            h = (31 * h + ord(c)) & 0xFFFFFFFF
        if h >= 0x80000000:
            h -= 0x100000000
        base = (base or "pack") + "-" + format(h & 0xFFFFFFFF, "x")
    return base


def main():
    body, number, title = body_of_event()
    pack = extract_pack(body)
    rules = validate(pack)

    name = (pack.get("name") or "").strip()
    if not name:
        name = re.sub(r"^规则包[：:]\s*", "", title).strip() or "未命名规则包"
    if len(name.encode("utf-8")) > 64:
        name = name.encode("utf-8")[:60].decode("utf-8", "ignore")

    pid = slug(name)
    pack = dict(pack)
    pack["name"] = name
    pack.setdefault("author", "GitHub 用户")
    pack.setdefault("updated", os.environ.get("TODAY") or datetime.date.today().isoformat())

    old_path = "rules/packs/%s.json" % pid
    old_pack = None
    if os.path.exists(old_path):
        try:
            with open(old_path, encoding="utf-8") as f:
                old_pack = json.load(f)
        except Exception:
            old_pack = None

    def finish():
        with open(os.environ.get("OUT", "pack_id.txt"), "w", encoding="utf-8") as f:
            f.write("%s\n%s\n%d\n" % (pid, name, len(rules)))

    # 幂等：同一个 Issue 被编辑、或被重复打标签时，规则没变就不该产生新提交，
    # 否则每一次触发都会把包版本 +1，列表里全是「第 N 版」而内容一模一样。
    if old_pack and old_pack.get("rules") == rules and old_pack.get("name") == name:
        finish()
        print("no change id=%s issue=#%s" % (pid, number))
        return

    os.makedirs("rules/packs", exist_ok=True)
    with open(old_path, "w", encoding="utf-8") as f:
        json.dump(pack, f, ensure_ascii=False, indent=2)
        f.write("\n")

    idx_path = "rules/index.json"
    if os.path.exists(idx_path):
        with open(idx_path, encoding="utf-8") as f:
            idx = json.load(f)
    else:
        idx = {"schema": 1, "packs": []}

    # 作用于哪些应用：取 src（「从哪个 App 跳出去」），去重保序。
    # 列表要在不下载包的前提下说清「这个包管抖音还是管酷狗」，所以写进清单。
    apps = []
    for r in rules:
        if r["src"] not in apps:
            apps.append(r["src"])

    entry = {
        "id": pid,
        "name": name,
        "desc": (pack.get("desc") or "").strip(),
        "file": "packs/%s.json" % pid,
        "version": 1,
        "count": len(rules),
        "updatedAt": pack["updated"],
    }
    if apps:
        entry["apps"] = apps[:MAX_APPS]
    packs = [p for p in idx.get("packs", []) if p.get("id") != pid]
    old = next((p for p in idx.get("packs", []) if p.get("id") == pid), None)
    if old:
        entry["version"] = int(old.get("version", 1)) + 1
    packs.insert(0, entry)
    idx["packs"] = packs
    idx["updatedAt"] = pack["updated"]
    with open(idx_path, "w", encoding="utf-8") as f:
        json.dump(idx, f, ensure_ascii=False, indent=2)
        f.write("\n")

    finish()
    print("ok id=%s name=%s rules=%d issue=#%s" % (pid, name, len(rules), number))


if __name__ == "__main__":
    main()
