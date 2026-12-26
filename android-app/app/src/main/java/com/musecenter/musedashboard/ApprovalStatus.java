package com.musecenter.musedashboard;

import java.util.Locale;
import java.util.Map;

/**
 * 服务器结构化批准状态（v2.9.14）纯逻辑。
 *
 * 服务器另一路正在提供结构化接口，字段名尚未完全定死，因此这里兼容多套
 * 合理字段名：汇报 key / 状态 / 当前层 / 批准人 / 下一层 / 时间 / 原因。
 * 读不到结构化状态时返回 null，调用方回退群里文字匹配与本机记录，绝不崩溃。
 *
 * 优先级：结构化状态优先；但本机刚点批准/群里刚同步批准、结构化接口还没
 * 更新时，若文字/本机决定时间晚于结构化时间，先按较新的决定显示，
 * 保证批准后立即已处理完/进下一层，计数与项目框一致。
 */
final class ApprovalStatus {
    final String key;
    final String status;       // pending / approved / rejected / archived
    final String currentLevel;
    final String approver;
    final String nextLevel;
    final String time;
    final String reason;
    /** 结构化层级字段（v2.9.15）：助理提交/老板待批准/待补理由/拟决定/截止/提交人。 */
    final Boolean assistantSubmitted;
    final Boolean bossPending;
    final boolean awaitingReason;
    final String pendingDecision; // awaiting 时拟批准/拟驳回 approved/rejected
    final String deadline;
    final String submitter;
    /** 超时升级助理（v2.9.15）：escalated/原上级/原因/升级时间/入队时间。 */
    final Boolean escalated;
    final String escalatedFrom;
    final String escalatedReason;
    final String pendingSince;

