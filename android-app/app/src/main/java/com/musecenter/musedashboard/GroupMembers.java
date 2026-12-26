package com.musecenter.musedashboard;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 分组群成员显示纯逻辑：服务器 member_names/member_roles 为准，旧服务器按固定分工兜底。 */
final class GroupMembers {
    private GroupMembers() {}

    static List<String> fallbackNames(String groupScope, String title, boolean general) {
        if (general) return new ArrayList<>(Arrays.asList(
            "老板","助理","凤雏","卧龙","颜良","文丑","子龙","潘凤","马超"));
        if ("tech".equals(groupScope) || "技术组".equals(title)) return new ArrayList<>(Arrays.asList(
            "老板","助理","卧龙","颜良","文丑","子龙","凤雏"));
        if ("test".equals(groupScope) || "测试组".equals(title)) return new ArrayList<>(Arrays.asList(
            "老板","助理","潘凤","马超","凤雏"));
        return new ArrayList<>();
    }

    static Map<String,String> fallbackRoles(String groupScope, String title, boolean general) {
        Map<String,String> r = new LinkedHashMap<>();
        r.put("老板","老板"); r.put("助理","助理·总负责"); r.put("凤雏","项目经理·监督");
        if (general || "tech".equals(groupScope) || "技术组".equals(title)) {
            r.put("卧龙","组长·技术部长"); r.put("颜良","技术组员");
            r.put("文丑","技术组员"); r.put("子龙","技术组员");
        }
        if (general || "test".equals(groupScope) || "测试组".equals(title)) {
            r.put("潘凤","组长·测试验证"); r.put("马超","测试验证");
        }
        return r;
    }

    static List<String> dedupe(List<String> in) {
        List<String> out = new ArrayList<>();
        if (in != null) for (String s : in) {
            String n = s == null ? "" : s.trim();
            if (!n.isEmpty() && !out.contains(n)) out.add(n);
        }
        return out;
    }

    static String shortRole(String name, Map<String,String> roles, String leader) {
        String r = roles == null ? "" : roles.getOrDefault(name, "");
        if (r == null) r = "";
        if (name != null && name.equals(leader) && !r.contains("组长")) r = "组长" + (r.isEmpty() ? "" : "·" + r);
        return r.trim();
    }

    /** 成员条：技术组 · 7人：老板、助理、卧龙（组长）… 凤雏（监督） */
    static String barText(String title, List<String> names, Map<String,String> roles, String leader) {
        List<String> ns = dedupe(names);
        if (ns.isEmpty()) return "";
        StringBuilder b = new StringBuilder();
        b.append(title == null || title.isEmpty() ? "本组" : title)
         .append(" · ").append(ns.size()).append("人：");
        for (int i = 0; i < ns.size(); i++) {
            if (i > 0) b.append("、");
            String n = ns.get(i);
            b.append(n);
            String r = shortRole(n, roles, leader);
            if (r.contains("组长")) b.append("（组长）");
            else if (r.contains("监督")) b.append("（监督）");
            else if (r.contains("总负责")) b.append("（总负责）");
        }
        return b.toString();
    }

    static boolean canMention(String name, List<String> names) {
        List<String> ns = dedupe(names);
        return ns.isEmpty() || ns.contains(name == null ? "" : name.trim());
    }
}
