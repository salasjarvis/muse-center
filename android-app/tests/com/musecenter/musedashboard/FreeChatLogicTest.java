package com.musecenter.musedashboard;

/** 全员自由交流开关纯逻辑模拟审核：未知不猜、切换不假显示、失败回滚、服务器为准。 */
public class FreeChatLogicTest {
    static int passed = 0;
    static void ok(boolean c, String n) {
        if (!c) throw new AssertionError("FAIL " + n);
        passed++; System.out.println("ok - " + n);
    }
    public static void main(String[] a) {
        // 接口约定
        ok("free_chat_status".equals(FreeChat.ACTION_STATUS), "status action");
        ok("free_chat_toggle".equals(FreeChat.ACTION_TOGGLE), "toggle action");

        // 初始未知：不猜开/关，灰色，未知不可盲切
        FreeChat f = new FreeChat();
        ok(!f.known && !f.busy, "initial unknown");
        ok("自由交流：未知".equals(f.label()), "unknown label");
        ok(f.bgColor() == FreeChat.COLOR_UNKNOWN, "unknown gray");
        ok(!f.toggleBlockReason(true).isEmpty(), "unknown blocks toggle on");
        ok(!f.toggleBlockReason(false).isEmpty(), "unknown blocks toggle off");
        ok(f.beginToggle(true) == null && !f.busy, "unknown beginToggle null");

        // 服务器返回关：采用真实状态，灰色，文案关
        ok(f.applyServer(true, Boolean.FALSE, "2026-12-25 00:40:00", "Owner", 1000L), "apply off");
        ok(f.known && !f.enabled && !f.stale, "known off");
        ok("自由交流：关".equals(f.label()), "off label");
        ok(f.bgColor() == FreeChat.COLOR_OFF, "off gray");
        ok(f.lastSyncAt == 1000L, "sync time recorded");
        ok(f.detailLine().contains("服务器当前：关")
                && f.detailLine().contains("Owner")
                && f.detailLine().contains("2026-12-25"), "detail line from server");

        // 已是目标状态不重复切（确认弹窗期间被别人改掉的防误切）
        ok(!f.toggleBlockReason(false).isEmpty(), "already off blocks off");
        ok(f.toggleBlockReason(true).isEmpty(), "off can toggle on");

        // 二次确认文案：开启提示成员可自由交流，关闭提示立即停
        ok(FreeChat.confirmTitle(true).contains("开启"), "confirm title on");
        ok(FreeChat.confirmMessage(true, "").contains("成员可自由交流"), "confirm msg on");
        ok(FreeChat.confirmTitle(false).contains("关闭"), "confirm title off");
        ok(FreeChat.confirmMessage(false, "").contains("立即停止"), "confirm msg off");
        ok("开启".equals(FreeChat.confirmPositive(true)), "positive on");
        ok("关闭".equals(FreeChat.confirmPositive(false)), "positive off");
        ok(FreeChat.confirmMessage(true, "服务器当前：关").contains("服务器当前：关"),
                "confirm carries detail");

        // 开始切换：忙碌、显示切换中、不乐观改 enabled/颜色真相
        Boolean t = f.beginToggle(true);
        ok(t != null && t.booleanValue(), "begin toggle on target");
        ok(f.busy && !f.enabled, "busy keeps old enabled, no optimistic");
        ok("自由交流：切换中…".equals(f.label()), "busy label");
        ok(f.bgColor() == FreeChat.COLOR_OFF, "busy keeps old color");
        ok(f.beginToggle(false) == null, "busy blocks second toggle");
        ok(!f.toggleBlockReason(false).isEmpty(), "busy block reason");

        // 切换失败：回滚显示关 + stale 警示 + 错误明示含原状态
        String err = FreeChat.errorMessage(403, "", "", false);
        ok(err.contains("已保持原状态") && err.contains("关")
                && err.contains("只有老板"), "toggle error rollback wording");
        f.finishToggleFailure(err);
        ok(!f.busy && f.known && !f.enabled, "failure rollback to off");
        ok(f.stale && "自由交流：关 ⚠".equals(f.label()), "failure stale label");
        ok(err.equals(f.lastError), "failure error recorded");

        // 重新同步成功清 stale；服务器改成开则显示开+绿色
        ok(f.applyServer(true, Boolean.TRUE, "2026-12-25 00:41:00", "Owner", 2000L), "apply on");
        ok(f.enabled && !f.stale && "自由交流：开".equals(f.label()), "on label");
        ok(f.bgColor() == FreeChat.COLOR_ON, "on green");
        ok(FreeChat.COLOR_ON != FreeChat.COLOR_OFF, "on/off colors differ");

        // 成功提示按实际状态：正常开/关、与目标不同明示
        ok(FreeChat.successToast(true, true).contains("已开启")
                && FreeChat.successToast(true, true).contains("成员可自由交流"), "toast on");
        ok(FreeChat.successToast(false, false).contains("已关闭")
                && FreeChat.successToast(false, false).contains("立即停止"), "toast off");
        ok(FreeChat.successToast(false, true).contains("与点击目标不同"), "toast mismatch");

        // 切换成功但服务器实际仍关（竞态）：以服务器为准不冒充已开
        ok(f.beginToggle(false) != null, "begin toggle off");
        ok(f.finishToggleSuccess(Boolean.TRUE, "", "", 3000L), "finish success server on");
        ok(f.enabled && !f.busy && f.pendingTarget == null, "server wins over target");

        // 切换回包缺字段：不采用、保留原显示、标 stale
        ok(f.beginToggle(false) != null, "begin toggle off again");
        ok(!f.finishToggleSuccess(null, "", "", 4000L), "missing field not applied");
        ok(f.enabled && !f.busy && f.stale, "missing field keeps old + stale");

        // 状态读取失败：已知保留+stale；未知仍未知不猜
        FreeChat g = new FreeChat();
        g.markStale("x");
        ok(!g.known && !g.stale && "自由交流：未知".equals(g.label()), "unknown stays unknown");
        ok(FreeChat.statusErrorMessage(0, "", "超时", false).contains("显示未知"),
                "status err unknown wording");
        ok(FreeChat.statusErrorMessage(0, "", "超时", true).contains("上次读到的状态"),
                "status err known wording");

        // ok=false / 缺字段的 status 回包不采用，不覆盖已知状态
        ok(!f.applyServer(false, Boolean.FALSE, "", "", 5000L), "ok false rejected");
        ok(f.enabled, "ok false keeps state");
        ok(!f.applyServer(true, null, "", "", 5000L), "missing enabled rejected");
        ok(f.enabled, "missing enabled keeps state");

        // 错误分类：401/404/429/500/服务器消息/网络错误
        ok(FreeChat.errorMessage(401, "", "", true).contains("令牌"), "err 401");
        ok(FreeChat.errorMessage(404, "", "", true).contains("尚未上线"), "err 404");
        ok(FreeChat.errorMessage(501, "", "", true).contains("尚未上线"), "err 501");
        ok(FreeChat.errorMessage(429, "", "", true).contains("限流"), "err 429");
        ok(FreeChat.errorMessage(500, "boom", "", true).contains("boom"), "err 500 msg");
        ok(FreeChat.errorMessage(0, "服务器拒绝", "", true).contains("服务器拒绝"), "err server msg");
        ok(FreeChat.errorMessage(0, "", "连接失败", true).contains("连接失败"), "err network");
        ok(FreeChat.errorMessage(0, "", "", true).contains("没有返回成功"), "err fallback");
        ok(FreeChat.errorMessage(401, "", "", true).contains("原状态（全员自由交流：开）"),
                "err rollback on wording");

        // 渲染签名：状态不变签名不变（不重绘），变化才变
        FreeChat h = new FreeChat();
        String s0 = h.signature();
        ok(s0.equals(h.signature()), "signature stable");
        h.applyServer(true, Boolean.FALSE, "", "", 1L);
        ok(!s0.equals(h.signature()), "signature changes with state");
        String s1 = h.signature();
        h.applyServer(true, Boolean.FALSE, "t2", "x", 2L);
        ok(s1.equals(h.signature()), "same state same signature no redraw");

        // reset（换令牌）：回到未知，旧状态不残留
        h.applyServer(true, Boolean.TRUE, "t", "Owner", 3L);
        h.reset();
        ok(!h.known && !h.enabled && !h.busy && !h.stale
                && h.updatedAt.isEmpty() && h.updatedBy.isEmpty(), "reset unknown");
        ok("自由交流：未知".equals(h.label()), "reset label");

        System.out.println("FreeChatLogicTest PASSED " + passed + " checks");
    }
}
