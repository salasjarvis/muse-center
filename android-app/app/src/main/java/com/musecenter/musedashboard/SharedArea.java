package com.musecenter.musedashboard;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 共享区纯逻辑（无 Android 依赖，可 JVM 单测）v2.9.44：
 * 服务器 action=shared_area_status 的容错解析、排序去重、格式化与增量签名。
 * 界面层把 JSONObject 转成 Map/List 纯数据后交给这里，字段名略有差异也能读；
 * 接口未部署（ok=false / unknown action 等）归为 WAITING，界面显示友好等待提示不崩溃。
 *
 * 约定字段：projects[{name,file_count,work_count,updated_at}]
 *           files[{project,path,size,owner,modified_at,kind}]
 *           activity[{who,project,path,action,at}]、patrol 在线成员。
 */
final class SharedArea {
    private SharedArea() {}

    static final String SECTION = "shared";
    static final String LABEL = "共享区";
    static final String ACTION = "shared_area_status";

    static final int OK = 0;
    static final int WAITING = 1;   // 接口未部署/暂不可用，等部署后自动恢复
    static final int ERROR = 2;     // 其他错误（鉴权、参数等），如实显示

    static final int MAX_FILES = 500;
    static final int MAX_ACTIVITY = 300;
    static final int FILE_WINDOW = 60;
    static final int ACTIVITY_WINDOW = 50;

    static final class Project {
        String name = "";
        int fileCount = -1;   // 源码数，-1=服务器没给
        int workCount = -1;   // 作品数，-1=服务器没给
        String updatedAt = "";
        long updatedMs = 0;
    }

    static final class FileItem {
        String project = "";
        String path = "";
        String name = "";
        long size = -1;       // -1=未知
        String owner = "";
        String modifiedAt = "";
        long modifiedMs = 0;
        String kind = "file"; // source / work / file
    }

    static final class Activity {
        String who = "";
        String project = "";
        String path = "";
        String action = "";   // 原始动作
        String detail = "";
        String at = "";
        long atMs = 0;
    }

    static final class Member {
        String name = "";
        boolean online = false;
        boolean busy = false;
        String status = "";   // 服务器原始状态文字，可空
        String lastSeen = "";
    }

    static final class Model {
        int state = WAITING;
        String message = "";
        final List<Project> projects = new ArrayList<>();
        final List<FileItem> files = new ArrayList<>();
        final List<Activity> activity = new ArrayList<>();
        final List<Member> members = new ArrayList<>();
        String generatedAt = "";

        int onlineCount() {
            int n = 0;
            for (Member m : members) if (m.online || m.busy) n++;
            return n;
        }
        int sourceCount() {
            int n = 0;
            for (FileItem f : files) if ("source".equals(f.kind)) n++;
            return n;
        }
        int workCount() {
            int n = 0;
            for (FileItem f : files) if ("work".equals(f.kind)) n++;
            return n;
        }
    }

    // ---------- 解析 ----------

    /** root 为 Map 纯数据（界面层由 JSONObject 转换）；任何异常形态都不抛错。 */
    static Model parse(Object rootObj) {
        Model m = new Model();
        Map<String, Object> root = asMap(rootObj);
        if (root == null) {
            m.state = WAITING;
            m.message = "共享区接口还没有返回数据，正在等待服务器部署。";
            return m;
        }
        Map<String, Object> data = unwrap(root);
        Object okVal = first(data, "ok", "success");
        if (okVal == null) okVal = first(root, "ok", "success");
        String msg = str(first(data, "error", "message", "msg", "detail"));
        if (msg.isEmpty()) msg = str(first(root, "error", "message", "msg"));
        boolean hasData = hasAny(data, "projects", "project_list", "shared_projects",
                "files", "file_list", "shared_files", "activity", "activities",
                "events", "patrol", "online_members", "members", "presence");
        if (Boolean.FALSE.equals(okVal) || (okVal instanceof String
                && ("false".equalsIgnoreCase((String) okVal) || "0".equals(okVal)))) {
            m.state = looksUndeployed(msg) ? WAITING : ERROR;
            m.message = friendlyMessage(m.state, msg);
            return m;
        }
        if (!hasData && okVal == null) {
            // 没有 ok 也没有任何共享区字段：多半是旧服务器不认识这个 action
            m.state = WAITING;
            m.message = friendlyMessage(WAITING, msg);
            return m;
        }
        m.state = OK;
        m.message = msg;
        m.generatedAt = str(first(data, "generated_at", "server_time", "now", "updated_at"));
        parseProjects(m, first(data, "projects", "project_list", "shared_projects", "dirs", "folders"));
        parseFiles(m, first(data, "files", "file_list", "shared_files", "items"));
        parseActivity(m, first(data, "activity", "activities", "events", "recent",
                "history", "logs", "feed"));
        parsePatrol(m, first(data, "patrol", "online_members", "members", "presence", "online"));
        sortAndDedupe(m);
        return m;
    }

