package com.dfy.rustplayer;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Toast;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.TextView;

/** 界面基建：Steam 蓝黑配色、圆角卡片、"QQ弹弹"的弹簧动效、自绘唱片 */
public final class Ui {

    // ---- Steam 蓝黑配色 ----
    public static final int BG = 0xFF171A21;        // 最底层
    public static final int PANEL = 0xFF1B2838;     // 面板
    public static final int CARD = 0xFF21374B;      // 卡片
    public static final int CARD_HI = 0xFF2A475E;   // 卡片高亮/选中
    public static final int ACCENT = 0xFF66C0F4;    // Steam 亮蓝
    public static final int ACCENT2 = 0xFF1A9FFF;   // 深一点的蓝
    public static final int TEXT = 0xFFC7D5E0;      // 正文
    public static final int DIM = 0xFF8F98A0;       // 次要文字
    public static final int DARK = 0xFF0E141B;      // 凹陷处

    private Ui() {
    }

    // ---------------------------------------------------------------- 尺寸

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static int sp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().scaledDensity);
    }

    // ---------------------------------------------------------------- 背景

    public static GradientDrawable round(int color, Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable roundStroke(int color, int stroke, Context c,
                                               float radiusDp, float strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(dp(c, strokeDp), stroke);
        return g;
    }

    /** 左上到右下的渐变卡（Steam 商店那种感觉） */
    public static GradientDrawable grad(Context c, int c1, int c2, float radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{c1, c2});
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    // ---------------------------------------------------------------- 文字

    public static TextView text(Context c, String s, float sizeSp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        return t;
    }

    public static TextView title(Context c, String s, float sizeSp) {
        TextView t = text(c, s, sizeSp, TEXT);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    // ---------------------------------------------------------------- 弹弹动效

    /**
     * 给控件绑"QQ弹弹"的点击：按下缩到 0.92，松手用 Overshoot 弹回去，
     * 弹过头一点点再收回，手感就是那种 q 弹的。
     */
    public static void bouncy(final View v, final View.OnClickListener action) {
        final float down = 0.92f;
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View view, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        view.animate().cancel();
                        view.animate().scaleX(down).scaleY(down)
                                .setDuration(90).setInterpolator(new DecelerateInterpolator())
                                .start();
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        springBack(view);
                        break;
                }
                return false;
            }
        });
        v.setOnClickListener(v2 -> {
            if (action != null) action.onClick(v2);
        });
    }

    /** 弹回原位，带一点过冲 */
    public static void springBack(View v) {
        v.animate().cancel();
        v.animate().scaleX(1f).scaleY(1f)
                .setDuration(420)
                .setInterpolator(new OvershootInterpolator(3.2f))
                .start();
    }

    /** 元素入场：从下方 14dp 浮上来 + 淡入，带轻微回弹 */
    public static void popIn(View v, long delayMs) {
        v.setAlpha(0f);
        v.setTranslationY(dp(v.getContext(), 14));
        v.setScaleX(0.97f);
        v.setScaleY(0.97f);
        v.animate().alpha(1f).translationY(0).scaleX(1f).scaleY(1f)
                .setStartDelay(delayMs)
                .setDuration(360)
                .setInterpolator(new OvershootInterpolator(1.6f))
                .start();
    }

    /** 列表逐条入场，最多错开 8 条，避免长列表等太久 */
    public static void popInList(View v, int index) {
        popIn(v, Math.min(index, 8) * 34L);
    }

    /** 一直"呼吸"的缩放动画，用在正在播放的按钮上 */
    public static ValueAnimator breathe(final View v, float max) {
        ValueAnimator a = ValueAnimator.ofFloat(1f, max);
        a.setDuration(1400);
        a.setRepeatMode(ValueAnimator.REVERSE);
        a.setRepeatCount(ValueAnimator.INFINITE);
        a.setInterpolator(new DecelerateInterpolator());
        a.addUpdateListener(an -> {
            float f = (float) an.getAnimatedValue();
            v.setScaleX(f);
            v.setScaleY(f);
        });
        return a;
    }

    /** 页面切换：淡入 + 轻微上浮 */
    public static void switchIn(View v) {
        v.setAlpha(0f);
        v.setTranslationY(dp(v.getContext(), 10));
        v.animate().alpha(1f).translationY(0).setDuration(240)
                .setInterpolator(new DecelerateInterpolator(1.6f)).start();
    }

    // ---------------------------------------------------------------- 小工具

    public static View spacer(Context c, int dp) {
        View v = new View(c);
        v.setLayoutParams(new ViewGroup.LayoutParams(1, dp(c, dp)));
        return v;
    }

    public static View hspacer(Context c, int dp) {
        View v = new View(c);
        v.setLayoutParams(new ViewGroup.LayoutParams(dp(c, dp), 1));
        return v;
    }

    public static View line(Context c, int color) {
        View v = new View(c);
        v.setBackgroundColor(color);
        v.setLayoutParams(new ViewGroup.LayoutParams(-1, dp(c, 1)));
        return v;
    }

    public static String fmtTime(int ms) {
        if (ms < 0) ms = 0;
        int s = ms / 1000;
        return String.format("%02d:%02d", s / 60, s % 60);
    }

    /** 圆形唱片：正在播放时它会转 */
    public static class Disc extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private float angle = 0f;
        private boolean spinning = false;
        private ValueAnimator anim;

        public Disc(Context c) {
            super(c);
            arc.setStyle(Paint.Style.STROKE);
            arc.setStrokeCap(Paint.Cap.ROUND);
        }

        public void setSpinning(boolean on) {
            if (spinning == on) return;
            spinning = on;
            if (on) startSpin();
            else stopSpin();
        }

        private void startSpin() {
            if (anim != null) return;
            anim = ValueAnimator.ofFloat(0f, 360f);
            anim.setDuration(4200);
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.setInterpolator(input -> input);
            anim.addUpdateListener(a -> {
                angle = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        private void stopSpin() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
        }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth();
            int h = getHeight();
            float cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) / 2f - getPaddingLeft() * 0f;

            // 外圈渐变盘
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(0, 0, w, h,
                    new int[]{ACCENT2, 0xFF0E141B, ACCENT}, null, Shader.TileMode.CLAMP));
            cv.drawCircle(cx, cy, r, p);
            p.setShader(null);

            // 黑胶纹路
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Ui.dp(getContext(), 1));
            p.setColor(0x33000000);
            for (int i = 1; i <= 3; i++) {
                cv.drawCircle(cx, cy, r * (0.42f + i * 0.13f), p);
            }

            // 中心小圆
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF1B2838);
            cv.drawCircle(cx, cy, r * 0.30f, p);

            // 转动的进度弧
            arc.setStrokeWidth(Ui.dp(getContext(), 2f));
            arc.setColor(ACCENT);
            rf.set(cx - r + 2, cy - r + 2, cx + r - 2, cy + r - 2);
            cv.drawArc(rf, angle, 70, false, arc);
            cv.drawArc(rf, angle + 180, 70, false, arc);
        }

        @Override
        protected void onDetachedFromWindow() {
            stopSpin();
            super.onDetachedFromWindow();
        }
    }

    /** 细进度条（自绘，圆头，Steam 蓝） */
    public static class Bar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private float pct = 0f;

        public Bar(Context c) {
            super(c);
        }

        public void setPct(float v) {
            pct = Math.max(0, Math.min(1, v));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            float h = Ui.dp(getContext(), 4);
            float y = (getHeight() - h) / 2f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF0E141B);
            rf.set(0, y, getWidth(), y + h);
            cv.drawRoundRect(rf, h / 2, h / 2, p);

            if (pct > 0) {
                p.setShader(new LinearGradient(0, 0, Math.max(1, getWidth()), 0,
                        ACCENT2, ACCENT, Shader.TileMode.CLAMP));
                rf.set(0, y, Math.max(h, getWidth() * pct), y + h);
                cv.drawRoundRect(rf, h / 2, h / 2, p);
                p.setShader(null);
            }
        }
    }

    public static int blend(int a, int b, float t) {
        t = Math.max(0, Math.min(1, t));
        int ar = Color.red(a), ag = Color.green(a), ab = Color.blue(a);
        int br = Color.red(b), bg = Color.green(b), bb = Color.blue(b);
        return Color.rgb((int) (ar + (br - ar) * t), (int) (ag + (bg - ag) * t),
                (int) (ab + (bb - ab) * t));
    }

    public static void toastShort(Context c, String msg) {
        Toast.makeText(c, msg, Toast.LENGTH_SHORT).show();
    }
}
