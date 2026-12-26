package com.musecenter.musedashboard;
import java.util.*;
/** v2.9.44 共享区：容错解析 / 排序去重 / 筛选 / 格式化 / 增量签名 / 轮询调度。 */
public class V2944SharedAreaTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    static Map<String,Object> map(Object... kv){
        Map<String,Object> m=new LinkedHashMap<>();
        for(int i=0;i<kv.length;i+=2)m.put(String.valueOf(kv[i]),kv[i+1]);
        return m;
    }
    static List<Object> list(Object... v){return new ArrayList<>(Arrays.asList(v));}

    public static void main(String[] a){
        long now=SharedArea.timeMs("2026-12-26 12:00:00");
        ok(now>0,"timeMs string parse");

        // ---- 标准字段全量解析 ----
        Map<String,Object> root=map(
            "ok",true,
            "projects",list(
                map("name","旧项目","file_count",3,"work_count",1,"updated_at","2026-12-25 09:00:00"),
                map("name","Muse中心","file_count",42,"work_count",5,"updated_at","2026-12-26 11:30:00")),
            "files",list(
                map("project","Muse中心","path","Muse中心/src/CenterActivity.java","size",204800,
                    "owner","卧龙","modified_at","2026-12-26 11:20:00","kind","source"),
                map("project","Muse中心","path","Muse中心/works/app.apk","size",10485760,
                    "owner","颜良","modified_at","2026-12-26 11:40:00","kind","work"),
                map("project","旧项目","path","旧项目/readme.txt","size",512,
                    "owner","文丑","modified_at","2026-12-24 08:00:00")),
            "activity",list(
                map("who","颜良","project","Muse中心","path","Muse中心/works/app.apk",
                    "action","upload","at","2026-12-26 11:40:00"),
                map("who","卧龙","project","Muse中心","path","Muse中心/src/CenterActivity.java",
                    "action","edit","at","2026-12-26 11:20:00")),
            "patrol",list(
                map("name","凤雏","online",true),
                map("name","卧龙","online",true,"busy",true),
                map("name","马超","online",false)));
        SharedArea.Model m=SharedArea.parse(root);
        ok(m.state==SharedArea.OK,"standard parse ok");
        ok(m.projects.size()==2&&"Muse中心".equals(m.projects.get(0).name),"projects sorted by updated desc");
        ok(m.projects.get(0).fileCount==42&&m.projects.get(0).workCount==5,"project counts");
        ok(m.files.size()==3&&m.files.get(0).path.endsWith("app.apk"),"files sorted by modified desc");
        ok("work".equals(m.files.get(0).kind)&&"source".equals(m.files.get(1).kind),"file kinds kept");
        ok("file".equals(m.files.get(2).kind),"unknown ext kind=file");
        ok("app.apk".equals(m.files.get(0).name),"file basename");
        ok(m.activity.size()==2&&"颜良".equals(m.activity.get(0).who),"activity newest first");
        ok(m.members.size()==3&&m.onlineCount()==2,"patrol online count");
        ok("卧龙".equals(m.members.get(0).name)&&m.members.get(0).busy,"busy member first");
        ok(SharedArea.summary(m).contains("2 个项目")&&SharedArea.summary(m).contains("成员在线 2/3"),"summary "+SharedArea.summary(m));

        // ---- 筛选 ----
        ok(SharedArea.filterFiles(m,"Muse中心","all").size()==2,"filter by project");
        ok(SharedArea.filterFiles(m,"","source").size()==1,"filter by kind source");
        ok(SharedArea.filterFiles(m,"","work").size()==1,"filter by kind work");
        ok(SharedArea.filterFiles(m,"不存在","all").isEmpty(),"filter unknown project empty");
        ok(SharedArea.filterActivity(m,"旧项目").isEmpty(),"filter activity empty");
        ok(SharedArea.filterFiles(null,"","all").isEmpty(),"filter null model safe");

        // ---- 别名字段 + 包裹层 + patrol 字符串数组 ----
        Map<String,Object> alias=map("data",map(
            "project_list",list(map("project","别名项目","source_count",7,"artifact_count",2,
                "mtime",1766721600L)),
            "file_list",list(map("filepath","别名项目/src/Main.kt","bytes","1024",
                "who","子龙","mtime","2026-12-26T10:00:00")),
            "events",list(map("member","子龙","file","别名项目/src/Main.kt",
                "op","created","timestamp",1766725200L,"note","新建入口")),
            "online_members",list("凤雏","潘凤")));
        SharedArea.Model am=SharedArea.parse(alias);
        ok(am.state==SharedArea.OK,"alias parse ok");
        ok(am.projects.size()==1&&am.projects.get(0).fileCount==7&&am.projects.get(0).workCount==2,"alias project counts");
        ok(am.files.size()==1&&"source".equals(am.files.get(0).kind)
            &&"别名项目".equals(am.files.get(0).project)&&am.files.get(0).size==1024,"alias file + kind infer + topdir");
        ok(am.activity.size()==1&&"新建".equals(SharedArea.actionLabel(am.activity.get(0).action)),"alias activity action label");
        ok(am.members.size()==2&&am.onlineCount()==2,"patrol string list online");

        // ---- patrol 其他形态 ----
        SharedArea.Model pm=SharedArea.parse(map("ok",true,"patrol",
            map("online",list("卧龙","颜良"),"busy",list("颜良"))));
        ok(pm.members.size()==2&&pm.onlineCount()==2,"patrol map online+busy");
        boolean yanBusy=false;for(SharedArea.Member mem:pm.members)if("颜良".equals(mem.name))yanBusy=mem.busy;
        ok(yanBusy,"patrol busy marked");
        SharedArea.Model pm2=SharedArea.parse(map("ok",true,"patrol",
            map("卧龙","online","马超","offline","潘凤",true)));
        ok(pm2.members.size()==3&&pm2.onlineCount()==2,"patrol name->status map");
        SharedArea.Model pm3=SharedArea.parse(map("ok",true,"members",
            list(map("name","文丑","status","忙碌"),map("name","子龙","status","离线"))));
        ok(pm3.onlineCount()==1&&pm3.members.get(0).busy,"members status text busy/offline");

        // ---- 接口未部署 / 错误 / 空数据：不崩溃、友好等待 ----
        SharedArea.Model w1=SharedArea.parse(map("ok",false,"error","unknown action"));
        ok(w1.state==SharedArea.WAITING&&w1.message.contains("正在部署"),"unknown action waiting");
        SharedArea.Model w2=SharedArea.parse(null);
        ok(w2.state==SharedArea.WAITING,"null root waiting");
        SharedArea.Model w3=SharedArea.parse("not a map");
        ok(w3.state==SharedArea.WAITING,"non-map root waiting");
        SharedArea.Model w4=SharedArea.parse(map("hello","world"));
        ok(w4.state==SharedArea.WAITING,"no shared fields waiting");
        SharedArea.Model e1=SharedArea.parse(map("ok",false,"error","unauthorized token"));
        ok(e1.state==SharedArea.ERROR&&e1.message.contains("unauthorized"),"auth error not waiting");
        SharedArea.Model empty=SharedArea.parse(map("ok",true,"projects",list(),"files",list(),
            "activity",list(),"patrol",list()));
        ok(empty.state==SharedArea.OK&&empty.projects.isEmpty()&&empty.files.isEmpty(),"deployed but empty ok");
        ok(SharedArea.looksUndeployed("HTTP 404")&&SharedArea.looksUndeployed("")
            &&!SharedArea.looksUndeployed("unauthorized"),"looksUndeployed");

        // ---- 去重 ----
        SharedArea.Model dup=SharedArea.parse(map("ok",true,
            "files",list(
                map("project","P","path","P/a.java","size",1,"modified_at","2026-12-26 10:00:00"),
                map("project","P","path","P/a.java","size",2,"modified_at","2026-12-26 11:00:00")),
            "activity",list(
                map("who","卧龙","action","edit","path","P/a.java","at","2026-12-26 11:00:00"),
                map("who","卧龙","action","edit","path","P/a.java","at","2026-12-26 11:00:00")),
            "patrol",list(map("name","卧龙","online",false),map("name","卧龙","online",true))));
        ok(dup.files.size()==1&&dup.files.get(0).size==2,"file dedupe keep newest");
        ok(dup.activity.size()==1,"activity dedupe");
        ok(dup.members.size()==1&&dup.members.get(0).online,"member dedupe online wins");

        // ---- 格式化 ----
        ok("512 B".equals(SharedArea.fmtSize(512)),"fmtSize B");
        ok("1 KB".equals(SharedArea.fmtSize(1024)),"fmtSize KB");
        ok("200 KB".equals(SharedArea.fmtSize(204800)),"fmtSize 200KB");
        ok("10 MB".equals(SharedArea.fmtSize(10485760)),"fmtSize MB");
        ok("".equals(SharedArea.fmtSize(-1)),"fmtSize unknown empty");
        ok("刚刚".equals(SharedArea.fmtTime("",now-30_000,now)),"fmtTime just now");
        ok("30分钟前".equals(SharedArea.fmtTime("",now-30*60_000,now)),"fmtTime minutes");
        ok("2小时前".equals(SharedArea.fmtTime("",now-2*3_600_000,now)),"fmtTime hours");
        ok(SharedArea.fmtTime("2026-12-26 11:20:00",0,now).equals("12-26 11:20"),"fmtTime string trim");
        ok("".equals(SharedArea.fmtTime("",0,now)),"fmtTime unknown empty");
        ok(SharedArea.timeMs(1766721600L)==1766721600000L,"epoch sec to ms");
        ok(SharedArea.timeMs(1766721600000L)==1766721600000L,"epoch ms kept");
        ok(SharedArea.timeMs("garbage")==0,"epoch garbage 0");
        ok("修改".equals(SharedArea.actionLabel("modified"))
            &&"上传".equals(SharedArea.actionLabel("upload"))
            &&"删除".equals(SharedArea.actionLabel("delete"))
            &&"编译打包".equals(SharedArea.actionLabel("build"))
            &&"操作".equals(SharedArea.actionLabel("")),"action labels");
        ok("源码".equals(SharedArea.kindLabel("source"))
            &&"作品".equals(SharedArea.kindLabel("work"))
            &&"文件".equals(SharedArea.kindLabel("file")),"kind labels");
        ok("work".equals(SharedArea.normalizeKind("","x/works/a.zip"))
            &&"source".equals(SharedArea.normalizeKind("","x/src/A.java"))
            &&"file".equals(SharedArea.normalizeKind("file","x/src/A.java")),"kind infer vs explicit");
        ok("CenterActivity.java".equals(SharedArea.baseName("a/b/CenterActivity.java")),"baseName");
        ok("Muse中心".equals(SharedArea.topDir("Muse中心/src/A.java")),"topDir");
        ok("".equals(SharedArea.topDir("A.java")),"topDir none");

        // ---- 增量签名：同数据稳定、变化可检出 ----
        SharedArea.FileItem f=m.files.get(1);
        String s1=SharedArea.fileSig(f,now),s2=SharedArea.fileSig(f,now);
        ok(s1.equals(s2),"file sig stable");
        long oldSize=f.size;f.size=oldSize+1;
        ok(!s1.equals(SharedArea.fileSig(f,now)),"file sig changes with size");
        f.size=oldSize;
        SharedArea.Project p=m.projects.get(0);
        ok(!SharedArea.projectSig(p,false,now).equals(SharedArea.projectSig(p,true,now)),
            "project sig changes with selection");
        ok(SharedArea.fileKey(f).contains(f.path),"file key contains path");
        ok(SharedArea.accentIndex("卧龙",8)==SharedArea.accentIndex("卧龙",8)
            &&SharedArea.accentIndex("卧龙",8)>=0&&SharedArea.accentIndex("卧龙",8)<8,"accent stable in range");

        // ---- 轮询调度：只在共享区页、3 秒错峰、离页停 ----
        int due=0;for(int t=0;t<12;t++)if(PerfLogic.sharedDue("shared",t))due++;
        ok(due==4,"sharedDue 3s cadence in page");
        ok(!PerfLogic.sharedDue("center",1)&&!PerfLogic.sharedDue("chat",4)
            &&!PerfLogic.sharedDue(null,1),"sharedDue off page stops");
        ok("shared".equals(SharedArea.SECTION)&&"共享区".equals(SharedArea.LABEL)
            &&"shared_area_status".equals(SharedArea.ACTION),"section/label/action constants");

        System.out.println("ALL "+passed+" PASSED");
    }
}