    /** 数据可能包在 data/shared_area/result 里一层，剥到含共享区字段的那层。 */
    private static Map<String, Object> unwrap(Map<String, Object> root) {
        if (hasAny(root, "projects", "files", "activity", "patrol", "members",
                "project_list", "file_list", "activities", "online_members"))
            return root;
        String[] wraps = {"data", "shared_area", "result", "shared", "payload"};
        for (String w : wraps) {
            Map<String, Object> inner = asMap(root.get(w));
            if (inner != null) return inner;
        }
        return root;
    }

    private static void parseProjects(Model m, Object v) {
        for (Object item : asList(v)) {
            Map<String, Object> o = asMap(item);
            Project p = new Project();
            if (o == null) {
                p.name = str(item);
                if (p.name.isEmpty()) continue;
            } else {
                p.name = str(first(o, "name", "project", "title", "dir", "path"));
                if (p.name.isEmpty()) continue;
                p.fileCount = countOf(first(o, "file_count", "source_count", "src_count",
                        "code_count", "files"));
                p.workCount = countOf(first(o, "work_count", "works", "artifact_count",
                        "output_count", "product_count"));
                p.updatedAt = str(first(o, "updated_at", "modified_at", "last_modified",
                        "mtime", "updated", "time"));
                p.updatedMs = timeMs(first(o, "updated_at", "modified_at", "last_modified",
                        "mtime", "updated", "time"));
            }
            m.projects.add(p);
        }
    }

    private static void parseFiles(Model m, Object v) {
        for (Object item : asList(v)) {
            Map<String, Object> o = asMap(item);
            FileItem f = new FileItem();
            if (o == null) {
                f.path = str(item);
                if (f.path.isEmpty()) continue;
            } else {
                f.path = str(first(o, "path", "filepath", "file_path", "file"));
                f.name = str(first(o, "name", "filename", "basename"));
                if (f.path.isEmpty()) f.path = f.name;
                if (f.path.isEmpty()) continue;
                f.project = str(first(o, "project", "project_name", "dir", "folder"));
                f.size = longOf(first(o, "size", "bytes", "file_size"), -1);
                f.owner = str(first(o, "owner", "who", "member", "author", "updated_by", "by"));
                Object mt = first(o, "modified_at", "updated_at", "mtime", "time", "at");
                f.modifiedAt = str(mt);
                f.modifiedMs = timeMs(mt);
                f.kind = normalizeKind(str(first(o, "kind", "type", "category")), f.path);
            }
            if (f.name.isEmpty()) f.name = baseName(f.path);
            if (f.project.isEmpty()) f.project = topDir(f.path);
            m.files.add(f);
            if (m.files.size() >= MAX_FILES) break;
        }
    }

    private static void parseActivity(Model m, Object v) {
        for (Object item : asList(v)) {
            Map<String, Object> o = asMap(item);
            if (o == null) continue;
            Activity a = new Activity();
            a.who = str(first(o, "who", "member", "name", "actor", "owner", "by", "user"));
            a.project = str(first(o, "project", "project_name", "dir"));
            a.path = str(first(o, "path", "filepath", "file_path", "file", "target"));
            a.action = str(first(o, "action", "op", "type", "event", "verb"));
            a.detail = str(first(o, "detail", "note", "desc", "description", "summary"));
            Object at = first(o, "at", "time", "created_at", "timestamp", "ts", "modified_at");
            a.at = str(at);
            a.atMs = timeMs(at);
            if (a.who.isEmpty() && a.path.isEmpty() && a.action.isEmpty()) continue;
            if (a.project.isEmpty()) a.project = topDir(a.path);
            m.activity.add(a);
            if (m.activity.size() >= MAX_ACTIVITY) break;
        }
    }

