package com.musecenter.musedashboard;

import java.util.Locale;

/**
 * 成员职位统一显示（v2.9.8）：聊天 / 讨论 / 汇报 / 成员列表共用同一口径。
 * 凤雏·项目经理、卧龙·技术部长、颜良·技术组员、文丑·技术组员、
 * 潘凤·测试验证、助理·验收汇总、老板。
 * 服务器 title 字段（成员编辑保存的新岗位）优先，编辑后立即按新岗位显示；
 * 无 title 时按固定分工映射；@提醒仍用原名，不走这里。
 */
final class MemberTitle {
    private MemberTitle() {}

    /** 固定岗位映射；未知成员返回空串（再由 duty 兜底）。 */
    static String fixedTitle(String name, String role) {
        String n = name == null ? "" : name.trim();
        if ("admin".equals(role) || "老板".equals(n) || "群主".equals(n)
                || "Owner".equalsIgnoreCase(n)) return "老板";
        if ("凤雏".equals(n)) return "项目经理";
        if ("卧龙".equals(n)) return "技术部长";
        if ("颜良".equals(n) || "文丑".equals(n) || "子龙".equals(n)) return "技术组员";
        if ("潘凤".equals(n) || "马超".equals(n)) return "测试验证";
        if ("助理".equals(n) || "小助理".equals(n) || "Jarvis".equalsIgnoreCase(n))
            return "验收汇总";
        return "";
    }

    /** 显示名：老板只显示「老板」；助理统一「助理·验收汇总」；其余「名字·岗位」。 */
    static String displayName(String name, String title, String duty, String role) {
        String n = name == null ? "" : name.trim();
        // 名字里已带「·岗位」时先剥掉，避免重复拼接
        int dot = n.indexOf('·');
        if (dot > 0) n = n.substring(0, dot).trim();
        String t = title == null ? "" : title.trim();
        if ("admin".equals(role) || "老板".equals(n) || "群主".equals(n)
                || "Owner".equalsIgnoreCase(n)) return "老板";
        if ("助理".equals(n) || "小助理".equals(n) || "Jarvis".equalsIgnoreCase(n)) {
            return "助理·" + (t.isEmpty() ? "验收汇总" : t);
        }
        if (n.isEmpty()) return t.isEmpty() ? "成员" : t;
        if (t.isEmpty()) t = fixedTitle(n, role);
        if (t.isEmpty()) t = shortDuty(duty);
        return t.isEmpty() ? n : n + "·" + t;
    }

    /** duty 兜底只取短岗位段，长职责不塞进名字后面。 */
    static String shortDuty(String duty) {
        String d = duty == null ? "" : duty.trim();
        if (d.isEmpty() || d.contains("官方连接")) return "";
        String first = d.split("[·，,；;、/\\s]")[0].trim();
        if (first.length() > 8) return "";
        if (first.equals("技术组")) return "技术组员";
        if (first.equals("测试兼检验员") || first.equals("测试兼检验")) return "测试验证";
        if (first.equals("助理验收汇总")) return "验收汇总";
        return first;
    }

    /** 编辑表单岗位默认值：服务器 title > 固定映射 > duty 短段。 */
    static String defaultTitle(String name, String title, String duty, String role) {
        String t = title == null ? "" : title.trim();
        if (!t.isEmpty()) return t;
        String fixed = fixedTitle(name, role);
        if (!fixed.isEmpty() && !"老板".equals(fixed)) return fixed;
        return shortDuty(duty);
    }

    /** 上级默认值（组织关系）；已有服务器值时不用默认。 */
    static String defaultSupervisor(String name) {
        String n = name == null ? "" : name.trim();
        if ("颜良".equals(n) || "文丑".equals(n) || "子龙".equals(n)) return "卧龙";
        if ("卧龙".equals(n)) return "凤雏";
        if ("潘凤".equals(n)) return "助理";
        if ("马超".equals(n)) return "潘凤";
        if ("凤雏".equals(n)) return "助理";
        if ("助理".equals(n) || "小助理".equals(n)
                || "Jarvis".equalsIgnoreCase(n)) return "老板";
        return "";
    }

    static String normalizeName(String name) {
        String n = name == null ? "" : name.trim();
        int dot = n.indexOf('·');
        return dot > 0 ? n.substring(0, dot).trim() : n;
    }

    static boolean isBoss(String name, String role) {
        String n = normalizeName(name);
        return "admin".equals(role) || "老板".equals(n) || "群主".equals(n)
                || n.toLowerCase(Locale.ROOT).equals("owner");
    }
}
