package com.musecenter.musedashboard;

/** 聊天模式纯逻辑：点模式只切换显示，不自动发送；用户发送只发原文。 */
final class ChatMode {
    static final String NORMAL = "normal";
    static final String DISCUSS = "discuss";
    static final String PARALLEL = "parallel";
    static final String REVIEW = "review";
    static final String RELAY = "relay";
    static final String COMMANDER = "commander";
    static final String TOTAL_DIVISION = "total_division";

    static final String[][] ALL = {
        {NORMAL, "普通"},
        {DISCUSS, "讨论"},
        {PARALLEL, "并行"},
        {REVIEW, "评审"},
        {RELAY, "接力"},
        {COMMANDER, "指挥"},
        {TOTAL_DIVISION, "总分工"}
    };

    private ChatMode() {}

    static String normalize(String mode) {
        if ("chief".equals(mode) || "chief_split".equals(mode)) return TOTAL_DIVISION;
        if (mode != null) {
            for (String[] item : ALL) {
                if (item[0].equals(mode)) return mode;
            }
        }
        return NORMAL;
    }

    static String label(String mode) {
        String normalized = normalize(mode);
        for (String[] item : ALL) {
            if (item[0].equals(normalized)) return item[1] + "模式";
        }
        return "普通模式";
    }

    static String title(String mode) {
        return "当前模式：" + label(mode);
    }

    static String compactButtonText(String mode) {
        return "☰ " + label(mode) + "⌄";
    }

    static String panelMeta(String serverName) {
        String server = serverName == null || serverName.trim().isEmpty() ? "未知线路" : serverName.trim();
        return BuildVersion.LABEL + " · 电脑服务器 · 聊天1秒 · 状态2秒";
    }

    /** 聊天页紧凑顶栏高度；其余状态与选项全部收进左上按钮弹窗。 */
    static int compactChatHeaderHeightDp() {
        return 64;
    }

    /** 点选任意模式都不产生要发送的消息。 */
    static String messageOnSelect(String mode) {
        return null;
    }

    /** 是否已带全体提醒（任一写法都算，避免重复 @）。 */
    static boolean hasAllMention(String text) {
        String clean = text == null ? "" : text;
        return clean.contains("@所有人") || clean.contains("@全体") || clean.contains("@all");
    }

    /** 是否手动打的 /discuss 指令（/discuss、/discuss 话题、/discuss话题）。 */
    static boolean isDiscussCommand(String text) {
        String clean = text == null ? "" : text.trim();
        if (!clean.startsWith("/discuss")) return false;
        if (clean.length() == 8) return true;
        char c = clean.charAt(8);
        return c == ' ' || c == '\t' || c > 127;
    }

    /**
     * 讨论首次发送的最短唤醒格式：/discuss 话题 @所有人。
     * 只带 4 字全体提醒保证五名外部成员被唤醒，不加任何长模板/解释；
     * 已带全体提醒时原样保留，绝不重复 @。服务器按 message+member 去重 mentions。
     */
    static String discussionMessage(String topic) {
        String clean = topic == null ? "" : topic.trim();
        if (isDiscussCommand(clean)) {
            String rest = clean.substring(8).trim();
            clean = rest;
        }
        if (clean.isEmpty()) return "/discuss @所有人";
        return "/discuss " + clean + (hasAllMention(clean) ? "" : " @所有人");
    }

    /**
     * 用户主动发送时的正文：普通/并行/评审/接力/指挥只发原文；
     * 讨论模式第一次发送用最短唤醒格式，之后只发原文；
     * 手动打 /discuss（任何模式）同样补全体提醒，保证唤醒五名外部成员。
     */
    static String outgoingMessage(String mode, String text, boolean discussionStarted) {
        String clean = text == null ? "" : text.trim();
        if (clean.isEmpty()) return clean;
        if (isDiscussCommand(clean)) return discussionMessage(clean);
        if (DISCUSS.equals(normalize(mode)) && !discussionStarted) {
            return discussionMessage(clean);
        }
        return clean;
    }

    static boolean startsDiscussion(String mode, String text, boolean discussionStarted) {
        String clean = text == null ? "" : text.trim();
        if (clean.isEmpty() || discussionStarted) return false;
        return DISCUSS.equals(normalize(mode)) || isDiscussCommand(clean);
    }

