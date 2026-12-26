package com.musecenter.musedashboard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * 电脑服务器状态动画：呼吸核心 + 负荷环 + 手机→服务器→成员数据流 + 延迟波形。
 * 只在前台且所在页面可见时由 Activity start/stop；数值变化在 View 内平滑过渡。
 */
public class PcServerStatusView extends View {
    public static final int CHECKING = 0;
    public static final int ONLINE = 1;
    public static final int OFFLINE = 2;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF arc = new RectF();
    private final List<Float> latencyHistory = new ArrayList<>();

    private boolean dark;
    private boolean compact;
    private boolean running;
    private int state = CHECKING;
    private float load = -1f;          // 0..1，-1=暂无数据
    private float shownLoad = 0f;
    private float requestRate = -1f;   // 近1分钟请求数，-1=暂无数据
    private int memberOnline = -1;
    private int memberTotal = -1;
    private long startedAt = System.currentTimeMillis();
    private long lastFrameAt = 0L;

    private final Runnable frame = new Runnable() {
        @Override public void run() {
            if (!running) return;
            long now = System.currentTimeMillis();
            if (lastFrameAt == 0L) lastFrameAt = now;
            float dt = Math.min(64f, Math.max(1f, now - lastFrameAt)) / 1000f;
            lastFrameAt = now;
            float target = load < 0f ? 0f : Math.max(0f, Math.min(1f, load));
            shownLoad += (target - shownLoad) * Math.min(1f, dt * 5.5f);
            invalidate();
            postDelayed(this, 66L); // 约15fps呼吸动画足够，滚动时少抢主线程
        }
    };

    public PcServerStatusView(Context context, boolean dark, boolean compact) {
        super(context);
        this.dark = dark;
        this.compact = compact;
        setLayerType(LAYER_TYPE_HARDWARE, null);
        setContentDescription("电脑服务器状态动画");
    }

    public void setDark(boolean dark) {
        if (this.dark == dark) return;
        this.dark = dark;
        invalidate();
    }

    public void setState(int state) {
        if (this.state == state) return;
        this.state = state;
        invalidate();
    }

    /** loadPercent: 0..100；负数表示接口未提供，环只显示轨道不编造负荷。 */
    public void setLoadPercent(double loadPercent) {
        float v = loadPercent < 0d ? -1f : (float) Math.max(0d, Math.min(100d, loadPercent)) / 100f;
        if (v == load) return;
        load = v;
        invalidate();
    }

    public void setRequestRate(double requestsLastMinute) {
        float v = requestsLastMinute < 0d ? -1f : (float) requestsLastMinute;
        if (v == requestRate) return;
        requestRate = v;
        invalidate();
    }

    public void setMembers(int online, int total) {
        if (memberOnline == online && memberTotal == total) return;
        memberOnline = online;
        memberTotal = total;
        invalidate();
    }

    public void addLatency(long latencyMs) {
        if (latencyMs < 0L) return;
        latencyHistory.add((float) latencyMs);
        while (latencyHistory.size() > 18) latencyHistory.remove(0);
        invalidate();
    }

    public void startAnimation() {
        if (running) return;
        running = true;
        lastFrameAt = 0L;
        removeCallbacks(frame);
        post(frame);
    }

    public void stopAnimation() {
        running = false;
        removeCallbacks(frame);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (getVisibility() == VISIBLE) startAnimation();
    }