    /** patrol 形态多变：字符串数组 / 对象数组 / {online:[],members:[]} / 名字→状态映射。 */
    private static void parsePatrol(Model m, Object v) {
        if (v == null) return;
        Map<String, Object> map = asMap(v);
        if (map != null) {
            Object inner = first(map, "online", "members", "list", "patrol", "all");
            if (inner != null) {
                parsePatrol(m, inner);
                Object busy = first(map, "busy");
                if (busy != null) markBusy(m, busy);
                return;
            }
            // 名字 -> true/false/状态文字/对象
            for (Map.Entry<String, Object> e : map.entrySet()) {
                Member mem = new Member();
                mem.name = e.getKey() == null ? "" : e.getKey().trim();
                if (mem.name.isEmpty()) continue;
                applyMemberState(mem, e.getValue());
                m.members.add(mem);
            }
            return;
        }
        for (Object item : asList(v)) {
            Member mem = new Member();
            Map<String, Object> o = asMap(item);
            if (o == null) {
                mem.name = str(item);
                mem.online = true; // 纯名字数组默认是在线名单
            } else {
                mem.name = str(first(o, "name", "member", "who", "user"));
                mem.lastSeen = str(first(o, "last_seen", "last_at", "seen_at", "at", "time"));
                Object st = first(o, "status", "state");
                mem.status = str(st);
                Object on = first(o, "online", "is_online", "connected");
                Object busy = first(o, "busy", "is_busy", "working");
                if (on != null) mem.online = truthy(on);
                if (busy != null) mem.busy = truthy(busy);
                if (on == null && busy == null) applyMemberState(mem, st);
                if (mem.busy) mem.online = true;
            }
            if (!mem.name.isEmpty()) m.members.add(mem);
        }
    }

    private static void markBusy(Model m, Object busyList) {
        Set<String> names = new HashSet<>();
        for (Object item : asList(busyList)) {
            Map<String, Object> o = asMap(item);
            names.add(o == null ? str(item) : str(first(o, "name", "member", "who")));
        }
        for (Member mem : m.members) if (names.contains(mem.name)) {
            mem.busy = true;
            mem.online = true;
        }
    }

    private static void applyMemberState(Member mem, Object v) {
        if (v == null) { mem.online = true; return; }
        if (v instanceof Boolean || v instanceof Number) { mem.online = truthy(v); return; }
        Map<String, Object> o = asMap(v);
        if (o != null) {
            Object on = first(o, "online", "is_online", "connected");
            Object busy = first(o, "busy", "is_busy", "working");
            if (on != null) mem.online = truthy(on);
            if (busy != null) mem.busy = truthy(busy);
            mem.status = str(first(o, "status", "state"));
            if (on == null && busy == null) applyMemberState(mem, mem.status);
            if (mem.busy) mem.online = true;
            return;
        }
        String s = str(v).toLowerCase(Locale.ROOT);
        mem.status = str(v);
        if (s.contains("busy") || s.contains("working") || s.contains("忙")) {
            mem.busy = true; mem.online = true;
        } else if (s.contains("offline") || s.contains("离线") || s.equals("off")
                || s.equals("false") || s.equals("0")) {
            mem.online = false;
        } else {
            mem.online = true; // online/在线/未知状态都按在岗显示，不误报离线
        }
    }

