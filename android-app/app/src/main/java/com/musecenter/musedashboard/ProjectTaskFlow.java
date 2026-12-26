package com.musecenter.musedashboard;

/**
 * 项目任务模式纯逻辑（v2.9.0，含拍板链显示）。
 *
 * 阶段只能逐级流转，不提供跳级入口：
 * 拆分 → 执行 → 测试 → 整改 → 复测 → 助理验收 → 批准完成；驳回退回整改并写原因。
 *
 * 软件类任务的潘凤硬门槛：技术执行完成必须先交潘凤测试验证；
 * 有问题以问题清单退技术部整改，整改后必须潘凤复测通过，
 * 才能进入助理验收批准/驳回。执行阶段批准只能进入测试，
 * 助理验收只能由复测阶段批准进入，任何路径都不能跳过潘凤。
 *
 * 分工链：老板拍板、凤雏拆分盯节点、卧龙定方案、颜良/文丑执行、
 * 潘凤测试复测、助理验收批准/驳回。
 * 逐级汇报：技术组（颜良/文丑）→ 卧龙 → 凤雏 → 助理 → 老板；
 * 潘凤不归技术部管，直属凤雏（项目经理）和助理；测试结论报凤雏和助理，问题清单发技术部整改，复测结论报凤雏/助理，助理验收批准/驳回；技术部不能干预潘凤结论，
 * 不能越级；老板直接点名时优先，被点名者直接回复老板。
 */
final class ProjectTaskFlow {
    static final int SPLIT = 0;      // 拆分
    static final int EXECUTE = 1;    // 执行
    static final int TEST = 2;       // 测试（潘凤测试验证）
    static final int FIX = 3;        // 整改（技术部按问题清单整改）
    static final int RETEST = 4;     // 复测（潘凤复测）
    static final int ACCEPT = 5;     // 助理验收
    static final int DONE = 6;       // 批准完成
    static final int REJECT = 7;     // 驳回（决定状态，退回整改，不停留）

    static final String[] STAGES = {
        "阶段拆分", "执行", "潘凤测试", "整改", "复测", "助理验收", "批准完成", "驳回"
    };

    /** 每阶段负责人（与分工链一一对应）。 */
    static final String[] OWNERS = {
        "凤雏（项目经理·拆分盯节点）",
        "卧龙（定方案）·颜良/文丑（执行）",
        "潘凤（测试验证·直属凤雏和助理）",
        "卧龙（定整改方案）·颜良/文丑（整改）",
        "潘凤（复测·直属凤雏和助理）",
        "助理（验收批准/驳回）",
        "助理汇总 · 老板拍板确认",
        "助理/老板驳回 · 退回整改"
    };

    /** 每阶段汇报对象：只报给上一级，不能越级。 */
    static final String[] REPORT_TO = {
        "凤雏 → 助理",
        "颜良/文丑 → 卧龙 → 凤雏",
        "潘凤 → 凤雏和助理（问题清单发技术部整改）",
        "颜良/文丑 → 卧龙 → 凤雏",
        "潘凤 → 凤雏+助理（同时同意才报老板；任一不同意退回整改/复测）",
        "助理 → 老板",
        "助理 → 老板",
        "助理 → 凤雏 → 卧龙 → 技术组"
    };

    /** 进入每阶段时给负责人的动作要求。 */
    static final String[] ACTIONS = {
        "凤雏拆分任务、定节点和负责人，拆分结果报助理。",
        "卧龙定技术方案，颜良/文丑按方案执行；执行完成先交潘凤测试验证，不能直接报验收。",
        "潘凤测试验证（不归技术部管，直属凤雏和助理）：绝对认真、不作假、实事求是，真测真验、证据说话；未验证的明说未验证，不放水、不冒充通过。测试结论报凤雏和助理；有问题列具体可复现的问题清单发技术部整改，技术部不能干预潘凤结论。严查功能、逻辑、边界、真机/模拟区别、未验证项，未经验证不得进入验收/汇报，不过关一律退回、不放水。",
        "技术部按潘凤问题清单逐项整改，整改结果报卧龙，再交潘凤复测；技术部不能干预潘凤结论。",
        "潘凤复测（直属凤雏和助理）：逐项核对问题清单，真测真验、证据说话，未验证明说，不放水、不冒充通过；复测结论先报凤雏+助理，两人同时同意才进入汇报结果报老板并进助理验收；任一不同意退回整改/复测并写原因，问题清单更新发技术部。复测同样严查功能、逻辑、边界、真机/模拟区别、未验证项，不过关一律退回、不放水。",
        "助理验收（前提：凤雏+助理已同时同意潘凤复测结论）：批准进入批准完成并汇报结果报老板，或驳回退回整改并写明原因；未双同意不得报老板。",
        "已批准完成，助理汇总结果报老板。",
        "已驳回，退回整改并写明原因，整改后重新走潘凤复测。"
    };

