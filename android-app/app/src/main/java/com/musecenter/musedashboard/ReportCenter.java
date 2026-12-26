package com.musecenter.musedashboard;

import java.util.Locale;

/** 汇报页纯逻辑：分类、识别、状态、筛选与排序口径。 */
final class ReportCenter {
    static final String ALL = "all";
    static final String BOSS = "boss";
    static final String DECISION = "decision";
    static final String RESULT = "result";
    static final String ASSISTANT = "assistant";
    static final String PM = "pm";
    static final String TECH = "tech";
    static final String TECH_GROUP = "techgroup";
    static final String TESTER = "tester";
    static final String UNREAD = "unread";
    static final String DONE = "done";
    static final String HIDDEN = "hidden";

    static final String[][] FILTERS = {
        {BOSS, "报告老板"},
        {DECISION, "待拍板"},
        {RESULT, "汇报结果"},
        {UNREAD, "未读"},
        {DONE, "已处理"}
    };

    static final String[][] MEMBER_CATEGORIES = {
        {ASSISTANT, "助理"},
        {PM, "项目经理"},
        {TECH, "技术部长"},
        {TECH_GROUP, "技术组"},
        {TESTER, "测试人员"},
        {HIDDEN, "不显示"}
    };

    private ReportCenter() {}
    static String clean(String v) { return v == null ? "" : v.trim(); }
    static boolean containsAny(String t, String... keys) {
        if (t == null) return false;
        for (String k : keys) if (k != null && t.contains(k)) return true;
        return false;
    }

    static String normalizeCategory(String value) {
        if (value != null) {
            for (String[] item : MEMBER_CATEGORIES) {
                if (item[0].equals(value)) return value;
            }
        }
        return TESTER;
    }

    static String categoryLabel(String category) {
        for (String[] item : MEMBER_CATEGORIES) {
            if (item[0].equals(category)) return item[1];
        }
        return "测试人员";
    }

    static String defaultCategory(int memberId, String name, String duty) {
        String n = clean(name);
        String d = clean(duty);
        if (memberId == 2 || "助理".equals(n) || "Jarvis".equalsIgnoreCase(n)
                || "小助理".equals(n) || n.contains("助理")) return ASSISTANT;
        if (memberId == 4 || "凤雏".equals(n) || d.contains("项目经理")) return PM;
        if (memberId == 3 || "卧龙".equals(n) || d.contains("技术部长")) return TECH;
        if (memberId == 5 || memberId == 6 || "颜良".equals(n) || "文丑".equals(n)
                || d.contains("技术组") || d.contains("技术") || d.contains("开发")) return TECH_GROUP;
        if (memberId == 8 || "潘凤".equals(n)
                || d.contains("测试兼检验") || d.contains("检验员")) return TESTER;
        return TESTER;
    }

    static boolean isReportText(String text) {
        String t = clean(text);
        if (t.isEmpty()) return false;
        String[] strong = {
            "汇报", "进度", "验收", "卡点", "已验证", "未验证", "实测结果",
            "任务结果", "执行结果", "测试结果", "交付", "报到", "三层监督",
            "双监督", "持久连接", "connected=true", "presence_mode=sse",
            "ack_fresh", "下一步", "已完成", "完成情况", "修复完成"
        };
        for (String key : strong) if (t.contains(key)) return true;

        boolean addressed = t.contains("老板") || t.contains("群主") || t.contains("Owner");
        String[] status = {
            "完成", "测试", "结果", "状态", "在线", "离线", "恢复", "断开",
            "问题", "失败", "通过", "阻塞", "进行中", "已处理", "待确认"
        };
        if (addressed) {
            for (String key : status) if (t.contains(key)) return true;
        }
        return false;
    }

    /** 汇报只收最终结果类：讨论过程不进汇报，带最终/汇报/验收汇总等才算。 */
    static boolean isFinalReportText(String text) {
        String t = clean(text);
        if (t.isEmpty()) return false;
        return containsAny(t, "最终", "汇报", "验收汇总", "验收结果", "测试检验",
                "检验结果", "项目进度", "进度汇报", "交付结果", "结论", "汇总结果",
                "已完成", "修复完成", "实测结果", "测试结果");
    }

    /**
     * 汇报准入（服务器 v1.5.0）：只认 channel/kind=report 或明确汇报标记；
     * channel=chat/discussion 的讨论/普通过程一律不进汇报。
     * 旧数据无 channel 时，强最终标记（汇报/验收汇总/最终结果等）算明确标记。
     */
    static boolean isReportChannel(String channel, String kind, String body, boolean markerField) {
        String c = clean(channel).toLowerCase(java.util.Locale.ROOT);
        String k = clean(kind).toLowerCase(java.util.Locale.ROOT);
        if ("report".equals(c) || "report".equals(k)) return true;
        if ("chat".equals(c) || "discussion".equals(c) || "discuss".equals(c)
                || "chat".equals(k) || "discussion".equals(k) || "discuss".equals(k)) return false;
        if (markerField) return true;
        String t = clean(body);
        return t.startsWith("[汇报]") || t.startsWith("【汇报】") || t.startsWith("汇报：")
                || t.startsWith("汇报:") || isFinalReportText(t);
    }

    static String inferStatus(String text, String sourceStatus) {
        String t = clean(text);
        String s = clean(sourceStatus).toLowerCase(Locale.ROOT);
        if ("blocked".equals(s) || "failed".equals(s)) return "卡点";
        if ("done".equals(s) || "completed".equals(s)) return "已完成";
        if (containsAny(t, "已恢复", "恢复在线", "重连成功", "已拉起", "验收通过",
                "测试通过", "已验证", "修复完成", "已完成", "全部完成", "交付完成")) {
            return "已完成";
        }
        if (containsAny(t, "卡点", "阻塞", "失败", "未通过", "离线", "断开",
                "无法", "不能", "异常", "报错", "停滞")) return "卡点";
        if (containsAny(t, "待验收", "请验收", "请老板验收", "等确认", "待确认", "需要老板定",
                "需老板定", "等分派", "待处理")) return "待验收";
        if ("doing".equals(s) || "processing".equals(s) || "assigned".equals(s)
                || containsAny(t, "进行中", "正在", "进度", "下一步", "已开始", "执行中")) {
            return "进行中";
        }
        if (containsAny(t, "完成", "通过", "交付", "恢复")) return "已完成";
        return "汇报";
    }

    static String titleOf(String text, String fallback) {
        String t = clean(text).replace('\r', '\n');
        if (t.isEmpty()) return clean(fallback).isEmpty() ? "任务汇报" : clean(fallback);
        String first = t.split("\n")[0].trim();
        first = first.replaceFirst("^[@＠][^\\s，。:：]{1,12}[\\s，。:：]*", "").trim();
        if (first.length() > 42) first = first.substring(0, 42) + "…";
        return first.isEmpty() ? "任务汇报" : first;
    }

