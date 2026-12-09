#!/usr/bin/env python3
"""把「赞」和「我装了」汇总成 rules/stats.json。

为什么是 Issue 反应而不是自建服务：仓库本来就是唯一的公共存储，一个赞就是
「某账号对某张 Issue 的一条 reaction」，GitHub 自己存着并且按账号去重（同一个人
同一种反应只能有一个），「一人一票」是白送的。我们要做的只是把它们数出来，
写成 App 能直接从三个源读的静态文件 —— 不需要服务器、不需要数据库、不需要 token
给每个用户（读接口对匿名也开放，只是有速率限制，所以汇总放在 Action 里做）。

为什么另开「统计卡」而不挂在提交 Issue 上：包会更新，每更新一次就多一张 Issue，
赞要是跟着走就会在每次更新时归零；而且早期的包（bodian-ads）根本不是从 Issue 进来的。
所以每个包一张专属的统计卡，正文第一行写 `<!-- nojump-stats:<包 id> -->`，
本脚本发现缺卡就补一张 —— 卡号稳定，赞不会丢。

产物（只写 App 需要的那几个数，别的一概不写，文件越小拉取越快）：

    {"schema":1,"updatedAt":"2026-12-10T01:00:00Z",
     "packs":{"91":{"likes":3,"installs":7,"issue":12}}}

注意 App 侧（PackStats）只认 "likes"/"installs"/"issue" 三个键，
改名要两边一起改，否则列表上就是「0 赞 0 装」而没有任何报错。

用法：
    python3 scripts/stats.py             # 正常跑（需要 GH_TOKEN / GITHUB_TOKEN）
    python3 scripts/stats.py --dry-run   # 只打印，不建卡也不写文件
"""
import datetime
import json
import os
import sys
import urllib.error
import urllib.request

API = "https://api.github.com"
INDEX = "rules/index.json"
STATS = "rules/stats.json"
# 统计卡的认领标记：正文里带它，这张 Issue 才被当成某个包的计票板。
# 刻意与 rules-pack 的标记不同，避免统计卡触发入库 Action。
MARKER = "<!-- nojump-stats:"
LIKE = "+1"      # 👍
INSTALL = "eyes"  # 👀
MAX_PAGES = 10   # 每页 100，够 1000 张 Issue；超了说明这个仓库该拆了


def repo():
    return os.environ.get("GITHUB_REPOSITORY") or "leyulvmax/nojump"


def token():
    return os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN") or ""


def warn(msg):
    print("::warning::" + msg)


def note(msg):
    print(msg, flush=True)


# ------------------------------------------------------------------
# HTTP
# ------------------------------------------------------------------

def request(path, method="GET", body=None, tok=None):
    url = path if path.startswith("http") else API + path
    data = None
    if body is not None:
        data = json.dumps(body).encode("utf-8")
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("X-GitHub-Api-Version", "2022-11-28")
    req.add_header("User-Agent", "nojump-stats")
    if data is not None:
        req.add_header("Content-Type", "application/json")
    if tok:
        req.add_header("Authorization", "Bearer " + tok)
    try:
        with urllib.request.urlopen(req, timeout=25) as r:
            raw = r.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        detail = ""
        try:
            detail = e.read().decode("utf-8", "replace")[:300]
        except Exception:
            pass
        raise RuntimeError("HTTP %s %s %s" % (e.code, path, detail))
    if not raw.strip():
        return {}
    return json.loads(raw)


# ------------------------------------------------------------------
# 纯函数（离线测试用，不碰网络）
# ------------------------------------------------------------------

def marker_id(body):
    """从 Issue 正文里抠出包 id；不是统计卡就返回 None。"""
    if not isinstance(body, str):
        return None
    i = body.find(MARKER)
    if i < 0:
        return None
    rest = body[i + len(MARKER):]
    j = rest.find("-->")
    if j < 0:
        return None
    pid = rest[:j].strip()
    return pid or None


def counts(issue):
    """一张 Issue 上的 (赞, 装)。缺 reactions 字段按 0 算（旧数据/权限不足）。"""
    r = (issue or {}).get("reactions") or {}
    return int(r.get(LIKE) or 0), int(r.get(INSTALL) or 0)