    static final String CHAIN =
        "分工链：老板拍板 · 凤雏拆分盯节点 · 卧龙定方案 · 颜良/文丑执行 · 潘凤测试复测（直属凤雏和助理） · 助理验收批准/驳回";
    static final String REPORT_CHAIN =
        "逐级汇报：技术组 → 卧龙 → 凤雏 → 助理 → 老板，不能越级；潘凤不归技术部管、直属凤雏和助理，测试/复测结论直报凤雏/助理，问题清单发技术部整改；老板直接点名优先，被点名者直接回复老板";
    static final String PANFENG_GATE =
        "软件阶段不能跳过潘凤：技术执行完成 → 潘凤测试验证 → 问题清单退技术部整改 → 潘凤复测通过 → 助理验收批准/驳回。潘凤是验证技术组产出问题的最关键一环节，严防死守：技术组产出未经潘凤验证不得进入验收/汇报；潘凤严查功能、逻辑、边界、真机/模拟区别、未验证项，问题不过关一律退回，不放水。";
    static final String PANFENG_DUTY =
        "潘凤职责：潘凤不归技术部管，直属凤雏（项目经理）和助理；测试结论报凤雏和助理，问题清单发技术部整改，复测结论报凤雏/助理，助理验收批准/驳回；技术部不能干预潘凤结论。验证测试绝对认真、不作假、实事求是，真测真验、证据说话；未验证明说未验证，问题清单具体可复现，不放水、不冒充通过。潘凤复测结论先报凤雏+助理，两人同时同意才进入汇报结果报老板；任一不同意退回整改/复测并写原因。潘凤是验证技术组产出问题的最关键一环节，严防死守：技术组产出未经潘凤验证不得进入验收/汇报；潘凤严查功能、逻辑、边界、真机/模拟区别、未验证项，问题不过关一律退回，不放水。";
    static final String SHARE_RULE =
        "成果共享：项目内代码、文件、输出结果对项目成员共享可见，可查看、引用、论证、改进；只限项目成员，不外泄令牌、密码和隐私；重要成果整理进汇报结果。";

    private ProjectTaskFlow() {}

    static int clamp(int stage) {
        return Math.max(SPLIT, Math.min(DONE, stage));
    }

    static String stageLabel(int stage) {
        if (stage == REJECT) return STAGES[REJECT];
        return STAGES[clamp(stage)];
    }

    static String owner(int stage) {
        if (stage == REJECT) return OWNERS[REJECT];
        return OWNERS[clamp(stage)];
    }

    static String reportTo(int stage) {
        if (stage == REJECT) return REPORT_TO[REJECT];
        return REPORT_TO[clamp(stage)];
    }

    static String action(int stage) {
        if (stage == REJECT) return ACTIONS[REJECT];
        return ACTIONS[clamp(stage)];
    }

    /** 批准只能进入紧邻的下一阶段；批准完成是终点。 */
    static int nextStage(int stage) {
        int s = clamp(stage);
        return s >= DONE ? DONE : s + 1;
    }

    static boolean canApprove(int stage) {
        return clamp(stage) < DONE;
    }

    /** 驳回一律退回整改（已在整改则留在整改并记录原因）；批准完成后不可驳回。 */
    static boolean canReject(int stage) {
        return clamp(stage) < DONE;
    }

    static int rejectStage(int stage) {
        return FIX;
    }

    /**
     * 潘凤门槛校验：进入助理验收只能来自复测批准；
     * 执行批准只能进测试。其它任何跳级组合都不合法。
     */
    static boolean legalTransition(int from, int to, boolean reject) {
        int f = clamp(from);
        if (reject) return canReject(f) && to == FIX;
        if (!canApprove(f)) return false;
        return to == f + 1;
    }

