package com.lyl.nojump.core;

import java.util.ArrayDeque;

/**
 * 每次 {@code ActivityStarter#execute} 调用的「本层状态」。
 *
 * <p>以前这几样东西是两个散着的 {@link ThreadLocal}（重放标记、改道标记、待建立的 Flow 记录）
 * 加一个只存身份的 {@code ArrayDeque<long[]>}。问题是它们各自独立：内层 execute 在
 * before 里无条件把外层标记 {@code remove()} 掉，外层 after 就再也看不到「我刚才在重放」；
 * 待建立的记录又是单值，内层 after 会把外层那一份取走。结果是一次本该建立豁免的重放
 * 被悄悄丢掉 —— 方向是保守的（用户多被问一次），但确实是 bug。
 *
 * <p>现在四样东西同属一个 {@link Frame}：身份、重放、改道、待建立记录。入栈即建立本层、
 * 出栈即恢复外层，和 execute 的调用层次一一对应。
 *
 * <p>这个类不碰 Android API（身份值由 {@code StarterHook} 从 {@code Binder} 取得后填进来），
 * 所以能在 JVM 里直接测嵌套场景 —— 这套状态错不错，靠真机是试不出来的。
 */
public final class HookFrames {

    /** 一帧 = 一次 execute。字段都是本层私有的，外层看不到内层。 */
    public static final class Frame {
        /** 本层改过的线程身份；(uid&lt;&lt;32)|pid。0 表示这一层没动过，出栈时不用还原。 */
        public long identity;
        /** 本层是「用户点打开」之后的重放。 */
        public boolean replaying;
        /** 本层把 intent 换成了确认页（改道）。 */
        public boolean redirecting;
        /** 本层等着「启动成立」之后再建立的 Flow 记录。 */
        public String pendingCaller;
        public String pendingTarget;
        public boolean hasPending;
        /** 本层改道用的确认页 Intent：系统没把这一跳发出去时，StarterHook 拿它从系统侧补发一次 */
        public Object retryIntent;

        public void setPending(String str, String str2) {
            this.pendingCaller = str;
            this.pendingTarget = str2;
            this.hasPending = true;
        }

        public void clearPending() {
            this.pendingCaller = null;
            this.pendingTarget = null;
            this.hasPending = false;
        }
    }

    private static final ThreadLocal<ArrayDeque<Frame>> STACK = new ThreadLocal<ArrayDeque<Frame>>() {
        @Override // java.lang.ThreadLocal
        protected ArrayDeque<Frame> initialValue() {
            return new ArrayDeque<Frame>();
        }
    };

    /**
     * 重放 / 改道标记仍然是线程级可见的。
     *
     * <p>Intent 重定向加固的执法点（{@code logAndAbortForIntentRedirect} 那两个方法）在
     * execute 内部被调用，拿不到我们的帧对象，只能读到线程标记。所以帧是「真相」，
     * 这两个 ThreadLocal 是「给同一层里的其它 hook 看的投影」：入栈时清零、出栈时写回外层。
     */
    private static final ThreadLocal<Boolean> REPLAYING = new ThreadLocal<Boolean>();
    private static final ThreadLocal<Boolean> REDIRECTING = new ThreadLocal<Boolean>();

    private HookFrames() {
    }

    /**
     * 进入一层 execute：压入空白帧，并把线程标记清掉。
     *
     * <p>清掉不是「丢掉外层状态」—— 外层的状态存在它自己那一帧里，出栈时写回去。
     * 这里清是为了让本层从「什么都没发生」开始，不会被上层残留标记误导。
     */
    public static Frame push() {
        Frame frame = new Frame();
        try {
            STACK.get().push(frame);
        } catch (Throwable unused) {
        }
        REPLAYING.remove();
        REDIRECTING.remove();
        return frame;
    }

    /** 本层帧；不在任何 execute 里时返回 null。 */
    public static Frame peek() {
        try {
            return STACK.get().peek();
        } catch (Throwable unused) {
            return null;
        }
    }

    /**
     * 离开一层 execute：弹出本层帧，并把外层帧的标记写回线程。
     *
     * <p>返回值给调用方做身份还原用；异常路径也必须调到这里，否则外层会以为自己在重放。
     */
    public static Frame poll() {
        Frame frame = null;
        try {
            frame = STACK.get().poll();
        } catch (Throwable unused) {
        }
        Frame outer = peek();
        if (outer != null) {
            if (outer.replaying) {
                REPLAYING.set(Boolean.TRUE);
            } else {
                REPLAYING.remove();
            }
            if (outer.redirecting) {
                REDIRECTING.set(Boolean.TRUE);
            } else {
                REDIRECTING.remove();
            }
        } else {
            REPLAYING.remove();
            REDIRECTING.remove();
        }
        return frame;
    }

    /** 本层标记为重放：同时写帧和线程投影（后者给 Intent 重定向执法点读）。 */
    public static void setReplaying(boolean z) {
        Frame frame = peek();
        if (frame != null) {
            frame.replaying = z;
        }
        if (z) {
            REPLAYING.set(Boolean.TRUE);
        } else {
            REPLAYING.remove();
        }
    }

    /** 本层标记为改道。 */
    public static void setRedirecting(boolean z) {
        Frame frame = peek();
        if (frame != null) {
            frame.redirecting = z;
        }
        if (z) {
            REDIRECTING.set(Boolean.TRUE);
        } else {
            REDIRECTING.remove();
        }
    }

    /** 本层是不是重放 —— 读帧，不读线程投影（投影可能属于外层）。 */
    public static boolean isReplaying() {
        Frame frame = peek();
        return frame != null ? frame.replaying : Boolean.TRUE.equals(REPLAYING.get());
    }

    /** 本层是不是改道。 */
    public static boolean isRedirecting() {
        Frame frame = peek();
        return frame != null ? frame.redirecting : Boolean.TRUE.equals(REDIRECTING.get());
    }

    /** 本层待建立的 Flow 记录；写进本层帧，内层读不到外层的。 */
    public static void setPending(String str, String str2) {
        Frame frame = peek();
        if (frame != null) {
            frame.setPending(str, str2);
        }
    }

    /** 本层待建立的 Flow 记录 {caller, target}；没有则 null。 */
    public static String[] pending() {
        Frame frame = peek();
        if (frame == null || !frame.hasPending) {
            return null;
        }
        String[] strArr = new String[]{frame.pendingCaller, frame.pendingTarget};
        frame.clearPending();
        return strArr;
    }

    /** 当前线程的嵌套层数，仅诊断与测试使用。 */
    public static int depth() {
        try {
            return STACK.get().size();
        } catch (Throwable unused) {
            return 0;
        }
    }

    /** 测试用：清空当前线程的全部状态。 */
    public static void reset() {
        try {
            STACK.remove();
        } catch (Throwable unused) {
        }
        REPLAYING.remove();
        REDIRECTING.remove();
    }
}