    // ---------- 讨论分区（v2.8.2）：普通/指挥与讨论消息互不混排 ----------
    static final String PARTITION_NORMAL = "normal";
    static final String PARTITION_DISCUSSION = "discussion";
    static final String PARTITION_REPORT = "report";
    static final String PARTITION_TOTAL_DIVISION = "total_division";

    /** 服务器 channel/kind 取值：chat=普通，discussion=讨论，report=汇报（聊天页不发 report）。 */
    static String channelForMode(String mode) {
        if (TOTAL_DIVISION.equals(normalize(mode))) return "total_division";
        return DISCUSS.equals(normalize(mode)) ? "discussion" : "chat";
    }

    /** 当前模式决定查看/发送分区：只有讨论模式进讨论专区，其余模式都在普通分区。 */
    static String partitionForMode(String mode) {
        if (TOTAL_DIVISION.equals(normalize(mode))) return PARTITION_TOTAL_DIVISION;
        return DISCUSS.equals(normalize(mode)) ? PARTITION_DISCUSSION : PARTITION_NORMAL;
    }

    /** 总分工隔离：总分工消息只进总分工分区，其他模式消息不进总分工。 */
    static boolean partitionMatches(String partition, String messageMode) {
        String p = partition == null ? PARTITION_NORMAL : partition;
        String mp = partitionForMode(messageMode);
        if (PARTITION_TOTAL_DIVISION.equals(p)) return PARTITION_TOTAL_DIVISION.equals(mp);
        if (PARTITION_TOTAL_DIVISION.equals(mp)) return false;
        return p.equals(mp) || (PARTITION_NORMAL.equals(p) && PARTITION_NORMAL.equals(mp));
    }

    /**
     * 解析服务器给的分区/模式字段（partition/channel/mode/chat_mode/type 等任一）。
     * 返回 PARTITION_* 或 null（字段缺失/无法识别，交给本地规则）。
     */
    static String explicitPartition(String value) {
        if (value == null) return null;
        String v = value.trim().toLowerCase(java.util.Locale.ROOT);
        if (v.isEmpty() || "null".equals(v)) return null;
        if (v.equals("discussion") || v.equals("discuss") || v.equals("discussing")
                || v.equals("roundtable") || v.equals("讨论") || v.equals("讨论专区")) {
            return PARTITION_DISCUSSION;
        }
        if (v.equals("report") || v.equals("汇报")) return PARTITION_REPORT;
        if (v.equals("total_division") || v.equals("chief") || v.equals("chief_split")
                || v.equals("总分工")) return PARTITION_TOTAL_DIVISION;
        if (v.equals("chat") || v.equals("normal") || v.equals("commander") || v.equals("parallel")
                || v.equals("review") || v.equals("relay") || v.equals("chat")
                || v.equals("group") || v.equals("main") || v.equals("普通")
                || v.equals("指挥") || v.equals("并行") || v.equals("评审") || v.equals("接力")) {
            return PARTITION_NORMAL;
        }
        return null;
    }

    /** 批准/停止是讨论控制消息，归讨论分区，不污染普通聊天。 */
    static boolean isDiscussionClose(String text) {
        String clean = text == null ? "" : text.trim();
        return clean.equals("批准通过") || clean.equals("停止全部对话")
                || clean.startsWith("批准通过") && clean.length() <= 8
                || clean.startsWith("停止全部对话") && clean.length() <= 10;
    }

    /**
     * 本地分区判定（服务器字段缺失时）：/discuss 开讨论并归讨论分区；
     * 讨论进行中后续消息归讨论分区；批准/停止归讨论分区并结束；
     * 服务器已明确标分区时以服务器为准，且不因一条普通消息误关讨论。
     */
    static String classifyPartition(String body, String explicit, boolean discussionActiveBefore) {
        // 分区单轨：服务器显式字段最高优先，正文 /discuss 不能压过显式普通/总分工
        if (explicit != null) return explicit;
        if (isDiscussCommand(body) || isDiscussionClose(body)) return PARTITION_DISCUSSION;
        return discussionActiveBefore ? PARTITION_DISCUSSION : PARTITION_NORMAL;
    }

