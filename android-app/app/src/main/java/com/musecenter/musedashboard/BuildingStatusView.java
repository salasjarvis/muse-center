package com.musecenter.musedashboard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Muse 大厦动态状态图 v3：伪 3D 剖面大楼（侧立面/屋顶面/楼板厚度/
 * 室内地面透视/3D 办公桌/玻璃反光），成员真实状态联动灯光/人物/名牌。
 * 名牌最后统一绘制、宽度按工位间距封顶、字号自适应，名字永不遮挡；
 * 楼层名写在楼板正面横带上，不与工位重叠。
 * 只在中心页可见时动画（Activity setActive 控制），离页/后台停帧省电。
 */
public class BuildingStatusView extends View {
    public interface OnSeatClick { void onSeat(String seatKey); }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private final List<BuildingStatus.Seat> seats = BuildingStatus.seats();
    private final int[] statuses = new int[seats.size()];
    private final String[] names = new String[seats.size()];
    private final List<RectF> hitRects = new ArrayList<>();
    private final List<String> hitKeys = new ArrayList<>();
    private String summary = "等待成员状态…";
    private OnSeatClick listener;
    private boolean active = true;
    private boolean running = false;
    private final long startedAt = System.currentTimeMillis();
    private LinearGradient skyGrad;
    private float gradW = -1f, gradH = -1f;

    private static final int[] SKIN = {0xFFFFD9B3, 0xFFF2C49B, 0xFFFFE0C2, 0xFFF7CFA5,
            0xFFFFD9B3, 0xFFE8B88A, 0xFFFFE0C2, 0xFFF2C49B, 0xFFFFD9B3};
    private static final int[] HAIR = {0xFF2B2118, 0xFF1F2430, 0xFF4A2C1A, 0xFF14181F,
            0xFF3A2A1E, 0xFF20242E, 0xFF2E1F14, 0xFF171B24, 0xFF33241A};

    private final Runnable frame = new Runnable() {
        @Override public void run() {
            if (!running) return;
            invalidate();
            postDelayed(this, 33L);
        }
    };

    public BuildingStatusView(Context context) {
        super(context);
        setLayerType(LAYER_TYPE_HARDWARE, null);
        setContentDescription("Muse大厦成员状态图");
        for (int i = 0; i < seats.size(); i++) {
            statuses[i] = BuildingStatus.UNKNOWN;
            names[i] = seats.get(i).name;
        }
    }

    public void setOnSeatClick(OnSeatClick l) { listener = l; }

    public void setData(int[] newStatuses, String[] newNames, String newSummary) {
        boolean changed = false;
        if (newStatuses != null) {
            for (int i = 0; i < seats.size() && i < newStatuses.length; i++) {
                if (statuses[i] != newStatuses[i]) { statuses[i] = newStatuses[i]; changed = true; }
            }
        }
        if (newNames != null) {
            for (int i = 0; i < seats.size() && i < newNames.length; i++) {
                String n = newNames[i] == null || newNames[i].isEmpty() ? seats.get(i).name : newNames[i];
                if (!n.equals(names[i])) { names[i] = n; changed = true; }
            }
        }
        if (newSummary != null && !newSummary.equals(summary)) { summary = newSummary; changed = true; }
        setContentDescription("Muse大厦成员状态图，" + summary);
        if (changed) invalidate();
    }

    public void setActive(boolean a) {
        active = a;
        if (a && isAttachedToWindow() && getVisibility() == VISIBLE) startAnim();
        else stopAnim();
    }

    private void startAnim() {
        if (running || !active) return;
        running = true;
        removeCallbacks(frame);
        post(frame);
    }

    private void stopAnim() {
        running = false;
        removeCallbacks(frame);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (active && getVisibility() == VISIBLE) startAnim();
    }