    private static void sortAndDedupe(Model m) {
        // 项目：最近更新在前；同名去重保留信息更全的一条
        Map<String, Project> byName = new LinkedHashMap<>();
        for (Project p : m.projects) {
            Project old = byName.get(p.name);
            if (old == null || p.updatedMs > old.updatedMs) byName.put(p.name, p);
        }
        m.projects.clear();
        m.projects.addAll(byName.values());
        Collections.sort(m.projects, new Comparator<Project>() {
            public int compare(Project a, Project b) {
                int c = compareTimeDesc(a.updatedMs, a.updatedAt, b.updatedMs, b.updatedAt);
                return c != 0 ? c : a.name.compareTo(b.name);
            }
        });
        // 文件：同项目同路径去重保留最新，整体最近修改在前
        Map<String, FileItem> byPath = new LinkedHashMap<>();
        for (FileItem f : m.files) {
            String k = f.project + "\n" + f.path;
            FileItem old = byPath.get(k);
            if (old == null || f.modifiedMs >= old.modifiedMs) byPath.put(k, f);
        }
        m.files.clear();
        m.files.addAll(byPath.values());
        Collections.sort(m.files, new Comparator<FileItem>() {
            public int compare(FileItem a, FileItem b) {
                int c = compareTimeDesc(a.modifiedMs, a.modifiedAt, b.modifiedMs, b.modifiedAt);
                return c != 0 ? c : a.path.compareTo(b.path);
            }
        });
        // 活动：完全重复去重，最新在前
        Set<String> seen = new HashSet<>();
        List<Activity> acts = new ArrayList<>();
        for (Activity a : m.activity) {
            String k = a.who + "|" + a.action + "|" + a.path + "|" + a.at + "|" + a.detail;
            if (seen.add(k)) acts.add(a);
        }
        m.activity.clear();
        m.activity.addAll(acts);
        Collections.sort(m.activity, new Comparator<Activity>() {
            public int compare(Activity a, Activity b) {
                return compareTimeDesc(a.atMs, a.at, b.atMs, b.at);
            }
        });
        // 成员：同名去重（在线优先），忙碌/在线在前
        Map<String, Member> byMember = new LinkedHashMap<>();
        for (Member mem : m.members) {
            Member old = byMember.get(mem.name);
            if (old == null || (mem.online && !old.online) || (mem.busy && !old.busy))
                byMember.put(mem.name, mem);
        }
        m.members.clear();
        m.members.addAll(byMember.values());
        Collections.sort(m.members, new Comparator<Member>() {
            public int compare(Member a, Member b) {
                int ra = a.busy ? 0 : a.online ? 1 : 2;
                int rb = b.busy ? 0 : b.online ? 1 : 2;
                return ra != rb ? ra - rb : a.name.compareTo(b.name);
            }
        });
    }

    private static int compareTimeDesc(long aMs, String aRaw, long bMs, String bRaw) {
        if (aMs > 0 && bMs > 0) return aMs == bMs ? 0 : (aMs > bMs ? -1 : 1);
        if (aMs > 0) return -1;
        if (bMs > 0) return 1;
        String a = aRaw == null ? "" : aRaw.replace('T', ' ');
        String b = bRaw == null ? "" : bRaw.replace('T', ' ');
        return b.compareTo(a);
    }

    // ---------- 筛选与汇总 ----------

    static List<FileItem> filterFiles(Model m, String project, String kind) {
        List<FileItem> out = new ArrayList<>();
        if (m == null) return out;
        for (FileItem f : m.files) {
            if (project != null && !project.isEmpty() && !project.equals(f.project)) continue;
            if (kind != null && !"all".equals(kind) && !kind.equals(f.kind)) continue;
            out.add(f);
        }
        return out;
    }

    static List<Activity> filterActivity(Model m, String project) {
        List<Activity> out = new ArrayList<>();
        if (m == null) return out;
        for (Activity a : m.activity) {
            if (project != null && !project.isEmpty() && !project.equals(a.project)) continue;
            out.add(a);
        }
        return out;
    }

    static String summary(Model m) {
        if (m == null) return "";
        StringBuilder sb = new StringBuilder();
        sb.append(m.projects.size()).append(" 个项目 · ")
          .append(m.files.size()).append(" 个文件（源码 ").append(m.sourceCount())
          .append(" · 作品 ").append(m.workCount()).append("）");
        if (!m.members.isEmpty())
            sb.append(" · 成员在线 ").append(m.onlineCount()).append("/").append(m.members.size());
        return sb.toString();
    }