    /** 显式分区字段按优先级取第一个可识别值：partition>channel>chat_mode>mode>…>type/category。 */
    static String explicitPartitionPriority(String... valuesInPriorityOrder) {
        if (valuesInPriorityOrder == null) return null;
        for (String v : valuesInPriorityOrder) {
            String p = explicitPartition(v);
            if (p != null) return p;
        }
        return null;
    }

    /** 消息会话归属：项目会话缺 session_id 不默认当前会话（防串话）；总聊天(0)兼容缺失。 */
    static boolean messageBelongsToSession(boolean hasSessionId, int messageSessionId,
                                           int currentSessionId) {
        if (currentSessionId <= 0) return !hasSessionId || messageSessionId <= 0;
        return hasSessionId && messageSessionId == currentSessionId;
    }

    /** 发文件分区单轨：总分工文件进 total_division，不写成 normal。 */
    static String partitionForUploadMode(String mode) {
        String m = mode == null ? "" : mode.trim();
        if (TOTAL_DIVISION.equals(m) || "chief".equals(m) || "chief_split".equals(m))
            return PARTITION_TOTAL_DIVISION;
        if (DISCUSS.equals(m) || PARTITION_DISCUSSION.equals(m)) return PARTITION_DISCUSSION;
        return PARTITION_NORMAL;
    }
    static String channelForUploadMode(String mode) {
        String p = partitionForUploadMode(mode);
        return PARTITION_NORMAL.equals(p) ? "chat" : p;
    }
    /** 媒体直链只对电脑服务器主机带令牌，外链绝不带 Authorization。 */
    static boolean isTrustedMediaUrl(String url, String trustedHost) {
        try {
            String host = new java.net.URL(url).getHost();
            return trustedHost != null && trustedHost.equalsIgnoreCase(host);
        } catch (Exception e) { return false; }
    }

    /** 总分工入口避开测试会话：真测/测试会话/test 标题不占用入口。 */
    static boolean isTestSessionTitle(String title) {
        String t = title == null ? "" : title.trim().toLowerCase(java.util.Locale.ROOT);
        return t.contains("真测") || t.contains("测试会话") || t.contains("test session")
                || t.contains("验收测试");
    }

    /** 一条消息过后讨论是否仍在进行（顺序扫描历史/增量消息时用）。 */
    static boolean discussionActiveAfter(String body, String explicit, boolean discussionActiveBefore) {
        if (isDiscussCommand(body)) return true;
        if (isDiscussionClose(body)) return false;
        if (PARTITION_DISCUSSION.equals(explicit)) return true;
        return discussionActiveBefore;
    }


    // ---------- 总分工会话 kind 感知（v2.9.21）：模式与会话强绑定，不串普通 ----------
    /** 会话 kind 是否总分工专属会话。 */
    static boolean isTotalDivisionKind(String kind) {
        return TOTAL_DIVISION.equals(kind) || "chief".equals(kind)
                || "chief_split".equals(kind);
    }

    /** 聊天类会话：普通 chat + 总分工 total_division，列表/分类/标题都包含。 */
    static boolean isChatLikeKind(String kind) {
        return "chat".equals(kind) || isTotalDivisionKind(kind);
    }

    /**
     * 一条会话记录是否总分工：kind/mode/chat_mode/partition/channel 任一字段
     * 明确标总分工即算（服务器字段命名兼容），不靠标题猜。
     */
    static boolean isTotalDivisionFields(String... values) {
        if (values == null) return false;
        for (String v : values) {
            if (isTotalDivisionKind(v == null ? null : v.trim()))
                return true;
            if (PARTITION_TOTAL_DIVISION.equals(explicitPartition(v))) return true;
        }
        return false;
    }

    /**
     * 请求 kind 与会话实际字段是否匹配：请求 "chat" 含 chat+total_division；
     * 请求 "total_division" 只认总分工；其余 kind 精确匹配。
     */
    static boolean sessionKindMatches(String requestedKind, String kind,
                                      String mode, String partition) {
        if ("chat".equals(requestedKind))
            return isChatLikeKind(kind) || isTotalDivisionFields(mode, partition);
        if (isTotalDivisionKind(requestedKind))
            return isTotalDivisionFields(kind, mode, partition);
        return requestedKind != null && requestedKind.equals(kind);
    }