    ApprovalStatus(String key, String status, String currentLevel, String approver,
                   String nextLevel, String time, String reason) {
        this(key, status, currentLevel, approver, nextLevel, time, reason,
                null, null, false, "", "", "", null, "", "", "");
    }
    ApprovalStatus(String key, String status, String currentLevel, String approver,
                   String nextLevel, String time, String reason,
                   Boolean assistantSubmitted, Boolean bossPending,
                   boolean awaitingReason, String pendingDecision,
                   String deadline, String submitter) {
        this(key, status, currentLevel, approver, nextLevel, time, reason,
                assistantSubmitted, bossPending, awaitingReason, pendingDecision,
                deadline, submitter, null, "", "", "");
    }
    ApprovalStatus(String key, String status, String currentLevel, String approver,
                   String nextLevel, String time, String reason,
                   Boolean assistantSubmitted, Boolean bossPending,
                   boolean awaitingReason, String pendingDecision,
                   String deadline, String submitter,
                   Boolean escalated, String escalatedFrom,
                   String escalatedReason, String pendingSince) {
        this.key = clean(key);
        this.status = normalizeStatus(status);
        this.currentLevel = clean(currentLevel);
        this.approver = clean(approver);
        this.nextLevel = clean(nextLevel);
        this.time = clean(time);
        this.reason = clean(reason);
        this.assistantSubmitted = assistantSubmitted;
        this.bossPending = bossPending;
        this.awaitingReason = awaitingReason;
        String pd = normalizeStatus(pendingDecision);
        this.pendingDecision = ReportCenter.APPROVAL_APPROVED.equals(pd)
                || ReportCenter.APPROVAL_REJECTED.equals(pd) ? pd : "";
        this.deadline = clean(deadline);
        this.submitter = clean(submitter);
        this.escalated = escalated;
        this.escalatedFrom = clean(escalatedFrom);
        this.escalatedReason = clean(escalatedReason);
        this.pendingSince = clean(pendingSince);
    }
    /**
     * 是否已超时升级助理：结构化 escalated=true，或下级上级超过 10 分钟
     * 未批准/驳回（本地按入队/更新时间推断）。待补理由优先不升级；
     * 已决定/已归档不升级；助理已提交老板的走老板待拍板不算升级。
     */
    boolean isEscalatedToAssistant(long nowMillis) {
        if (isAwaitingReason()) return false;
        if (isDecided() || ReportCenter.APPROVAL_ARCHIVED.equals(status)) return false;
        if (Boolean.TRUE.equals(assistantSubmitted)
                && ReportCenter.isBossLevel(currentLevel)) return false;
        if (Boolean.TRUE.equals(escalated)) return true;
        String who = !approver.isEmpty() ? approver : currentLevel;
        String since = !pendingSince.isEmpty() ? pendingSince : time;
        return ReportCenter.isEscalationDue(who, since, nowMillis);
    }
    /** 升级后原上级（结构化 escalated_from 优先）。 */
    String originalSuperior() {
        if (!escalatedFrom.isEmpty()) return escalatedFrom;
        return !approver.isEmpty() ? approver : currentLevel;
    }
    /** 有效待确认人：升级后为助理，否则结构化 approver/current_level。 */
    String effectiveApprover(long nowMillis) {
        if (isEscalatedToAssistant(nowMillis)) return "助理";
        return !approver.isEmpty() ? approver : currentLevel;
    }
    /** 有效当前层：升级后助理层，结构化 current_level 优先于本地推断。 */
    String effectiveCurrentLevel(long nowMillis) {
        return isEscalatedToAssistant(nowMillis) ? "助理" : currentLevel;
    }
    String escalatedDisplay(long nowMillis) {
        return isEscalatedToAssistant(nowMillis)
                ? ReportCenter.escalatedLabel(originalSuperior(), escalatedReason) : "";
    }
    /** 布尔字段兼容：true/1/yes/是；缺失返回 null（不靠猜）。 */
    static Boolean parseBool(String raw) {
        String v = clean(raw).toLowerCase(Locale.ROOT);
        if (v.isEmpty()) return null;
        if (v.equals("true") || v.equals("1") || v.equals("yes") || v.equals("是"))
            return Boolean.TRUE;
        if (v.equals("false") || v.equals("0") || v.equals("no") || v.equals("否"))
            return Boolean.FALSE;
        return null;
    }
    /**
     * 是否待补理由：结构化 awaiting_reason=true，或已决定但上级（非老板）
     * 没带理由。老板本人豁免；消息不丢，补齐才进下一层。
     */
    boolean isAwaitingReason() {
        if (ReportCenter.isBossAuthor(approver)) return false;
        if (awaitingReason) return true;
        return isDecided() && !ReportCenter.isSubstantiveReason(reason);
    }
    /** 拟决定：pending_decision 优先，其次已决定状态本身。 */
    String intendedDecision() {
        if (!pendingDecision.isEmpty()) return pendingDecision;
        return isDecided() ? status : ReportCenter.APPROVAL_APPROVED;
    }
    /** 老板待批准（红字/我的队列）：只助理提交给老板的未决事项。 */
    boolean isBossPending() {
        if (ReportCenter.isTestSyncText(key)) return false;
        if (isDecided() && !isAwaitingReason()) return false;
        if (isAwaitingReason()) return false;
        if (ReportCenter.APPROVAL_ARCHIVED.equals(status)) return false;
        // 超时升级助理不计老板红字，除非助理已提交老板（下方 assistant+老板层）。
        if (Boolean.TRUE.equals(escalated)
                && !(Boolean.TRUE.equals(assistantSubmitted)
                     && ReportCenter.isBossLevel(currentLevel))) return false;
        boolean assistant = Boolean.TRUE.equals(assistantSubmitted)
                || ReportCenter.isAssistantAuthor(submitter, 0);
        if (assistant && ReportCenter.isBossLevel(currentLevel)) return true;
        if (assistant && ReportCenter.isBossAuthor(approver)
                && !Boolean.FALSE.equals(bossPending)) return true;
        return Boolean.TRUE.equals(bossPending)
                && !Boolean.FALSE.equals(assistantSubmitted)
                && (ReportCenter.isBossLevel(currentLevel) || currentLevel.isEmpty());
    }
    /** 我的待处理队列计数（老板视角只助理提交）；下层/待补理由不计。 */
    static int countBossQueue(java.util.List<ApprovalStatus> items) {
        int n = 0;
        if (items != null) for (ApprovalStatus a : items)
            if (a != null && a.isBossPending()) n++;
        return n;
    }

