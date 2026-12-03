package com.lyl.nojump.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * M3 风格开关。
 *
 * 视觉尺寸 52x32：轨道 26dp 高、13dp 圆角；滑块 20dp 圆，带一层下投影，
 * 保证在白色卡片上也能看出「这是一颗可以拨动的圆点」，而不是一条横线。
 * 控件本身做成 52x40，上下各多留 4dp 当点按热区。
 */
public final class Toggle extends View {
    private final Paint track = new Paint(1);
    private final Paint thumb = new Paint(1);
    private final Paint shadow = new Paint(1);
    private final Paint ring = new Paint(1);
    private final RectF rect = new RectF();
    private boolean checked;
    private float pos;
    private ValueAnimator anim;

    public Toggle(Context context) {
        super(context);
        this.thumb.setStyle(Paint.Style.FILL);
        this.shadow.setStyle(Paint.Style.FILL);
        this.ring.setStyle(Paint.Style.STROKE);
        this.ring.setStrokeWidth(Math.max(1.0f, UiKit.dp(context, 0.8f)));
    }

    public boolean isChecked() {
        return this.checked;
    }

    public void setChecked(boolean z) {
        setChecked(z, true);
    }

    public void setChecked(boolean z, boolean z2) {
        if (this.checked == z && z2) {
            return;
        }
        this.checked = z;
        float f = z ? 1.0f : 0.0f;
        if (!z2) {
            this.pos = f;
            invalidate();
            return;
        }
        ValueAnimator valueAnimator = this.anim;
        if (valueAnimator != null) {
            valueAnimator.cancel();
        }
        ValueAnimator valueAnimatorOfFloat = ValueAnimator.ofFloat(this.pos, f);
        this.anim = valueAnimatorOfFloat;
        valueAnimatorOfFloat.setDuration(180L);
        valueAnimatorOfFloat.setInterpolator(new DecelerateInterpolator());
        valueAnimatorOfFloat.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator valueAnimator2) {
                Toggle.this.pos = ((Float) valueAnimator2.getAnimatedValue()).floatValue();
                Toggle.this.invalidate();
            }
        });
        valueAnimatorOfFloat.start();
    }

    /** 只在用户点按时回调，程序里 setChecked 不会触发 */
    public void setOnChangeListener(final Listener listener) {
        setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                Toggle.this.setChecked(!Toggle.this.checked);
                if (listener != null) {
                    listener.onChange(Toggle.this.checked);
                }
            }
        });
    }

    public interface Listener {
        void onChange(boolean z);
    }

    @Override
    protected void onMeasure(int i, int i2) {
        setMeasuredDimension(UiKit.dp(getContext(), 52.0f), UiKit.dp(getContext(), 40.0f));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        Context context = getContext();
        float width = getWidth();
        float height = getHeight();

        // 轨道：居中，高 26dp
        float trackH = UiKit.dp(context, 26.0f);
        float top = (height - trackH) / 2.0f;
        this.rect.set(0.0f, top, width, top + trackH);
        float radius = trackH / 2.0f;
        this.track.setColor(UiKit.mix(UiKit.mix(UiKit.CARD, UiKit.INK, 0.16f), UiKit.ACCENT, this.pos));
        canvas.drawRoundRect(this.rect, radius, radius, this.track);

        // 滑块：20dp 圆，从距边 3dp 滑到距边 3dp
        float r = UiKit.dp(context, 10.0f);
        float margin = UiKit.dp(context, 3.0f);
        float left = margin + r;
        float cx = left + ((width - left * 2.0f) * this.pos);
        float cy = height / 2.0f;

        // 投影（固定向下 1dp，给一点立体感）
        this.shadow.setColor(UiKit.alpha(0xff000000, UiKit.DARK ? 0.42f : 0.16f));
        canvas.drawCircle(cx, cy + UiKit.dp(context, 1.2f), r, this.shadow);

        // 滑块本体：关 → 白（浅色）/ 灰（深色），开 → 主色上的前景色
        this.thumb.setColor(UiKit.mix(UiKit.THUMB_OFF, UiKit.ON_ACCENT, this.pos));
        canvas.drawCircle(cx, cy, r, this.thumb);

        // 极细描边，避免白色滑块在白卡片上边界发虚
        this.ring.setColor(UiKit.alpha(0xff000000, 0.12f));
        canvas.drawCircle(cx, cy, r - (this.ring.getStrokeWidth() / 2.0f), this.ring);
    }
}