    /**
     * 进入会话时的模式解析：总分工会话强制总分工；
     * 非总分工会话存的总分工模式回普通（不把总分工带串到普通会话）；
     * 其余按存的模式。
     */
    static String resolveModeForSession(String savedMode, boolean totalDivisionSession) {
        if (totalDivisionSession) return TOTAL_DIVISION;
        String saved = normalize(savedMode);
        return TOTAL_DIVISION.equals(saved) ? NORMAL : saved;
    }

    /** 新建项目建什么 kind：当前总分工模式建 total_division，普通照旧 chat，任务不受影响。 */
    static String createKindForMode(String currentMode, String requestedKind) {
        if ("chat".equals(requestedKind) && TOTAL_DIVISION.equals(normalize(currentMode)))
            return TOTAL_DIVISION;
        return requestedKind;
    }

    // selectChatMode 动作：0=原地设模式 1=切已有总分工会话 2=新建总分工会话 3=先切回总聊天(0)
    static final int MODE_ACTION_STAY = 0;
    static final int MODE_ACTION_SWITCH_TOTAL = 1;
    static final int MODE_ACTION_CREATE_TOTAL = 2;
    static final int MODE_ACTION_SWITCH_GENERAL = 3;

    /**
     * 选模式动作判定：选总分工且当前非总分工会话→切已有最新总分工/没有则新建；
     * 选非总分工且当前是总分工会话→先切回总聊天再设模式；其余原地。
     */
    static int selectModeAction(String nextMode, boolean currentIsTotalDivision,
                                boolean hasExistingTotalDivision) {
        if (TOTAL_DIVISION.equals(normalize(nextMode))) {
            if (currentIsTotalDivision) return MODE_ACTION_STAY;
            return hasExistingTotalDivision
                    ? MODE_ACTION_SWITCH_TOTAL : MODE_ACTION_CREATE_TOTAL;
        }
        return currentIsTotalDivision ? MODE_ACTION_SWITCH_GENERAL : MODE_ACTION_STAY;
    }

    /** chief_split 提交带哪个 session_id：只有当前是总分工会话才带，否则 0=不传（服务器新建专属）。 */
    static int chiefSplitSessionId(int currentSessionId, boolean currentIsTotalDivision) {
        return currentIsTotalDivision && currentSessionId > 0 ? currentSessionId : 0;
    }

    /**
     * 发送成功服务器自动路由：返回 session_id 与发送不同且有效时返回它（切过去），
     * 相同/缺失/无效返回 0（不切）。
     */
    static int routedSessionId(int sentSessionId, int returnedSessionId) {
        return returnedSessionId > 0 && returnedSessionId != sentSessionId
                ? returnedSessionId : 0;
    }

    /** 列表/分类条可辨识标题：总分工加 ⚑ 前缀，已有 ⚑ 不重复。 */
    static String sessionListTitle(String title, boolean totalDivision, int sessionId) {
        String t = title == null ? "" : title.trim();
        if (totalDivision) {
            if (t.isEmpty()) t = "总分工 #" + sessionId;
            return t.startsWith("⚑") ? t : "⚑ " + t;
        }
        return t;
    }


    // ---------- v2.9.27：服务器字段为准，本地误记不能把普通项目当总分工 ----------
    /**
     * 会话是否总分工的最终判定：服务器列表里有这条会话时只认服务器字段，
     * 本地 knownTotalDivisionIds 的 stale/误记一律不算；服务器还没列出
     * （刚新建/刚路由、列表未到）时才临时认本地记录，等列表到齐再校正清理。
     */
    static boolean resolveTotalDivision(boolean serverPresent, boolean serverTotal,
                                        boolean locallyKnown) {
        return serverPresent ? serverTotal : locallyKnown;
    }

    /**
     * 清理本地总分工记录：服务器已列出且字段不是总分工的 id 是误记，删掉；
     * 服务器确认总分工的保留；服务器还没列出的暂留（待列表校正）。
     */
    static java.util.Set<Integer> pruneKnownTotalDivision(
            java.util.Set<Integer> known, java.util.Set<Integer> serverPresentIds,
            java.util.Set<Integer> serverTotalIds) {
        java.util.Set<Integer> out = new java.util.HashSet<>();
        if (known == null) return out;
        for (Integer id : known) {
            if (id == null || id <= 0) continue;
            boolean present = serverPresentIds != null && serverPresentIds.contains(id);
            boolean serverTotal = serverTotalIds != null && serverTotalIds.contains(id);
            if (!present || serverTotal) out.add(id);
        }
        return out;
    }