    static String summaryOf(String text) {
        String t = sanitizeDisplayText(text).replaceAll("\\s+", " ").trim();
        if (t.length() <= 72) return t;
        return t.substring(0, 72) + "…";
    }
    /** 明显测试同步项：只认明确 test-sync / boss-*-sync-test 模式，真实事项不误删。 */
    static final java.util.regex.Pattern TEST_SYNC_PATTERN =
        java.util.regex.Pattern.compile(
            "(?i)(boss[-_](reject|approve|decision)[-_ ]sync[-_ ]test"
            + "|test[-_ ]sync|sync[-_ ]test)");
    static boolean isTestSyncText(String text) {
        return text != null && TEST_SYNC_PATTERN.matcher(text).find();
    }
    /**
     * 测试残留判定：key/title 含明确测试同步模式即过滤；
     * 正文只认 key=/approval_key= 指向测试项，避免真实汇报正文提到
     * 测试名（如汇报修复该残留）被误删。
     */
    static boolean isTestSyncItem(String key, String title, String body) {
        if (isTestSyncText(key) || isTestSyncText(title)) return true;
        String b = clean(body);
        if (b.isEmpty()) return false;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
            "(?i)(?:汇报key|approval_key|report_key|key)\\s*[:=]\\s*([^\\s，。；;）)\\]]+)")
            .matcher(b);
        while (m.find()) if (isTestSyncText(m.group(1))) return true;
        return false;
    }
    /**
     * 卡片展示文本清洗：key/approval_key/report_key/hash/id 等内部字段
     * 一律不外露（展开详情同样清洗），提交标记也不占卡片正文。
     */
    static String sanitizeDisplayText(String text) {
        String t = text == null ? "" : text;
        t = t.replace("【助理已批准提交老板】", "").replace("[助理已批准提交老板]", "")
             .replace("【助理上报老板】", "").replace("[助理上报老板]", "")
             .replace("【重大事项】", "").replace("[重大事项]", "");
        t = t.replaceAll("(?i)[（(]?\\s*(?:汇报key|approval_key|report_key|key|hash|token_hash"
                + "|message_id|task_id|session_id|member_id|id)\\s*[:=]\\s*[^\\s，。；;）)\\]]+[）)]?",
                "");
        StringBuilder out = new StringBuilder();
        for (String line : t.split("\n", -1)) {
            String l = line.trim();
            if (l.isEmpty()) continue;
            if (out.length() > 0) out.append('\n');
            out.append(l);
        }
        return out.toString().trim();
    }
    /** 卡片标题：清洗内部字段；标题本身是测试/key 残留时用中性标题。 */
    static String displayTitle(String title, String body) {
        String t = sanitizeDisplayText(titleOf(title, ""))
                .replaceAll("\\s*#\\d+\\s*", " ").trim();
        if (t.isEmpty() || isTestSyncText(t)) {
            String b = sanitizeDisplayText(body);
            t = b.isEmpty() ? "助理提交事项" : titleOf(b, "助理提交事项");
        }
        return isTestSyncText(t) ? "助理提交事项" : t;
    }
    /** 真实未读：已读/已处理/已决定/自动归档/历史补齐/测试项都不算。 */
    static boolean isRealUnread(boolean read, boolean handled, boolean decided,
                                boolean autoArchived, boolean backfill, boolean testItem) {
        return !read && !handled && !decided && !autoArchived && !backfill && !testItem;
    }
    /**
     * 卡片单一状态文案（互斥）：已处理完 > 待补理由 > 待老板拍板 >
     * 待上级确认 > 处理中/未处理。待补理由绝不与待老板同时出现。
     */
    static String displayStatusLabel(String approvalState, boolean bossPending,
                                     boolean awaitingReason, String confirmer,
                                     boolean handled, boolean autoArchived,
                                     String decision, String processingState) {
        String dec = clean(decision);
        if (handled || autoArchived || APPROVAL_APPROVED.equals(dec)
                || APPROVAL_REJECTED.equals(dec)
                || APPROVAL_ARCHIVED.equals(clean(approvalState))
                || APPROVAL_APPROVED.equals(clean(approvalState))
                || APPROVAL_REJECTED.equals(clean(approvalState)))
            return "已处理完";
        if (awaitingReason || APPROVAL_AWAITING_REASON.equals(clean(approvalState))) {
            String who = clean(confirmer);
            return who.isEmpty() || "老板".equals(who)
                    ? "待补理由" : "待补理由（待" + who + "补）";
        }
        if (bossPending) return "待老板拍板";
        if (APPROVAL_PENDING.equals(clean(approvalState))) {
            String who = clean(confirmer);
            return who.isEmpty() ? "待上级确认" : "待" + who + "确认";
        }
        String ps = clean(processingState);
        return ps.isEmpty() ? "未处理" : ps;
    }
    /**
     * 老板批准/驳回按钮资格：待拍板列表成员必须同时满足，
     * 无按钮的卡（待补理由/下层/已决定/归档/测试）不进待拍板。
     */
    static boolean bossDecisionCardEligible(String bucket, String approvalState,
                                            boolean eligibleRaw, boolean handled,
                                            boolean autoArchived, boolean testItem,
                                            boolean awaitingReason) {
        return DECISION.equals(bucket)
                && APPROVAL_PENDING.equals(clean(approvalState))
                && eligibleRaw && !handled && !autoArchived
                && !testItem && !awaitingReason;
    }

    /** 正文去重：标题已单独显示，正文不再重复首行/标题前缀。 */
    static String bodyWithoutTitle(String title, String body) {
        String b = body == null ? "" : body.trim();
        String t = clean(title).replace("…", "").trim();
        if (!t.isEmpty() && b.startsWith(t)) b = b.substring(t.length()).trim();
        int nl = b.indexOf('\n');
        if (nl > 0) {
            String first = b.substring(0, nl).trim();
            if (!t.isEmpty() && (first.startsWith(t) || t.startsWith(first)))
                b = b.substring(nl + 1).trim();
        }
        return b;
    }
    static boolean matchesFilter(String filter, String category, boolean read, boolean handled) {
        return matchesFilter(filter, category, read, handled, false);
    }

    static boolean matchesFilter(String filter, String category, boolean read, boolean handled,
                                 boolean bossReport) {
        return matchesFilter(filter, category, read, handled, bossReport ? BOSS : RESULT);
    }

    static boolean matchesFilter(String filter, String category, boolean read, boolean handled, String bucket) {
        return matchesFilter(filter, category, read, handled, bucket, false, false, false);
    }
    /**
     * 列表口径（与计数同一数据源）：待拍板是报告老板子集，报告老板列表
     * 含待拍板；已归档只进已处理；已决定进已处理且不算未读（仍可在
     * 汇报结果看记录）；测试项不进任何汇报列表。
     */
    static boolean matchesFilter(String filter, String category, boolean read, boolean handled,
                                 String bucket, boolean decided, boolean testItem,
                                 boolean backfill) {
        String f = filter == null ? BOSS : filter;
        if (HIDDEN.equals(category) || testItem) return false;
        if (ALL.equals(f)) return true;
        if (handled && (BOSS.equals(f) || DECISION.equals(f) || RESULT.equals(f))) return false;
        if (BOSS.equals(f)) return BOSS.equals(bucket) || DECISION.equals(bucket);
        if (DECISION.equals(f) || RESULT.equals(f)) return f.equals(bucket);
        if (UNREAD.equals(f))
            return isRealUnread(read, handled, decided, false, backfill, testItem);
        if (DONE.equals(f)) return handled || decided;
        return f.equals(category);
    }
    static boolean isBossReportText(String text) {
        String t = clean(text); if (t.isEmpty()) return false;
        String lower = t.toLowerCase(Locale.ROOT);
        return t.contains("@老板") || t.contains("＠老板") || t.contains("@群主") || t.contains("＠群主")
            || lower.contains("@owner") || lower.contains("＠owner")
            || containsAny(t, "报告老板", "报告群主", "向老板汇报", "向群主汇报", "请老板拍板", "请群主拍板",
                "老板拍板", "群主拍板", "请老板确认", "请群主确认", "需要老板定", "需老板定", "[报告老板]", "【报告老板】");
    }
    static boolean isDecisionText(String text) {
        String t = clean(text); if (t.isEmpty()) return false;
        return containsAny(t, "待拍板", "请老板拍板", "请群主拍板", "老板拍板", "群主拍板", "请老板决定", "请群主决定",
            "需要老板决定", "需要老板定", "需老板定", "请老板批准", "请群主批准", "老板批准", "是否批准", "请批准",
            "请老板选择", "请群主选择", "老板选", "选哪个", "选哪一个", "请老板确认", "请群主确认", "是否同意",
            "同意吗", "可以吗老板", "老板定一下", "群主定一下", "等老板定", "等群主定");
    }
    static boolean isResultText(String text, String status) {
        String t = clean(text), st = clean(status);
        if (isFinalReportText(t)) return true;
        if (containsAny(st, "已完成", "卡点", "待验收", "进行中")
                && containsAny(t, "结果", "进度", "验收", "测试", "完成", "卡点", "交付")) return true;
        return containsAny(t, "进度状态", "执行结果", "任务结果", "测试结果", "验收结果", "最终结果", "汇总结果", "交付结果", "修复完成", "已完成");
    }
    static String bucketOf(String text, String status, boolean bossReport) {
        if (isDecisionText(text)) return DECISION;
        if (isResultText(text, status)) return RESULT;
        if (bossReport || isBossReportText(text)) return BOSS;
        return RESULT;
    }
    static final String JUDGMENT_PENDING = "待助理判断：是否可执行、原因、风险、建议批准或驳回，判断后再拍板。";
    static String assistantJudgmentOf(String text) {
        String t = text == null ? "" : text.trim();
        String[] marks = {"【助理判断】", "[助理判断]", "助理判断：", "助理判断:"};
        int best = -1, bestLen = 0;
        for (String m : marks) { int i = t.lastIndexOf(m); if (i > best) { best = i; bestLen = m.length(); } }
        return best < 0 ? "" : t.substring(best + bestLen).trim();
    }
    static String assistantJudgmentDisplay(String text) {
        String j = assistantJudgmentOf(text); return j.isEmpty() ? JUDGMENT_PENDING : j;
    }
    static boolean needsAssistantJudgment(String bucket) { return DECISION.equals(bucket) || RESULT.equals(bucket); }
    /** 助理本人作者（成员ID 2 / 助理 / Jarvis）。 */
    static boolean isAssistantAuthor(String name, int memberId) {
        String n = clean(name);
        return memberId == 2 || n.contains("助理") || "Jarvis".equalsIgnoreCase(n);
    }
    /**
     * 成员普通说话/汇报结果末尾不加助理判断：成员预填的【助理判断】段不显示、不算数，
     * 直接从正文剥掉；只有助理本人写的才保留。
     */
    static String stripPrefilledJudgment(String body, String name, int memberId) {
        String t = body == null ? "" : body;
        if (isAssistantAuthor(name, memberId)) return t;
        String[] marks = {"【助理判断】", "[助理判断]", "助理判断：", "助理判断:"};
        int best = -1;
        for (String m : marks) { int i = t.indexOf(m); if (i >= 0 && (best < 0 || i < best)) best = i; }
        return best < 0 ? t : t.substring(0, best).trim();
    }
    /**
     * 助理判断只在助理问老板/老板批准拍板时显示：即助理已批准提交老板的
     * 重大事项待拍板卡。成员普通汇报、汇报结果、下层处理中都不显示，
     * 也不显示“待助理判断”占位。
     */
    static boolean showAssistantJudgment(String bucket, String name, String body) {
        return DECISION.equals(bucket) && bossDecisionEligible(name, body);
    }
    /** 已知成员名（层层上报链）：颜良/文丑→卧龙→凤雏→助理→老板，潘凤直属凤雏/助理。 */
    static final String[] CHAIN_NAMES = {"颜良", "文丑", "潘凤", "卧龙", "凤雏", "助理", "老板"};
    static boolean isBossAuthor(String name) {
        String n = clean(name);
        return "老板".equals(n) || "群主".equals(n) || "Owner".equalsIgnoreCase(n);
    }
    /** 剔除请求/建议/未定表述，避免把“建议批准入卷/已批准层级：暂无”误判成已批准。 */
    static String stripNonDecisionPhrases(String t) {
        return clean(t)
                .replaceAll("已批准层级\\s*[:：][^；;。\\n，,]*", "")
                .replace("已批准层级", "")
                .replace("建议批准", "").replace("请批准", "").replace("是否批准", "")
                .replace("待批准", "").replace("未批准", "").replace("批准后", "")
                .replace("建议驳回", "").replace("请驳回", "").replace("是否驳回", "")
                .replace("待驳回", "").replace("未驳回", "")
                .replace("请确认", "").replace("待确认", "").replace("是否确认", "")
                .replace("等确认", "").replace("请验收", "").replace("待验收", "");
    }
    /**
     * 群里批准/驳回消息识别（v2.9.15）：只认明确已批准/已驳回表述，
     * 建议批准/请批准/待批准/未批准/已批准层级暂无不算。
     * 带【类型：汇报结果】/【助理判断】的正文不再一律排除：明确写已批准并
     * 点名下级或引用消息（如凤雏“已批准卧龙消息815”）就是批准记录；
     * 只是汇报里提到已批准层级/建议批准的仍不算。
     */
    static String approvalDecisionOf(String body) {
        String t = clean(body);
        if (t.isEmpty()) return "";
        String u = stripNonDecisionPhrases(t);
        boolean reportBody = containsAny(t, "【助理判断】", "[助理判断]",
                "类型：汇报结果", "类型:汇报结果", "【汇报结果】", "[汇报结果]");
        if (reportBody) {
            // 汇报正文里必须是“已批准/已驳回 + 点名下级或引用消息”的明确记录，
            // 助理提交老板时罗列的既往层级、判断里的建议都不算本条已决定。
            if (containsAny(u, "【汇报驳回", "【驳回")
                    || explicitRecordDecision(u, "已驳回") || explicitRecordDecision(u, "驳回"))
                return "rejected";
            if (containsAny(u, "【本层批准", "【批准", "【已批准")
                    || explicitRecordDecision(u, "已批准")
                    || explicitRecordDecision(u, "批准通过"))
                return "approved";
            return "";
        }
        if (containsAny(u, "【汇报驳回", "【驳回", "已驳回", "驳回退回", "不批准", "驳回。", "驳回："))
            return "rejected";
        // 上级批准/确认完成都算已处理完：执行完成+上级确认后不再处理中待确认。
        if (containsAny(u, "【本层批准", "【批准", "【已批准", "已批准", "批准通过",
                "本层批准", "同意批准", "批准入", "批准进下一层", "批准完成",
                "批准。", "批准：", "批准:", "同意。", "同意：",
                "已确认完成", "确认完成", "已确认通过", "确认通过", "验收通过",
                "已验收", "确认无误", "复测通过", "双同意", "已处理完", "处理完成"))
            return "approved";
        return "";
    }
    /** “已批准卧龙/已批准消息815/卧龙消息815已批准”式明确记录（动词紧邻点名或引用）。 */
    static boolean explicitRecordDecision(String u, String verb) {
        int from = 0;
        while (true) {
            int i = u.indexOf(verb, from);
            if (i < 0) return false;
            String after = u.substring(i + verb.length(),
                    Math.min(u.length(), i + verb.length() + 16));
            String before = u.substring(Math.max(0, i - 16), i);
            for (String n : CHAIN_NAMES)
                if (after.contains(n) || before.contains(n)) return true;
            if (after.contains("消息") || before.contains("消息")
                    || after.contains("汇报key=") || before.contains("汇报key="))
                return true;
            from = i + verb.length();
        }
    }
    /** 批准记录点名的下级（作者本人除外），无则空。 */
    static String approvalTargetName(String author, String body) {
        String t = stripNonDecisionPhrases(body), a = clean(author);
        for (String verb : new String[]{"已批准", "已驳回", "批准通过", "已验收", "确认完成", "驳回"}) {
            int from = 0;
            while (true) {
                int i = t.indexOf(verb, from);
                if (i < 0) break;
                String around = t.substring(Math.max(0, i - 16),
                        Math.min(t.length(), i + verb.length() + 16));
                for (String n : CHAIN_NAMES)
                    if (!n.equals(a) && around.contains(n)) return n;
                from = i + verb.length();
            }
        }
        return "";
    }
    /** 引用的消息 id 列表（消息815 / 消息 #815 / message:815）。 */
    static java.util.List<Long> referencedMessageIds(String body) {
        java.util.List<Long> out = new java.util.ArrayList<>();
        String t = clean(body);
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:消息\\s*#?|message\\s*[:：#]\\s*)(\\d+)").matcher(t);
        while (m.find()) {
            try {
                long id = Long.parseLong(m.group(1));
                if (!out.contains(id)) out.add(id);
            } catch (Exception ignored) {}
        }
        return out;
    }
    /**
     * 批准/驳回理由提取：理由/原因/依据/备注/审核意见等标注段，
     * 或“因为…”、证据+风险/结果的审核依据。无/暂无不算理由。
     */
    static String approvalReasonOf(String body) {
        String t = clean(body);
        if (t.isEmpty()) return "";
        String[] labels = {"批准理由", "驳回理由", "驳回原因", "理由", "原因",
                "依据", "审核意见", "批准意见", "驳回意见", "备注"};
        for (String label : labels) {
            int from = 0;
            while (true) {
                int i = t.indexOf(label, from);
                if (i < 0) break;
                int j = i + label.length();
                while (j < t.length() && " :：=、".indexOf(t.charAt(j)) >= 0) j++;
                int end = j;
                while (end < t.length() && "；;\n".indexOf(t.charAt(end)) < 0
                        && !t.startsWith("（汇报key=", end)
                        && !t.startsWith("(汇报key=", end)) end++;
                String seg = t.substring(j, end).trim()
                        .replaceAll("[。．.]+$", "").trim();
                String firstSentence = seg.split("[。．.]")[0].trim();
                if (isSubstantiveReason(firstSentence)
                        && isSubstantiveReason(seg)) return seg;
                from = i + label.length();
            }
        }
        int bi = t.indexOf("因为");
        if (bi >= 0) {
            String seg = t.substring(bi + 2).trim();
            int end = seg.length();
            for (char c : new char[]{'；', ';', '\n'}) {
                int k = seg.indexOf(c);
                if (k >= 0 && k < end) end = k;
            }
            seg = seg.substring(0, end).trim().replaceAll("[。．.]+$", "").trim();
            if (seg.length() >= 4 && isSubstantiveReason(seg)) return seg;
        }
        if (t.contains("证据") && containsAny(t, "风险", "结果", "实测", "验收"))
            return "证据/风险/结果已审核（正文依据）";
        return "";
    }
    static boolean isSubstantiveReason(String reason) {
        String r = clean(reason).replaceAll("[。．.，,、；;：:]+$", "").trim();
        return r.length() >= 2 && !"无".equals(r) && !"暂无".equals(r)
                && !"没有".equals(r) && !"-".equals(r) && !"待补".equals(r)
                && !"待补充".equals(r);
    }
    /**
     * 是否批准记录本身：明确已批准/已驳回并点名下级或引用消息/key。
     * 助理已批准提交老板待拍板的不是批准记录（仍待老板拍板）；
     * 成员汇报自己完成/测试通过也不是批准记录。
     */
    static boolean isApprovalRecord(String name, String body) {
        String t = clean(body);
        if (approvalDecisionOf(t).isEmpty()) return false;
        if (bossDecisionEligible(name, t)) return false;
        if (containsAny(t, "【本层批准", "【汇报驳回", "【批准", "【已批准", "【驳回"))
            return true;
        if (!referencedReportKey(t).isEmpty()) return true;
        if (!referencedMessageIds(t).isEmpty()
                && explicitRecordDecision(stripNonDecisionPhrases(t),
                        "approved".equals(approvalDecisionOf(t)) ? "已批准" : "已驳回"))
            return true;
        String target = approvalTargetName(name, t);
        return !target.isEmpty() && !isBossAuthor(target);
    }
    /**
     * 有效批准决定：除老板本人外，上级批准/驳回必须带理由；
     * 无理由不算已批准/已驳回（存待补理由，见 awaitingReasonDecision），
     * 消息不丢、补齐理由才进下一层。老板批准理由可选。
     */
    static String validApprovalDecision(String name, String body) {
        String dec = approvalDecisionOf(body);
        if (dec.isEmpty()) return "";
        if (isBossAuthor(name)) return dec;
        return approvalReasonOf(body).isEmpty() ? "" : dec;
    }
    /** 拟批准/拟驳回但缺理由（老板豁免）：approved/rejected/空。 */
    static String awaitingReasonDecision(String name, String body) {
        String dec = approvalDecisionOf(body);
        if (dec.isEmpty() || isBossAuthor(name)) return "";
        return approvalReasonOf(body).isEmpty() ? dec : "";
    }
    /** 本条自身作为批准记录的有效决定（无理由返回空，走待补理由）。 */
    static String ownApprovalDecision(String name, String body) {
        return isApprovalRecord(name, body) ? validApprovalDecision(name, body) : "";
    }
    /** 本条自身作为批准记录但缺理由时的拟决定。 */
    static String ownAwaitingReasonDecision(String name, String body) {
        return isApprovalRecord(name, body) ? awaitingReasonDecision(name, body) : "";
    }
    /** 待补理由卡片标记：谁拟批准/拟驳回、等谁补理由。 */
    static String awaitingReasonLabel(String who, String pendingDecision) {
        String w = clean(who).isEmpty() ? "上级" : clean(who);
        String what = "rejected".equals(clean(pendingDecision)) ? "拟驳回" : "拟批准";
        return "⏳ 待补理由（" + w + what + "，补齐理由才进下一层）";
    }
    /** 批准消息引用的汇报 key（软件批准消息带 汇报key=message:123）。 */
    static String referencedReportKey(String body) {
        String t = clean(body);
        int i = t.indexOf("汇报key=");
        if (i < 0) return "";
        String rest = t.substring(i + "汇报key=".length());
        int end = 0;
        while (end < rest.length()) {
            char c = rest.charAt(end);
            if (Character.isLetterOrDigit(c) || c == ':' || c == '-' || c == '_') end++;
            else break;
        }
        return rest.substring(0, end);
    }
    /**
     * 无 key 的群批准是否指向某条汇报：批准消息点名汇报人且引用其标题片段，
     * 或带汇报 key 精确匹配。避免把对别人的批准误同步到这条。
     */
    static boolean approvalAppliesTo(String approvalBody, String itemKey,
                                     String itemName, String itemTitle) {
        String ref = referencedReportKey(approvalBody);
        if (!ref.isEmpty()) return ref.equals(clean(itemKey));
        for (long mid : referencedMessageIds(approvalBody))
            if (("message:" + mid).equals(clean(itemKey))) return true;
        String t = clean(approvalBody), n = clean(itemName), title = clean(itemTitle).replace("…", "");
        if (n.isEmpty() || !t.contains(n)) return false;
        // 标题引用长短不一：从 14 字逐段缩到 6 字，任一前缀命中即算引用了该事项。
        for (int len = Math.min(14, title.length()); len >= 6; len--)
            if (t.contains(title.substring(0, len))) return true;
        return title.length() >= 4 && title.length() < 6 && t.contains(title);
    }

    /**
     * 汇报处理状态统一口径：执行状态与审批状态分开写，避免把“待当前层确认”
     * 误写成“当前层处理中”。state 只取未处理 / 处理中 / 已处理完三值，
     * 卡片与按钮共用同一结果，保证一致。
     */
    static final class Processing {
        final String state;       // 未处理 / 处理中 / 已处理完
        final String detail;      // 状态说明（谁在做什么、等谁）
        final String handler;     // 当前处理人
        final String confirmer;   // 待确认人（无则空）
        final String nextLayer;   // 下一层
        final String buttonLabel; // 与卡片状态一致的按钮文案
        Processing(String state, String detail, String handler, String confirmer,
                   String nextLayer, String buttonLabel) {
            this.state = state; this.detail = detail; this.handler = handler;
            this.confirmer = confirmer; this.nextLayer = nextLayer; this.buttonLabel = buttonLabel;
        }
        /** 折叠卡压缩行（2 行内）：当前层→下一层 · 状态 · 待确认人。 */
        String compactLine(DecisionChain.Route route) {
            StringBuilder sb = new StringBuilder();
            sb.append(route.level).append(" → ").append(nextLayer);
            sb.append(" · ").append(state);
            if (!confirmer.isEmpty()) sb.append(" · 待").append(confirmer).append("确认");
            else if (!handler.isEmpty()) sb.append(" · ").append(handler);
            return sb.toString();
        }
        String cardLine(DecisionChain.Route route, String approvedLevels) {
            StringBuilder sb = new StringBuilder();
            sb.append("当前层：").append(route.level);
            sb.append("\n处理状态：").append(state).append("（").append(detail).append("）");
            sb.append("\n处理人：").append(handler);
            if (!confirmer.isEmpty()) sb.append(" · 待确认：").append(confirmer);
            sb.append("\n下一层：").append(nextLayer);
            sb.append("\n已批准层级：")
              .append(approvedLevels == null || approvedLevels.isEmpty() ? "暂无" : approvedLevels);
            if (!"已处理完".equals(state))
                sb.append("\n不能跳级：当前层批准后才进下一层，未经助理批准不进老板待拍板");
            return sb.toString();
        }
    }

    static Processing processingOf(String status, String decision, boolean handled,
                                   boolean autoArchived, DecisionChain.Route route,
                                   String submitter) {
        String st = clean(status), dec = clean(decision);
        String who = clean(submitter).isEmpty() ? route.submitter : clean(submitter);
        if (autoArchived)
            return new Processing("已处理完", "旧报告已自动归档，不需要老板同意",
                "系统自动归档", "", "无（已归档）", "已处理完·已自动归档");
        if (handled)
            return new Processing("已处理完", "已归档", "已归档", "",
                "无（已归档）", "已处理完·已归档");
        if ("approved".equals(dec))
            return new Processing("已处理完",
                "执行完成，" + route.approver + "已批准/确认完成",
                route.approver, "", route.nextApprover(), "已处理完·已确认完成");
        if ("rejected".equals(dec))
            return new Processing("已处理完", route.approver + "已驳回，退回整改", route.approver, "",
                who + "整改后重新逐级上报", "已处理完·已驳回");
        if ("进行中".equals(st))
            return new Processing("处理中", who + "执行中，待" + route.approver + "确认",
                who + "（执行）", route.approver, route.nextApprover(),
                "处理中·待" + route.approver + "确认");
        if ("已完成".equals(st))
            return new Processing("处理中", who + "执行完成，待" + route.approver + "批准/确认（尚未确认完成）",
                who + "（执行已完成）", route.approver, route.nextApprover(),
                "处理中·待" + route.approver + "确认");
        if ("卡点".equals(st))
            return new Processing("处理中", who + "执行卡点，待" + route.approver + "处理",
                who + "（执行卡点）", route.approver, route.nextApprover(),
                "处理中·待" + route.approver + "处理");
        // 待验收 / 汇报 / 其他：当前层还没处理，明说未处理，不冒充处理中。
        return new Processing("未处理", "待" + route.approver + "处理",
            route.approver, "", route.nextApprover(),
            "未处理·待" + route.approver + "处理");
    }
    /**
     * 批准记录本身的处理状态：本层已批准/已驳回（带理由才算），
     * 不显示未批准；下一层确认是后续层的事，记录本身已处理完。
     * 无理由拟批准/拟驳回显示待补理由，不算已批准、不进下一层。
     */
    static Processing processingOfRecord(String author, String recordDecision,
                                         String awaitingDecision, DecisionChain.Route route) {
        String who = clean(author).isEmpty() ? route.approver : clean(author);
        if (!clean(awaitingDecision).isEmpty())
            return new Processing("待补理由",
                awaitingReasonLabel(who, awaitingDecision) + "；消息保留，补齐才进下一层",
                who + "（待补理由）", who, route.nextApprover(),
                awaitingReasonLabel(who, awaitingDecision));
        if ("rejected".equals(clean(recordDecision)))
            return new Processing("已处理完", who + "本层已驳回（带理由），退回整改",
                who, "", "整改后重新逐级上报", "✕ 已驳回（本层）");
        return new Processing("已处理完",
            who + "本层已批准（带理由），记录已同步目标，待下一层确认",
            who, "", route.nextApprover(), "✓ 已批准（本层）");
    }
    /** 当前层是否为老板层（结构化 current_level 优先口径）。 */
    static boolean isBossLevel(String level) {
        String l = clean(level);
        return l.contains("老板") || l.contains("群主") || l.startsWith("L4")
                || l.contains("L4 ");
    }
    /**
     * 老板待批准（红字）口径：只有助理提交给老板的未决事项才算——
     * 本地 bossDecisionEligible，或结构化 assistant_submitted=true 且
     * current_level=老板，或结构化 boss_pending=true 且非明确非助理提交。
     * 下层（待卧龙/凤雏/助理确认）一律不进老板待批准。
     */
    static boolean isBossPendingItem(String name, String body, Boolean assistantSubmitted,
                                     Boolean bossPendingFlag, String currentLevel) {
        if (bossDecisionEligible(name, body)) return true;
        if (Boolean.TRUE.equals(assistantSubmitted) && isBossLevel(currentLevel)) return true;
        return Boolean.TRUE.equals(bossPendingFlag)
                && !Boolean.FALSE.equals(assistantSubmitted)
                && (isBossLevel(currentLevel) || clean(currentLevel).isEmpty());
    }
    /** 待拍板桶口径：只助理提交进待拍板；已决定/归档移出；下层不进。 */
    static String effectiveBucketFor(String bucket, String decision, boolean autoArchived,
                                     boolean bossPendingEligible) {
        return effectiveBucketFor(bucket, decision, autoArchived,
                bossPendingEligible, false, false, false);
    }
    /**
     * 待拍板资格完整口径：待补理由归上级补齐、不进老板待拍板；
     * 已归档/测试项不进待拍板。这样待拍板列表里每张卡都有批准/驳回按钮。
     */
    static String effectiveBucketFor(String bucket, String decision, boolean autoArchived,
                                     boolean bossPendingEligible, boolean awaitingReason,
                                     boolean handled, boolean testItem) {
        if (autoArchived || handled || testItem || awaitingReason) return RESULT;
        String dec = clean(decision);
        if ("approved".equals(dec) || "rejected".equals(dec))
            return DECISION.equals(bucket) ? RESULT : bucket;
        if (bossPendingEligible) return DECISION;
        if (DECISION.equals(bucket)) return RESULT;
        return bucket;
    }
    // ---------- 结构化上报（v2.9.15） ----------
    /** 成员结构化上报：服务器定上级，上级必须批准/驳回，不乱堆老板。 */
    static final class StructuredReport {
        final String key, superior, submitter, level, deadline;
        StructuredReport(String key, String superior, String submitter,
                         String level, String deadline) {
            this.key = clean(key); this.superior = clean(superior);
            this.submitter = clean(submitter); this.level = clean(level);
            this.deadline = clean(deadline);
        }
        boolean hasSuperior() { return !superior.isEmpty(); }
        /** 老板视角是否待拍板：只助理提交给老板才算，成员直报老板不堆老板。 */
        boolean bossPendingFor(String author) {
            return isBossAuthor(superior)
                    && (isAssistantAuthor(author, 0) || isAssistantAuthor(submitter, 0));
        }
        String pendingLabel(String author) {
            if (!hasSuperior()) return "待服务器定上级";
            if (isBossAuthor(superior) && !bossPendingFor(author))
                return "待助理分流（非助理提交，不进老板待拍板）";
            return "待" + superior + "处理";
        }
    }
    static boolean isStructuredReportText(String body) {
        String t = clean(body);
        return containsAny(t, "【结构化上报】", "[结构化上报]",
                "类型：结构化上报", "类型:结构化上报", "结构化上报：", "结构化上报:");
    }
    private static String fieldValue(String t, String... labels) {
        for (String label : labels) {
            int i = t.indexOf(label);
            if (i < 0) continue;
            int j = i + label.length();
            while (j < t.length() && " :：=、".indexOf(t.charAt(j)) >= 0) j++;
            int end = j;
            while (end < t.length() && "；;，,。\n】]".indexOf(t.charAt(end)) < 0) end++;
            String v = t.substring(j, end).trim();
            if (!v.isEmpty()) return v;
        }
        return "";
    }
    private static String knownNameIn(String segment) {
        String seg = clean(segment);
        int best = -1; String hit = "";
        for (String n : CHAIN_NAMES) {
            int i = seg.indexOf(n);
            if (i >= 0 && (best < 0 || i < best)) { best = i; hit = n; }
        }
        return hit;
    }
    /** 解析【结构化上报】key/待处理上级/当前层/截止；非结构化返回 null。 */
    static StructuredReport parseStructuredReport(String body) {
        String t = clean(body);
        if (!isStructuredReportText(t)) return null;
        String key = referencedReportKey(t);
        if (key.isEmpty()) key = fieldValue(t, "上报key", "report_key", "key");
        if (key.isEmpty()) {
            java.util.List<Long> ids = referencedMessageIds(t);
            if (!ids.isEmpty()) key = "message:" + ids.get(0);
        }
        String superior = knownNameIn(fieldValue(t,
                "待处理上级", "待处理人", "上级", "superior", "pending_approver", "approver"));
        if (superior.isEmpty())
            superior = knownNameIn(fieldValue(t, "待处理", "当前层", "current_level"));
        String submitter = knownNameIn(fieldValue(t, "提交人", "上报人", "submitter"));
        String level = fieldValue(t, "当前层", "current_level", "层级");
        String deadline = fieldValue(t, "截止时间", "截止", "超时时间", "deadline", "due_at", "timeout_at");
        return new StructuredReport(key, superior, submitter, level, deadline);
    }
    /** 截止时间是否已过（北京时间 yyyy-MM-dd HH:mm[:ss] 或日期）；解析不了不红标。 */
    static boolean isOverdueDeadline(String deadline, long nowMillis) {
        String d = clean(deadline).replace('T', ' ');
        if (d.isEmpty()) return false;
        String[] patterns = {"yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy-MM-dd"};
        for (String pat : patterns) {
            try {
                java.text.SimpleDateFormat f =
                        new java.text.SimpleDateFormat(pat, Locale.ROOT);
                f.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
                f.setLenient(false);
                long at = f.parse(d.length() > pat.length() ? d.substring(0, pat.length()) : d)
                        .getTime();
                if ("yyyy-MM-dd".equals(pat)) at += 24L * 3600 * 1000 - 1;
                return nowMillis > at;
            } catch (Exception ignored) {}
        }
        return false;
    }
    /** 上级超时自动升级助理时限：10 分钟未批准/驳回进助理。 */
    static final long ESCALATION_MINUTES = 10;
    /** 时间字符串转毫秒（北京时间）；解析不了返回 -1。 */
    static long parseBeijingMillis(String time) {
        String d = clean(time).replace('T', ' ');
        if (d.isEmpty()) return -1;
        int plus = d.indexOf('+');
        if (plus > 0) d = d.substring(0, plus).trim();
        if (d.endsWith("Z")) d = d.substring(0, d.length() - 1).trim();
        String[] patterns = {"yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy-MM-dd"};
        for (String pat : patterns) {
            try {
                java.text.SimpleDateFormat f =
                        new java.text.SimpleDateFormat(pat, Locale.ROOT);
                f.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
                f.setLenient(false);
                return f.parse(d.length() > pat.length()
                        ? d.substring(0, pat.length()) : d).getTime();
            } catch (Exception ignored) {}
        }
        return -1;
    }
    /**
     * 是否到期自动升级助理：待处理上级不是助理/老板、且自上报/入队起
     * 超过 10 分钟仍未批准/驳回。助理层本身不再升级，老板层不升级。
     */
    static boolean isEscalationDue(String superior, String sinceTime, long nowMillis) {
        String who = clean(superior);
        if (who.isEmpty() || who.contains("助理") || isBossAuthor(who)) return false;
        long since = parseBeijingMillis(sinceTime);
        return since > 0 && nowMillis - since > ESCALATION_MINUTES * 60L * 1000L;
    }
    /** 升级卡片文案：原待谁 + 原因；当前层变为助理。 */
    static String escalatedLabel(String originalSuperior, String reason) {
        String who = clean(originalSuperior).isEmpty() ? "上级" : clean(originalSuperior);
        String why = clean(reason).isEmpty()
                ? ESCALATION_MINUTES + "分钟未批准/驳回" : clean(reason);
        return "⏰ 已超时升级助理（原待" + who + " · " + why + "）";
    }
    /** 结构化上报卡片一行：待谁处理 + 超时红标文案（调用方上红）。 */
    static String structuredReportLine(StructuredReport sr, String author, long nowMillis) {
        if (sr == null) return "";
        StringBuilder sb = new StringBuilder("🧾 结构化上报 · ").append(sr.pendingLabel(author));
        if (!sr.deadline.isEmpty()) {
            sb.append(" · 截止 ").append(sr.deadline);
            if (isOverdueDeadline(sr.deadline, nowMillis)) sb.append(" · ⚠ 已超时");
        }
        return sb.toString();
    }
    /** 结构化上报行（带升级）：到期未批显示升级助理，当前层助理。 */
    static String structuredReportLine(StructuredReport sr, String author,
                                       long nowMillis, String sinceTime,
                                       boolean escalatedFlag, String escalatedReason) {
        if (sr == null) return "";
        boolean escalated = escalatedFlag
                || isEscalationDue(sr.superior, sinceTime, nowMillis);
        if (!escalated) return structuredReportLine(sr, author, nowMillis);
        StringBuilder sb = new StringBuilder("🧾 结构化上报 · ")
                .append(escalatedLabel(sr.superior, escalatedReason))
                .append(" · 当前层：助理 · 待助理确认");
        return sb.toString();
    }
    /**
     * 偏离规则/漏洞类型识别（v2.9.14）：助理上报成员偏离现有规则自创新规则、
     * 或回复/流程漏洞时，类型写清楚进老板待拍板。只认明确类型表述，
     * 成员普通汇报提到“漏洞”二字不自动变待拍板（还要过助理门禁）。
     */
    static String deviationType(String body) {
        String t = clean(body);
        boolean deviation = containsAny(t, "偏离规则", "偏离现有规则",
            "自创新规则", "自创规则", "违反规则", "不按规则", "规则偏离");
        boolean vuln = containsAny(t, "流程漏洞", "回复漏洞", "规则漏洞",
            "漏洞上报", "【漏洞】", "[漏洞]", "类型：漏洞", "类型:漏洞");
        if (deviation && vuln) return "偏离规则/漏洞";
        if (deviation) return "偏离规则";
        if (vuln) return "漏洞";
        return "";
    }
    static boolean isDeviationReport(String name, String body) {
        return !deviationType(body).isEmpty() && bossDecisionEligible(name, body);
    }
    /** 助理判断要素是否齐全：可否执行/原因/风险/建议批准或驳回。 */
    static boolean judgmentComplete(String body) {
        String j = assistantJudgmentOf(body);
        return containsAny(j, "可否执行", "能否执行", "可执行", "不可执行")
            && j.contains("原因") && j.contains("风险")
            && containsAny(j, "建议批准", "建议驳回", "建议：批准", "建议：驳回");
    }
    static String judgmentDisplayWithChecklist(String body) {
        String j = assistantJudgmentDisplay(body);
        if (judgmentComplete(body)) return j;
        return j + "\n判断要素：可否执行 / 原因 / 风险 / 建议批准或驳回"
            + "（助理原文如上，缺项待助理补充后再拍板）";
    }
    /** 老板待拍板严格门禁：只有助理本人提交、带助理判断、且明确重大事项
        或偏离规则/漏洞上报才进。成员预填【助理判断】、正文引用规则里的
        "助理批准"字样，一律不算助理批准；成员普通汇报不加助理判断。 */
    static boolean bossDecisionEligible(String name, String body) {
        String n = clean(name), t = clean(body);
        if (assistantJudgmentOf(t).isEmpty()) return false;
        boolean assistantSubmit = n.contains("助理") || "Jarvis".equalsIgnoreCase(n);
        boolean explicitSubmit = containsAny(t, "【助理已批准提交老板】", "[助理已批准提交老板]",
            "【助理上报老板】", "[助理上报老板]");
        if (!assistantSubmit && !explicitSubmit) return false;
        if (!deviationType(t).isEmpty()) return true;
        return containsAny(t, "【重大事项】", "[重大事项]", "重大事项提交老板",
            "花钱", "付款", "对外发送", "隐私", "不可逆删除", "改规则", "换服务器",
            "换令牌", "方向改变", "方向变更");
    }
    /** 历史补齐的旧消息（如 Cloudflare 尾部补齐），不是新事项。 */
    static boolean isBackfillOldReport(String text) {
        String t = clean(text);
        return containsAny(t, "Cloudflare补齐", "cloudflare补齐", "历史补齐", "尾部补齐")
                || (t.contains("补齐") && t.contains("原消息"));
    }
    /** 正文要求老板本人确认/同意/批准。 */
    static boolean requiresBossConsentText(String text) {
        String t = clean(text);
        return containsAny(t, "请老板在主聊天", "请群主在主聊天", "老板在主聊天直接确认",
                "老板在主聊天亲自确认", "必须由老板", "须老板", "需老板确认", "需要老板确认",
                "请老板确认", "请群主确认", "请老板同意", "请群主同意", "老板同意后",
                "老板确认后", "等老板同意", "等老板确认", "非要老板同意", "要求老板同意");
    }
    /** 事项本身已完成或已过期作废。 */
    static boolean isCompletedOrExpired(String text, String status) {
        String t = clean(text), st = clean(status);
        if (containsAny(t, "已过期", "过期作废", "已作废", "无需再确认", "不用再确认",
                "已迁移完成", "迁移已完成", "已切换完成", "切换已完成", "已处理完毕"))
            return true;
        return "已完成".equals(st)
                && containsAny(t, "已完成", "完成", "已验证", "已恢复", "验收通过", "测试通过");
    }
    /**
     * 旧报告自动归档：补齐旧消息、已完成/过期却仍要求老板确认的，
     * 未经助理批准不要求老板同意，助理可直接归档处理。
     * 唯一例外：助理已批准提交的重大事项（bossDecisionEligible）不自动归档，仍进老板待拍板。
     */
    static boolean autoArchiveReport(String name, String text, String status) {
        if (bossDecisionEligible(name, text)) return false;
        if (isBackfillOldReport(text)) return true;
        return isCompletedOrExpired(text, status) && requiresBossConsentText(text);
    }
    /** 已批准/已驳回移出待拍板，进汇报结果查看；自动归档旧报告不进报告老板/待拍板。 */
    static String effectiveBucket(String bucket, String decisionState) {
        if (DECISION.equals(bucket) && ("approved".equals(decisionState)
                || "rejected".equals(decisionState))) return RESULT;
        return bucket;
    }
    static String effectiveBucket(String bucket, String decisionState, boolean autoArchived) {
        if (autoArchived) return RESULT;
        return effectiveBucket(bucket, decisionState);
    }
    static String gatedBucket(String bucket, String name, String body) {
        // 助理提交的偏离规则/漏洞/重大事项直接进老板待拍板，
        // 不因正文没写“请批准”停在汇报结果；批准后 effectiveBucket 移出待拍板进记录。
        if (bossDecisionEligible(name, body)) return DECISION;
        if (DECISION.equals(bucket)) return RESULT;
        return bucket;
    }
    static String bucketLabel(String bucket) {
        if (BOSS.equals(bucket)) return "报告老板";
        if (DECISION.equals(bucket)) return "待拍板";
        return "汇报结果";
    }
    // ---------- 按项目批准记录（v2.9.15 层层上报口径） ----------
    static final String APPROVAL_PENDING = "pending";
    static final String APPROVAL_APPROVED = "approved";
    static final String APPROVAL_REJECTED = "rejected";
    static final String APPROVAL_ARCHIVED = "archived";
    static final String APPROVAL_AWAITING_REASON = "awaiting_reason";
    /**
     * 一条汇报的批准状态：已批准/已驳回以有效批准记录为准（上级须带理由，
     * 老板豁免；归档后仍保留记录）；无理由拟批准/拟驳回为待补理由，
     * 不算已批准、也不丢消息；未决且未归档为待确认（老板/下层由
     * ApprovalRow 的 bossPending/lowerPending 区分，红字只算老板）；
     * 已归档但从未批准保留为未批准·已归档，不再计待确认；
     * 普通报告老板（无需批准）返回空，不进项目批准记录。
     */
    static String approvalState(String bucket, String decision,
                                boolean handled, boolean autoArchived) {
        return approvalState(bucket, decision, handled, autoArchived, "");
    }
    static String approvalState(String bucket, String decision,
                                boolean handled, boolean autoArchived,
                                String awaitingDecision) {
        String dec = clean(decision);
        if (APPROVAL_APPROVED.equals(dec)) return APPROVAL_APPROVED;
        if (APPROVAL_REJECTED.equals(dec)) return APPROVAL_REJECTED;
        if (!clean(awaitingDecision).isEmpty() && !handled && !autoArchived)
            return APPROVAL_AWAITING_REASON;
        if (!DECISION.equals(bucket) && !RESULT.equals(bucket)) return "";
        if (handled || autoArchived) return APPROVAL_ARCHIVED;
        return APPROVAL_PENDING;
    }
    static boolean isPendingApproval(String bucket, String decision,
                                     boolean handled, boolean autoArchived) {
        return APPROVAL_PENDING.equals(approvalState(bucket, decision, handled, autoArchived));
    }
    /**
     * 记录标记：待老板批准红点、下层待确认橙点（写清待谁）、
     * 待补理由沙漏、已批准绿勾（批准记录本身标本层）、已驳回。
     * 批准记录本身绝不显示未批准。
     */
    static String approvalMarker(String state) {
        return approvalMarker(state, false, false, "");
    }
    static String approvalMarker(String state, boolean bossPending,
                                 boolean approvalRecord, String confirmer) {
        if (APPROVAL_AWAITING_REASON.equals(state)) return "⏳ 待补理由";
        if (APPROVAL_PENDING.equals(state)) {
            if (bossPending) return "● 待老板批准";
            String who = clean(confirmer);
            return who.isEmpty() ? "● 待下层确认" : "● 待" + who + "确认";
        }
        if (APPROVAL_APPROVED.equals(state))
            return approvalRecord ? "✓ 已批准（本层）" : "✓ 已批准";
        if (APPROVAL_REJECTED.equals(state))
            return approvalRecord ? "✕ 已驳回（本层）" : "✕ 已驳回";
        if (APPROVAL_ARCHIVED.equals(state)) return "● 未批准·已归档";
        return "";
    }
    /** 项目记录排序：待老板批准最前，其次待补理由、下层待确认、已驳回、已批准、已归档。 */
    static int approvalSortRank(String state) {
        return approvalSortRank(state, false);
    }
    static int approvalSortRank(String state, boolean bossPending) {
        if (APPROVAL_PENDING.equals(state)) return bossPending ? 0 : 2;
        if (APPROVAL_AWAITING_REASON.equals(state)) return 1;
        if (APPROVAL_REJECTED.equals(state)) return 3;
        if (APPROVAL_APPROVED.equals(state)) return 4;
        if (APPROVAL_ARCHIVED.equals(state)) return 5;
        return 6;
    }
    /** 汇报属于哪个项目框：总聊天框收 session_id<=0 与总聊天会话，项目框只收本项目。 */
    static boolean belongsToApprovalProject(int itemSessionId, int projectId, int generalId) {
        if (projectId == generalId) return itemSessionId <= 0 || itemSessionId == generalId;
        return itemSessionId == projectId;
    }
    static final class ApprovalRow {
        final int sessionId; final String bucket, decision, category;
        final boolean handled, autoArchived;
        /** 红字口径：bossPending 只算助理提交老板未决；lowerPending 下层待确认。 */
        final boolean bossPending, lowerPending, awaitingReason;
        ApprovalRow(int sessionId, String bucket, String decision,
                    boolean handled, boolean autoArchived, String category) {
            this(sessionId, bucket, decision, handled, autoArchived, category,
                    false, false, false);
        }
        ApprovalRow(int sessionId, String bucket, String decision,
                    boolean handled, boolean autoArchived, String category,
                    boolean bossPending, boolean lowerPending, boolean awaitingReason) {
            this.sessionId = sessionId; this.bucket = bucket; this.decision = decision;
            this.handled = handled; this.autoArchived = autoArchived; this.category = category;
            this.bossPending = bossPending; this.lowerPending = lowerPending;
            this.awaitingReason = awaitingReason;
        }
    }
    static final class ProjectApprovalCounts {
        /** pending 为旧别名，只等于 bossPending（红字），下层不进。 */
        int pending, bossPending, lowerPending, awaitingReason;
        int approved, rejected, archived, total;
    }
    /**
     * 项目框计数：红字只算 bossPending（助理提交老板未决）；
     * 下层未决计 lowerPending（待卧龙/凤雏/助理确认），待补理由单独计，
     * 三者互斥不重复；与点进项目后看到的记录同一口径。
     */
    static ProjectApprovalCounts countProjectApprovals(
            java.util.List<ApprovalRow> rows, int projectId, int generalId) {
        ProjectApprovalCounts c = new ProjectApprovalCounts();
        if (rows != null) for (ApprovalRow r : rows) {
            if (r == null || HIDDEN.equals(r.category)) continue;
            if (!belongsToApprovalProject(r.sessionId, projectId, generalId)) continue;
            String state = approvalState(r.bucket, r.decision, r.handled, r.autoArchived,
                    r.awaitingReason ? "approved" : "");
            if (state.isEmpty()) continue;
            c.total++;
            if (APPROVAL_PENDING.equals(state)) {
                if (r.bossPending) c.bossPending++;
                else c.lowerPending++;
            } else if (APPROVAL_AWAITING_REASON.equals(state)) c.awaitingReason++;
            else if (APPROVAL_APPROVED.equals(state)) c.approved++;
            else if (APPROVAL_REJECTED.equals(state)) c.rejected++;
            else c.archived++;
        }
        c.pending = c.bossPending;
        return c;
    }
    /** 项目框红字文案：只助理提交；无则明说无待老板批准。 */
    static String projectBossPendingLabel(ProjectApprovalCounts c) {
        return c != null && c.bossPending > 0
                ? "● 待老板批准 " + c.bossPending + "（助理提交）" : "无待老板批准";
    }
    /** 项目框小字：下层待确认/待补理由不占红字。 */
    static String projectLowerPendingLabel(ProjectApprovalCounts c) {
        if (c == null) return "";
        StringBuilder sb = new StringBuilder();
        if (c.lowerPending > 0) sb.append("下层待确认 ").append(c.lowerPending);
        if (c.awaitingReason > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("⏳待补理由 ").append(c.awaitingReason);
        }
        return sb.toString();
    }
    static boolean isUnread(boolean read, boolean handled) { return !read && !handled; }
    static final class CountRow {
        final String bucket, category; final boolean read, handled; final int sessionId;
        final boolean decided, testItem, backfill, autoArchived;
        CountRow(String bucket, String category, boolean read, boolean handled, int sessionId) {
            this(bucket, category, read, handled, sessionId, false, false, false, false);
        }
        CountRow(String bucket, String category, boolean read, boolean handled, int sessionId,
                 boolean decided, boolean testItem, boolean backfill, boolean autoArchived) {
            this.bucket = bucket; this.category = category; this.read = read;
            this.handled = handled; this.sessionId = sessionId;
            this.decided = decided; this.testItem = testItem;
            this.backfill = backfill; this.autoArchived = autoArchived;
        }
        boolean realUnread() {
            return isRealUnread(read, handled, decided, autoArchived, backfill, testItem);
        }
    }
    static final class Counts {
        /** boss 为报告老板未读（含待拍板子集）；total=boss+result，不重复计待拍板。 */
        int total, boss, decision, result, handled, projectUnread;
        boolean consistent() {
            return total == boss + result && boss >= decision && decision >= 0;
        }
    }
    static Counts countUnread(java.util.List<CountRow> rows, int projectId) {
        Counts c = new Counts();
        if (rows != null) for (CountRow r : rows) {
            if (r == null || HIDDEN.equals(r.category) || r.testItem) continue;
            if (r.handled || r.decided) c.handled++;
            if (!r.realUnread()) continue;
            if (DECISION.equals(r.bucket)) { c.decision++; c.boss++; }
            else if (BOSS.equals(r.bucket)) c.boss++;
            else c.result++;
            if (projectId >= 0 && r.sessionId == projectId) c.projectUnread++;
        }
        c.total = c.boss + c.result;
        return c;
    }
    /** 各筛选列表条数（按钮数字）：与 matchesFilter 同口径、同一批 rows。 */
    static final class ListCounts {
        int boss, decision, result, unread, done;
        int of(String filter) {
            if (BOSS.equals(filter)) return boss;
            if (DECISION.equals(filter)) return decision;
            if (RESULT.equals(filter)) return result;
            if (UNREAD.equals(filter)) return unread;
            if (DONE.equals(filter)) return done;
            return 0;
        }
    }
    static ListCounts countLists(java.util.List<CountRow> rows) {
        ListCounts c = new ListCounts();
        if (rows != null) for (CountRow r : rows) {
            if (r == null || HIDDEN.equals(r.category) || r.testItem) continue;
            if (matchesFilter(BOSS, r.category, r.read, r.handled, r.bucket,
                    r.decided, r.testItem, r.backfill)) c.boss++;
            if (matchesFilter(DECISION, r.category, r.read, r.handled, r.bucket,
                    r.decided, r.testItem, r.backfill)) c.decision++;
            if (matchesFilter(RESULT, r.category, r.read, r.handled, r.bucket,
                    r.decided, r.testItem, r.backfill)) c.result++;
            if (r.realUnread()) c.unread++;
            if (r.handled || r.decided) c.done++;
        }
        return c;
    }
    static String storageKey(String mode, String kind, String key) {
        return "report_pc_" + kind + "_" + key; // v2.9.14 只用电脑服务器
    }
    static String sharedStateKey(String kind, String key) { return "report_shared_" + kind + "_" + key; }
    static String categoryStorageKey(String mode, int memberId) {
        return "report_category_pc_" + memberId;
    }
    static String watermarkKey() { return "report_read_watermark_v287"; }
    static String projectWatermarkKey(int sessionId) { return "report_project_watermark_" + sessionId; }
    static String reporterSelectionKey(String mode) {
        return "report_reporters_pc";
    }
    static String serializeReporterSelection(java.util.Set<Integer> ids) {
        if (ids == null || ids.isEmpty()) return "";
        java.util.List<Integer> list = new java.util.ArrayList<>(ids);
        java.util.Collections.sort(list);
        StringBuilder sb = new StringBuilder();
        for (int id : list) { if (sb.length() > 0) sb.append(','); sb.append(id); }
        return sb.toString();
    }
    static java.util.Set<Integer> parseReporterSelection(String s) {
        java.util.Set<Integer> out = new java.util.HashSet<>();
        if (s != null) for (String p : s.split(",")) {
            try { if (!p.trim().isEmpty()) out.add(Integer.parseInt(p.trim())); } catch (Exception ignored) {}
        }
        return out;
    }
    static boolean matchesReporter(java.util.Set<Integer> ids, int memberId) {
        return ids == null || ids.isEmpty() || ids.contains(memberId);
    }
    static boolean matchesQuery(String query, String... fields) {
        String q = clean(query).toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return true;
        if (fields != null) for (String f : fields)
            if (f != null && f.toLowerCase(Locale.ROOT).contains(q)) return true;
        return false;
    }
    static String formatBeijing(long millis) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        f.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
        return f.format(new java.util.Date(millis));
    }
    static String laterWatermark(String a, String b) {
        String x = clean(a), y = clean(b);
        return x.compareTo(y) >= 0 ? x : y;
    }
    static boolean isReadByWatermark(String time, String watermark, Boolean explicit) {
        if (explicit != null) return explicit;
        // 统一成 yyyy-MM-dd HH:mm:ss 再比：ISO 的 T 与 +08:00 后缀不能参与字典序比较，
        // 否则同日旧汇报会被误判成水位线之后、清除未读后刷新复活。
        String t = clean(time).replace('T', ' '), w = clean(watermark).replace('T', ' ');
        if (t.length() > 19) t = t.substring(0, 19);
        if (w.length() > 19) w = w.substring(0, 19);
        // 无时间戳的历史/合成项无法定位新旧，不虚报未读；显式标未读仍优先。
        if (t.isEmpty()) return true;
        if (w.isEmpty()) return false;
        return t.compareTo(w) <= 0;
    }
    static int compareReports(boolean pinA, String timeA, long idA, boolean pinB, String timeB, long idB) {
        if (pinA != pinB) return pinA ? -1 : 1;
        int c = clean(timeB).compareTo(clean(timeA));
        return c != 0 ? c : Long.compare(idB, idA);
    }
    static int filterButtonWidthDp(String label) {
        int w = 28;
        if (label != null) for (int i = 0; i < label.length(); i++) w += label.charAt(i) < 128 ? 7 : 13;
        return Math.max(64, Math.min(150, w));
    }
    static java.util.List<Long> mergedMessageIds(java.util.List<Long> full, java.util.List<Long> chan) {
        java.util.LinkedHashSet<Long> out = new java.util.LinkedHashSet<>();
        if (full != null) out.addAll(full);
        if (chan != null) out.addAll(chan);
        return new java.util.ArrayList<>(out);
    }
    static boolean shouldCommitSnapshot(int seq, int currentSeq, String modeAtStart, String currentMode,
                                        int succeeded, int total) {
        return seq == currentSeq && clean(modeAtStart).equals(clean(currentMode)) && succeeded >= total;
    }
    // ---------- v2.9.33 角标全局口径 / 历史积压 ----------
    /**
     * 全局基集准入：只排除隐藏分类与测试项。
     * 项目筛选、汇报人多选、分类筛选、搜索词都不进这里——
     * 底部角标与「清除未读」只认全局基集，筛选只影响列表与页内小计，
     * 避免切个筛选角标就变（83 积压口径污染根因）。
     */
    static boolean isGlobalBase(String category, boolean testItem) {
        return !HIDDEN.equals(category) && !testItem;
    }
    /** 角标计数：入参必须是全局基集行；与 countUnread 同一真实未读口径。 */
    static Counts badgeCounts(java.util.List<CountRow> globalRows) {
        return countUnread(globalRows, -1);
    }
    /**
     * 历史积压一次性清理时是否保留未读：只有助理提交、待老板拍板的
     * 保留未读（不能被积压清理吞掉）；其余旧汇报标已读（仍在列表可查）。
     */
    static boolean backlogPreserveUnread(boolean bossPending) {
        return bossPending;
    }
    /** 积压清理只跑一次的持久标记键（commit 落盘，重启不重跑）。 */
    static String backlogClearedKey() { return "report_backlog_cleared_v2933"; }
    /** 快照为空不跑积压清理：防服务器异常空回包把水位线推到现在、吞掉真积压。 */
    static boolean shouldClearBacklog(boolean alreadyCleared, int snapshotSize) {
        return !alreadyCleared && snapshotSize > 0;
    }
}
