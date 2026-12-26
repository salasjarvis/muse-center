package com.musecenter.musedashboard;

import java.util.Locale;

/** 项目拆分纯逻辑：凤雏拆分安排，助理只在最后验收汇总。 */
final class SplitFlow {
    static final String OWNER = "凤雏（项目经理）";
    static final String DIALOG_TITLE = "项目拆分 · 交给凤雏（项目经理）";
    static final String DIALOG_NOTE = "只发给凤雏拆分安排。项目任务模式逐级流转：拆分→执行→潘凤测试验证→问题清单退技术部整改→潘凤复测通过→助理验收批准/驳回→批准完成，不能跳过潘凤。拍板链：颜良/文丑→卧龙拍板、卧龙→凤雏拍板、凤雏→助理拍板、助理→老板拍板（重大/最终）；潘凤不归技术部管、直属凤雏和助理，测试/复测结论报凤雏/助理、问题清单发技术部整改，技术部不能干预潘凤结论，复测须凤雏+助理同时同意才报老板、任一不同意退回整改/复测写原因，未经潘凤验证不得进入验收/汇报、不过关一律退回不放水；上级须严格审核证据/风险/结果，超权限或重大继续向上。";
    static final String SUBMIT_BUTTON = "交给凤雏";
    static final String[] STAGES = {
        "已收到", "拆分中", "已指派", "技术执行",
        "潘凤测试", "整改复测", "助理验收", "完成"
    };

    private SplitFlow() {}

    static String ownerLabel(String targetName) {
        String target = clean(targetName);
        if (target.isEmpty() || target.contains("Jarvis") || target.contains("助理")
                || target.contains("总指挥")) return OWNER;
        if ("凤雏".equals(target)) return OWNER;
        return target;
    }

    static int stageIndex(String displayStatus, int total, int done, int doing,
                          int failed, String evidenceText) {
        String display = clean(displayStatus).toLowerCase(Locale.ROOT);
        String evidence = clean(evidenceText);

        if (containsAny(evidence, "助理验收完成", "验收汇总完成", "最终验收通过", "项目完成")) return 7;
        if ("done".equals(display) && containsAny(evidence, "助理验收", "验收汇总")) return 6;
        if (containsAny(evidence, "复测通过", "整改完成", "问题已整改")) return 6;
        if (containsAny(evidence, "整改复测", "正在整改", "整改中", "复测中", "退回整改")) return 5;
        if (containsAny(evidence, "潘凤测试", "测试兼检验", "检验中", "测试中", "待潘凤", "交潘凤")) return 4;
        if (containsAny(evidence, "助理验收", "验收汇总")) return 6;

        if ("done".equals(display) || (total > 0 && done >= total)) return 4;
        if (doing > 0 || failed > 0 || containsAny(evidence, "技术执行", "执行中", "正在处理")) return 3;
        if ("assigned".equals(display) || total > 0) return 2;
        if ("processing".equals(display) || containsAny(evidence, "拆分中", "开始拆分")) return 1;
        return 0;
    }

    static String stageLabel(int index) {
        return STAGES[clamp(index)];
    }

    static String stageText(int index) {
        int current = clamp(index);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < STAGES.length; i++) {
            if (i > 0) out.append(" → ");
            out.append(i < current ? "● " : i == current ? "◉ " : "○ ").append(STAGES[i]);
        }
        return out.toString();
    }

    static String blockerText(String evidenceText, int failed) {
        String evidence = clean(evidenceText);
        if (failed > 0) return "卡点：" + failed + " 个子任务失败，待技术部整改";
        String[] lines = evidence.split("\\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (containsAny(line, "卡点", "阻塞", "失败", "未通过", "异常", "报错")) {
                return "卡点：" + shorten(line, 90);
            }
        }
        return "卡点：暂无";
    }

    static String deadlineText(String... deadlines) {
        String best = "";
        if (deadlines != null) {
            for (String deadline : deadlines) {
                String value = clean(deadline);
                if (!value.isEmpty() && (best.isEmpty() || value.compareTo(best) < 0)) best = value;
            }
        }
        return "节点/截止：" + (best.isEmpty() ? "未填写" : best);
    }

    /** 360dp 窄屏弹窗内容宽估算：屏幕减弹窗外边距与内边距。 */
    static int dialogContentWidthDp(int screenWidthDp) {
        return Math.max(0, screenWidthDp - 48 - 40);
    }

    private static int clamp(int index) {
        return Math.max(0, Math.min(STAGES.length - 1, index));
    }

    private static boolean containsAny(String text, String... keys) {
        for (String key : keys) if (text.contains(key)) return true;
        return false;
    }

    private static String shorten(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
