# 规则包仓库（rules/）

在线规则中心的「服务器」就是这两个目录里的静态文件 —— 不需要后端。

```
rules/index.json          清单：有哪些包
rules/packs/<id>.json     包本体
```

App 端（v2.1.3 起）在「设置 → 规则中心」里：

- **拉取**：读 `index.json` → 点某个包 → 下载 → 严格校验 → 装进本机规则。
  下载会按 `raw.githubusercontent` → `cdn.jsdelivr` → `gitee` 三个源回退（国内只有后者通常可达）。
- **上传**：把本机规则打包，直接提交到本目录（需要在该页填一个有 `contents:write` 的 GitHub token）。
  上传会先写 `packs/<id>.json`，再改 `index.json`，并且是读回来合并后再写，
  不会覆盖别人刚加的包。

## 包格式

跟「导入规则」用的是同一个格式，`format` 必须是 `nojump-pack`：

```json
{
  "format": "nojump-pack",
  "schema": 1,
  "version": 8,
  "name": "包名（≤64 字节）",
  "author": "作者",
  "updated": "2026-12-08",
  "rules": [
    { "src": "com.a", "dst": "com.b", "host": "*",
      "act": "com.b.SomeActivity", "allow": false }
  ]
}
```

硬性限制（校验不过的条目会被逐条拒绝，整包结构错则整包不进）：

- 最多 100 条；包体 ≤ 512 KB。
- `src` / `dst` 必须是具体包名（至少两段，不能是 `*`）。
- `act` 必须是全类名；**不接受 `*`（整应用规则）**，也不接受开头通配。
- `host` 只接受 `*`。

## 安全

规则只影响「跨应用跳转是否放行」，但一条恶意规则足以让用户被静默带去支付页。
所以：只装你信任的来源的包；装完可以在「功能 → 规则」里逐条看，也能整包「卸载」
（只删仍归属于该包的规则，用户改过的不动）。
