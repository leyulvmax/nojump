package com.lyl.nojump.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.lyl.nojump.data.GitHubAuth;

/**
 * GitHub 登录页（设备码授权）。
 *
 * <p>流程：点「打开 GitHub 授权页」→ 在<b>系统浏览器</b>里输入这 8 位码 → 回来时这里已经轮询到
 * token，页面自己关掉。"以后每次提交都不用再出去" 才是重点，登录这一次免不了要走浏览器：
 * 塞进内置 WebView 反而要重输密码 + 过两步验证，GitHub 对内嵌浏览器的登录还有风控。
 *
 * <p>轮询在后台线程里跑。页面被关掉（或 Activity 被系统收走）时 {@link Page#closed} 置位，
 * 线程下一轮自己退出 —— 不 cancel 定时器就得防着「页面已经摘掉了还在往里写文字」。
 *
 * <p><b>断线要能续上</b>：人去浏览器输码那几分钟，App 可能被系统收走，线程跟着消失。
 * 所以设备码流程会存进 prefs（{@link GitHubAuth#savePending}）；重开这一页、或者从后台
 * 回到前台时（{@link GitHubAuth#resumePending}）接着用同一串码去问，而不是重新申请 ——
 * 重新申请会让用户刚输进去的那串码立刻作废，表现就是「明明授权了，还是未登录」。
 */
public final class GitHubLoginPage {

    private GitHubLoginPage() {
    }

    public static void open(Activity act, FrameLayout root, int iTop, int iBottom, Runnable onChanged) {
        if (act == null || root == null) {
            return;
        }
        new Page(act, root, iTop, iBottom, onChanged).build();
    }

    private static final class Page {

        private final Activity act;
        private final FrameLayout root;
        private final int iTop;
        private final int iBottom;
        private final SubPage page;
        private final Runnable onChanged;

        private final TextView code;
        private final TextView hint;
        private final TextView status;
        private final TextView open;
        private final TextView retry;
        private final TextView check;
        private final LinearLayout codeBlock;

        /** 页面已关：后台轮询循环靠它退出 */
        private volatile boolean closed;

        Page(Activity act, FrameLayout root, int iTop, int iBottom, Runnable onChanged) {
            this.act = act;
            this.root = root;
            this.iTop = iTop;
            this.iBottom = iBottom;
            this.page = SubPage.open(act, root, iTop, iBottom, "GitHub 登录", null);
            this.onChanged = onChanged;
            this.code = UiKit.text(act, "", 26.0f, UiKit.INK, true);
            this.hint = UiKit.text(act, "在授权页输入这串码", 11.5f, UiKit.INK3, false);
            this.status = UiKit.text(act, "", 12.5f, UiKit.INK3, false);
            this.open = UiKit.button(act, "打开 GitHub 授权页", true);
            this.retry = UiKit.button(act, "重新获取验证码", false);
            this.check = UiKit.text(act, "已经授权了？点这里立即检查", 12.0f, UiKit.ACCENT_INK, false);
            this.codeBlock = UiKit.column(act);
        }

        void build() {
            int side = UiKit.dp(act, 16.0f);
            ScrollView scroll = new ScrollView(act);
            scroll.setFillViewport(true);
            LinearLayout box = UiKit.column(act);
            box.setPadding(side, UiKit.dp(act, 6.0f), side, UiKit.dp(act, 18.0f));
            scroll.addView(box, new FrameLayout.LayoutParams(-1, -2));
            page.body().addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1.0f));

            page.onClose(new Runnable() {
                @Override
                public void run() {
                    closed = true;
                }
            });

            // 不要用 UiKit.texts：它总会先塞一个 15sp 的标题，传空串就白留一行空行
            box.addView(UiKit.text(act,
                    "登录后「打包并提交」会直接以你的名义建一条 Issue，不再跳浏览器、也不用粘贴。",
                    12.5f, UiKit.INK3, false), lp(4.0f));

            if (GitHubAuth.loggedIn(act)) {
                buildLoggedIn(box);
            } else if (GitHubAuth.clientId(act).length() == 0) {
                buildConfig(box);
            } else {
                buildFlow(box);
            }

