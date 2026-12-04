package com.lyl.nojump.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

import java.util.Random;

/**
 * 流光背景。
 *
 * 取自 HyperOS 设置页那一套「BgEffect」：几团柔光按正弦轨迹缓慢游走、互相叠加，
 * 再压一层很淡的颗粒。HyperMusicCover-Enhanced 的关于页用的就是它（AGSL 里叫
 * OS3_BG_FRAG：点位置 sin/cos 漂移 + 噪声调制饱和度与亮度）。
 *
 * 这里不引 Compose、也不用 RuntimeShader（那是 API 33 的事），直接 View 自绘：
 * 每个点一个复用的 RadialGradient，靠 setLocalMatrix 平移+缩放，避免每帧重新分配。
 *
 * 时间不用 ValueAnimator，而是 postOnAnimationDelayed 自驱动：
 *   1) 第一版用 30 秒一圈、位移只有 7%，肉眼几乎看不出在动，等于没做；
 *   2) 现在 12 秒一圈、位移 13%/17%，半径还跟着呼吸，一眼能看出光在走。
 * 所有三角函数都用 1 倍基频，t 从 2π 回到 0 时相位完全对齐，循环没有跳帧。
 */
public final class FlowView extends View {

    /** 一圈的时长。太慢看不出动，太快像呼吸灯，12s 是手滑过屏幕能察觉的速度 */
    private static final long PERIOD_MS = 12000L;
    /** 每帧间隔：约 30fps。光斑移动很慢，60fps 纯属浪费电 */
    private static final long FRAME_MS = 33L;
    private static final float TWO_PI = (float) (Math.PI * 2.0d);

    /** 四个柔光点：x/y 是基准位置（相对宽高），r 是半径（相对宽度），ph 是各自相位 */
    private static final float[] PX = {0.14f, 0.88f, 0.08f, 0.68f};
    private static final float[] PY = {0.16f, 0.08f, 0.92f, 0.94f};
    private static final float[] PR = {1.05f, 0.95f, 1.00f, 0.80f};
    private static final float[] PH = {0.0f, 1.9f, 3.4f, 5.1f};
    /** 0 → 实色，0.52 → 已很淡，1 → 完全透明；越靠外越慢，像光在雾里散开。
     *  停靠点从 0.46 挪到 0.52：实色区更宽一圈，光团有了「芯」，不再是均匀糊开的一片 */
    private static final float[] STOPS = {0.0f, 0.52f, 1.0f};
    private static final int NOISE_SIZE = 128;

    private final Paint fill = new Paint();
    private final Paint soft = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint grain = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Shader[] blobs = new Shader[4];
    private final Matrix move = new Matrix();
    private final Matrix grainMove = new Matrix();
    private final int[] colors = new int[4];

    private int base = 0xfff6f7f9;
    private Bitmap noise;
    private boolean grainOn = true;
    private boolean running;
    private long origin;

    public FlowView(Context context) {
        super(context);
        this.fill.setStyle(Paint.Style.FILL);
        this.soft.setStyle(Paint.Style.FILL);
        this.grain.setStyle(Paint.Style.FILL);
        setLayerType(View.LAYER_TYPE_HARDWARE, null);
    }

    /** base 是底色，后面四个是四团光的颜色（自带 alpha，越小越淡） */
    public void setPalette(int iBase, int c0, int c1, int c2, int c3) {
        this.base = iBase;
        this.colors[0] = c0;
        this.colors[1] = c1;
        this.colors[2] = c2;
        this.colors[3] = c3;
        buildBlobs();
        invalidate();
    }

    /** 整页背景时关掉颗粒：几百 dp 铺满屏幕，噪点看不出来，只白白多一层混合 */
    public void setGrainEnabled(boolean z) {
        this.grainOn = z;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        buildBlobs();
    }

    /** 半径跟宽度走，所以只在尺寸或配色变化时重建，之后每帧只改矩阵 */
    private void buildBlobs() {
        int w = getWidth();
        if (w <= 0) {
            return;
        }
        for (int i = 0; i < 4; i++) {
            int solid = this.colors[i];
            // 同色相、alpha 收到 0：边缘是「淡出」而不是「变黑」
            int clear = solid & 0x00ffffff;
            this.blobs[i] = new RadialGradient(0.0f, 0.0f, PR[i] * w,
                    new int[]{solid, clear, clear}, STOPS, Shader.TileMode.CLAMP);
        }
        this.ready = true;
    }

    private boolean ready;