    /** 阶段条：● 已过、◉ 当前、○ 未到；刚被驳回时驳回位也标 ◉。 */
    static String stageText(int stage, boolean justRejected) {
        int current = clamp(stage);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < STAGES.length; i++) {
            if (i > 0) out.append(" → ");
            if (i == REJECT) {
                out.append(justRejected ? "◉ " : "○ ").append(STAGES[i]);
            } else {
                out.append(i < current ? "● " : i == current ? "◉ " : "○ ").append(STAGES[i]);
            }
        }
        return out.toString();
    }

    /**
     * 无本机流转记录时的初始阶段：按服务器拆分/子任务状态推断，
     * 推断也遵守潘凤门槛——子任务做完只到测试，绝不直接推断到验收/完成。
     */
    static int inferredStage(String splitDisplayStatus, String assignmentStatus,
                             boolean hasAssignments) {
        String a = assignmentStatus == null ? "" : assignmentStatus.trim().toLowerCase(java.util.Locale.ROOT);
        if ("failed".equals(a) || "blocked".equals(a)) return FIX;
        if ("done".equals(a) || "completed".equals(a)) return TEST;
        if ("doing".equals(a) || "running".equals(a)) return EXECUTE;
        if (hasAssignments) return EXECUTE;
        String d = splitDisplayStatus == null ? "" : splitDisplayStatus.trim().toLowerCase(java.util.Locale.ROOT);
        if ("assigned".equals(d)) return EXECUTE;
        return SPLIT;
    }

    /** 当前状态文案：阶段 + 最近决定（驳回原因优先显示）。 */
    static String statusText(int stage, String lastDecision, String lastReason) {
        int s = clamp(stage);
        if (s == DONE) return "状态：已批准完成";
        if ("reject".equals(lastDecision)) {
            String r = lastReason == null ? "" : lastReason.trim();
            return "状态：已驳回 · 退回整改" + (r.isEmpty() ? "" : "（原因：" + r + "）");
        }
        if ("approve".equals(lastDecision)) return "状态：" + STAGES[s] + "进行中（上一阶段已批准）";
        return "状态：" + STAGES[s] + "进行中";
    }

    /**
     * 批准/驳回后发到群里的通知正文：点名下一阶段负责人，
     * 写清阶段变化、汇报对象和不能越级/不能跳过潘凤，老板点名优先。
     * assistantName 用成员表里助理的实际名字，保证 @ 能唤醒。
     */
    static String decisionMessage(String projectTitle, String taskTitle, int from, int to,
                                  boolean reject, String reason, String assistantName) {
        StringBuilder sb = new StringBuilder();
        sb.append(mentionsFor(to, assistantName)).append(" ");
        sb.append("【项目任务").append(reject ? "驳回" : "批准").append("】");
        if (projectTitle != null && !projectTitle.trim().isEmpty())
            sb.append("项目「").append(projectTitle.trim()).append("」");
        if (taskTitle != null && !taskTitle.trim().isEmpty())
            sb.append("任务「").append(taskTitle.trim()).append("」");
        sb.append("：").append(stageLabel(from)).append(" → ").append(stageLabel(to));
        if (reject) {
            String r = reason == null ? "" : reason.trim();
            sb.append("。驳回原因/问题清单：").append(r.isEmpty() ? "（未写明）" : r);
            sb.append("。请技术部按问题清单整改，整改后交潘凤复测，复测通过才能进助理验收，不能跳过潘凤。");
        } else {
            String note = reason == null ? "" : reason.trim();
            if (!note.isEmpty()) sb.append("。批准备注：").append(note);
            sb.append("。").append(action(to));
        }
        if (to >= TEST) sb.append(PANFENG_GATE).append("。");
        if (to == TEST || to == RETEST) sb.append(PANFENG_DUTY);
        sb.append("负责人：").append(owner(to)).append("。汇报对象：").append(reportTo(to))
          .append("，逐级汇报不能越级；老板直接点名优先。")
          .append(DecisionChain.forStage(from).line())
          .append("。审核要求：").append(DecisionChain.AUDIT).append("。")
          .append(DecisionChain.CHAIN).append("。").append(DecisionChain.PANFENG_ROUTE).append("。")
          .append(SHARE_RULE);
        return sb.toString();
    }

    /** 下一阶段要 @ 的人：只点名该阶段负责人，不全员广播。 */
    static String mentionsFor(int stage, String assistantName) {
        String a = assistantName == null || assistantName.trim().isEmpty() ? "助理" : assistantName.trim();
        switch (clamp(stage)) {
            case SPLIT: return "@凤雏";
            case EXECUTE: return "@卧龙 @颜良 @文丑";
            case TEST: return "@潘凤";
            case FIX: return "@卧龙 @颜良 @文丑";
            case RETEST: return "@潘凤";
            case ACCEPT: return "@" + a;
            case DONE: return "@" + a + " @凤雏";
            default: return "@" + a;
        }
    }

    /** 闭环进度百分比：阶段进度与子任务完成率取较高者，完成阶段恒 100。 */
    static int progressPercent(int stage, int subDone, int subTotal) {
        int s = clamp(stage);
        if (s >= DONE) return 100;
        int byStage = (int) Math.round(s * 100.0 / DONE);
        int bySub = subTotal > 0
            ? (int) Math.round(Math.max(0, Math.min(subDone, subTotal)) * 100.0 / subTotal)
            : 0;
        // 子任务全完成也只到潘凤测试门槛，不能冒充闭环完成。
        if (s < ACCEPT) bySub = Math.min(bySub, 83);
        return Math.max(0, Math.min(99, Math.max(byStage, bySub)));
    }

    static String progressText(int stage, int subDone, int subTotal) {
        return "闭环进度 " + progressPercent(stage, subDone, subTotal) + "% · 当前节点："
            + stageLabel(stage) + "（" + (clamp(stage) + 1) + "/" + (DONE + 1) + "）";
    }

    /**
     * 解析节点截止时间（北京时间口径）：yyyy-MM-dd[ HH:mm[:ss]] / ISO 形态。
     * 解析不了返回 -1，界面明示未设置/格式不明，不编造超时。
     */
    static long parseDeadlineMillis(String deadline) {
        String s = deadline == null ? "" : deadline.trim().replace('T', ' ');
        if (s.isEmpty()) return -1;
        int plus = s.indexOf('+');
        if (plus > 0) s = s.substring(0, plus).trim();
        if (s.endsWith("Z")) s = s.substring(0, s.length() - 1).trim();
        String[] patterns = {"yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy-MM-dd"};
        for (String pattern : patterns) {
            try {
                java.text.SimpleDateFormat f =
                    new java.text.SimpleDateFormat(pattern, java.util.Locale.ROOT);
                f.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
                f.setLenient(false);
                java.util.Date d = f.parse(s);
                if (d == null) continue;
                long ms = d.getTime();
                // 只写日期时截止到当天 23:59:59，不一过零点就误报超时。
                if ("yyyy-MM-dd".equals(pattern)) ms += 24L * 60 * 60 * 1000 - 1000;
                return ms;
            } catch (Exception ignored) {}
        }
        return -1;
    }

    /** 是否超时：已批准完成不算超时；截止解析不了不算超时。 */
    static boolean isOverdue(int stage, String deadline, long nowMillis) {
        if (clamp(stage) >= DONE) return false;
        long due = parseDeadlineMillis(deadline);
        return due > 0 && nowMillis > due;
    }

    /** 24 小时内到期（未超时）标临近截止，提前提醒。 */
    static boolean isDueSoon(int stage, String deadline, long nowMillis) {
        if (clamp(stage) >= DONE) return false;
        long due = parseDeadlineMillis(deadline);
        return due > 0 && nowMillis <= due && due - nowMillis <= 24L * 60 * 60 * 1000;
    }

    static String deadlineText(int stage, String deadline, long nowMillis) {
        String d = deadline == null ? "" : deadline.trim();
        if (d.isEmpty()) return "节点/截止：未设置（凤雏拆分时定节点与截止）";
        if (parseDeadlineMillis(d) < 0) return "节点/截止：" + d + "（格式不明，不判超时）";
        if (isOverdue(stage, d, nowMillis)) return "● 已超时 · 节点/截止：" + d;
        if (isDueSoon(stage, d, nowMillis)) return "◐ 临近截止 · 节点/截止：" + d;
        return "节点/截止：" + d;
    }

    /** 当前阶段绩效被评人（与评分链对应），项目卡显示低分整改期限用。 */
    static String[] performanceRatees(int stage) {
        switch (clamp(stage)) {
            case SPLIT: return new String[]{"凤雏"};
            case EXECUTE: return new String[]{"颜良", "文丑", "卧龙"};
            case TEST: return new String[]{"潘凤"};
            case FIX: return new String[]{"颜良", "文丑", "卧龙"};
            case RETEST: return new String[]{"潘凤"};
            case ACCEPT: return new String[]{"凤雏", "助理"};
            case DONE: return new String[]{"助理"};
            default: return new String[]{"凤雏"};
        }
    }
}
