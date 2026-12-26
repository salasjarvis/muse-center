package com.musecenter.musedashboard;

import java.util.Locale;

/**
 * 系统规则修改纯逻辑：请求字段、校验、已修改标记、草稿本机保存、
 * 接口不支持判定（只用电脑服务器）。无 Android 依赖，可用 JVM 脚本直接模拟验证。
 */
final class RulesEdit {
    static final String ACTION_UPDATE = "rules_update";
    static final String ACTION_RESET = "rules_reset";
    static final int MAX_TITLE = 80; // 与服务器 v1.5.0 rules_update 一致
    static final int MAX_BODY = 4000; // 与服务器 v1.5.0 rules_update 一致

    private RulesEdit() {}

    static String clean(String s) { return s == null ? "" : s.trim(); }

    /** 草稿存储键：电脑服务器 + 规则 key。 */
    static String draftPrefKey(String serverMode, String ruleKey) {
        String mode = "pc"; // v2.9.14 只用电脑服务器
        String k = clean(ruleKey).replaceAll("[^A-Za-z0-9_\\-]", "_");
        if (k.isEmpty()) k = "_empty";
        return "builtin_rule_draft_" + mode + "_" + k;
    }

    /** 展开状态键：优先用服务器 key，旧接口无 key 时退回序号，避免刷新后串段。 */
    static String expandKey(String ruleKey, int index) {
        String k = clean(ruleKey);
        return k.isEmpty() ? ("idx:" + index) : ("key:" + k);
    }

    /** 正文取新字段 body，旧接口只有 content 时兼容。 */
    static String bodyOf(String body, String content) {
        String b = body == null ? "" : body;
        return !b.trim().isEmpty() ? b : (content == null ? "" : content);
    }

    /**
     * 是否可编辑：必须有 key；editable 字段存在且为 false 时不可编辑；
     * 旧接口没给 editable 字段时按可尝试处理（保存失败再明示不支持）。
     */
    static boolean editable(String ruleKey, boolean hasEditableField, boolean editableField) {
        if (clean(ruleKey).isEmpty()) return false;
        return !hasEditableField || editableField;
    }

    static String badgeLabel(boolean overridden, boolean hasDraft) {
        if (overridden && hasDraft) return "已修改 · 有草稿";
        if (overridden) return "已修改";
        if (hasDraft) return "有草稿";
        return "";
    }

    /** 返回空串表示校验通过，否则返回给用户看的原因。 */
    static String validate(String ruleKey, String title, String body) {
        if (clean(ruleKey).isEmpty()) return "这条系统规则没有服务器标识（key），无法保存。";
        String t = clean(title), b = clean(body);
        if (t.isEmpty()) return "标题不能为空。";
        if (t.length() > MAX_TITLE) return "标题最多 " + MAX_TITLE + " 字，当前 " + t.length() + " 字。";
        if (b.isEmpty()) return "正文不能为空。";
        if (b.length() > MAX_BODY) return "正文最多 " + MAX_BODY + " 字，当前 " + b.length() + " 字。";
        return "";
    }

    /** 草稿与服务器现值不同才算有草稿；完全一致视为无草稿。 */
    static boolean draftDiffers(String draftTitle, String draftBody, String title, String body) {
        if (draftTitle == null && draftBody == null) return false;
        return !clean(draftTitle).equals(clean(title)) || !clean(draftBody).equals(clean(body));
    }

    /**
     * 接口不存在/不支持判定：HTTP 404/405/501，或错误文案明确说未知接口/不支持。
     * 普通网络失败、令牌错误、限流不算不支持。
     */
    static boolean isUnsupported(int httpCode, String errorText) {
        if (httpCode == 404 || httpCode == 405 || httpCode == 501) return true;
        String e = errorText == null ? "" : errorText.toLowerCase(Locale.ROOT);
        if (e.isEmpty()) return false;
        return e.contains("unknown action") || e.contains("unknown_action")
            || e.contains("not found") || e.contains("not implemented")
            || e.contains("unsupported") || e.contains("no such action")
            || e.contains("接口不存在") || e.contains("不支持")
            || e.contains("未开通") || e.contains("未知接口")
            || e.contains("未知操作") || e.contains("action 不存在");
    }

    /** 不支持时的明示文案：绝不假装已保存。 */
    static String unsupportedMessage(String serverMode, boolean reset) {
        String what = reset ? "恢复默认" : "修改系统规则";
        return "当前电脑服务器不支持" + what + "（接口不存在/未开通），未保存。"
            + "请确认电脑服务器已更新到支持 rules_update/rules_reset 的版本；草稿已保留。";
    }

    static String failureMessage(String serverMode, boolean reset, int httpCode, String reason) {
        if (isUnsupported(httpCode, reason)) return unsupportedMessage(serverMode, reset);
        String r = clean(reason);
        if (r.isEmpty()) r = httpCode > 0 ? ("服务器返回 HTTP " + httpCode) : "连不上服务器";
        return (reset ? "恢复默认失败，未恢复：" : "保存失败，未保存：") + r
            + (reset ? "。已修改状态保持不变。" : "。编辑内容和草稿已保留，可改好后重试。");
    }

    static String successMessage(boolean reset, String title, int distributedCount) {
        String t = clean(title);
        String head = reset ? ("✅ 已恢复默认「" + t + "」") : ("✅ 已保存系统规则「" + t + "」");
        if (distributedCount > 0) head += "，已下发 " + distributedCount + " 位成员";
        return head + "。规则列表已刷新。";
    }
}
