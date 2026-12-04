package com.lyl.nojump.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * 线性图标。24x24 网格，描边 1.8，圆头圆角，和卡片里的行高对齐。
 * 不依赖资源：整个 APK 只换 classes.dex，加不了 drawable，所以图标用路径画。
 */
public final class Glyph extends View {
    public static final int SHIELD = 1;
    public static final int EYE = 2;
    public static final int LIST = 3;
    public static final int BOLT = 4;
    public static final int DEVICE = 5;
    public static final int CHECK = 6;
    public static final int BAN = 7;
    public static final int CLOCK = 8;
    public static final int TRASH = 9;
    public static final int CHEVRON = 10;
    public static final int PAGE = 11;
    public static final int SEARCH = 12;
    public static final int ARROW = 13;
    public static final int HOME = 14;
    public static final int SLIDERS = 15;
    public static final int HEX = 16;
    public static final int INFO = 17;
    public static final int HEART = 18;
    public static final int SEAL = 19;
    public static final int REFRESH = 20;
    public static final int EXPORT = 21;
    public static final int IMPORT = 22;
    public static final int CLOSE = 23;
    public static final int BOOKMARK = 24;

    private final Paint paint = new Paint(1);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private int type;
    private int color;

    public Glyph(Context context, int i, int i2) {
        super(context);
        this.type = i;
        this.color = i2;
        this.paint.setStyle(Paint.Style.STROKE);
        this.paint.setStrokeCap(Paint.Cap.ROUND);
        this.paint.setStrokeJoin(Paint.Join.ROUND);
        this.paint.setColor(i2);
    }

    public void setType(int i) {
        this.type = i;
        invalidate();
    }