    // ---------- 行键与增量签名（界面按此复用 View，只重建变化的行） ----------

    static String projectKey(Project p) { return "p:" + p.name; }
    static String fileKey(FileItem f) { return "f:" + f.project + "\n" + f.path; }
    static String activityKey(Activity a) {
        return "a:" + a.who + "|" + a.action + "|" + a.path + "|" + a.at + "|" + a.detail;
    }
    static String memberKey(Member mem) { return "m:" + mem.name; }

    static String projectSig(Project p, boolean selected, long nowMs) {
        return p.name + "|" + p.fileCount + "|" + p.workCount + "|"
                + fmtTime(p.updatedAt, p.updatedMs, nowMs) + "|" + selected;
    }
    static String fileSig(FileItem f, long nowMs) {
        return f.project + "|" + f.path + "|" + f.size + "|" + f.owner + "|"
                + f.kind + "|" + fmtTime(f.modifiedAt, f.modifiedMs, nowMs);
    }
    static String activitySig(Activity a, long nowMs) {
        return a.who + "|" + a.action + "|" + a.project + "|" + a.path + "|"
                + a.detail + "|" + fmtTime(a.at, a.atMs, nowMs);
    }
    static String memberSig(Member mem) {
        return mem.name + "|" + mem.online + "|" + mem.busy + "|" + mem.status;
    }

    // ---------- 格式化 ----------

    static String normalizeKind(String raw, String path) {
        String k = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (k.contains("source") || k.contains("code") || k.equals("src") || k.contains("源码"))
            return "source";
        if (k.contains("work") || k.contains("artifact") || k.contains("output")
                || k.contains("作品") || k.contains("成品") || k.contains("product"))
            return "work";
        if (!k.isEmpty() && !k.equals("file") && !k.contains("文件")) {
            // 未知 kind 不硬猜成源码/作品，落到按路径推断
        } else if (!k.isEmpty()) {
            return "file";
        }
        String p = path == null ? "" : path.toLowerCase(Locale.ROOT);
        if (p.contains("/works/") || p.contains("作品") || p.contains("/output/")
                || p.contains("/dist/") || p.contains("/build/")
                || p.endsWith(".apk") || p.endsWith(".zip") || p.endsWith(".exe")
                || p.endsWith(".png") || p.endsWith(".jpg") || p.endsWith(".mp4")
                || p.endsWith(".pdf"))
            return "work";
        if (p.contains("/src/") || p.contains("源码") || p.contains("/source/")
                || p.endsWith(".java") || p.endsWith(".kt") || p.endsWith(".py")
                || p.endsWith(".js") || p.endsWith(".ts") || p.endsWith(".html")
                || p.endsWith(".css") || p.endsWith(".php") || p.endsWith(".go")
                || p.endsWith(".rs") || p.endsWith(".c") || p.endsWith(".cpp")
                || p.endsWith(".h") || p.endsWith(".md") || p.endsWith(".json")
                || p.endsWith(".xml") || p.endsWith(".sh") || p.endsWith(".gradle"))
            return "source";
        return "file";
    }

    static String kindLabel(String kind) {
        if ("source".equals(kind)) return "源码";
        if ("work".equals(kind)) return "作品";
        return "文件";
    }

    static String actionLabel(String raw) {
        String a = raw == null ? "" : raw.trim();
        if (a.isEmpty()) return "操作";
        String k = a.toLowerCase(Locale.ROOT);
        if (k.contains("create") || k.contains("add") || k.contains("new")
                || a.contains("新建") || a.contains("创建")) return "新建";
        if (k.contains("upload") || a.contains("上传")) return "上传";
        if (k.contains("delete") || k.contains("remove") || a.contains("删除")) return "删除";
        if (k.contains("rename") || a.contains("重命名")) return "重命名";
        if (k.contains("move") || a.contains("移动")) return "移动";
        if (k.contains("build") || k.contains("compile") || k.contains("pack")
                || a.contains("编译") || a.contains("打包")) return "编译打包";
        if (k.contains("download") || a.contains("下载")) return "下载";
        if (k.contains("sync") || a.contains("同步")) return "同步";
        if (k.contains("claim") || a.contains("认领")) return "认领";
        if (k.contains("done") || k.contains("complete") || k.contains("finish")
                || a.contains("完成")) return "完成";
        if (k.contains("view") || k.contains("read") || k.contains("open")
                || a.contains("查看") || a.contains("打开")) return "查看";
        if (k.contains("edit") || k.contains("modif") || k.contains("update")
                || k.contains("write") || k.contains("save")
                || a.contains("修改") || a.contains("编辑") || a.contains("更新"))
            return "修改";
        return a.length() > 8 ? a.substring(0, 8) : a;
    }