            box.addView(UiKit.section(act, "如何操作"), lp(18.0f));
            box.addView(howToCard(), new LinearLayout.LayoutParams(-1, -2));
        }

        // ---------------- 三种状态 ----------------

        void buildLoggedIn(LinearLayout box) {
            box.addView(UiKit.section(act, "当前账号"), lp(18.0f));
            LinearLayout card = card();
            String login = GitHubAuth.login(act);
            card.addView(UiKit.text(act, login.length() == 0 ? "已登录" : "已登录 @" + login,
                    17.0f, UiKit.INK, true), new LinearLayout.LayoutParams(-1, -2));
            card.addView(small("token 只存在这台手机上，退出登录会把它删掉。"), lp(4.0f));

            final TextView out = UiKit.dangerButton(act, "退出登录");
            out.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    GitHubAuth.clear(act);
                    toast("已退出登录");
                    if (onChanged != null) {
                        onChanged.run();
                    }
                    page.close();
                }
            });
            card.addView(out, lp(14.0f));
            box.addView(card, new LinearLayout.LayoutParams(-1, -2));
        }

        void buildConfig(LinearLayout box) {
            box.addView(UiKit.section(act, "还没有配置 OAuth App"), lp(18.0f));
            LinearLayout card = card();
            card.addView(small("设备码那一步要一个 client id（不是密钥，可以公开）。"
                    + "在 GitHub 上建一个 OAuth App，勾上 Device Flow，把 Client ID 粘到下面。"), new LinearLayout.LayoutParams(-1, -2));

            final EditText input = new EditText(act);
            input.setHint("Iv23… 或 Ov23…");
            input.setTextSize(13.5f);
            input.setSingleLine(true);
            input.setTextColor(UiKit.INK);
            input.setHintTextColor(UiKit.INK3);
            LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(-1, -2);
            inputLp.topMargin = UiKit.dp(act, 12.0f);
            card.addView(input, inputLp);

            TextView save = UiKit.button(act, "保存并开始登录", true);
            save.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    String id = input.getText() == null ? "" : input.getText().toString().trim();
                    if (id.length() < 6) {
                        toast("client id 看起来不对");
                        return;
                    }
                    GitHubAuth.setClientId(act, id);
                    // 换了 client id，之前那串码就作废了
                    GitHubAuth.clearPending(act);
                    // 这份界面是按「没 client id」搭的，改完重开一页，直接进授权流程
                    page.close();
                    new Page(act, root, iTop, iBottom, onChanged).build();
                }
            });
            LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(-1, -2);
            saveLp.topMargin = UiKit.dp(act, 12.0f);
            card.addView(save, saveLp);

            TextView create = UiKit.text(act, "去 GitHub 创建 OAuth App（记得勾 Device Flow）",
                    12.0f, UiKit.ACCENT_INK, false);
            create.setPadding(0, UiKit.dp(act, 12.0f), 0, 0);
            create.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    browse(GitHubAuth.NEW_APP);
                }
            });
            card.addView(create, new LinearLayout.LayoutParams(-1, -2));
            box.addView(card, new LinearLayout.LayoutParams(-1, -2));
        }

        void buildFlow(LinearLayout box) {
            box.addView(UiKit.section(act, "登录"), lp(18.0f));

            codeBlock.setBackground(UiKit.tonal(act, 18.0f, UiKit.mix(UiKit.CARD, UiKit.INK, 0.05f)));
            codeBlock.setPadding(UiKit.dp(act, 16.0f), UiKit.dp(act, 16.0f),
                    UiKit.dp(act, 16.0f), UiKit.dp(act, 16.0f));
            code.setTypeface(android.graphics.Typeface.MONOSPACE);
            code.setLetterSpacing(0.08f);
            code.setGravity(17);
            codeBlock.addView(code, new LinearLayout.LayoutParams(-1, -2));
            hint.setGravity(17);
            LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(-1, -2);
            hintLp.topMargin = UiKit.dp(act, 6.0f);
            codeBlock.addView(hint, hintLp);
            codeBlock.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    String s = code.getText() == null ? "" : code.getText().toString();
                    if (s.length() == 0 || "…".equals(s) || "—".equals(s)) {
                        return;
                    }
                    copy(s);
                    toast("验证码已复制");
                }
            });

            LinearLayout card = card();
            card.addView(codeBlock, new LinearLayout.LayoutParams(-1, -2));

            LinearLayout.LayoutParams openLp = new LinearLayout.LayoutParams(-1, -2);
            openLp.topMargin = UiKit.dp(act, 14.0f);
            card.addView(open, openLp);
            open.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    browse(GitHubAuth.VERIFY_PAGE);
                }
            });

            LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(-1, -2);
            statusLp.topMargin = UiKit.dp(act, 10.0f);
            card.addView(status, statusLp);

            retry.setVisibility(View.GONE);
            LinearLayout.LayoutParams retryLp = new LinearLayout.LayoutParams(-1, -2);
            retryLp.topMargin = UiKit.dp(act, 10.0f);
            card.addView(retry, retryLp);
            retry.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    // 用户明确要新的码：作废旧的，重新申请
                    GitHubAuth.clearPending(act);
                    retry.setVisibility(View.GONE);
                    startFlow();
                }
            });

            check.setGravity(android.view.Gravity.CENTER);
            check.setPadding(0, UiKit.dp(act, 12.0f), 0, 0);
            check.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    checkNow();
                }
            });
            card.addView(check, new LinearLayout.LayoutParams(-1, -2));

            // 填错/换 App 时得能改回来 —— 没有这个入口，prefs 里那个错 id 就永远赖着
            TextView changeId = UiKit.text(act, "更换 client id", 12.0f, UiKit.INK3, false);
            changeId.setGravity(android.view.Gravity.CENTER);
            changeId.setPadding(0, UiKit.dp(act, 14.0f), 0, 0);
            changeId.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    GitHubAuth.setClientId(act, "");
                    GitHubAuth.clearPending(act);
                    page.close();
                    new Page(act, root, iTop, iBottom, onChanged).build();
                }
            });

            box.addView(card, new LinearLayout.LayoutParams(-1, -2));
            box.addView(changeId, new LinearLayout.LayoutParams(-1, -2));

            // 上一次没走完的流程（页被关过、或者人从浏览器回来时进程已经重启）：
            // 接着用同一串码问，不再申请新的 —— 新码会让用户刚输的那串立刻作废。
            GitHubAuth.Pending pend = GitHubAuth.pending(act);
            if (pend != null && pend.userCode.length() > 0) {
                code.setText(pend.userCode);
                status.setText("继续用刚才那串码（还没过期），在授权页确认后这里会自动完成");
                loop(pend.clientId, pend.deviceCode, pend.interval, pend.until);
            } else {
                startFlow();
            }
        }

        /**
         * 「下一步该点哪儿」写成人话。
         *
         * <p>这一块以前是权限声明（public_repo 能干什么、token 存在哪）。读完知道风险，
         * 却不知道手该往哪放 —— 可这个页面本身就是操作台：没配置时有输入框，配置了有
         * 验证码，登录完要回规则中心。三种状态各自只要三步，所以按状态分开写，
         * token 的去留压成已登录时的一行小字，不再单独占一节。
         */
        View howToCard() {
            LinearLayout card = card();
            if (GitHubAuth.loggedIn(act)) {
                step(card, "1", "关掉这一页，回规则中心点「打包并提交」。", 0);
                step(card, "2", "勾要分享的规则、起个名字，然后等它自己提交。", 8);
                step(card, "3", "不用盯着：收录后列表里自己会出现，约十几秒到一分钟。", 8);
                card.addView(small("换账号或收回权限点上面的「退出登录」；彻底撤销去 GitHub 的"
                        + " Authorized OAuth Apps。token 只存这台手机，不上传。"), lp(12.0f));
            } else if (GitHubAuth.clientId(act).length() == 0) {
                step(card, "1", "点下面的「去 GitHub 创建 OAuth App」：名字随便，回调地址填 http://localhost。", 0);
                step(card, "2", "建好后进它的设置，勾上 Enable Device Flow（不勾会一直拿不到码）。", 8);
                step(card, "3", "复制它的 Client ID，粘到上面的输入框，点「保存并开始登录」。", 8);
            } else {
                step(card, "1", "点「打开 GitHub 授权页」，没登录过 GitHub 的话先登录。", 0);
                step(card, "2", "把上面那 8 位码输进去，Continue → Authorize。", 8);
                step(card, "3", "回这一页等状态变成「已登录」；码过期就点「重新获取验证码」。", 8);
                card.addView(small("连不上 github.com 时这里会直接写出来 —— 那多半是网络，不是码错了。"
                        + "换 Wi-Fi 再点「重新获取验证码」即可。"), lp(12.0f));
            }
            return card;
        }

        /** 一步一行：号码用强调色，说明用小字，两列顶对齐（长句换行时不会歪） */
        void step(LinearLayout card, String no, String text, float top) {
            LinearLayout row = UiKit.row(act);
            row.setGravity(android.view.Gravity.TOP);
            TextView n = UiKit.text(act, no, 11.5f, UiKit.ACCENT_INK, true);
            n.setMinWidth(UiKit.dp(act, 20.0f));
            row.addView(n, new LinearLayout.LayoutParams(-2, -2));
            TextView t = UiKit.text(act, text, 12.5f, UiKit.INK2, false);
            row.addView(t, new LinearLayout.LayoutParams(0, -2, 1.0f));
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            rowLp.topMargin = UiKit.dp(act, top);
            card.addView(row, rowLp);
        }

        // ---------------- 授权流程 ----------------

        void startFlow() {
            if (closed) {
                return;
            }
            final String cid = GitHubAuth.clientId(act);
            if (cid.length() == 0) {
                status.setText("还没有配置 client id");
                return;
            }
            code.setText("…");
            status.setText("正在申请验证码…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        final GitHubAuth.Device d = GitHubAuth.start(cid);
                        // 存下来：页面被收走、进程被杀之后还能接着问同一串码
                        GitHubAuth.savePending(act, cid, d);
                        ui(new Runnable() {
                            @Override
                            public void run() {
                                code.setText(d.userCode);
                                status.setText("在授权页输入上面的码，这里会自动完成");
                            }
                        });
                        loop(cid, d.deviceCode, d.interval,
                                System.currentTimeMillis() + Math.max(60, d.expiresIn) * 1000L);
                    } catch (Throwable th) {
                        final String msg = GitHubAuth.netErrorText(th);
                        ui(new Runnable() {
                            @Override
                            public void run() {
                                code.setText("—");
                                status.setText("申请验证码失败：" + msg);
                                retry.setVisibility(View.VISIBLE);
                            }
                        });
                    }
                }
            }, "gh-device").start();
        }

        void loop(String cid, String deviceCode, int interval, long until) {
            int wait = interval <= 0 ? 5 : interval;
            // 连续失败计数：只显示「等待确认」会让人以为它在动，其实早就连不上了
            int fails = 0;
            while (!closed) {
                if (System.currentTimeMillis() >= until) {
                    GitHubAuth.clearPending(act);
                    ui(new Runnable() {
                        @Override
                        public void run() {
                            status.setText("验证码已过期，点下面重新获取");
                            retry.setVisibility(View.VISIBLE);
                        }
                    });
                    return;
                }
                try {
                    Thread.sleep(wait * 1000L);
                } catch (InterruptedException ie) {
                    return;
                }
                if (closed) {
                    return;
                }
                GitHubAuth.Poll p;
                try {
                    p = GitHubAuth.poll(cid, deviceCode);
                    fails = 0;
                } catch (Throwable th) {
                    fails++;
                    final int n = fails;
                    final String msg = GitHubAuth.netErrorText(th);
                    ui(new Runnable() {
                        @Override
                        public void run() {
                            status.setText("第 " + n + " 次连不上：" + msg);
                            if (n >= 2) {
                                retry.setVisibility(View.VISIBLE);
                            }
                        }
                    });
                    // 连续 8 次（约一分钟以上）就停手，别在死网络上空转到过期；
                    // 存根还在，回前台或重开页面会自动接着问
                    if (fails >= 8) {
                        return;
                    }
                    continue;
                }
                if (GitHubAuth.OK.equals(p.status)) {
                    finishLogin(p.token);
                    return;
                }
                if (GitHubAuth.SLOW_DOWN.equals(p.status)) {
                    wait += 5;
                    continue;
                }
                if (GitHubAuth.PENDING.equals(p.status)) {
                    final int left = (int) Math.max(0, (until - System.currentTimeMillis()) / 1000L);
                    ui(new Runnable() {
                        @Override
                        public void run() {
                            status.setText("等待在 GitHub 上确认（还剩 "
                                    + Math.max(1, left / 60) + " 分钟）");
                        }
                    });
                    continue;
                }
                // 过期 / 被拒绝 / 配置错：这些重试也没用，把原因说清楚
                GitHubAuth.clearPending(act);
                final String why = reasonOf(p.status, p.error);
                ui(new Runnable() {
                    @Override
                    public void run() {
                        status.setText(why);
                        retry.setVisibility(View.VISIBLE);
                    }
                });
                return;
            }
        }

        /**
         * 手动查一次。
         *
         * <p>轮询线程可能已经停了（连续连不上、页面被关过、进程重启），
         * 但人在浏览器里明明点了 Authorize —— 这时候不该让人再走一遍全流程。
         */
        void checkNow() {
            final GitHubAuth.Pending p = GitHubAuth.pending(act);
            if (p == null || p.deviceCode.length() == 0) {
                status.setText("没有待确认的验证码了，点「重新获取验证码」重新开始");
                retry.setVisibility(View.VISIBLE);
                return;
            }
            status.setText("正在向 GitHub 确认…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        GitHubAuth.Poll r = GitHubAuth.poll(p.clientId, p.deviceCode);
                        if (GitHubAuth.OK.equals(r.status)) {
                            finishLogin(r.token);
                        } else if (GitHubAuth.PENDING.equals(r.status)) {
                            ui(new Runnable() {
                                @Override
                                public void run() {
                                    status.setText("GitHub 还没收到你的授权：确认码输对了、"
                                            + "并点了绿色的 Authorize 按钮");
                                }
                            });
                        } else {
                            if (GitHubAuth.EXPIRED.equals(r.status)
                                    || GitHubAuth.DENIED.equals(r.status)) {
                                GitHubAuth.clearPending(act);
                            }
                            final String why = reasonOf(r.status, r.error);
                            ui(new Runnable() {
                                @Override
                                public void run() {
                                    status.setText(why);
                                    retry.setVisibility(View.VISIBLE);
                                }
                            });
                        }
                    } catch (Throwable th) {
                        final String msg = GitHubAuth.netErrorText(th);
                        ui(new Runnable() {
                            @Override
                            public void run() {
                                status.setText("连不上：" + msg);
                                retry.setVisibility(View.VISIBLE);
                            }
                        });
                    }
                }
            }, "gh-check").start();
        }

        /** 拿到 token：存起来、清掉存根、通知调用方，然后关页 */
        void finishLogin(String token) {
            final String login = GitHubAuth.whoami(token);
            GitHubAuth.save(act, token, login);
            GitHubAuth.clearPending(act);
            ui(new Runnable() {
                @Override
                public void run() {
                    toast(login.length() == 0 ? "已登录" : "已登录 @" + login);
                    if (onChanged != null) {
                        onChanged.run();
                    }
                    page.close();
                }
            });
        }

        String reasonOf(String status, String error) {
            if (GitHubAuth.EXPIRED.equals(status)) {
                return "验证码已过期，点下面重新获取";
            }
            if (GitHubAuth.DENIED.equals(status)) {
                return "你在授权页点了拒绝";
            }
            if ("device_flow_disabled".equals(status)) {
                return "这个 OAuth App 没开 Device Flow，去它的设置里打开";
            }
            if ("incorrect_client_credentials".equals(status)) {
                return "client id 不对";
            }
            String tail = error == null || error.length() == 0 ? status : error;
            return "授权失败：" + tail;
        }

        // ---------------- 小工具 ----------------

        LinearLayout card() {
            LinearLayout c = UiKit.column(act);
            c.setBackground(UiKit.card(act, 20.0f));
            c.setPadding(UiKit.dp(act, 16.0f), UiKit.dp(act, 15.0f),
                    UiKit.dp(act, 16.0f), UiKit.dp(act, 15.0f));
            return c;
        }

        TextView small(CharSequence s) {
            return UiKit.text(act, s, 11.5f, UiKit.INK3, false);
        }

        LinearLayout.LayoutParams lp(float top) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
            p.topMargin = UiKit.dp(act, top);
            return p;
        }

        void ui(final Runnable r) {
            if (closed) {
                return;
            }
            try {
                act.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!closed) {
                            r.run();
                        }
                    }
                });
            } catch (Throwable th) {
                // 页面已经摘掉，别再往里写
            }
        }

        void browse(String url) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                act.startActivity(i);
            } catch (Throwable th) {
                toast("打不开浏览器，手动访问 " + url);
            }
        }

        void copy(String text) {
            try {
                ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("user_code", text));
            } catch (Throwable th) {
                // 剪贴板不可用不影响在上面看码
            }
        }

        void toast(String s) {
            try {
                Toast.makeText(act, s, Toast.LENGTH_SHORT).show();
            } catch (Throwable th) {
                // Activity 不在了
            }
        }
    }
}