    public void setColor(int i) {
        this.color = i;
        this.paint.setColor(i);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float f = Math.min(getWidth(), getHeight());
        if (f <= 0.0f) {
            return;
        }
        float f2 = f / 24.0f;
        canvas.save();
        canvas.translate((getWidth() - f) / 2.0f, (getHeight() - f) / 2.0f);
        canvas.scale(f2, f2);
        this.paint.setStrokeWidth(1.85f);
        this.path.reset();
        switch (this.type) {
            case SHIELD:
                this.path.moveTo(12.0f, 2.9f);
                this.path.lineTo(19.4f, 5.7f);
                this.path.lineTo(19.4f, 10.9f);
                this.path.cubicTo(19.4f, 16.1f, 16.2f, 19.7f, 12.0f, 21.3f);
                this.path.cubicTo(7.8f, 19.7f, 4.6f, 16.1f, 4.6f, 10.9f);
                this.path.lineTo(4.6f, 5.7f);
                this.path.close();
                canvas.drawPath(this.path, this.paint);
                this.path.reset();
                this.path.moveTo(8.7f, 11.6f);
                this.path.lineTo(11.2f, 14.1f);
                this.path.lineTo(15.5f, 9.5f);
                canvas.drawPath(this.path, this.paint);
                break;
            case EYE:
                this.path.moveTo(2.4f, 12.0f);
                this.path.cubicTo(5.0f, 7.4f, 8.4f, 5.9f, 12.0f, 5.9f);
                this.path.cubicTo(15.6f, 5.9f, 19.0f, 7.4f, 21.6f, 12.0f);
                this.path.cubicTo(19.0f, 16.6f, 15.6f, 18.1f, 12.0f, 18.1f);
                this.path.cubicTo(8.4f, 18.1f, 5.0f, 16.6f, 2.4f, 12.0f);
                this.path.close();
                canvas.drawPath(this.path, this.paint);
                canvas.drawCircle(12.0f, 12.0f, 2.6f, this.paint);
                break;
            case LIST:
                for (int i = 0; i < 3; i++) {
                    float f3 = 7.0f + (i * 5.0f);
                    canvas.drawLine(9.2f, f3, 20.0f, f3, this.paint);
                    boolean z = this.paint.getStyle() == Paint.Style.FILL;
                    this.paint.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(5.2f, f3, 1.5f, this.paint);
                    if (!z) {
                        this.paint.setStyle(Paint.Style.STROKE);
                    }
                }
                break;
            case BOLT:
                this.path.moveTo(13.6f, 2.6f);
                this.path.lineTo(5.6f, 13.9f);
                this.path.lineTo(11.0f, 13.9f);
                this.path.lineTo(10.2f, 21.4f);
                this.path.lineTo(18.4f, 10.1f);
                this.path.lineTo(13.0f, 10.1f);
                this.path.close();
                canvas.drawPath(this.path, this.paint);
                break;
            case DEVICE:
                this.rect.set(6.2f, 2.6f, 17.8f, 21.4f);
                canvas.drawRoundRect(this.rect, 3.2f, 3.2f, this.paint);
                canvas.drawLine(10.4f, 18.4f, 13.6f, 18.4f, this.paint);
                break;
            case CHECK:
                this.path.moveTo(5.0f, 12.8f);
                this.path.lineTo(10.0f, 17.6f);
                this.path.lineTo(19.0f, 7.4f);
                canvas.drawPath(this.path, this.paint);
                break;
            case BAN:
                canvas.drawCircle(12.0f, 12.0f, 8.6f, this.paint);
                canvas.drawLine(6.0f, 18.0f, 18.0f, 6.0f, this.paint);
                break;
            case CLOCK:
                canvas.drawCircle(12.0f, 12.0f, 8.6f, this.paint);
                this.path.moveTo(12.0f, 7.0f);
                this.path.lineTo(12.0f, 12.4f);
                this.path.lineTo(15.8f, 14.6f);
                canvas.drawPath(this.path, this.paint);
                break;
            case TRASH:
                canvas.drawLine(4.0f, 6.8f, 20.0f, 6.8f, this.paint);
                this.path.moveTo(7.2f, 6.8f);
                this.path.lineTo(8.0f, 20.0f);
                this.path.lineTo(16.0f, 20.0f);
                this.path.lineTo(16.8f, 6.8f);
                canvas.drawPath(this.path, this.paint);
                this.path.reset();
                this.path.moveTo(9.6f, 6.8f);
                this.path.lineTo(10.2f, 3.6f);
                this.path.lineTo(13.8f, 3.6f);
                this.path.lineTo(14.4f, 6.8f);
                canvas.drawPath(this.path, this.paint);
                break;
            case CHEVRON:
                this.path.moveTo(9.6f, 5.4f);
                this.path.lineTo(16.0f, 12.0f);
                this.path.lineTo(9.6f, 18.6f);
                canvas.drawPath(this.path, this.paint);
                break;
            case PAGE:
                this.path.moveTo(6.4f, 3.2f);
                this.path.lineTo(14.0f, 3.2f);
                this.path.lineTo(18.2f, 7.4f);
                this.path.lineTo(18.2f, 20.8f);
                this.path.lineTo(6.4f, 20.8f);
                this.path.close();
                canvas.drawPath(this.path, this.paint);
                this.path.reset();
                this.path.moveTo(13.8f, 3.4f);
                this.path.lineTo(13.8f, 7.6f);
                this.path.lineTo(18.0f, 7.6f);
                canvas.drawPath(this.path, this.paint);
                break;
            case SEARCH:
                canvas.drawCircle(10.6f, 10.6f, 6.6f, this.paint);
                canvas.drawLine(15.4f, 15.4f, 20.2f, 20.2f, this.paint);
                break;
            case ARROW:
                canvas.drawLine(3.5f, 12.0f, 19.0f, 12.0f, this.paint);
                this.path.moveTo(13.4f, 6.4f);
                this.path.lineTo(19.2f, 12.0f);
                this.path.lineTo(13.4f, 17.6f);
                canvas.drawPath(this.path, this.paint);
                break;
            case HOME:
                this.path.moveTo(3.2f, 10.8f);
                this.path.lineTo(12.0f, 3.4f);
                this.path.lineTo(20.8f, 10.8f);
                canvas.drawPath(this.path, this.paint);
                this.path.reset();
                this.path.moveTo(5.6f, 9.0f);
                this.path.lineTo(5.6f, 20.4f);
                this.path.lineTo(18.4f, 20.4f);
                this.path.lineTo(18.4f, 9.0f);
                canvas.drawPath(this.path, this.paint);
                this.path.reset();
                this.path.moveTo(9.8f, 20.4f);
                this.path.lineTo(9.8f, 14.6f);
                this.path.lineTo(14.2f, 14.6f);
                this.path.lineTo(14.2f, 20.4f);
                canvas.drawPath(this.path, this.paint);
                break;
            case SLIDERS: {
                this.path.reset();
                this.path.moveTo(3.4f, 8.3f);
                this.path.lineTo(20.6f, 8.3f);
                canvas.drawPath(this.path, this.paint);
                this.path.reset();
                this.path.moveTo(3.4f, 15.7f);
                this.path.lineTo(20.6f, 15.7f);
                canvas.drawPath(this.path, this.paint);
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(15.4f, 8.3f, 2.5f, this.paint);
                canvas.drawCircle(8.6f, 15.7f, 2.5f, this.paint);
                this.paint.setStyle(Paint.Style.STROKE);
                break;
            }
            case HEX:
                this.path.moveTo(12.0f, 2.5f);
                this.path.lineTo(20.3f, 7.3f);
                this.path.lineTo(20.3f, 16.7f);
                this.path.lineTo(12.0f, 21.5f);
                this.path.lineTo(3.7f, 16.7f);
                this.path.lineTo(3.7f, 7.3f);
                this.path.close();
                canvas.drawPath(this.path, this.paint);
                canvas.drawCircle(12.0f, 12.0f, 3.5f, this.paint);
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(12.0f, 12.0f, 1.15f, this.paint);
                this.paint.setStyle(Paint.Style.STROKE);
                break;
            case INFO:
                canvas.drawCircle(12.0f, 12.0f, 8.7f, this.paint);
                canvas.drawLine(12.0f, 11.2f, 12.0f, 16.7f, this.paint);
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(12.0f, 7.9f, 1.35f, this.paint);
                this.paint.setStyle(Paint.Style.STROKE);
                break;
            case HEART:
                // 实心：捐赠入口的小红心
                this.path.moveTo(12.0f, 20.4f);
                this.path.cubicTo(12.0f, 20.4f, 3.5f, 15.0f, 3.5f, 9.2f);
                this.path.cubicTo(3.5f, 6.3f, 5.9f, 4.2f, 8.5f, 4.2f);
                this.path.cubicTo(10.3f, 4.2f, 11.4f, 5.3f, 12.0f, 6.5f);
                this.path.cubicTo(12.6f, 5.3f, 13.7f, 4.2f, 15.5f, 4.2f);
                this.path.cubicTo(18.1f, 4.2f, 20.5f, 6.3f, 20.5f, 9.2f);
                this.path.cubicTo(20.5f, 15.0f, 12.0f, 20.4f, 12.0f, 20.4f);
                this.path.close();
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawPath(this.path, this.paint);
                this.paint.setStyle(Paint.Style.STROKE);
                break;
            case SEAL:
                // 状态卡右侧那个大水印：圆圈 + 粗勾
                canvas.drawCircle(12.0f, 12.0f, 10.2f, this.paint);
                this.path.moveTo(7.0f, 12.5f);
                this.path.lineTo(10.5f, 16.0f);
                this.path.lineTo(17.2f, 8.4f);
                canvas.drawPath(this.path, this.paint);
                break;
            case REFRESH:
                this.rect.set(3.4f, 3.4f, 20.6f, 20.6f);
                canvas.drawArc(this.rect, -58.0f, 296.0f, false, this.paint);
                this.path.moveTo(13.1f, 2.9f);
                this.path.lineTo(17.6f, 4.9f);
                this.path.lineTo(15.6f, 9.1f);
                canvas.drawPath(this.path, this.paint);
                break;
            case EXPORT:
                // 托盘 + 向上的箭头：规则送出去
                this.path.moveTo(4.6f, 15.0f);
                this.path.lineTo(4.6f, 19.8f);
                this.path.lineTo(19.4f, 19.8f);
                this.path.lineTo(19.4f, 15.0f);
                canvas.drawPath(this.path, this.paint);
                canvas.drawLine(12.0f, 16.6f, 12.0f, 4.6f, this.paint);
                this.path.reset();
                this.path.moveTo(7.8f, 8.6f);
                this.path.lineTo(12.0f, 4.4f);
                this.path.lineTo(16.2f, 8.6f);
                canvas.drawPath(this.path, this.paint);
                break;
            case IMPORT:
                // 同一个托盘，箭头朝下：规则收进来
                this.path.moveTo(4.6f, 15.0f);
                this.path.lineTo(4.6f, 19.8f);
                this.path.lineTo(19.4f, 19.8f);
                this.path.lineTo(19.4f, 15.0f);
                canvas.drawPath(this.path, this.paint);
                canvas.drawLine(12.0f, 4.6f, 12.0f, 16.6f, this.paint);
                this.path.reset();
                this.path.moveTo(7.8f, 12.4f);
                this.path.lineTo(12.0f, 16.6f);
                this.path.lineTo(16.2f, 12.4f);
                canvas.drawPath(this.path, this.paint);
                break;
            case CLOSE:
                // 弹层右上角的叉：两条对角线，圆头收尾
                canvas.drawLine(6.6f, 6.6f, 17.4f, 17.4f, this.paint);
                canvas.drawLine(17.4f, 6.6f, 6.6f, 17.4f, this.paint);
                break;
            case BOOKMARK:
                // 「保存为规则」的小书签：上边平、下边剪成 V 口
                this.path.moveTo(6.4f, 3.6f);
                this.path.lineTo(17.6f, 3.6f);
                this.path.lineTo(17.6f, 20.6f);
                this.path.lineTo(12.0f, 16.2f);
                this.path.lineTo(6.4f, 20.6f);
                this.path.close();
                canvas.drawPath(this.path, this.paint);
                break;
            default:
                break;
        }
        canvas.restore();
    }
}