    static String memberStatusLabel(Member mem) {
        if (mem == null) return "";
        if (mem.busy) return "忙碌";
        if (mem.online) return "在线";
        return "离线";
    }

    static String fmtSize(long bytes) {
        if (bytes < 0) return "";
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB", "TB"};
        double v = bytes;
        int i = -1;
        while (v >= 1024 && i < units.length - 1) { v /= 1024.0; i++; }
        String s = String.format(Locale.ROOT, "%.1f", v);
        if (s.endsWith(".0")) s = s.substring(0, s.length() - 2);
        return s + " " + units[i];
    }

    /** 时间显示：相对时间优先；只有字符串时截成 MM-dd HH:mm；未知返回空串由界面省略。 */
    static String fmtTime(String raw, long ms, long nowMs) {
        if (ms > 0) {
            long diff = nowMs - ms;
            if (diff >= 0 && diff < 60_000) return "刚刚";
            if (diff >= 60_000 && diff < 3_600_000) return (diff / 60_000) + "分钟前";
            if (diff >= 3_600_000 && diff < 6 * 3_600_000L) return (diff / 3_600_000) + "小时前";
            Calendar c = Calendar.getInstance();
            c.setTimeInMillis(ms);
            Calendar now = Calendar.getInstance();
            now.setTimeInMillis(nowMs);
            String hm = String.format(Locale.ROOT, "%02d:%02d",
                    c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
            if (sameDay(c, now)) return "今天 " + hm;
            now.add(Calendar.DAY_OF_YEAR, -1);
            if (sameDay(c, now)) return "昨天 " + hm;
            if (c.get(Calendar.YEAR) == Calendar.getInstance().get(Calendar.YEAR))
                return String.format(Locale.ROOT, "%02d-%02d %s",
                        c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH), hm);
            return String.format(Locale.ROOT, "%04d-%02d-%02d",
                    c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1,
                    c.get(Calendar.DAY_OF_MONTH));
        }
        String s = raw == null ? "" : raw.trim().replace('T', ' ');
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return "";
        // yyyy-MM-dd HH:mm:ss -> MM-dd HH:mm
        if (s.length() >= 16 && s.charAt(4) == '-' && s.charAt(7) == '-')
            return s.substring(5, 16);
        return s.length() > 16 ? s.substring(0, 16) : s;
    }

    private static boolean sameDay(Calendar a, Calendar b) {
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
                && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }

    static String baseName(String path) {
        if (path == null) return "";
        String p = path.replace('\\', '/');
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        int i = p.lastIndexOf('/');
        return i >= 0 ? p.substring(i + 1) : p;
    }

    static String topDir(String path) {
        if (path == null) return "";
        String p = path.replace('\\', '/');
        while (p.startsWith("./")) p = p.substring(2);
        while (p.startsWith("/")) p = p.substring(1);
        int i = p.indexOf('/');
        return i > 0 ? p.substring(0, i) : "";
    }

    // ---------- 接口未部署判定与友好文案 ----------

    static boolean looksUndeployed(String msg) {
        if (msg == null) return true;
        String s = msg.toLowerCase(Locale.ROOT);
        return s.isEmpty() || s.contains("unknown") || s.contains("not found")
                || s.contains("404") || s.contains("not implement")
                || s.contains("unsupported") || s.contains("no such")
                || s.contains("invalid action") || s.contains("bad action")
                || msg.contains("未部署") || msg.contains("不存在")
                || msg.contains("未上线") || msg.contains("稍后");
    }