    static String clean(String v) { return v == null ? "" : v.trim(); }

    /** 状态别名归一：中英文、不同命名都收敛到四值；未知返回空。 */
    static String normalizeStatus(String raw) {
        String s = clean(raw).toLowerCase(Locale.ROOT);
        if (s.isEmpty()) return "";
        if (s.equals("approved") || s.equals("approve") || s.equals("passed")
                || s.equals("pass") || s.equals("done") || s.equals("completed")
                || s.equals("confirmed") || s.equals("confirm_done")
                || s.equals("accepted") || s.equals("verified")
                || s.contains("已批准") || s.contains("批准通过") || s.contains("已通过")
                || s.contains("批准完成") || s.contains("已确认完成")
                || s.contains("确认完成") || s.contains("已确认通过")
                || s.contains("验收通过") || s.contains("已处理完"))
            return ReportCenter.APPROVAL_APPROVED;
        if (s.equals("rejected") || s.equals("reject") || s.equals("denied")
                || s.equals("failed") || s.contains("已驳回") || s.contains("驳回")
                || s.contains("不批准") || s.contains("退回整改"))
            return ReportCenter.APPROVAL_REJECTED;
        if (s.equals("archived") || s.equals("archive") || s.equals("closed")
                || s.contains("已归档") || s.contains("自动归档"))
            return ReportCenter.APPROVAL_ARCHIVED;
        if (s.equals("pending") || s.equals("waiting") || s.equals("unapproved")
                || s.equals("processing") || s.equals("in_progress")
                || s.contains("待批准") || s.contains("未批准") || s.contains("待拍板")
                || s.contains("处理中") || s.contains("未处理"))
            return ReportCenter.APPROVAL_PENDING;
        return "";
    }

    private static String pick(Map<String, Object> m, String... keys) {
        if (m == null) return "";
        for (String k : keys) {
            Object v = m.get(k);
            if (v == null) continue;
            String s = String.valueOf(v).trim();
            if (!s.isEmpty() && !"null".equalsIgnoreCase(s)) return s;
        }
        return "";
    }