    private void ensureNoise() {
        if (this.noise != null || !this.grainOn) {
            return;
        }
        Bitmap bitmap = Bitmap.createBitmap(NOISE_SIZE, NOISE_SIZE, Bitmap.Config.ARGB_8888);
        int[] pixels = new int[NOISE_SIZE * NOISE_SIZE];
        Random random = new Random(7L);
        for (int i = 0; i < pixels.length; i++) {
            // 半透明白噪点：亮度只有 ±，不会把画面拉灰
            int v = 118 + random.nextInt(76);
            pixels[i] = (v << 24) | 0x00ffffff;
        }
        bitmap.setPixels(pixels, 0, NOISE_SIZE, 0, 0, NOISE_SIZE, NOISE_SIZE);
        this.noise = bitmap;
        this.grain.setShader(new BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
        this.grain.setAlpha(6);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        this.fill.setShader(null);
        this.fill.setColor(this.base);
        canvas.drawRect(0.0f, 0.0f, w, h, this.fill);
        if (!this.ready) {
            buildBlobs();
            if (!this.ready) {
                return;
            }
        }

        float t = timeNow();
        for (int i = 0; i < 4; i++) {
            Shader shader = this.blobs[i];
            if (shader == null) {
                continue;
            }
            float phase = PH[i];
            // 1 倍频：走一圈正好回到原点，循环无缝。x 用 sin、y 用 cos 且相位错开，
            // 轨迹是个斜椭圆，四团光不会同步呼吸
            float cx = (PX[i] + 0.13f * (float) Math.sin(t + phase)) * w;
            float cy = (PY[i] + 0.17f * (float) Math.cos(t + phase * 1.7f)) * h;
            // 半径也跟着涨落：光在「散开」和「收紧」之间来回，比只平移更像流体
            float scale = 0.86f + 0.16f * (float) Math.sin(t + phase * 1.3f);
            this.move.setScale(scale, scale);
            this.move.postTranslate(cx, cy);
            shader.setLocalMatrix(this.move);
            this.soft.setShader(shader);
            // 亮度呼吸：四团光的浓淡错开，叠加处才有明暗流动，而不是整块一起亮暗。
            // 下限从 0.78 抬到 0.88：原来最暗的一刻整片几乎归零，看上去像「光没了」，
            // 现在只在自己那一档上下浮动 12%，始终挂着色
            this.soft.setAlpha((int) ((0.88f + 0.12f * (float) Math.sin(t + phase * 2.1f)) * 255.0f));
            // 只画光斑的包围盒，别整屏重刷四遍（混叠填充率省 60% 以上）
            float r = PR[i] * w * scale;
            canvas.drawRect(cx - r, cy - r, cx + r, cy + r, this.soft);
        }

        if (this.grainOn) {
            ensureNoise();
            if (this.noise != null) {
                // 颗粒也慢慢走，避免看着像一张死贴图
                this.grainMove.setTranslate((t * 14.0f) % NOISE_SIZE, (t * 8.0f) % NOISE_SIZE);
                this.grain.getShader().setLocalMatrix(this.grainMove);
                canvas.drawRect(0.0f, 0.0f, w, h, this.grain);
            }
        }
    }

    /** 0..2π 循环的时间轴 */
    private float timeNow() {
        long elapsed = SystemClock.uptimeMillis() - this.origin;
        long phase = elapsed % PERIOD_MS;
        return phase / (float) PERIOD_MS * TWO_PI;
    }

    private final Runnable frame = new Runnable() {
        @Override
        public void run() {
            if (!FlowView.this.running) {
                return;
            }
            // 真正不可见就自己停下（切到别的 tab 时父容器是 GONE）
            if (!isShown()) {
                FlowView.this.running = false;
                return;
            }
            invalidate();
            postOnAnimationDelayed(this, FRAME_MS);
        }
    };

    /** 从头开始计时：回到前台时接上，而不是把离开期间的时间一次算完跳一大步 */
    private void start() {
        if (this.running || !isShown()) {
            return;
        }
        this.running = true;
        this.origin = SystemClock.uptimeMillis();
        removeCallbacks(this.frame);
        postOnAnimation(this.frame);
    }

    private void stop() {
        this.running = false;
        removeCallbacks(this.frame);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        start();
    }

    @Override
    protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View view, int i) {
        super.onVisibilityChanged(view, i);
        if (i == View.VISIBLE) {
            start();
        } else {
            stop();
        }
    }

    @Override
    protected void onWindowVisibilityChanged(int i) {
        super.onWindowVisibilityChanged(i);
        if (i == View.VISIBLE) {
            start();
        } else {
            stop();
        }
    }
}