    static String friendlyMessage(int state, String serverMsg) {
        if (state == WAITING)
            return "共享区接口正在部署，部署完成后这里会自动显示项目、文件和成员动态，不用重新装软件。";
        String m = serverMsg == null ? "" : serverMsg.trim();
        return m.isEmpty() ? "共享区数据读取失败，稍后会自动重试。"
                : "共享区数据读取失败：" + m;
    }

    // ---------- 纯数据小工具 ----------

    @SuppressWarnings("unchecked")
    static Map<String, Object> asMap(Object v) {
        if (!(v instanceof Map)) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet())
            out.put(String.valueOf(e.getKey()), e.getValue());
        return out;
    }

    static List<Object> asList(Object v) {
        List<Object> out = new ArrayList<>();
        if (v instanceof List) out.addAll((List<?>) v);
        else if (v instanceof Object[]) Collections.addAll(out, (Object[]) v);
        return out;
    }

    static Object first(Map<String, Object> o, String... keys) {
        if (o == null) return null;
        for (String k : keys) {
            Object v = o.get(k);
            if (v != null && !"null".equals(String.valueOf(v))) return v;
        }
        return null;
    }

    static boolean hasAny(Map<String, Object> o, String... keys) {
        if (o == null) return false;
        for (String k : keys) if (o.get(k) != null) return true;
        return false;
    }

    static String str(Object v) {
        if (v == null) return "";
        if (v instanceof Map || v instanceof List) return "";
        String s = String.valueOf(v).trim();
        return "null".equalsIgnoreCase(s) ? "" : s;
    }

    static boolean truthy(Object v) {
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).doubleValue() != 0;
        String s = str(v).toLowerCase(Locale.ROOT);
        return s.equals("true") || s.equals("1") || s.equals("yes") || s.equals("online")
                || s.contains("在线") || s.contains("忙");
    }

    static long longOf(Object v, long def) {
        if (v instanceof Number) return ((Number) v).longValue();
        String s = str(v);
        if (s.isEmpty()) return def;
        try { return (long) Double.parseDouble(s); } catch (Exception e) { return def; }
    }

    /** 计数：数字直接用；列表用长度；缺失 -1。 */
    static int countOf(Object v) {
        if (v == null) return -1;
        if (v instanceof List) return ((List<?>) v).size();
        long n = longOf(v, -1);
        return n < 0 ? -1 : (int) Math.min(n, Integer.MAX_VALUE);
    }

    /** 时间转毫秒：数字秒/毫秒、数字字符串、yyyy-MM-dd HH:mm:ss / ISO 均可；失败 0。 */
    static long timeMs(Object v) {
        if (v == null) return 0;
        if (v instanceof Number) return epochMs(((Number) v).longValue());
        String s = str(v);
        if (s.isEmpty()) return 0;
        try {
            double d = Double.parseDouble(s);
            return epochMs((long) d);
        } catch (Exception ignored) { }
        String norm = s.replace('T', ' ');
        int dot = norm.indexOf('.');
        if (dot > 0 && norm.length() > 19) norm = norm.substring(0, dot);
        norm = norm.replaceAll("[+-]\\d{2}:?\\d{2}$", "").trim();
        String[] patterns = {"yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy/MM/dd HH:mm:ss",
                "yyyy/MM/dd HH:mm", "yyyy-MM-dd"};
        for (String pat : patterns) {
            try {
                SimpleDateFormat f = new SimpleDateFormat(pat, Locale.ROOT);
                f.setLenient(false);
                return f.parse(norm).getTime();
            } catch (Exception ignored) { }
        }
        return 0;
    }

    private static long epochMs(long v) {
        if (v <= 0) return 0;
        if (v >= 100_000_000_000L) return v;          // 已是毫秒
        if (v >= 100_000_000L) return v * 1000L;      // 秒
        return 0;
    }

    /** 成员头像底色下标：名字哈希稳定映射，界面取 UiTokens.ACCENTS。 */
    static int accentIndex(String name, int paletteSize) {
        if (paletteSize <= 0) return 0;
        int h = name == null ? 0 : name.hashCode();
        return Math.floorMod(h, paletteSize);
    }
}