def aggregate(pack_ids, issues):
    """把 Issue 列表按包 id 聚合。

    pack_ids 是清单里的 id（顺序即输出顺序），issues 是已经带 reactions 的 Issue 列表。
    同一包有多张卡时取号最小的那张（最早建的那张，赞都攒在上面），其余忽略并在返回值
    的 dup 里记一笔 —— 重复建卡是异常，要能看见但不能让它把计数翻倍。
    """
    cards = {}
    dup = []
    for it in issues:
        pid = marker_id(it.get("body"))
        if not pid:
            continue
        n = int(it.get("number") or 0)
        if n <= 0:
            continue
        if pid in cards and cards[pid].get("number", 0) <= n:
            dup.append((pid, n))
            continue
        if pid in cards:
            dup.append((pid, cards[pid].get("number")))
        cards[pid] = {
            "number": n,
            "likes": counts(it)[0],
            "installs": counts(it)[1],
        }

    out = {}
    for pid in pack_ids:
        c = cards.get(pid)
        if not c:
            continue
        out[pid] = {"likes": c["likes"], "installs": c["installs"], "issue": c["number"]}
    return out, dup


def load_packs():
    if not os.path.exists(INDEX):
        return []
    with open(INDEX, encoding="utf-8") as f:
        idx = json.load(f)
    out = []
    for p in idx.get("packs") or []:
        if isinstance(p, dict) and isinstance(p.get("id"), str) and p["id"]:
            out.append(p)
    return out


def write_stats(packs, dry):
    doc = {
        "schema": 1,
        "updatedAt": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "packs": packs,
    }
    text = json.dumps(doc, ensure_ascii=False, indent=2) + "\n"
    if os.path.exists(STATS):
        try:
            with open(STATS, encoding="utf-8") as f:
                old = json.load(f)
            # 只比 packs：updatedAt 每次都变，拿它判断会每 3 小时产生一个空提交
            if old.get("packs") == packs:
                note("stats: 没有变化，不写文件")
                return False
        except Exception:
            pass
    if dry:
        note("[dry-run] " + text)
        return False
    os.makedirs(os.path.dirname(STATS), exist_ok=True)
    with open(STATS, "w", encoding="utf-8") as f:
        f.write(text)
    note("stats: 写入 %d 个包" % len(packs))
    return True


# ------------------------------------------------------------------
# 网络部分
# ------------------------------------------------------------------

def list_issues(tok):
    """所有 Issue（开着和关着都要）—— 数数不分状态，锁住的老卡也算。"""
    out = []
    for page in range(1, MAX_PAGES + 1):
        path = "/repos/%s/issues?state=all&per_page=100&page=%d" % (repo(), page)
        batch = request(path, tok=tok)
        if not isinstance(batch, list) or not batch:
            break
        for it in batch:
            if isinstance(it, dict) and not it.get("pull_request"):
                out.append(it)
        if len(batch) < 100:
            break
    return out


def create_card(tok, pack):
    pid = pack["id"]
    name = (pack.get("name") or pid).strip() or pid
    body = "\n".join([
        MARKER + pid + " -->",
        "",
        "这张 Issue 只用来数数，**不是提交入口**。别在这里贴规则包，会被忽略。",
        "",
        "- App「规则中心」里给这个包点 👍 → 这里多一条 👍 反应",
        "- 点「我装了」→ 这里多一条 👀 反应",
        "",
        "同一个账号每种反应只算一次（GitHub 自己去重）。",
        "机器每 3 小时汇总一次，数字写在 `rules/stats.json`，App 直接读那个文件。",
    ])
    it = request("/repos/%s/issues" % repo(), "POST", {
        "title": "［统计］「%s」的赞与安装数" % name,
        "body": body,
    }, tok=tok)
    note("建卡 #%s ← %s" % (it.get("number"), pid))
    return it


def main():
    dry = "--dry-run" in sys.argv
    tok = token()
    if not tok and not dry:
        print("::error::没有 GH_TOKEN / GITHUB_TOKEN，跑不了")
        return 1

    packs = load_packs()
    if not packs:
        note("清单里没有包，跳过")
        return 0

    issues = list_issues(tok) if tok else []
    had, _ = aggregate([p["id"] for p in packs], issues)

    created = 0
    if not dry:
        for p in packs:
            if p["id"] in had:
                continue
            try:
                it = create_card(tok, p)
                issues.append(it)
                created += 1
            except Exception as e:
                warn("给 %s 建卡失败：%s" % (p["id"], e))

    agg, dup = aggregate([p["id"] for p in packs], issues)
    for pid, n in dup:
        warn("%s 有多张统计卡，#%s 被忽略（用最早那张）" % (pid, n))
    missing = [p["id"] for p in packs if p["id"] not in agg]
    if missing:
        note("还没有卡：%s" % ", ".join(missing))

    likes = sum(v["likes"] for v in agg.values())
    installs = sum(v["installs"] for v in agg.values())
    note("stats: %d 个包有卡，共 %d 赞 / %d 装，本次建卡 %d 张"
         % (len(agg), likes, installs, created))
    write_stats(agg, dry)
    return 0


if __name__ == "__main__":
    sys.exit(main())
