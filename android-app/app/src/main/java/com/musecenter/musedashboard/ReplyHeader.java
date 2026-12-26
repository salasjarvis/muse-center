package com.musecenter.musedashboard;

/**
 * 回复头 + 批准回执纯逻辑（v2.9.21 真实挂钩：只用服务器字段生成，不从正文猜）。
 * 所有模式回复头：【模式：X｜任务：有/无｜跟踪：是/否｜任务名：Y】
 * 批准回执：pending_ack 待回馈 → acknowledged 已收到 → executing 已执行 → completed 已完成。
 */
final class ReplyHeader {
    private ReplyHeader() {}

    static String modeLabel(String mode) {
        return ChatMode.label(mode).replace("模式", "");
    }

    static String header(String mode, String taskName, boolean hasTask, boolean tracking) {
        String name = taskName == null ? "" : taskName.trim();
        if (name.isEmpty()) name = "无";
        if (name.length() > 60) name = name.substring(0, 60);
        return "【模式：" + modeLabel(mode)
                + "｜任务：" + (hasTask ? "有" : "无")
                + "｜跟踪：" + (tracking ? "是" : "否")
                + "｜任务名：" + name + "】";
    }

    static boolean hasHeader(String body) {
        if (body == null) return false;
        String t = body.trim();
        return t.startsWith("【模式：") && t.contains("任务：")
                && t.contains("跟踪：") && t.contains("任务名：")
                && t.indexOf('】') > 0;
    }

    /** 提取回复头一行；无头返回空。 */
    static String extract(String body) {
        if (!hasHeader(body)) return "";
        String t = body.trim();
        return t.substring(0, t.indexOf('】') + 1);
    }

    /** 去头正文，显示时头单独成行不重复。 */
    static String strip(String body) {
        if (!hasHeader(body)) return body == null ? "" : body;
        String t = body.trim();
        return t.substring(t.indexOf('】') + 1).trim();
    }


    /**
     * 气泡回复头（真实挂钩）：只用服务器字段 reply_header/mode/task_name/
     * has_task/tracking/task_id 生成显示，绝不从正文猜模式/任务。
     * - reply_header 非空：原样用；有 task_id 且头里没写任务ID时补「任务ID：#id」，
     *   保证任务ID与任务名一致可见。
     * - 无 reply_header 但任一服务器字段存在：按字段生成；task_id>0 即任务有，
     *   任务名缺失用「任务 #id」不写无；无任务明确「任务：无｜任务名：无」。
     * - 服务器字段全缺失：返回空（不编造普通/无任务），正文仍去头不重复。
     * hasTask/tracking 用 Boolean 区分字段缺失(null)与明确 false。
     */
    static String displayHeader(String replyHeader, String mode, String taskName,
                                Boolean hasTask, Boolean tracking, long taskId) {
        String head = replyHeader == null ? "" : replyHeader.trim();
        // 回复头单轨：服务器 reply_header 原样显示，手机不拼任务ID/不改写，
        // 与正文头、服务器字段三处完全一致（任务ID点按仍可看任务）。
        if (!head.isEmpty()) {
            boolean has = taskId > 0 || Boolean.TRUE.equals(hasTask);
            boolean headNoTask = head.contains("任务：无");
            if (!has || !headNoTask) return head;
            // 头与真实字段矛盾（有任务却写无）：按字段重生成，不照单全收
        }
        String m = mode == null ? "" : mode.trim();
        String name = taskName == null ? "" : taskName.trim();
        boolean anyField = !m.isEmpty() || !name.isEmpty()
                || hasTask != null || tracking != null || taskId > 0;
        if (!anyField) return "";
        boolean has = taskId > 0 || Boolean.TRUE.equals(hasTask);
        boolean track = Boolean.TRUE.equals(tracking);
        String modeText = m.isEmpty() ? "未标注" : modeLabel(m);
        String nameText;
        if (!has) nameText = "无";
        else if (!name.isEmpty()) nameText = name.length() > 60 ? name.substring(0, 60) : name;
        else nameText = taskId > 0 ? "任务 #" + taskId : "无";
        StringBuilder sb = new StringBuilder();
        sb.append("【模式：").append(modeText)
          .append("｜任务：").append(has ? "有" : "无")
          .append("｜跟踪：").append(track ? "是" : "否")
          .append("｜任务名：").append(nameText);
        sb.append("】");
        return sb.toString();
    }

    /**
     * 发送时带哪个 task_id：只有明确任务上下文（回复带 task_id 的消息/任务卡回复，
     * 且上下文会话与发送会话一致）才带；无上下文/串会话返回 0=不带，不乱带。
     */
    static long sendTaskId(long contextTaskId, int contextSessionId, int sendSessionId) {
        return contextTaskId > 0 && contextSessionId == sendSessionId ? contextTaskId : 0;
    }

    static String receiptLabel(String status) {
        if (status == null) return "无回执要求";
        switch (status) {
            case "pending_ack": return "待回馈·是否已收到批准";
            case "acknowledged": return "已回馈·已收到批准";
            case "executing": return "已回馈·已执行中";
            case "completed": return "已回馈·已完成执行";
            default: return "无回执要求";
        }
    }

    static boolean receiptPending(String status) {
        return "pending_ack".equals(status) || "acknowledged".equals(status)
                || "executing".equals(status);
    }

    /** 下一步回馈按钮文案；已完成/无回执返回空（不显示按钮）。 */
    static String nextReceiptAction(String status) {
        if ("pending_ack".equals(status)) return "回馈已收到";
        if ("acknowledged".equals(status)) return "回馈已执行";
        if ("executing".equals(status)) return "回馈已完成";
        return "";
    }

    static String nextReceiptStage(String status) {
        if ("pending_ack".equals(status)) return "acknowledged";
        if ("acknowledged".equals(status)) return "executing";
        if ("executing".equals(status)) return "completed";
        return "";
    }
}