    /** 空普通项目：非总聊天、非总分工、一条消息都没有的项目会话。 */
    static boolean isEmptyOrdinaryProject(int itemCount, long lastItemId,
                                          boolean general, boolean totalDivision) {
        return !general && !totalDivision && itemCount <= 0 && lastItemId <= 0;
    }

    /**
     * 默认落点：停在空普通项目或已不存在的会话时落总聊天；
     * 总聊天本身（0 或 generalId）、有内容项目、总分工会话都保持不动不串话。
     */
    static int landingChatSessionId(int currentId, int generalId,
                                    boolean currentPresent,
                                    boolean currentEmptyOrdinaryProject) {
        if (currentId <= 0 || currentId == generalId) return currentId;
        if (generalId < 0) return currentId;
        if (!currentPresent || currentEmptyOrdinaryProject) return generalId;
        return currentId;
    }

    /** 某会话是否有没看过的新消息：最后消息 id 超过已看水位且不在眼前看。 */
    static boolean sessionHasNew(long lastItemId, long seenLastItemId,
                                 boolean viewingThisSession) {
        return !viewingThisSession && lastItemId > 0 && lastItemId > seenLastItemId;
    }

    /** 分类条标签：有新消息加醒目红点文案（配合红底），没有则原样。 */
    static String chipLabelWithNew(String label, boolean hasNew) {
        String t = label == null ? "" : label;
        return hasNew ? "● 新消息 " + t : t;
    }

    /** 空分区提示按真实分区写，总分工绝不再显示「普通分区暂无消息」。 */
    static String emptyPartitionHint(String partition) {
        if (PARTITION_TOTAL_DIVISION.equals(partition))
            return "总分工分区暂无消息。在这里发需求，助理拆分、全员并行、助理汇总。";
        if (PARTITION_DISCUSSION.equals(partition))
            return "讨论专区暂无消息。点左上模式选讨论，或在这里发第一条话题。";
        return "普通分区暂无消息，发第一条吧";
    }

    /**
     * 发送模式最后一道防线：总分工会话只发总分工；
     * 已知非总分工会话不发总分工（回普通）；会话未知时保留总分工等服务器路由。
     */
    static String resolveSendMode(String mode, boolean sessionIsTotalDivision,
                                  boolean sessionKnown) {
        if (sessionIsTotalDivision) return TOTAL_DIVISION;
        String m = normalize(mode);
        if (TOTAL_DIVISION.equals(m) && sessionKnown) return NORMAL;
        return m;
    }

    /** 新建会话返回的 id 必须 >0。 */
    static boolean validSessionId(int sessionId) {
        return sessionId > 0;
    }

    /** 上传/发送目标：总聊天 session_id=0 是服务器合法会话，允许；负数才拦。 */
    static boolean validUploadSessionId(int sessionId) {
        return sessionId >= 0;
    }