    @Override protected void onDetachedFromWindow() {
        stopAnim();
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE && active && isShown()) startAnim();
        else stopAnim();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        if (w <= 0) w = (int) (360 * getResources().getDisplayMetrics().density);
        int h = Math.round(w * 1.70f);
        setMeasuredDimension(w, h);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP && listener != null) {
            for (int i = 0; i < hitRects.size(); i++) {
                if (hitRects.get(i).contains(e.getX(), e.getY())) {
                    performClick();
                    listener.onSeat(hitKeys.get(i));
                    return true;
                }
            }
        }
        return super.onTouchEvent(e);
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    private static int alpha(int color, int a) {
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }

    private static int mix(int c1, int c2, float f) {
        f = Math.max(0f, Math.min(1f, f));
        return Color.rgb(
                Math.round(Color.red(c1) + (Color.red(c2) - Color.red(c1)) * f),
                Math.round(Color.green(c1) + (Color.green(c2) - Color.green(c1)) * f),
                Math.round(Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * f));
    }

    private void fill(int color) { p.setStyle(Paint.Style.FILL); p.setColor(color); p.setShader(null); }
    private void stroke(int color, float width) {
        p.setStyle(Paint.Style.STROKE); p.setColor(color); p.setStrokeWidth(width);
        p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); p.setShader(null);
    }
    private void roundRect(Canvas c, float l, float t, float r, float b, float rad, int color) {
        fill(color); rect.set(l, t, r, b); c.drawRoundRect(rect, rad, rad, p);
    }
    /** 四边形（3D 面）：点序左下、右下、右上、左上。 */
    private void quad(Canvas c, float x1, float y1, float x2, float y2,
                      float x3, float y3, float x4, float y4, int color) {
        fill(color);
        path.reset();
        path.moveTo(x1, y1); path.lineTo(x2, y2); path.lineTo(x3, y3); path.lineTo(x4, y4);
        path.close();
        c.drawPath(path, p);
    }
    private void text(Canvas c, String s, float x, float y, float size, int color,
                      boolean bold, Paint.Align align) {
        p.setStyle(Paint.Style.FILL); p.setShader(null); p.setColor(color);
        p.setTextSize(size); p.setFakeBoldText(bold); p.setTextAlign(align);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(s, x, y - (fm.ascent + fm.descent) / 2f, p);
    }
    private float textW(String s, float size, boolean bold) {
        p.setTextSize(size); p.setFakeBoldText(bold);
        return p.measureText(s);
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float t = (System.currentTimeMillis() - startedAt) / 1000f;
        float u = w / 100f;
        hitRects.clear(); hitKeys.clear();

        path.reset();
        rect.set(0, 0, w, h);
        path.addRoundRect(rect, u * 5.5f, u * 5.5f, Path.Direction.CW);
        c.save();
        c.clipPath(path);

        drawSky(c, w, h, u, t);
        drawHeader(c, w, u, t);

        // 3D 几何：正面 bx..bx+bw，侧面深度向右上偏移 (dx,dy)
        float bx = w * 0.035f, bw = w * 0.845f;
        float dx = w * 0.085f, dy = -u * 4.6f;
        float roofY = h * 0.175f, baseY = h * 0.905f;
        float floorH = (baseY - roofY) / 5f;

        drawSideCity(c, w, h, u, t, baseY);
        drawGround(c, w, h, u, t, bx, bw, dx, baseY);
        drawSideFacade(c, bx, bw, dx, dy, roofY, baseY, floorH, u, t);
        drawFrontShell(c, bx, bw, roofY, baseY, floorH, u, t);
        for (int f = 0; f < 5; f++) {
            drawFloor(c, f, bx, roofY + f * floorH, bw, floorH, u, t);
        }
        // 工位（人物/桌椅）在楼层背景之上
        for (int i = 0; i < seats.size(); i++) {
            BuildingStatus.Seat s = seats.get(i);
            drawSeat(c, i, s, bx + bw * BuildingStatus.centerFrac(s),
                    roofY + s.floor * floorH, floorH, bw, u, t);
        }
        drawGlass(c, bx, bw, roofY, baseY, floorH, u, t);
        drawRoof(c, bx, bw, dx, dy, roofY, u, t);
        drawStreetCars(c, w, h, u, t, baseY);
        // 名牌 + 楼层名最后统一画，永不被人物/显示器/玻璃遮挡
        for (int f = 0; f < 5; f++) {
            drawSlabLabel(c, f, bx, roofY + f * floorH, bw, floorH, u);
        }
        for (int i = 0; i < seats.size(); i++) {
            BuildingStatus.Seat s = seats.get(i);
            drawNamePill(c, i, s, bx + bw * BuildingStatus.centerFrac(s),
                    roofY + s.floor * floorH + floorH * 0.145f, bx, bw, u, t);
        }
        c.restore();

        stroke(alpha(0xFF7DD3FC, 90), Math.max(1f, u * 0.28f));
        rect.set(u * 0.14f, u * 0.14f, w - u * 0.14f, h - u * 0.14f);
        c.drawRoundRect(rect, u * 5.5f, u * 5.5f, p);
    }

    private void drawSky(Canvas c, float w, float h, float u, float t) {
        if (skyGrad == null || gradW != w || gradH != h) {
            skyGrad = new LinearGradient(0, 0, w * 0.35f, h,
                    new int[]{0xFF060D24, 0xFF0B1B42, 0xFF1B1150, 0xFF0A1230},
                    new float[]{0f, 0.45f, 0.78f, 1f}, Shader.TileMode.CLAMP);
            gradW = w; gradH = h;
        }
        p.setStyle(Paint.Style.FILL); p.setShader(skyGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        for (int i = 0; i < 70; i++) {
            float x = ((i * 37.7f) % 100f) / 100f * w;
            float y = ((i * 23.3f) % 42f) / 100f * h;
            float tw = 0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(t * (1.2f + (i % 5) * 0.35f) + i * 1.7f));
            fill(alpha(0xFFFFFFFF, Math.round(70 + 150 * tw)));
            c.drawCircle(x, y, u * (i % 7 == 0 ? 0.42f : 0.24f), p);
        }
        float mx = w * 0.92f, my = h * 0.045f, mr = u * 3.1f;
        fill(alpha(0xFFFFE9A8, 36)); c.drawCircle(mx, my, mr * 2.1f, p);
        fill(0xFFFFF3C4); c.drawCircle(mx, my, mr, p);
        fill(0xFF0B1B42); c.drawCircle(mx + mr * 0.42f, my - mr * 0.25f, mr * 0.82f, p);
    }

    private void drawHeader(Canvas c, float w, float u, float t) {
        text(c, "团队状态", u * 5f, u * 5.6f, u * 5.4f, 0xFFFFFFFF, true, Paint.Align.LEFT);
        text(c, "Muse大厦 · 实时联动", u * 5f, u * 10.6f, u * 3.0f, alpha(0xFFBFE3FF, 220), false, Paint.Align.LEFT);
        float fs = u * 3.05f;
        float tw = textW(summary, fs, true);
        float pw = tw + u * 9f, ph = u * 7f;
        float px = w - u * 4f - pw, py = u * 2.8f;
        roundRect(c, px, py, px + pw, py + ph, ph / 2f, alpha(0xFF06281E, 215));
        stroke(alpha(0xFF34D399, 170), Math.max(1f, u * 0.3f));
        rect.set(px, py, px + pw, py + ph);
        c.drawRoundRect(rect, ph / 2f, ph / 2f, p);
        float pulse = 0.6f + 0.4f * (float) Math.sin(t * 3f);
        fill(alpha(0xFF34D399, Math.round(90 + 90 * pulse)));
        c.drawCircle(px + u * 4.2f, py + ph / 2f, u * 1.9f, p);
        fill(0xFF34D399);
        c.drawCircle(px + u * 4.2f, py + ph / 2f, u * 1.05f, p);
        text(c, summary, px + u * 7.2f, py + ph / 2f, fs, 0xFFD1FAE5, true, Paint.Align.LEFT);
    }

    private void drawSideCity(Canvas c, float w, float h, float u, float t, float baseY) {
        // 远景楼群：正面 + 侧面，带窗灯
        float[][] blocks = {{0f, 0.05f, 0.30f}, {0.955f, 0.045f, 0.38f}};
        for (int b = 0; b < blocks.length; b++) {
            float x = w * blocks[b][0], bw2 = w * blocks[b][1];
            float top = baseY - h * blocks[b][2];
            quad(c, x + bw2, baseY, x + bw2 + u * 1.6f, baseY - u * 1f,
                    x + bw2 + u * 1.6f, top - u * 1f, x + bw2, top, 0xFF08122E);
            fill(alpha(0xFF0D1D42, 240));
            c.drawRect(x, top, x + bw2, baseY, p);
            for (int r = 0; r < 11; r++) {
                int seed = b * 31 + r * 7;
                if (seed % 3 == 0) continue;
                float flick = 0.55f + 0.45f * (float) Math.sin(t * 0.7f + seed);
                fill(alpha(seed % 4 == 0 ? 0xFF7DD3FC : 0xFFFFD27D, Math.round(90 + 110 * flick)));
                float wy = top + (baseY - top) * (0.07f + r * 0.082f);
                c.drawRect(x + bw2 * 0.30f, wy, x + bw2 * 0.30f + u * 1.1f, wy + u * 1.4f, p);
            }
        }
    }

    private void drawGround(Canvas c, float w, float h, float u, float t,
                            float bx, float bw, float dx, float baseY) {
        // 地面透视面 + 楼体落影
        quad(c, 0, h, w, h, w * 0.94f, baseY, w * 0.06f, baseY, 0xFF0A142E);
        fill(alpha(0xFF000000, 120));
        rect.set(bx - u * 1f, baseY - u * 0.6f, bx + bw + dx + u * 2.5f, baseY + u * 2.6f);
        c.drawOval(rect, p);
        // 人行道
        quad(c, w * 0.02f, baseY + u * 3.2f, w * 0.98f, baseY + u * 3.2f,
                w * 0.94f, baseY, w * 0.06f, baseY, 0xFF1B2B52);
        // 停车位透视线
        stroke(alpha(0xFF7DD3FC, 70), u * 0.32f);
        for (int i = 0; i <= 6; i++) {
            float fx = w * (0.10f + i * 0.135f);
            c.drawLine(fx, baseY + u * 3.4f, fx + (fx - w / 2f) * 0.22f, h - u * 1f, p);
        }
    }

    private void drawSideFacade(Canvas c, float bx, float bw, float dx, float dy,
                                float roofY, float baseY, float floorH, float u, float t) {
        float rx = bx + bw;
        // 右侧立面（深色玻璃 + 窗格透视）
        LinearGradient side = new LinearGradient(rx, roofY, rx + dx, baseY,
                new int[]{0xFF13294F, 0xFF0C1B38}, null, Shader.TileMode.CLAMP);
        p.setStyle(Paint.Style.FILL); p.setShader(side);
        path.reset();
        path.moveTo(rx, baseY); path.lineTo(rx + dx, baseY + dy);
        path.lineTo(rx + dx, roofY + dy); path.lineTo(rx, roofY);
        path.close(); c.drawPath(path, p);
        p.setShader(null);
        for (int f = 0; f < 5; f++) {
            float ft = roofY + f * floorH;
            // 侧面楼板线
            stroke(alpha(0xFF7DD3FC, 90), u * 0.4f);
            c.drawLine(rx, ft + floorH, rx + dx, ft + floorH + dy, p);
            // 侧面窗（平行四边形，随层灯光亮灭）
            int glow = f < 4 ? BuildingStatus.floorGlow(f, statuses, seats) : 1;
            for (int r = 0; r < 2; r++) {
                float wy = ft + floorH * (0.24f + r * 0.36f);
                boolean lit = glow > 0 && ((f * 2 + r) % 3 != 2);
                int wc = lit ? (glow == 2 ? alpha(0xFFFFC24B, 200) : alpha(0xFF7DD3FC, 170))
                        : alpha(0xFF1E3A5F, 200);
                quad(c, rx + dx * 0.18f, wy + floorH * 0.24f + dy * 0.18f,
                        rx + dx * 0.82f, wy + floorH * 0.24f + dy * 0.82f,
                        rx + dx * 0.82f, wy + dy * 0.82f,
                        rx + dx * 0.18f, wy + dy * 0.18f, wc);
            }
        }
        // 侧面霓虹竖边
        float glowA = 0.65f + 0.35f * (float) Math.sin(t * 1.6f);
        stroke(alpha(0xFFA78BFA, Math.round(170 * glowA)), u * 0.55f);
        c.drawLine(rx + dx, roofY + dy, rx + dx, baseY + dy, p);
    }

    private void drawFrontShell(Canvas c, float bx, float bw, float roofY, float baseY,
                                float floorH, float u, float t) {
        LinearGradient facade = new LinearGradient(bx, roofY, bx + bw, baseY,
                new int[]{0xFF182C56, 0xFF111F44, 0xFF1C1644},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        p.setStyle(Paint.Style.FILL); p.setShader(facade);
        rect.set(bx, roofY, bx + bw, baseY);
        c.drawRoundRect(rect, u * 1.6f, u * 1.6f, p);
        p.setShader(null);
        float glow = 0.65f + 0.35f * (float) Math.sin(t * 1.6f);
        stroke(alpha(0xFF22D3EE, Math.round(170 * glow)), u * 0.6f);
        c.drawLine(bx + u * 0.35f, roofY + u * 1.5f, bx + u * 0.35f, baseY - u * 0.8f, p);
        stroke(alpha(0xFF7DD3FC, Math.round(140 * glow)), u * 0.45f);
        c.drawLine(bx + bw - u * 0.35f, roofY + u * 1.5f, bx + bw - u * 0.35f, baseY - u * 0.8f, p);
    }

    private void drawFloor(Canvas c, int floor, float bx, float ft, float bw,
                           float fh, float u, float t) {
        int glow = floor < 4 ? BuildingStatus.floorGlow(floor, statuses, seats) : 1;
        float slabH = u * 3.1f;                 // 楼板正面横带（写楼层名）
        float roomBot = ft + fh - slabH;
        // 后墙
        int top = glow == 2 ? 0xFF3A2A4A : glow == 1 ? 0xFF1D315E : 0xFF131E3A;
        int bottom = glow == 2 ? 0xFF5A3A34 : glow == 1 ? 0xFF24365F : 0xFF101830;
        LinearGradient room = new LinearGradient(0, ft, 0, roomBot,
                new int[]{top, bottom}, null, Shader.TileMode.CLAMP);
        p.setStyle(Paint.Style.FILL); p.setShader(room);
        c.drawRect(bx + u * 1f, ft + u * 0.7f, bx + bw - u * 1f, roomBot, p);
        p.setShader(null);
        // 后墙夜景窗（远处灯火）
        for (int i = 0; i < 26; i++) {
            int seed = floor * 41 + i * 17;
            float wx = bx + u * 3f + ((seed * 29) % 100) / 100f * (bw - u * 6f);
            float wy = ft + u * 2.5f + ((seed * 13) % 100) / 100f * (fh * 0.42f);
            fill(alpha(seed % 4 == 0 ? 0xFF7DD3FC : 0xFFFFD27D, glow == 0 ? 36 : 84));
            c.drawRect(wx, wy, wx + u * 0.95f, wy + u * 1.3f, p);
        }
        // 天花板面（透视梯形）+ 吊灯
        quad(c, bx + u * 1f, ft + u * 3.4f, bx + bw - u * 1f, ft + u * 3.4f,
                bx + bw - u * 4.5f, ft + u * 0.7f, bx + u * 4.5f, ft + u * 0.7f,
                glow == 0 ? 0xFF16223F : 0xFF2A3F6E);
        if (glow > 0) {
            for (int i = 0; i < 3; i++) {
                float lx = bx + bw * (0.27f + i * 0.23f);
                float ly = ft + fh * 0.115f;
                fill(alpha(glow == 2 ? 0xFFFFC24B : 0xFFFFE3A3, 40));
                c.drawCircle(lx, ly + fh * 0.15f, fh * 0.32f, p);
                stroke(alpha(0xFF0B1736, 200), u * 0.3f);
                c.drawLine(lx, ft + u * 2.6f, lx, ly, p);
                fill(0xFFFFE9A8);
                path.reset();
                path.moveTo(lx - u * 1.9f, ly + u * 1.5f);
                path.lineTo(lx + u * 1.9f, ly + u * 1.5f);
                path.lineTo(lx + u * 1.0f, ly);
                path.lineTo(lx - u * 1.0f, ly);
                path.close(); c.drawPath(path, p);
            }
        }
        // 左右内墙面（深度）
        quad(c, bx + u * 1f, roomBot, bx + u * 4.5f, roomBot - u * 3.6f,
                bx + u * 4.5f, ft + u * 0.7f, bx + u * 1f, ft + u * 3.4f,
                glow == 0 ? 0xFF101B34 : 0xFF1E3260);
        quad(c, bx + bw - u * 4.5f, roomBot - u * 3.6f, bx + bw - u * 1f, roomBot,
                bx + bw - u * 1f, ft + u * 3.4f, bx + bw - u * 4.5f, ft + u * 0.7f,
                glow == 0 ? 0xFF0D1830 : 0xFF1A2C54);
        // 地面透视面（木色/蓝灰，带纵深板线）
        int floorCol = glow == 2 ? 0xFF6B4A34 : glow == 1 ? 0xFF33507E : 0xFF1B2947;
        quad(c, bx + u * 1f, roomBot, bx + bw - u * 1f, roomBot,
                bx + bw - u * 4.5f, roomBot - u * 3.6f, bx + u * 4.5f, roomBot - u * 3.6f, floorCol);
        stroke(alpha(0xFFFFFFFF, glow == 0 ? 14 : 34), u * 0.3f);
        for (int i = 1; i < 6; i++) {
            float fx = bx + bw * i / 6f;
            c.drawLine(fx, roomBot, bx + u * 4.5f + (bw - u * 9f) * i / 6f, roomBot - u * 3.6f, p);
        }
        fill(alpha(0xFFFFFFFF, glow == 0 ? 8 : 22));
        c.drawRect(bx + u * 1f, roomBot - u * 1.1f, bx + bw - u * 1f, roomBot, p);

        if (floor == 0) drawManagementDecor(c, bx, ft, bw, fh, u, t, roomBot);
        else if (floor == 1) drawMeetingRoom(c, bx, ft, bw, fh, u, t, glow, roomBot);
        else if (floor == 3) drawReportBoard(c, bx, ft, bw, fh, u, t, glow);
        else if (floor == 4) drawLobby(c, bx, ft, bw, fh, u, t, roomBot);
        drawPlant(c, bx + u * 3.6f, roomBot - u * 0.4f, u * 0.82f, glow);
        drawPlant(c, bx + bw - u * 3.6f, roomBot - u * 0.4f, u * 0.82f, glow);

        // 楼板 3D 横带：顶面亮线 + 正面渐变 + 底影
        LinearGradient slab = new LinearGradient(0, roomBot, 0, ft + fh,
                new int[]{0xFF2A4474, 0xFF14264A}, null, Shader.TileMode.CLAMP);
        p.setStyle(Paint.Style.FILL); p.setShader(slab);
        c.drawRect(bx, roomBot, bx + bw, ft + fh, p);
        p.setShader(null);
        fill(alpha(0xFF7DD3FC, 150));
        c.drawRect(bx, roomBot, bx + bw, roomBot + u * 0.42f, p);
        fill(alpha(0xFF000000, 90));
        c.drawRect(bx, ft + fh - u * 0.5f, bx + bw, ft + fh, p);
    }

    /** 楼层名写在楼板横带上：左组名 + 右说明，横排不遮工位。 */
    private void drawSlabLabel(Canvas c, int floor, float bx, float ft, float bw, float fh, float u) {
        float cy = ft + fh - u * 1.55f;
        int glow = floor < 4 ? BuildingStatus.floorGlow(floor, statuses, seats) : 1;
        int dot = glow == 2 ? 0xFFFFC24B : glow == 1 ? 0xFF34D399 : 0xFF64748B;
        fill(dot);
        c.drawCircle(bx + u * 3.4f, cy, u * 0.85f, p);
        text(c, BuildingStatus.FLOOR_TITLES[floor], bx + u * 5.6f, cy, u * 2.75f,
                0xFFE8F4FF, true, Paint.Align.LEFT);
        text(c, BuildingStatus.FLOOR_SUBS[floor], bx + bw - u * 3f, cy, u * 2.35f,
                alpha(0xFFBFE3FF, 205), false, Paint.Align.RIGHT);
    }

    private void drawPlant(Canvas c, float x, float baseY, float u, int glow) {
        // 3D 花盆：正面 + 侧面
        quad(c, x - u * 1.7f, baseY, x + u * 0.7f, baseY,
                x + u * 0.4f, baseY - u * 2.6f, x - u * 1.3f, baseY - u * 2.6f, 0xFF8A5A3B);
        quad(c, x + u * 0.7f, baseY, x + u * 1.9f, baseY - u * 0.7f,
                x + u * 1.5f, baseY - u * 3.1f, x + u * 0.4f, baseY - u * 2.6f, 0xFF6B4226);
        int leaf = glow == 0 ? 0xFF1E4D3A : 0xFF2FA36B;
        fill(leaf);
        c.drawCircle(x, baseY - u * 4.6f, u * 2.5f, p);
        c.drawCircle(x - u * 1.9f, baseY - u * 3.6f, u * 1.8f, p);
        c.drawCircle(x + u * 1.9f, baseY - u * 3.6f, u * 1.8f, p);
        fill(alpha(0xFF7FE7B2, glow == 0 ? 40 : 130));
        c.drawCircle(x - u * 0.8f, baseY - u * 5.4f, u * 0.9f, p);
        fill(alpha(0xFF000000, 60));
        c.drawCircle(x + u * 1.2f, baseY - u * 4.2f, u * 1.1f, p);
    }

    private void drawManagementDecor(Canvas c, float bx, float ft, float bw, float fh,
                                     float u, float t, float roomBot) {
        float cx = bx + bw * 0.5f;
        // 3D 沙发：靠背 + 座面透视 + 扶手
        roundRect(c, cx - u * 6.6f, roomBot - u * 6.4f, cx + u * 6.6f, roomBot - u * 2.6f, u * 1.6f, 0xFF31517E);
        quad(c, cx - u * 6.6f, roomBot - u * 1.2f, cx + u * 6.6f, roomBot - u * 1.2f,
                cx + u * 5.6f, roomBot - u * 3.2f, cx - u * 5.6f, roomBot - u * 3.2f, 0xFF3D6496);
        roundRect(c, cx - u * 7.6f, roomBot - u * 4.6f, cx - u * 5.4f, roomBot - u * 0.8f, u * 1.2f, 0xFF2A4474);
        roundRect(c, cx + u * 5.4f, roomBot - u * 4.6f, cx + u * 7.6f, roomBot - u * 0.8f, u * 1.2f, 0xFF2A4474);
        // 挂钟
        float clockY = ft + fh * 0.36f;
        fill(alpha(0xFF000000, 70)); c.drawCircle(cx + u * 0.5f, clockY + u * 0.5f, u * 2.7f, p);
        fill(0xFFF8FAFC); c.drawCircle(cx, clockY, u * 2.7f, p);
        stroke(0xFF334155, u * 0.35f); c.drawCircle(cx, clockY, u * 2.7f, p);
        stroke(0xFF334155, u * 0.4f);
        c.drawLine(cx, clockY, cx + (float) Math.sin(t * 0.5) * u * 1.7f,
                clockY - (float) Math.cos(t * 0.5) * u * 1.7f, p);
        stroke(0xFFF59E0B, u * 0.32f);
        c.drawLine(cx, clockY, cx + (float) Math.sin(t * 2.2) * u * 2.2f,
                clockY - (float) Math.cos(t * 2.2) * u * 2.2f, p);
    }

    private void drawMeetingRoom(Canvas c, float bx, float ft, float bw, float fh,
                                 float u, float t, int glow, float roomBot) {
        float x0 = bx + bw * 0.50f, x1 = bx + bw * 0.93f;
        // 白板（带边框厚度，不压凤雏名牌）
        float boardY = ft + fh * 0.26f;
        roundRect(c, x0 + u * 3.6f, boardY + u * 0.6f, x1 - u * 2.4f, boardY + fh * 0.28f + u * 0.6f,
                u * 1.1f, alpha(0xFF000000, 80));
        roundRect(c, x0 + u * 3f, boardY, x1 - u * 3f, boardY + fh * 0.28f, u * 1.1f,
                glow == 0 ? 0xFF334155 : 0xFFF1F5F9);
        stroke(0xFF0EA5E9, u * 0.55f);
        path.reset();
        int pts = 6;
        for (int i = 0; i < pts; i++) {
            float px = x0 + u * 6f + (x1 - x0 - u * 12f) * i / (pts - 1f);
            float py = boardY + fh * 0.22f - fh * 0.15f * (i / (pts - 1f))
                    - (float) Math.sin(t * 1.4f + i) * u * 0.3f;
            if (i == 0) path.moveTo(px, py); else path.lineTo(px, py);
        }
        c.drawPath(path, p);
        fill(0xFFFF7BAC);
        c.drawCircle(x1 - u * 6f, boardY + fh * 0.07f, u * 0.95f, p);
        // 3D 会议桌：桌面透视 + 桌身 + 椅子
        float tableY = roomBot - u * 3.4f;
        quad(c, x0 + u * 2f, tableY, x1 - u * 2f, tableY,
                x1 - u * 4.5f, tableY - u * 2.6f, x0 + u * 4.5f, tableY - u * 2.6f, 0xFF8A5A3B);
        fill(0xFF6B4226);
        c.drawRect(x0 + u * 2f, tableY, x1 - u * 2f, tableY + u * 1.5f, p);
        fill(0xFF54381F);
        c.drawRect(x0 + u * 5f, tableY + u * 1.5f, x0 + u * 6.4f, roomBot - u * 0.4f, p);
        c.drawRect(x1 - u * 6.4f, tableY + u * 1.5f, x1 - u * 5f, roomBot - u * 0.4f, p);
        for (int i = 0; i < 4; i++) {
            float chx = x0 + bw * 0.05f + i * bw * 0.082f;
            roundRect(c, chx, tableY - u * 6.2f, chx + u * 4.2f, tableY - u * 2.9f, u * 1.1f, 0xFF2C4A73);
            fill(alpha(0xFF7DD3FC, 60));
            c.drawRect(chx, tableY - u * 6.2f, chx + u * 1.1f, tableY - u * 2.9f, p);
        }
    }

    private void drawReportBoard(Canvas c, float bx, float ft, float bw, float fh,
                                 float u, float t, int glow) {
        // 中间报告墙：窄版居中，两侧工位名牌不被压
        float cx = bx + bw * 0.5f;
        float bw2 = u * 13.5f, bh = fh * 0.42f;
        float x0 = cx - bw2 / 2f, y0 = ft + fh * 0.34f;
        roundRect(c, x0 + u * 0.6f, y0 + u * 0.6f, x0 + bw2 + u * 0.6f, y0 + bh + u * 0.6f,
                u * 1.3f, alpha(0xFF000000, 80));
        roundRect(c, x0, y0, x0 + bw2, y0 + bh, u * 1.3f, glow == 0 ? 0xFF2A3550 : 0xFFF8FAFC);
        text(c, "测试报告", cx, y0 + u * 3.2f, u * 2.9f, glow == 0 ? 0xFF94A3B8 : 0xFF1E293B,
                true, Paint.Align.CENTER);
        for (int i = 0; i < 3; i++) {
            float ry = y0 + u * 7f + i * u * 3.9f;
            boolean done = glow > 0 && ((int) (t * 0.7f) + i) % 4 != 3;
            stroke(done ? 0xFF16A34A : 0xFF94A3B8, u * 0.55f);
            path.reset();
            path.moveTo(x0 + u * 2f, ry);
            path.lineTo(x0 + u * 3.1f, ry + u * 1.05f);
            path.lineTo(x0 + u * 5f, ry - u * 1.4f);
            c.drawPath(path, p);
            roundRect(c, x0 + u * 6.4f, ry - u * 0.5f, x0 + bw2 - u * 2f, ry + u * 0.5f, u * 0.5f,
                    alpha(0xFF64748B, glow == 0 ? 90 : 170));
        }
    }

    private void drawLobby(Canvas c, float bx, float ft, float bw, float fh,
                           float u, float t, float roomBot) {
        // 服务器机柜 3D 盒（左）
        float rx = bx + bw * 0.065f, ry = ft + fh * 0.30f;
        float rw = u * 10.5f, rBot = roomBot - u * 0.5f;
        quad(c, rx + rw, rBot, rx + rw + u * 2.2f, rBot - u * 1.4f,
                rx + rw + u * 2.2f, ry - u * 1.4f, rx + rw, ry, 0xFF0A1A2E);
        quad(c, rx, ry, rx + rw, ry, rx + rw + u * 2.2f, ry - u * 1.4f, rx + u * 2.2f, ry - u * 1.4f, 0xFF1E3A5F);
        roundRect(c, rx, ry, rx + rw, rBot, u * 1.1f, 0xFF0F2238);
        stroke(alpha(0xFF22D3EE, 120), u * 0.3f);
        rect.set(rx, ry, rx + rw, rBot);
        c.drawRoundRect(rect, u * 1.1f, u * 1.1f, p);
        for (int r = 0; r < 4; r++) {
            float yy = ry + u * 2.4f + r * u * 4.1f;
            if (yy + u * 2.9f > rBot - u * 3.4f) break;
            fill(0xFF1E3A5F);
            c.drawRect(rx + u * 1.1f, yy, rx + rw - u * 1.1f, yy + u * 2.9f, p);
            for (int d = 0; d < 3; d++) {
                boolean on = ((int) (t * 2.2f) + r * 3 + d) % 4 != 0;
                fill(on ? (d == 0 ? 0xFF34D399 : 0xFF22D3EE) : 0xFF1E293B);
                c.drawCircle(rx + u * (2.9f + d * 2.5f), yy + u * 1.45f, u * 0.72f, p);
            }
        }
        text(c, "电脑服务器", rx + rw / 2f, rBot - u * 1.9f, u * 2.4f,
                alpha(0xFFBFE3FF, 215), true, Paint.Align.CENTER);
        // 中央玻璃大门（凹进门框 + 暖光 + 反光）
        float cx = bx + bw * 0.5f;
        float doorW = u * 17.5f, doorTop = ft + fh * 0.30f, doorBot = roomBot - u * 0.3f;
        roundRect(c, cx - doorW / 2f - u * 1.6f, doorTop - u * 1.6f,
                cx + doorW / 2f + u * 1.6f, doorBot, u * 2f, 0xFF0B1736);
        LinearGradient door = new LinearGradient(0, doorTop, 0, doorBot,
                new int[]{alpha(0xFFFFE3A3, 240), alpha(0xFFFFB75E, 205)}, null, Shader.TileMode.CLAMP);
        p.setStyle(Paint.Style.FILL); p.setShader(door);
        rect.set(cx - doorW / 2f, doorTop, cx + doorW / 2f, doorBot);
        c.drawRoundRect(rect, u * 1.6f, u * 1.6f, p);
        p.setShader(null);
        stroke(alpha(0xFF7C4A12, 170), u * 0.4f);
        c.drawLine(cx, doorTop, cx, doorBot, p);
        c.drawLine(cx - doorW / 2f, doorTop + (doorBot - doorTop) * 0.42f,
                cx + doorW / 2f, doorTop + (doorBot - doorTop) * 0.42f, p);
        fill(alpha(0xFFFFFFFF, 75));
        path.reset();
        path.moveTo(cx - doorW * 0.38f, doorBot);
        path.lineTo(cx - doorW * 0.10f, doorTop);
        path.lineTo(cx + doorW * 0.06f, doorTop);
        path.lineTo(cx - doorW * 0.20f, doorBot);
        path.close(); c.drawPath(path, p);
        // 门前台阶透视
        quad(c, cx - doorW * 0.62f, roomBot + u * 0.2f, cx + doorW * 0.62f, roomBot + u * 0.2f,
                cx + doorW * 0.52f, doorBot, cx - doorW * 0.52f, doorBot, 0xFF2A4474);
        text(c, "总聊天", cx, doorTop - u * 3.4f, u * 3.0f, 0xFFFFE3A3, true, Paint.Align.CENTER);
        // 右侧休息沙发 + 落地灯
        float sx = bx + bw * 0.805f;
        roundRect(c, sx - u * 7.4f, roomBot - u * 6f, sx + u * 7.4f, roomBot - u * 2.4f, u * 1.6f, 0xFF4A3A6B);
        quad(c, sx - u * 7.4f, roomBot - u * 1f, sx + u * 7.4f, roomBot - u * 1f,
                sx + u * 6.4f, roomBot - u * 3f, sx - u * 6.4f, roomBot - u * 3f, 0xFF5B4A82);
        float lampX = bx + bw * 0.935f;
        stroke(0xFF94A3B8, u * 0.45f);
        c.drawLine(lampX, roomBot - u * 0.6f, lampX, ft + fh * 0.44f, p);
        fill(alpha(0xFFFFE3A3, 55));
        c.drawCircle(lampX, ft + fh * 0.42f, u * 4.4f, p);
        fill(0xFFFFE9A8);
        path.reset();
        path.moveTo(lampX - u * 2.5f, ft + fh * 0.48f);
        path.lineTo(lampX + u * 2.5f, ft + fh * 0.48f);
        path.lineTo(lampX + u * 1.4f, ft + fh * 0.36f);
        path.lineTo(lampX - u * 1.4f, ft + fh * 0.36f);
        path.close(); c.drawPath(path, p);
    }

    private void drawSeat(Canvas c, int idx, BuildingStatus.Seat s, float cx,
                          float ft, float fh, float bw, float u, float t) {
        int status = statuses[idx];
        boolean duty = BuildingStatus.onDuty(status);
        boolean busy = status == BuildingStatus.BUSY;
        boolean off = status == BuildingStatus.OFFLINE || status == BuildingStatus.FORCED;
        float slotW = s.slots == 4 ? bw * 0.235f : bw * 0.36f;
        float phase = idx * 1.37f;
        float bob = duty ? (float) Math.sin(t * (busy ? 7f : 2.6f) + phase) * u * (busy ? 0.5f : 0.32f) : 0f;
        float roomBot = ft + fh - u * 3.1f;

        hitRects.add(new RectF(cx - slotW / 2f, ft + fh * 0.05f, cx + slotW / 2f, ft + fh * 0.98f));
        hitKeys.add(s.key);

        // 地面投影 + 地毯光圈（椭圆透视）
        fill(alpha(0xFF000000, 85));
        rect.set(cx - slotW * 0.42f, roomBot - u * 2.2f, cx + slotW * 0.46f, roomBot + u * 0.4f);
        c.drawOval(rect, p);
        fill(alpha(s.color, duty ? (busy ? 66 : 42) : 15));
        rect.set(cx - slotW * 0.44f, roomBot - u * 2.5f, cx + slotW * 0.44f, roomBot - u * 0.1f);
        c.drawOval(rect, p);
        if (busy) {
            float pr = (t * 0.9f + idx * 0.23f) % 1f;
            stroke(alpha(0xFFFFC24B, Math.round((1f - pr) * 170)), u * 0.42f);
            rect.set(cx - slotW * (0.18f + pr * 0.27f), roomBot - u * (1.9f + pr * 0.7f),
                    cx + slotW * (0.18f + pr * 0.27f), roomBot - u * (0.5f - pr * 0.4f));
            c.drawOval(rect, p);
        }

        float deskY = ft + fh * 0.76f;
        float headR = u * 3.35f;
        float headY = ft + fh * 0.475f + bob + (off ? u * 1.0f : 0f);
        float bodyTop = headY + headR * 0.82f;

        // 椅背（带侧面厚度）
        roundRect(c, cx - u * 4.4f, bodyTop - u * 0.6f, cx + u * 5.4f, deskY + u * 2.6f,
                u * 2f, off ? 0xFF1E2942 : mix(0xFF243B5E, s.color, 0.22f));
        roundRect(c, cx - u * 5.3f, bodyTop - u * 1.2f, cx + u * 4.5f, deskY + u * 2f,
                u * 2f, off ? 0xFF26314A : mix(0xFF2C4A73, s.color, 0.25f));
        // 身体（衣服 + 右侧阴影面）
        int shirt = off ? 0xFF475569 : status == BuildingStatus.UNKNOWN ? 0xFF64748B : s.color;
        path.reset();
        path.moveTo(cx - u * 4.4f, deskY + u * 1.4f);
        path.lineTo(cx - u * 3.7f, bodyTop + u * 1.2f);
        path.quadTo(cx, bodyTop - u * 1.4f, cx + u * 3.7f, bodyTop + u * 1.2f);
        path.lineTo(cx + u * 4.4f, deskY + u * 1.4f);
        path.close();
        fill(shirt); c.drawPath(path, p);
        fill(alpha(0xFF000000, 52));
        path.reset();
        path.moveTo(cx + u * 0.6f, bodyTop - u * 0.6f);
        path.quadTo(cx + u * 3.2f, bodyTop, cx + u * 3.7f, bodyTop + u * 1.2f);
        path.lineTo(cx + u * 4.4f, deskY + u * 1.4f);
        path.lineTo(cx + u * 0.6f, deskY + u * 1.4f);
        path.close(); c.drawPath(path, p);
        fill(alpha(0xFFFFFFFF, duty ? 200 : 90));
        path.reset();
        path.moveTo(cx - u * 1.4f, bodyTop + u * 0.4f);
        path.lineTo(cx + u * 1.4f, bodyTop + u * 0.4f);
        path.lineTo(cx, bodyTop + u * 2.2f);
        path.close(); c.drawPath(path, p);

        // 头（球面明暗）+ 头发 + 脸
        int skin = off ? mix(SKIN[idx], 0xFF94A3B8, 0.55f) : SKIN[idx];
        fill(skin); c.drawCircle(cx, headY, headR, p);
        fill(alpha(0xFF000000, 42));
        rect.set(cx - headR, headY - headR, cx + headR, headY + headR);
        c.drawArc(rect, -55f, 110f, true, p);
        fill(alpha(0xFFFFFFFF, duty ? 70 : 26));
        c.drawCircle(cx - headR * 0.42f, headY - headR * 0.38f, headR * 0.34f, p);
        fill(off ? mix(HAIR[idx], 0xFF64748B, 0.5f) : HAIR[idx]);
        rect.set(cx - headR, headY - headR * 1.08f, cx + headR, headY + headR * 0.55f);
        c.drawArc(rect, 180f, 180f, true, p);
        if (idx == 2 || idx == 7) {
            roundRect(c, cx - headR * 1.08f, headY - headR * 0.5f, cx - headR * 0.62f,
                    headY + headR * 1.15f, headR * 0.4f, off ? 0xFF475569 : HAIR[idx]);
            roundRect(c, cx + headR * 0.62f, headY - headR * 0.5f, cx + headR * 1.08f,
                    headY + headR * 1.15f, headR * 0.4f, off ? 0xFF475569 : HAIR[idx]);
        }
        boolean blink = duty && ((t + idx * 0.9f) % 3.4f) < 0.12f;
        float eyeY = headY + headR * 0.12f;
        if (off || blink) {
            stroke(0xFF334155, u * 0.36f);
            c.drawLine(cx - headR * 0.52f, eyeY, cx - headR * 0.20f, eyeY, p);
            c.drawLine(cx + headR * 0.20f, eyeY, cx + headR * 0.52f, eyeY, p);
        } else {
            fill(0xFF1F2937);
            c.drawCircle(cx - headR * 0.36f, eyeY, u * 0.4f, p);
            c.drawCircle(cx + headR * 0.36f, eyeY, u * 0.4f, p);
            fill(0xFFFFFFFF);
            c.drawCircle(cx - headR * 0.36f + u * 0.13f, eyeY - u * 0.13f, u * 0.14f, p);
            c.drawCircle(cx + headR * 0.36f + u * 0.13f, eyeY - u * 0.13f, u * 0.14f, p);
        }
        fill(alpha(0xFFFF9FB2, duty ? 130 : 40));
        c.drawCircle(cx - headR * 0.62f, headY + headR * 0.42f, u * 0.68f, p);
        c.drawCircle(cx + headR * 0.62f, headY + headR * 0.42f, u * 0.68f, p);
        stroke(0xFF9A3412, u * 0.34f);
        if (duty) {
            rect.set(cx - u * 1.05f, headY + headR * 0.24f, cx + u * 1.05f, headY + headR * 0.8f);
            c.drawArc(rect, 20f, 140f, false, p);
        } else {
            c.drawLine(cx - u * 0.75f, headY + headR * 0.52f, cx + u * 0.75f, headY + headR * 0.52f, p);
        }
        if (duty) {
            stroke(alpha(s.color, 230), u * 0.8f);
            rect.set(cx - headR * 1.12f, headY - headR * 1.12f, cx + headR * 1.12f, headY + headR * 0.75f);
            c.drawArc(rect, 185f, 170f, false, p);
            roundRect(c, cx - headR * 1.22f, headY - headR * 0.18f, cx - headR * 0.82f,
                    headY + headR * 0.55f, u * 0.75f, s.color);
            roundRect(c, cx + headR * 0.82f, headY - headR * 0.18f, cx + headR * 1.22f,
                    headY + headR * 0.55f, u * 0.75f, mix(s.color, 0xFF000000, 0.22f));
            stroke(alpha(s.color, 220), u * 0.4f);
            c.drawLine(cx + headR * 1.02f, headY + headR * 0.5f, cx + headR * 0.55f, headY + headR * 0.78f, p);
            fill(0xFFFFC24B);
            c.drawCircle(cx + headR * 0.5f, headY + headR * 0.8f, u * 0.4f, p);
        }

        // 3D 办公桌：桌面透视面 + 正面 + 右侧面
        float deskW = slotW * 0.90f;
        float dl = cx - deskW / 2f, dr = cx + deskW / 2f;
        float depthX = u * 2.0f, depthY = -u * 1.9f;
        quad(c, dr, deskY + u * 1.9f, dr + depthX, deskY + u * 1.9f + depthY,
                dr + depthX, deskY + depthY, dr, deskY, 0xFF5C3A20);
        quad(c, dl, deskY, dr, deskY, dr + depthX, deskY + depthY, dl + depthX, deskY + depthY, 0xFFA06A3E);
        fill(0xFF8A5A3B);
        c.drawRect(dl, deskY, dr, deskY + u * 1.9f, p);
        fill(alpha(0xFFFFFFFF, 36));
        c.drawRect(dl, deskY, dr, deskY + u * 0.5f, p);
        fill(0xFF6B4226);
        c.drawRect(dl + u * 1.1f, deskY + u * 1.9f, dl + u * 2.4f, roomBot - u * 0.5f, p);
        c.drawRect(dr - u * 2.4f, deskY + u * 1.9f, dr - u * 1.1f, roomBot - u * 0.5f, p);

        // 显示器（斜置四边形，左右交替不挡脸）
        float monSide = idx % 2 == 0 ? -1f : 1f;
        float monCx = cx + monSide * slotW * 0.285f;
        float monW = slotW * 0.37f, monH = fh * 0.25f;
        float monY = deskY - monH - u * 0.6f;
        float skew = monSide * u * 0.9f;
        fill(0xFF1F2937);
        c.drawRect(monCx - u * 0.65f, deskY - u * 1.3f, monCx + u * 0.65f, deskY + depthY * 0.4f, p);
        quad(c, monCx - monW / 2f, monY + monH, monCx + monW / 2f, monY + monH,
                monCx + monW / 2f + skew, monY, monCx - monW / 2f + skew, monY, 0xFF111827);
        int screen = busy ? 0xFF2A1E3F : duty ? 0xFF0B2B3A : 0xFF1E293B;
        quad(c, monCx - monW / 2f + u * 0.75f, monY + monH - u * 0.75f,
                monCx + monW / 2f - u * 0.75f, monY + monH - u * 0.75f,
                monCx + monW / 2f - u * 0.75f + skew, monY + u * 0.75f,
                monCx - monW / 2f + u * 0.75f + skew, monY + u * 0.75f, screen);
        if (duty) {
            for (int r = 0; r < 4; r++) {
                float f = r / 4f;
                float ly = monY + u * 2.4f + f * (monH - u * 4.2f);
                float lx = monCx - monW / 2f + u * 1.9f + skew * (1f - f) * 0.85f;
                float frac = 0.45f + 0.4f * (0.5f + 0.5f * (float) Math.sin(t * (busy ? 5f : 2f) + r * 1.9f + idx));
                int lc = r % 3 == 0 ? 0xFF34D399 : r % 3 == 1 ? 0xFF7DD3FC : 0xFFFFC24B;
                roundRect(c, lx, ly, lx + (monW - u * 3.8f) * frac, ly + u * 0.9f,
                        u * 0.42f, alpha(lc, busy ? 240 : 190));
            }
            // 屏幕辉光
            fill(alpha(busy ? 0xFFFFC24B : 0xFF22D3EE, 34));
            c.drawCircle(monCx, monY + monH / 2f, monW * 0.62f, p);
            if (busy) {
                for (int d = 0; d < 3; d++) {
                    float dy2 = (float) Math.abs(Math.sin(t * 6f + d * 0.9f)) * u * 1.05f;
                    fill(0xFFFFC24B);
                    c.drawCircle(monCx - u * 2.5f + d * u * 2.5f, monY - u * 2f - dy2, u * 0.74f, p);
                }
            }
        } else {
            text(c, status == BuildingStatus.UNKNOWN ? "?" : "—", monCx, monY + monH / 2f,
                    u * 3.2f, alpha(0xFF94A3B8, 200), true, Paint.Align.CENTER);
        }

        // 键盘（桌面透视）+ 手臂打字
        quad(c, cx - u * 4.4f, deskY + u * 0.1f, cx + u * 4.4f, deskY + u * 0.1f,
                cx + u * 5.1f, deskY - u * 1.5f, cx - u * 3.7f, deskY - u * 1.5f, 0xFF1F2937);
        float armSpeed = busy ? 11f : duty ? 5f : 0f;
        float armL = duty ? (float) Math.sin(t * armSpeed + phase) * u * 0.8f : 0f;
        float armR = duty ? (float) Math.sin(t * armSpeed + phase + Math.PI) * u * 0.8f : 0f;
        stroke(shirt, u * 1.9f);
        c.drawLine(cx - u * 3.9f, bodyTop + u * 2.6f, cx - u * 2.6f, deskY - u * 0.8f + armL, p);
        c.drawLine(cx + u * 3.9f, bodyTop + u * 2.6f, cx + u * 2.6f, deskY - u * 0.8f + armR, p);
        fill(skin);
        c.drawCircle(cx - u * 2.6f, deskY - u * 0.8f + armL, u * 1.0f, p);
        c.drawCircle(cx + u * 2.6f, deskY - u * 0.8f + armR, u * 1.0f, p);
        // 咖啡杯
        float cupX = cx - monSide * slotW * 0.33f;
        roundRect(c, cupX - u * 1.4f, deskY - u * 2.6f, cupX + u * 1.4f, deskY - u * 0.4f, u * 0.55f,
                duty ? 0xFFF8FAFC : 0xFF94A3B8);
        fill(s.color);
        c.drawRect(cupX - u * 1.4f, deskY - u * 1.8f, cupX + u * 1.4f, deskY - u * 1.15f, p);
        if (busy) {
            stroke(alpha(0xFFFFFFFF, 170), u * 0.4f);
            for (int sIdx = 0; sIdx < 2; sIdx++) {
                float sx2 = cupX - u * 0.65f + sIdx * u * 1.3f;
                path.reset();
                path.moveTo(sx2, deskY - u * 3.1f);
                path.quadTo(sx2 + (float) Math.sin(t * 4f + sIdx) * u * 0.75f, deskY - u * 4.6f,
                        sx2, deskY - u * 5.9f);
                c.drawPath(path, p);
            }
        }
        if (off) {
            for (int z = 0; z < 3; z++) {
                float zp = (t * 0.45f + z / 3f + idx * 0.11f) % 1f;
                float zx = cx + headR * 0.9f + zp * u * 4.2f;
                float zy = headY - headR * 0.7f - zp * u * 6f;
                text(c, "z", zx, zy, u * (2.3f + zp * 2.1f),
                        alpha(0xFFBFE3FF, Math.round((1f - zp) * 230)), true, Paint.Align.CENTER);
            }
        }
        if (status == BuildingStatus.OFFICIAL) {
            stroke(alpha(0xFF22D3EE, 200), u * 0.48f);
            rect.set(cx - u * 6.2f, ft + fh * 0.22f, cx + u * 6.2f, ft + fh * 0.44f);
            float dash = (t * 40f) % 18f;
            p.setPathEffect(new android.graphics.DashPathEffect(new float[]{u * 1.5f, u * 1.1f}, dash));
            c.drawArc(rect, 200f, 140f, false, p);
            p.setPathEffect(null);
            fill(0xFF22D3EE);
            c.drawCircle(cx - u * 5.8f, ft + fh * 0.30f, u * 0.85f, p);
            c.drawCircle(cx + u * 5.8f, ft + fh * 0.30f, u * 0.85f, p);
        }
    }

    /** 名牌：最后画、宽度封顶、字号自适应、x 钳制在楼内，名字完整不遮挡。 */
    private void drawNamePill(Canvas c, int idx, BuildingStatus.Seat s, float cx,
                              float cy, float bx, float bw, float u, float t) {
        int status = statuses[idx];
        String label = names[idx];
        String st = BuildingStatus.statusShort(status);
        float maxW = bw * BuildingStatus.pillMaxFrac(s);
        float nameFs = u * 3.15f, stFs = u * 2.3f;
        float pw;
        while (true) {
            pw = textW(label, nameFs, true) + textW(st, stFs, true) + u * 8.2f;
            if (pw <= maxW || nameFs <= u * 2.1f) break;
            nameFs -= u * 0.18f;
            stFs -= u * 0.14f;
        }
        pw = Math.min(pw, maxW);
        float ph = u * 5.7f;
        float px = Math.max(bx + u * 1.2f, Math.min(cx - pw / 2f, bx + bw - u * 1.2f - pw));
        float py = cy - ph / 2f;
        int dot = status == BuildingStatus.BUSY ? 0xFFFFC24B
                : status == BuildingStatus.ONLINE ? 0xFF34D399
                : status == BuildingStatus.OFFICIAL ? 0xFF22D3EE
                : status == BuildingStatus.FORCED ? 0xFFF87171
                : status == BuildingStatus.OFFLINE ? 0xFF94A3B8 : 0xFF64748B;
        int bg = status == BuildingStatus.BUSY ? 0xFFFFC24B
                : BuildingStatus.onDuty(status) ? 0xFF0B2E2A : 0xFF1E293B;
        if (status == BuildingStatus.OFFICIAL) bg = 0xFF083344;
        roundRect(c, px, py + u * 0.5f, px + pw, py + ph + u * 0.5f, ph / 2f, alpha(0xFF000000, 110));
        roundRect(c, px, py, px + pw, py + ph, ph / 2f, bg);
        stroke(alpha(status == BuildingStatus.BUSY ? 0xFFFFE3A3 : dot, 210), u * 0.34f);
        rect.set(px, py, px + pw, py + ph);
        c.drawRoundRect(rect, ph / 2f, ph / 2f, p);
        float pulse = BuildingStatus.onDuty(status)
                ? 0.75f + 0.25f * (float) Math.sin(t * (status == BuildingStatus.BUSY ? 6f : 3f) + idx) : 1f;
        fill(alpha(dot, 90));
        c.drawCircle(px + u * 3f, cy, u * 1.7f * pulse, p);
        fill(dot);
        c.drawCircle(px + u * 3f, cy, u * 1.0f, p);
        int nameColor = status == BuildingStatus.BUSY ? 0xFF3A2A00 : 0xFFFFFFFF;
        int stColor = status == BuildingStatus.BUSY ? 0xFF7C4A12
                : BuildingStatus.onDuty(status) ? 0xFFA7F3D0 : 0xFF94A3B8;
        float nw = textW(label, nameFs, true);
        float tx = px + u * 5.2f;
        text(c, label, tx, cy, nameFs, nameColor, true, Paint.Align.LEFT);
        text(c, st, tx + nw + u * 1.2f, cy + u * 0.12f, stFs, stColor, true, Paint.Align.LEFT);
    }

    private void drawGlass(Canvas c, float bx, float bw, float roofY, float baseY,
                           float floorH, float u, float t) {
        // 玻璃幕墙：竖框 + 对角反光带（低透明，不压名牌——名牌在其后画）
        for (int i = 1; i < 6; i++) {
            float x = bx + bw * i / 6f;
            stroke(alpha(0xFF7DD3FC, 34), u * 0.3f);
            c.drawLine(x, roofY + u * 1f, x, baseY - u * 1f, p);
        }
        float shift = (float) Math.sin(t * 0.35f) * u * 2.5f;
        fill(alpha(0xFFBFE3FF, 20));
        path.reset();
        path.moveTo(bx + bw * 0.16f + shift, baseY);
        path.lineTo(bx + bw * 0.42f + shift, roofY);
        path.lineTo(bx + bw * 0.58f + shift, roofY);
        path.lineTo(bx + bw * 0.32f + shift, baseY);
        path.close(); c.drawPath(path, p);
        fill(alpha(0xFFBFE3FF, 13));
        path.reset();
        path.moveTo(bx + bw * 0.66f + shift, baseY);
        path.lineTo(bx + bw * 0.84f + shift, roofY);
        path.lineTo(bx + bw * 0.92f + shift, roofY);
        path.lineTo(bx + bw * 0.74f + shift, baseY);
        path.close(); c.drawPath(path, p);
    }

    private void drawRoof(Canvas c, float bx, float bw, float dx, float dy, float roofY, float u, float t) {
        // 屋顶面（平行四边形）+ 正面檐口
        quad(c, bx - u * 1f, roofY, bx + bw + u * 1f, roofY,
                bx + bw + dx + u * 1f, roofY + dy, bx + dx - u * 1f, roofY + dy, 0xFF22386A);
        fill(alpha(0xFF7DD3FC, 60));
        quad(c, bx - u * 1f, roofY, bx + bw + u * 1f, roofY,
                bx + bw + dx + u * 1f, roofY + dy, bx + dx - u * 1f, roofY + dy, alpha(0xFF7DD3FC, 26));
        roundRect(c, bx - u * 1.2f, roofY - u * 1.1f, bx + bw + u * 1.2f, roofY + u * 1.1f,
                u * 1.1f, 0xFF1B2B52);
        stroke(alpha(0xFF7DD3FC, 150), u * 0.4f);
        c.drawLine(bx - u * 1.2f, roofY - u * 1.1f, bx + bw + u * 1.2f, roofY - u * 1.1f, p);
        // 栏杆 + 串灯（沿正面檐口）
        stroke(alpha(0xFF7DD3FC, 120), u * 0.32f);
        c.drawLine(bx + u * 1f, roofY - u * 4.2f, bx + bw - u * 1f, roofY - u * 4.2f, p);
        for (int i = 0; i <= 14; i++) {
            float x = bx + u * 1f + (bw - u * 2f) * i / 14f;
            c.drawLine(x, roofY - u * 4.2f, x, roofY - u * 1.1f, p);
        }
        for (int i = 0; i <= 16; i++) {
            float f = i / 16f;
            float x = bx + u * 2f + (bw - u * 4f) * f;
            float sag = (float) Math.sin(f * Math.PI) * u * 1.6f;
            float y = roofY - u * 4.2f + sag;
            int[] bulb = {0xFFFFC24B, 0xFF7DD3FC, 0xFFFF7BAC, 0xFF34D399};
            float tw = 0.6f + 0.4f * (float) Math.sin(t * 3f + i * 1.3f);
            fill(alpha(bulb[i % 4], Math.round(120 + 120 * tw)));
            c.drawCircle(x, y + u * 0.75f, u * 0.68f, p);
        }
        drawTree(c, bx + bw * 0.09f, roofY - u * 1.1f, u);
        drawTree(c, bx + bw * 0.91f, roofY - u * 1.1f, u);
        drawTree(c, bx + bw * 0.23f, roofY - u * 1.1f, u * 0.76f);
        drawTree(c, bx + bw * 0.77f, roofY - u * 1.1f, u * 0.76f);
        // 霓虹招牌（带厚度侧面）
        float cx = bx + bw / 2f;
        String sign = "Muse 大厦";
        float fs = u * 4.9f;
        float sw = textW(sign, fs, true) + u * 9f;
        float sh = u * 8.4f;
        float sx = cx - sw / 2f, sy = roofY - u * 13.6f;
        float flicker = (Math.sin(t * 17f) > 0.985f) ? 0.55f : 1f;
        stroke(0xFF334155, u * 0.7f);
        c.drawLine(cx - sw * 0.28f, sy + sh, cx - sw * 0.28f, roofY - u * 1.1f, p);
        c.drawLine(cx + sw * 0.28f, sy + sh, cx + sw * 0.28f, roofY - u * 1.1f, p);
        fill(alpha(0xFFFF4D8D, Math.round(52 * flicker)));
        rect.set(sx - u * 2.2f, sy - u * 2.2f, sx + sw + u * 2.2f, sy + sh + u * 2.2f);
        c.drawRoundRect(rect, sh / 2f, sh / 2f, p);
        roundRect(c, sx + u * 0.9f, sy + u * 0.9f, sx + sw + u * 0.9f, sy + sh + u * 0.9f,
                sh / 2f, 0xFF120A2A);
        roundRect(c, sx, sy, sx + sw, sy + sh, sh / 2f, alpha(0xFF1B0F38, 240));
        stroke(alpha(0xFFFF4D8D, Math.round(230 * flicker)), u * 0.55f);
        rect.set(sx, sy, sx + sw, sy + sh);
        c.drawRoundRect(rect, sh / 2f, sh / 2f, p);
        text(c, sign, cx, sy + sh / 2f, fs, alpha(0xFFFFD6E8, Math.round(255 * flicker)),
                true, Paint.Align.CENTER);
        // 天线信标（侧面后角）
        float ax = bx + bw + dx * 0.85f;
        stroke(0xFF64748B, u * 0.5f);
        c.drawLine(ax, roofY + dy * 0.85f, ax, roofY + dy * 0.85f - u * 10f, p);
        float beacon = 0.5f + 0.5f * (float) Math.sin(t * 4f);
        fill(alpha(0xFFF87171, Math.round(70 + 120 * beacon)));
        c.drawCircle(ax, roofY + dy * 0.85f - u * 10.6f, u * 2.1f, p);
        fill(0xFFF87171);
        c.drawCircle(ax, roofY + dy * 0.85f - u * 10.6f, u * 0.95f, p);
    }

    private void drawTree(Canvas c, float x, float baseY, float u) {
        fill(0xFF6B4226);
        c.drawRect(x - u * 0.55f, baseY - u * 3.2f, x + u * 0.55f, baseY, p);
        fill(0xFF1F7A4D);
        c.drawCircle(x, baseY - u * 6.2f, u * 3.4f, p);
        c.drawCircle(x - u * 2.5f, baseY - u * 4.6f, u * 2.4f, p);
        c.drawCircle(x + u * 2.5f, baseY - u * 4.6f, u * 2.4f, p);
        fill(alpha(0xFF000000, 55));
        c.drawCircle(x + u * 1.5f, baseY - u * 5.2f, u * 2.2f, p);
        fill(alpha(0xFF7FE7B2, 150));
        c.drawCircle(x - u * 1.2f, baseY - u * 7.4f, u * 1.3f, p);
    }

    private void drawStreetCars(Canvas c, float w, float h, float u, float t, float baseY) {
        // 路灯
        for (int i = 0; i < 3; i++) {
            float lx = w * (0.08f + i * 0.42f);
            stroke(0xFF475569, u * 0.55f);
            c.drawLine(lx, baseY + u * 3.2f, lx, baseY - u * 4.6f, p);
            fill(alpha(0xFFFFE3A3, 55));
            c.drawCircle(lx, baseY - u * 5.3f, u * 3.4f, p);
            fill(0xFFFFE9A8);
            c.drawCircle(lx, baseY - u * 5.3f, u * 1.1f, p);
        }
        drawCar(c, ((t * 0.055f) % 1.25f - 0.12f) * w, baseY + u * 4.6f, u, 0xFF38BDF8, true, t);
        drawCar(c, (1.12f - (t * 0.042f) % 1.25f) * w, h - u * 7.2f, u * 0.98f, 0xFFFF7BAC, false, t);
        drawCar(c, ((t * 0.034f + 0.55f) % 1.25f - 0.12f) * w, baseY + u * 4.6f, u * 0.88f, 0xFF34D399, true, t);
    }

    private void drawCar(Canvas c, float x, float y, float u, int color, boolean right, float t) {
        float dir = right ? 1f : -1f;
        float cw = u * 13f, ch = u * 4.6f;
        // 地面投影 + 车灯光束
        fill(alpha(0xFF000000, 100));
        rect.set(x - cw * 0.55f, y + ch * 0.75f, x + cw * 0.55f, y + ch * 1.45f);
        c.drawOval(rect, p);
        fill(alpha(0xFFFFE3A3, 42));
        path.reset();
        float frontX = x + dir * cw / 2f;
        path.moveTo(frontX, y + ch * 0.55f);
        path.lineTo(frontX + dir * u * 9f, y + ch * 0.95f);
        path.lineTo(frontX + dir * u * 9f, y + ch * 1.45f);
        path.lineTo(frontX, y + ch * 0.95f);
        path.close(); c.drawPath(path, p);
        // 车身 3D：顶面 + 侧面 + 前脸
        quad(c, x - cw / 2f, y, x + cw / 2f, y,
                x + cw / 2f - dir * u * 1.6f, y - u * 1.7f, x - cw / 2f - dir * u * 1.6f, y - u * 1.7f,
                mix(color, 0xFFFFFFFF, 0.28f));
        roundRect(c, x - cw / 2f, y, x + cw / 2f, y + ch, u * 1.8f, color);
        fill(alpha(0xFF000000, 55));
        rect.set(x - cw / 2f, y + ch * 0.55f, x + cw / 2f, y + ch);
        c.drawRoundRect(rect, u * 1.8f, u * 1.8f, p);
        roundRect(c, x - cw * 0.30f, y - ch * 0.78f, x + cw * 0.26f, y + u * 0.5f, u * 1.6f,
                mix(color, 0xFF0B1B42, 0.35f));
        fill(alpha(0xFFBFE3FF, 225));
        roundRect(c, x - cw * 0.24f, y - ch * 0.64f, x - u * 0.6f, y - u * 0.2f, u * 0.8f, alpha(0xFFBFE3FF, 225));
        roundRect(c, x + u * 0.6f, y - ch * 0.64f, x + cw * 0.20f, y - u * 0.2f, u * 0.8f, alpha(0xFFBFE3FF, 225));
        for (int i = 0; i < 2; i++) {
            float wx = x + (i == 0 ? -cw * 0.32f : cw * 0.32f);
            float wy = y + ch;
            fill(0xFF111827); c.drawCircle(wx, wy, u * 1.85f, p);
            fill(0xFFCBD5E1); c.drawCircle(wx, wy, u * 0.85f, p);
            stroke(0xFF475569, u * 0.4f);
            double a = t * 9f * dir + i;
            c.drawLine(wx, wy, wx + (float) Math.cos(a) * u * 0.8f, wy + (float) Math.sin(a) * u * 0.8f, p);
        }
        fill(0xFFFFE9A8);
        c.drawCircle(frontX - dir * u * 0.7f, y + ch * 0.62f, u * 0.85f, p);
        fill(0xFFF87171);
        c.drawCircle(x - dir * (cw / 2f - u * 0.7f), y + ch * 0.62f, u * 0.7f, p);
    }
}