    @Override protected void onDetachedFromWindow() {
        stopAnimation();
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE && isShown()) startAnimation();
        else stopAnimation();
    }

    private int stateColor() {
        if (state == ONLINE) return load >= 0.85f ? UiTokens.WARNING : UiTokens.SUCCESS;
        if (state == OFFLINE) return UiTokens.DANGER;
        return UiTokens.WARNING;
    }

    private int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0f || h <= 0f) return;
        float t = (System.currentTimeMillis() - startedAt) / 1000f;
        int accent = stateColor();
        int violet = UiTokens.PRIMARY;
        int teal = dark ? UiTokens.TEAL_BRIGHT : UiTokens.TEAL_DARK;
        int track = dark ? UiTokens.outlineVariant(true) : UiTokens.chartGrid(false);
        int label = dark ? UiTokens.onSurface(true) : UiTokens.onSurface(false);
        int sub = dark ? UiTokens.outlineVariant(false) : UiTokens.outlineVariant(true);
        float density = getResources().getDisplayMetrics().density;

        float cx = w * 0.50f;
        float cy = compact ? h * 0.50f : h * 0.46f;
        float coreR = Math.min(w, h) * (compact ? 0.20f : 0.17f);
        float breath = state == OFFLINE ? 0.35f : (float) (0.5f + 0.5f * Math.sin(t * 2.4f));
        float pulseR = coreR * (1.45f + breath * 0.55f);

        // 背景光晕与脉冲环
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(withAlpha(violet, dark ? 34 : 24));
        canvas.drawCircle(cx, cy, pulseR * 1.35f, paint);
        for (int i = 0; i < 2; i++) {
            float phase = (t * 0.42f + i * 0.5f) % 1f;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1.5f, density * 1.6f));
            paint.setColor(withAlpha(accent, Math.round((1f - phase) * (state == OFFLINE ? 55 : 130))));
            canvas.drawCircle(cx, cy, coreR * (1.25f + phase * 1.25f), paint);
        }

        // 手机 -> 服务器 -> 成员 数据流
        float phoneX = w * 0.13f;
        float memberX = w * 0.87f;
        float nodeY = cy;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(2f, density * 2.2f));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(withAlpha(track, 210));
        canvas.drawLine(phoneX, nodeY, cx - coreR * 1.35f, nodeY, paint);
        canvas.drawLine(cx + coreR * 1.35f, nodeY, memberX, nodeY, paint);

        float speed = requestRate < 0f ? 0.22f : 0.22f + Math.min(1.15f, requestRate / 90f);
        int dots = requestRate < 0f ? 3 : 3 + Math.min(5, Math.round(requestRate / 28f));
        if (state != OFFLINE) {
            for (int i = 0; i < dots; i++) {
                float p = (t * speed + i / (float) dots) % 1f;
                float x;
                if (p < 0.5f) x = phoneX + (cx - coreR * 1.35f - phoneX) * (p * 2f);
                else x = cx + coreR * 1.35f + (memberX - cx - coreR * 1.35f) * ((p - 0.5f) * 2f);
                float y = nodeY + (float) Math.sin((p * 2f + i) * Math.PI) * density * 3f;
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(withAlpha(i % 2 == 0 ? teal : violet, 225));
                canvas.drawCircle(x, y, density * (compact ? 3.2f : 4f), paint);
            }
        }

        drawPhone(canvas, phoneX, nodeY, density, label, sub, accent);
        drawMembers(canvas, memberX, nodeY, density, label, sub, accent);

        // 负荷环：无数据时只画轨道；有数据时按真实负荷平滑填充
        float ringR = coreR * 1.28f;
        arc.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(5f, density * 6f));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(withAlpha(track, 190));
        canvas.drawArc(arc, 0f, 360f, false, paint);
        if (load >= 0f) {
            paint.setColor(accent);
            canvas.drawArc(arc, -90f, 360f * shownLoad, false, paint);
        } else if (state == CHECKING) {
            paint.setColor(accent);
            canvas.drawArc(arc, (t * 140f) % 360f, 82f, false, paint);
        }

        // 呼吸核心
        float shownCoreR = coreR * (0.94f + breath * 0.10f);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(withAlpha(accent, dark ? 72 : 52));
        canvas.drawCircle(cx, cy, shownCoreR * 1.28f, paint);
        paint.setColor(violet);
        canvas.drawCircle(cx, cy, shownCoreR, paint);
        paint.setColor(UiTokens.ON_PRIMARY);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setFakeBoldText(true);
        paint.setTextSize(Math.max(11f * density, shownCoreR * 0.52f));
        String coreText = state == ONLINE ? "✓" : state == OFFLINE ? "!" : "…";
        Paint.FontMetrics fm = paint.getFontMetrics();
        canvas.drawText(coreText, cx, cy - (fm.ascent + fm.descent) / 2f, paint);

        if (!compact) {
            drawLatencyWave(canvas, w, h, density, teal, violet, track, sub);
            paint.setFakeBoldText(true);
            paint.setTextSize(12f * density);
            paint.setColor(sub);
            paint.setTextAlign(Paint.Align.CENTER);
            String memberText = memberTotal < 0 ? "成员暂无数据"
                    : "成员 " + Math.max(0, memberOnline) + "/" + memberTotal + " 在线/忙碌";
            canvas.drawText(memberText, cx, h - density * 8f, paint);
        }
    }

    private void drawPhone(Canvas canvas, float x, float y, float density,
                           int label, int sub, int accent) {
        float pw = density * (compact ? 24f : 30f);
        float ph = density * (compact ? 42f : 52f);
        RectF r = new RectF(x - pw / 2f, y - ph / 2f, x + pw / 2f, y + ph / 2f);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(dark ? UiTokens.surfaceContainerHigh(true) : UiTokens.ON_PRIMARY);
        canvas.drawRoundRect(r, density * 7f, density * 7f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1.5f, density * 1.8f));
        paint.setColor(label);
        canvas.drawRoundRect(r, density * 7f, density * 7f, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(accent);
        canvas.drawCircle(x, y + ph * 0.32f, density * 2.4f, paint);
        if (!compact) {
            paint.setColor(sub);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setFakeBoldText(true);
            paint.setTextSize(11f * density);
            canvas.drawText("手机", x, y + ph / 2f + density * 16f, paint);
        }
    }

    private void drawMembers(Canvas canvas, float x, float y, float density,
                             int label, int sub, int accent) {
        float r = density * (compact ? 10f : 13f);
        float[] xs = {x - r * 1.15f, x + r * 1.15f, x};
        float[] ys = {y + r * 0.55f, y + r * 0.55f, y - r * 0.95f};
        for (int i = 0; i < 3; i++) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(i == 2 ? accent : (dark ? UiTokens.primaryContainer(true) : UiTokens.ON_HEADER_SOFT));
            canvas.drawCircle(xs[i], ys[i], r, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1.2f, density * 1.4f));
            paint.setColor(label);
            canvas.drawCircle(xs[i], ys[i], r, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(i == 2 ? UiTokens.ON_PRIMARY : label);
            canvas.drawCircle(xs[i], ys[i] - r * 0.22f, r * 0.30f, paint);
            canvas.drawArc(new RectF(xs[i] - r * 0.52f, ys[i] + r * 0.05f,
                    xs[i] + r * 0.52f, ys[i] + r * 0.95f), 180f, 180f, true, paint);
        }
        if (!compact) {
            paint.setColor(sub);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setFakeBoldText(true);
            paint.setTextSize(11f * density);
            canvas.drawText("成员", x, y + r * 2.15f, paint);
        }
    }

    private void drawLatencyWave(Canvas canvas, float w, float h, float density,
                                 int teal, int violet, int track, int sub) {
        float left = w * 0.18f;
        float right = w * 0.82f;
        float base = h - density * 34f;
        float maxH = density * 34f;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1.2f, density * 1.3f));
        paint.setColor(withAlpha(track, 180));
        canvas.drawLine(left, base, right, base, paint);
        if (latencyHistory.isEmpty()) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(sub);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setFakeBoldText(false);
            paint.setTextSize(11f * density);
            canvas.drawText("延迟波形等待真实检测", w / 2f, base - density * 8f, paint);
            return;
        }
        float max = 300f;
        for (Float v : latencyHistory) max = Math.max(max, v);
        int n = latencyHistory.size();
        float step = (right - left) / Math.max(1, n - 1);
        path.reset();
        for (int i = 0; i < n; i++) {
            float x = n == 1 ? w / 2f : left + step * i;
            float y = base - Math.min(1f, latencyHistory.get(i) / max) * maxH;
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(2f, density * 2.4f));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setColor(teal);
        canvas.drawPath(path, paint);
        for (int i = 0; i < n; i++) {
            float x = n == 1 ? w / 2f : left + step * i;
            float y = base - Math.min(1f, latencyHistory.get(i) / max) * maxH;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(i == n - 1 ? violet : teal);
            canvas.drawCircle(x, y, density * (i == n - 1 ? 4f : 2.6f), paint);
        }
    }
}