    /**
     * 从一层扁平 Map 解析；key 或状态缺失返回 null（回退文字匹配）。
     * key 也可由调用方在 Map 外单独给出（对象以 key 为键的字典形态）。
     */
    static ApprovalStatus fromMap(Map<String, Object> m, String fallbackKey) {
        if (m == null) return null;
        String key = pick(m, "report_key", "reportKey", "key", "id_key",
                "message_key", "ref_key", "reference_key");
        if (key.isEmpty()) key = clean(fallbackKey);
        // 数字 id 形态：message_id / task_id 转成本机汇报 key 口径
        if (key.isEmpty()) {
            String mid = pick(m, "message_id", "msg_id");
            if (!mid.isEmpty()) key = "message:" + mid;
        }
        if (key.isEmpty()) {
            String tid = pick(m, "task_id");
            if (!tid.isEmpty()) key = "task:" + tid;
        }
        String status = pick(m, "approval_status", "status", "state",
                "decision", "decision_status", "result", "approval_state");
        Boolean assistantSubmitted = parseBool(pick(m,
                "assistant_submitted", "assistantSubmitted", "submitted_by_assistant"));
        Boolean bossPendingFlag = parseBool(pick(m,
                "boss_pending", "bossPending", "pending_boss", "awaiting_boss"));
        Boolean awaiting = parseBool(pick(m,
                "awaiting_reason", "awaitingReason", "need_reason", "needs_reason",
                "reason_required", "pending_reason"));
        String pendingDecision = pick(m,
                "pending_decision", "pendingDecision", "intended_decision",
                "proposed_decision", "tentative_decision");
        // 队列/结构化上报条目可能没写 status：有层级标记即按待确认处理。
        if (normalizeStatus(status).isEmpty()
                && (assistantSubmitted != null || bossPendingFlag != null
                    || Boolean.TRUE.equals(awaiting) || !pendingDecision.isEmpty()
                    || !pick(m, "pending_approver", "superior", "current_level",
                            "escalated").isEmpty()))
            status = ReportCenter.APPROVAL_PENDING;
        ApprovalStatus a = new ApprovalStatus(key, status,
                pick(m, "current_level", "currentLevel", "level", "layer",
                        "current_layer", "stage", "current_stage"),
                pick(m, "approver", "approver_name", "approved_by", "confirmed_by", "decided_by",
                        "handler", "current_approver", "reviewer",
                        "pending_approver", "superior", "pending_superior"),
                pick(m, "next_level", "nextLevel", "next_layer", "next_approver",
                        "next_stage", "next"),
                pick(m, "time", "updated_at", "decided_at", "approved_at",
                        "created_at", "timestamp", "at"),
                pick(m, "reason", "approval_reason", "decision_reason",
                        "note", "comment", "remark"),
                assistantSubmitted, bossPendingFlag,
                Boolean.TRUE.equals(awaiting), pendingDecision,
                pick(m, "deadline", "due_at", "timeout_at", "expire_at", "expires_at"),
                pick(m, "submitter", "submitted_by", "reporter", "from_name"),
                parseBool(pick(m, "escalated", "escalated_to_assistant",
                        "auto_escalated", "is_escalated")),
                pick(m, "escalated_from", "original_approver", "previous_approver",
                        "from_approver", "escalated_from_name"),
                pick(m, "escalation_reason", "escalated_reason", "escalate_reason"),
                pick(m, "pending_since", "queued_at", "submitted_at",
                        "escalated_at", "waiting_since"));
        return a.key.isEmpty() || a.status.isEmpty() ? null : a;
    }

    boolean isDecided() {
        return ReportCenter.APPROVAL_APPROVED.equals(status)
                || ReportCenter.APPROVAL_REJECTED.equals(status);
    }

    /** 时间可比口径：统一成 yyyy-MM-dd HH:mm:ss 前缀再字典序比较。 */
    static String comparableTime(String t) {
        String s = clean(t).replace('T', ' ');
        int plus = s.indexOf('+');
        if (plus > 0) s = s.substring(0, plus).trim();
        if (s.endsWith("Z")) s = s.substring(0, s.length() - 1).trim();
        return s.length() > 19 ? s.substring(0, 19) : s;
    }

    /** a 是否严格晚于 b；任一为空返回 false（不靠猜）。 */
    static boolean laterThan(String a, String b) {
        String x = comparableTime(a), y = comparableTime(b);
        return !x.isEmpty() && !y.isEmpty() && x.compareTo(y) > 0;
    }

