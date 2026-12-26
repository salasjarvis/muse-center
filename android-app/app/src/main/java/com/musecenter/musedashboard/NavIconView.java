package com.musecenter.musedashboard;
import android.content.Context;
import android.graphics.*;
import android.view.View;

/**
 * 底部导航图标（2026-12-22 重设计）：统一线条风格。
 * 同一视觉尺寸、同一线宽、圆角端点；不用点阵/四小块。
 * 中心=房子，聊天=气泡+文字线，讨论=双气泡，汇报=报告纸，共享区=文件夹+人物，
 * 叠话=叠放气泡，回复=回转箭头，更多=调节滑杆。
 */
public class NavIconView extends View {
    private String kind;
    private int color = UiTokens.STATE_UNKNOWN;
    private int badge = 0;
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);

    public NavIconView(Context c, String kind) {
        super(c);
        this.kind = kind;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        fill.setStyle(Paint.Style.FILL);
        text.setColor(UiTokens.ON_PRIMARY);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.DEFAULT_BOLD);
    }
    public void setKind(String k) { if (k == null ? kind == null : k.equals(kind)) return; kind = k; invalidate(); }
    public void setIconColor(int c) { if (color == c) return; color = c; invalidate(); }
    public void setBadge(int n) { if (badge != n) { badge = n; invalidate(); } }

    private float dp(float v) { return v * 0.74f * getResources().getDisplayMetrics().density; }

    protected void onDraw(Canvas cv) {
        super.onDraw(cv);
        float w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f, s = Math.min(w, h);
        stroke.setColor(color);
        stroke.setStrokeWidth(Math.max(1.7f, dp(2.0f)));
        fill.setColor(color);
        RectF r; Path p;
        if ("tasks".equals(kind)) {
            // 任务：清单 + 对勾
            r = new RectF(cx - s * 0.27f, cy - s * 0.34f, cx + s * 0.27f, cy + s * 0.34f);
            cv.drawRoundRect(r, dp(6), dp(6), stroke);
            p = new Path();
            p.moveTo(cx - s * 0.14f, cy + s * 0.02f);
            p.lineTo(cx - s * 0.03f, cy + s * 0.14f);
            p.lineTo(cx + s * 0.16f, cy - s * 0.13f);
            cv.drawPath(p, stroke);
        } else if ("chat".equals(kind)) {
            // 聊天：圆角气泡 + 两条文字线（不再用三个点）
            r = new RectF(cx - s * 0.34f, cy - s * 0.29f, cx + s * 0.34f, cy + s * 0.20f);
            cv.drawRoundRect(r, dp(10), dp(10), stroke);
            p = new Path();
            p.moveTo(cx - s * 0.16f, cy + s * 0.19f);
            p.lineTo(cx - s * 0.18f, cy + s * 0.36f);
            p.lineTo(cx + s * 0.03f, cy + s * 0.19f);
            cv.drawPath(p, stroke);
            cv.drawLine(cx - s * 0.18f, cy - s * 0.11f, cx + s * 0.18f, cy - s * 0.11f, stroke);
            cv.drawLine(cx - s * 0.18f, cy + s * 0.03f, cx + s * 0.06f, cy + s * 0.03f, stroke);
        } else if ("quota".equals(kind)) {
            // 额度：仪表盘圆弧 + 指针
            r = new RectF(cx - s * 0.33f, cy - s * 0.28f, cx + s * 0.33f, cy + s * 0.38f);
            cv.drawArc(r, 180, 180, false, stroke);
            p = new Path();
            p.moveTo(cx, cy + s * 0.05f);
            p.lineTo(cx + s * 0.19f, cy - s * 0.16f);
            cv.drawPath(p, stroke);
            cv.drawCircle(cx, cy + s * 0.05f, Math.max(2f, dp(2.5f)), fill);
        } else if ("quad".equals(kind)) {
            // 叠话：后层气泡只露上/右边缘，前层气泡完整带尾巴和文字线——叠放对话
            p = new Path();
            p.moveTo(cx - s * 0.08f, cy - s * 0.34f);
            p.lineTo(cx + s * 0.24f, cy - s * 0.34f);
            p.quadTo(cx + s * 0.36f, cy - s * 0.34f, cx + s * 0.36f, cy - s * 0.22f);
            p.lineTo(cx + s * 0.36f, cy + s * 0.10f);
            cv.drawPath(p, stroke);
            r = new RectF(cx - s * 0.36f, cy - s * 0.20f, cx + s * 0.22f, cy + s * 0.24f);
            cv.drawRoundRect(r, dp(9), dp(9), stroke);
            p = new Path();
            p.moveTo(cx - s * 0.20f, cy + s * 0.23f);
            p.lineTo(cx - s * 0.22f, cy + s * 0.38f);
            p.lineTo(cx - s * 0.02f, cy + s * 0.23f);
            cv.drawPath(p, stroke);
            cv.drawLine(cx - s * 0.20f, cy - s * 0.06f, cx + s * 0.06f, cy - s * 0.06f, stroke);
            cv.drawLine(cx - s * 0.20f, cy + s * 0.07f, cx - s * 0.04f, cy + s * 0.07f, stroke);
        } else if ("discuss".equals(kind)) {
            // 讨论：两个重叠气泡（成员互相讨论）
            r = new RectF(cx - s * 0.36f, cy - s * 0.30f, cx + s * 0.10f, cy + s * 0.08f);
            cv.drawRoundRect(r, dp(8), dp(8), stroke);
            r = new RectF(cx - s * 0.08f, cy - s * 0.02f, cx + s * 0.36f, cy + s * 0.34f);
            cv.drawRoundRect(r, dp(8), dp(8), stroke);
            cv.drawCircle(cx - s * 0.22f, cy - s * 0.11f, dp(2), fill);
            cv.drawCircle(cx - s * 0.10f, cy - s * 0.11f, dp(2), fill);
            cv.drawCircle(cx + s * 0.08f, cy + s * 0.16f, dp(2), fill);
            cv.drawCircle(cx + s * 0.20f, cy + s * 0.16f, dp(2), fill);
        } else if ("report".equals(kind)) {
            // 汇报：报告纸 + 顶部夹子 + 文字线/对勾
            r = new RectF(cx - s * 0.27f, cy - s * 0.30f, cx + s * 0.27f, cy + s * 0.36f);
            cv.drawRoundRect(r, dp(6), dp(6), stroke);
            r = new RectF(cx - s * 0.13f, cy - s * 0.40f, cx + s * 0.13f, cy - s * 0.20f);
            cv.drawRoundRect(r, dp(5), dp(5), stroke);
            cv.drawLine(cx - s * 0.15f, cy - s * 0.02f, cx + s * 0.15f, cy - s * 0.02f, stroke);
            cv.drawLine(cx - s * 0.15f, cy + s * 0.11f, cx + s * 0.05f, cy + s * 0.11f, stroke);
            p = new Path();
            p.moveTo(cx + s * 0.02f, cy + s * 0.24f);
            p.lineTo(cx + s * 0.09f, cy + s * 0.31f);
            p.lineTo(cx + s * 0.20f, cy + s * 0.16f);
            cv.drawPath(p, stroke);
        } else if ("replies".equals(kind)) {
            // 回复：回转箭头
            p = new Path();
            p.moveTo(cx + s * 0.30f, cy + s * 0.30f);
            p.lineTo(cx + s * 0.30f, cy + s * 0.02f);
            p.quadTo(cx + s * 0.30f, cy - s * 0.20f, cx + s * 0.08f, cy - s * 0.20f);
            p.lineTo(cx - s * 0.24f, cy - s * 0.20f);
            cv.drawPath(p, stroke);
            p = new Path();
            p.moveTo(cx - s * 0.08f, cy - s * 0.34f);
            p.lineTo(cx - s * 0.26f, cy - s * 0.20f);
            p.lineTo(cx - s * 0.08f, cy - s * 0.06f);
            cv.drawPath(p, stroke);
        } else if ("shared".equals(kind) || "folder".equals(kind)) {
            // 共享区：文件夹（标签页+箱体一笔）+ 箱内人物（头+肩），多人共用一个区；
            // folder 为项目行复用版，只画文件夹与横线。
            p = new Path();
            p.moveTo(cx - s * 0.34f, cy + s * 0.30f);
            p.lineTo(cx - s * 0.34f, cy - s * 0.20f);
            p.quadTo(cx - s * 0.34f, cy - s * 0.28f, cx - s * 0.26f, cy - s * 0.28f);
            p.lineTo(cx - s * 0.10f, cy - s * 0.28f);
            p.lineTo(cx + s * 0.00f, cy - s * 0.16f);
            p.lineTo(cx + s * 0.26f, cy - s * 0.16f);
            p.quadTo(cx + s * 0.34f, cy - s * 0.16f, cx + s * 0.34f, cy - s * 0.08f);
            p.lineTo(cx + s * 0.34f, cy + s * 0.22f);
            p.quadTo(cx + s * 0.34f, cy + s * 0.30f, cx + s * 0.26f, cy + s * 0.30f);
            p.close();
            cv.drawPath(p, stroke);
            if ("shared".equals(kind)) {
                cv.drawCircle(cx, cy + s * 0.02f, s * 0.075f, fill);
                r = new RectF(cx - s * 0.15f, cy + s * 0.08f, cx + s * 0.15f, cy + s * 0.32f);
                cv.drawArc(r, 180, 180, false, stroke);
            } else {
                cv.drawLine(cx - s * 0.34f, cy - s * 0.02f, cx + s * 0.34f, cy - s * 0.02f, stroke);
            }
        } else if ("more".equals(kind)) {
            // 更多：三条调节滑杆（不用三个点）
            float[] ys = {-0.20f, 0f, 0.20f};
            float[] kx = {0.10f, -0.12f, 0.04f};
            for (int i = 0; i < 3; i++) {
                float y = cy + s * ys[i], x = cx + s * kx[i], rad = s * 0.085f;
                cv.drawLine(cx - s * 0.32f, y, x - rad, y, stroke);
                cv.drawLine(x + rad, y, cx + s * 0.32f, y, stroke);
                cv.drawCircle(x, y, rad, stroke);
            }
        } else {
            // 中心：房子（屋顶与墙体一笔，拱形门）
            p = new Path();
            p.moveTo(cx - s * 0.36f, cy - s * 0.02f);
            p.lineTo(cx, cy - s * 0.34f);
            p.lineTo(cx + s * 0.36f, cy - s * 0.02f);
            cv.drawPath(p, stroke);
            p = new Path();
            p.moveTo(cx - s * 0.26f, cy - s * 0.12f);
            p.lineTo(cx - s * 0.26f, cy + s * 0.30f);
            p.quadTo(cx - s * 0.26f, cy + s * 0.36f, cx - s * 0.20f, cy + s * 0.36f);
            p.lineTo(cx + s * 0.20f, cy + s * 0.36f);
            p.quadTo(cx + s * 0.26f, cy + s * 0.36f, cx + s * 0.26f, cy + s * 0.30f);
            p.lineTo(cx + s * 0.26f, cy - s * 0.12f);
            cv.drawPath(p, stroke);
            p = new Path();
            p.moveTo(cx - s * 0.09f, cy + s * 0.36f);
            p.lineTo(cx - s * 0.09f, cy + s * 0.14f);
            p.quadTo(cx - s * 0.09f, cy + s * 0.04f, cx, cy + s * 0.04f);
            p.quadTo(cx + s * 0.09f, cy + s * 0.04f, cx + s * 0.09f, cy + s * 0.14f);
            p.lineTo(cx + s * 0.09f, cy + s * 0.36f);
            cv.drawPath(p, stroke);
        }
        if (badge > 0) {
            String t = badge > 99 ? "99+" : String.valueOf(badge);
            text.setTextSize(dp(10));
            float tw = text.measureText(t);
            float bw = Math.max(dp(18), tw + dp(9));
            float bx = w - bw / 2f - dp(1), by = dp(10);
            fill.setColor(UiTokens.DANGER);
            r = new RectF(bx - bw / 2f, by - dp(9), bx + bw / 2f, by + dp(9));
            cv.drawRoundRect(r, dp(9), dp(9), fill);
            Paint.FontMetrics fm = text.getFontMetrics();
            cv.drawText(t, bx, by - (fm.ascent + fm.descent) / 2f, text);
        }
    }
}