    /** 正文里 @ 到的成员名（去重保序）；@所有人/@全体/@all 单独由 hasAllMention 判断。 */
    /** 按成员名单最长前缀匹配：@助理把代码发群里（无空格）也能识别助理。 */
    static java.util.List<String> mentionedNames(String text, java.util.Collection<String> known) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (text == null) return new java.util.ArrayList<>();
        if (known == null || known.isEmpty()) return new java.util.ArrayList<>(); // 名单未加载不猜名字，防整串误认
        java.util.List<String> names = new java.util.ArrayList<>(known);
        names.sort((a,b)->Integer.compare(b==null?0:b.length(), a==null?0:a.length()));
        for (int i=0;i<text.length();i++) {
            char c=text.charAt(i);
            if (c!='@' && c!='＠') continue;
            String rest=text.substring(i+1);
            for (String n:names) {
                if (n!=null && n.length()>=2 && rest.startsWith(n)) {
                    if (!out.contains(n)) out.add(n);
                    break;
                }
            }
        }
        return out;
    }
    static java.util.List<String> mentionedNames(String text) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (text == null) return out;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("[@＠]([^\\s@＠，。:：、；;！!？?（）()【】\\[\\]]{1,16})").matcher(text);
        while (m.find()) {
            String name = m.group(1).trim();
            if (name.isEmpty() || "所有人".equals(name) || "全体".equals(name)
                    || "all".equalsIgnoreCase(name)) continue;
            if (!out.contains(name)) out.add(name);
        }
        return out;
    }

    static String approveMessage() {
        return "批准通过";
    }

    static String stopMessage() {
        return "停止全部对话";
    }

    static String storageKey(String serverMode, int sessionId) {
        String server = "pc"; // v2.9.14 只用电脑服务器
        return "chat_mode_" + server + "_" + sessionId;
    }

    /**
     * 状态计数口径：online 含 busy，busy 是 online 的子集，offline=total-online。
     * 文案用“成员在线 X/Y（忙碌 B）· 离线 Z”，避免把忙碌再与在线相加误读。
     */
    static String statusText(int online, int total, int busy, int offline, boolean discussionActive) {
        int safeTotal = Math.max(0, total);
        int safeOnline = Math.min(safeTotal, Math.max(0, online));
        int safeBusy = Math.min(safeOnline, Math.max(0, busy));
        int safeOffline = Math.max(0, offline);
        if (safeTotal > 0) safeOffline = safeTotal - safeOnline;
        String text = "成员在线 " + safeOnline + "/" + safeTotal
            + "（忙碌 " + safeBusy + "）· 离线 " + safeOffline;
        return discussionActive ? "讨论中 · " + text : text;
    }

    /** 占位账号 id10、老板和助理不计入五名外部成员状态。 */
    static boolean countedStatusMember(int id, String role, String name, boolean verifiedOrReachable) {
        if (id <= 0 || id == 2 || id == 10) return false;
        if ("admin".equalsIgnoreCase(role == null ? "" : role)) return false;
        String n = name == null ? "" : name.trim();
        if ("助理".equals(n) || "Jarvis".equalsIgnoreCase(n)
                || "小助理".equals(n) || "助理·总指挥".equals(n)) return false;
        return verifiedOrReachable;
    }

    // ---------- v2.9.33 页面层级：面包屑 / 发送目标 / 总分工单入口 ----------
    static String partitionLabel(String partition) {
        if (PARTITION_DISCUSSION.equals(partition)) return "讨论专区";
        if (PARTITION_TOTAL_DIVISION.equals(partition)) return "总分工";
        if (PARTITION_REPORT.equals(partition)) return "汇报";
        return "普通聊天";
    }
    /**
     * 面包屑：入口 › 会话 › 分区，一眼知道自己在哪一层。
     * 会话名为空回退总聊天；分区与会话同名时不重复拼（如总分工会话 › 总分工只留一层）。
     */
    static String breadcrumb(String entryLabel, String sessionLabel, String partition) {
        String entry = entryLabel == null || entryLabel.trim().isEmpty()
                ? "聊天" : entryLabel.trim();
        String session = sessionLabel == null || sessionLabel.trim().isEmpty()
                ? "总聊天" : sessionLabel.trim();
        String part = partitionLabel(partition);
        if (session.contains(part)) return entry + " › " + session;
        return entry + " › " + session + " › " + part;
    }
    /**
     * 发送目标条：发送前明示这条消息进哪个会话、哪个分区、什么模式；
     * 有引用回复时点名回复对象。只展示不改变发送逻辑。
     */
    static String sendTargetLabel(String sessionLabel, String partition,
                                  String mode, String replyName) {
        String session = sessionLabel == null || sessionLabel.trim().isEmpty()
                ? "总聊天" : sessionLabel.trim();
        StringBuilder sb = new StringBuilder("发送到：").append(session)
                .append(" · ").append(partitionLabel(partition))
                .append(" · ").append(label(mode));
        String reply = replyName == null ? "" : replyName.trim();
        if (!reply.isEmpty()) sb.append(" · 回复 ").append(reply);
        return sb.toString();
    }
    /**
     * 模式弹窗可选模式：总分工不在模式弹窗里再设入口，
     * 聊天页只保留分区行「⚑ 总分工」一个入口（单入口，不重复）。
     */
    static String[][] panelModes() {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        for (String[] item : ALL) if (!TOTAL_DIVISION.equals(item[0])) out.add(item);
        return out.toArray(new String[0][]);
    }
}