    /**
     * 有效决定（approved/rejected/空）：结构化优先；
     * 本机/群文字决定明显更新时用较新的，避免批准后被旧结构化状态打回待批准。
     */
    static String effectiveDecision(ApprovalStatus structured,
                                    String groupDecision, String groupTime,
                                    String localDecision, String localTime) {
        String group = normalizeStatus(groupDecision);
        if (!ReportCenter.APPROVAL_APPROVED.equals(group)
                && !ReportCenter.APPROVAL_REJECTED.equals(group)) group = "";
        String local = normalizeStatus(localDecision);
        if (!ReportCenter.APPROVAL_APPROVED.equals(local)
                && !ReportCenter.APPROVAL_REJECTED.equals(local)) local = "";
        if (structured == null) return !group.isEmpty() ? group : local;
        // 待补理由（上级无理由拟批准/拟驳回）不算已决定，不进下一层；
        // 本机老板决定或群里补齐理由后的有效决定更新时才生效。
        if (structured.isAwaitingReason()) {
            if (!local.isEmpty() && laterThan(localTime, structured.time)) return local;
            if (!group.isEmpty() && laterThan(groupTime, structured.time)) return group;
            if (!local.isEmpty() && comparableTime(structured.time).isEmpty()) return local;
            return "";
        }
        if (structured.isDecided()) {
            // 结构化已决定：除非本机有更新的相反决定，否则以结构化为准。
            if (!local.isEmpty() && !local.equals(structured.status)
                    && laterThan(localTime, structured.time)) return local;
            return structured.status;
        }
        // 结构化仍待批准/已归档：本机或群里更新的批准立即生效。
        if (!local.isEmpty() && laterThan(localTime, structured.time)) return local;
        if (!group.isEmpty() && laterThan(groupTime, structured.time)) return group;
        // 时间缺失时本机刚点批准也要立即生效（同机操作不等待接口刷新）。
        if (!local.isEmpty() && comparableTime(structured.time).isEmpty()) return local;
        return "";
    }

    /**
     * 有效批准状态（pending/approved/rejected/archived/空），
     * 与项目框计数、记录红绿标共用同一口径。
     */
    static String effectiveState(String bucket, ApprovalStatus structured,
                                 String groupDecision, String groupTime,
                                 String localDecision, String localTime,
                                 boolean handled, boolean autoArchived) {
        String decision = effectiveDecision(structured, groupDecision, groupTime,
                localDecision, localTime);
        if (!decision.isEmpty())
            return ReportCenter.approvalState(bucket, decision, handled, autoArchived);
        if (structured != null) {
            if (structured.isAwaitingReason() && !handled && !autoArchived)
                return ReportCenter.APPROVAL_AWAITING_REASON;
            if (ReportCenter.APPROVAL_ARCHIVED.equals(structured.status))
                return ReportCenter.APPROVAL_ARCHIVED;
            if (ReportCenter.APPROVAL_PENDING.equals(structured.status)) {
                // 结构化明确待批准：即使本地归档过，也以服务器待批准为准，
                // 除非本机归档是更新的操作由调用方 handled 体现——这里保持
                // 与旧口径一致：已归档进未批准·已归档，不重复计待批准。
                if (handled || autoArchived) return ReportCenter.APPROVAL_ARCHIVED;
                return ReportCenter.APPROVAL_PENDING;
            }
        }
        return ReportCenter.approvalState(bucket, "", handled, autoArchived);
    }

    /** 卡片一行：结构化状态来源写清楚，不冒充文字匹配。 */
    String displayLine() {
        StringBuilder sb = new StringBuilder("结构化批准状态：");
        String marker = isAwaitingReason()
                ? ReportCenter.approvalMarker(ReportCenter.APPROVAL_AWAITING_REASON)
                : ReportCenter.approvalMarker(status, isBossPending(), false,
                        approver.isEmpty() ? currentLevel : approver);
        sb.append(marker.isEmpty() ? status : marker);
        if (!currentLevel.isEmpty()) sb.append(" · 当前层：").append(currentLevel);
        if (!approver.isEmpty()) sb.append(" · 批准人：").append(approver);
        if (!nextLevel.isEmpty()) sb.append(" · 下一层：").append(nextLevel);
        if (!time.isEmpty()) sb.append(" · ").append(comparableTime(time));
        if (isAwaitingReason())
            sb.append(" · ").append(ReportCenter.awaitingReasonLabel(
                    approver.isEmpty() ? currentLevel : approver, intendedDecision()));
        if (ReportCenter.isSubstantiveReason(reason))
            sb.append(" · 理由：").append(reason);
        String esc = escalatedDisplay(System.currentTimeMillis());
        if (!esc.isEmpty()) sb.append(" · ").append(esc).append(" · 当前层：助理");
        if (!deadline.isEmpty()) sb.append(" · 截止 ").append(deadline);
        return sb.toString();
    }
}
