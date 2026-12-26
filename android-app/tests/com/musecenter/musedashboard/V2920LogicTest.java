package com.musecenter.musedashboard;
import java.util.*;
/** v2.9.20 总分工会话kind绑定/回复头真实挂钩/额度成员回归补充。 */
public class V2920LogicTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    public static void main(String[]a){
        // 1 会话kind感知：聊天类含 chat+total_division
        ok(ChatMode.isChatLikeKind("chat"),"chat like chat");
        ok(ChatMode.isChatLikeKind("total_division"),"chat like total");
        ok(!ChatMode.isChatLikeKind("task"),"task not chat like");
        ok(ChatMode.isTotalDivisionFields("total_division",null,null),"total by kind");
        ok(ChatMode.isTotalDivisionFields("chat","total_division",null),"total by mode");
        ok(ChatMode.isTotalDivisionFields("chat",null,"total_division"),"total by partition");
        ok(ChatMode.isTotalDivisionFields(null,"chief",null),"total by chief alias");
        ok(!ChatMode.isTotalDivisionFields("chat","normal","normal"),"normal not total");
        ok(!ChatMode.isTotalDivisionFields("chat",null,null),"plain chat not total");
        ok(ChatMode.sessionKindMatches("chat","total_division",null,null),"chat filter includes total");
        ok(ChatMode.sessionKindMatches("chat","chat","total_division",null),"chat filter includes total-mode");
        ok(!ChatMode.sessionKindMatches("chat","task",null,null),"chat filter excludes task");
        ok(ChatMode.sessionKindMatches("total_division","chat",null,"total_division"),"total filter by partition");
        ok(!ChatMode.sessionKindMatches("total_division","chat","normal","normal"),"total filter excludes normal");
        ok(ChatMode.sessionKindMatches("task","task",null,null),"task exact");
        ok("⚑ 语音控制".equals(ChatMode.sessionListTitle("语音控制",true,9)),"list title flag");
        ok("⚑ 总分工".equals(ChatMode.sessionListTitle("⚑ 总分工",true,9)),"list title no dup flag");
        ok("⚑ 总分工 #9".equals(ChatMode.sessionListTitle("",true,9)),"list title empty total");
        ok("项目A".equals(ChatMode.sessionListTitle("项目A",false,3)),"list title normal");

        // ChatScope：总分工进列表但不当总聊天
        List<ChatScope.SessionRef> refs=Arrays.asList(
            new ChatScope.SessionRef(5,"总分工","",true,true),
            new ChatScope.SessionRef(2,"总聊天","general",true),
            new ChatScope.SessionRef(7,"项目A","project",false));
        ok(ChatScope.generalSessionId(refs)==2,"general not stolen by total");
        List<ChatScope.SessionRef> ordered=ChatScope.orderedForList(refs);
        ok(ordered.size()==3&&ordered.get(0).id==2,"ordered general first includes total");
        ok(ordered.stream().anyMatch(r->r.id==5&&r.totalDivision),"ordered contains total");
        ok("⚑ 总分工「语音」".equals(ChatScope.labelOf(5,2,"语音",true)),"scope label total");
        // 只有总分工+项目时总聊天取非总分工最小 id
        ok(ChatScope.generalSessionId(Arrays.asList(
            new ChatScope.SessionRef(1,"总分工","",false,true),
            new ChatScope.SessionRef(3,"项目","",false)))==3,"general skips total smallest");

        // 2 loadChatMode 解析
        ok(ChatMode.TOTAL_DIVISION.equals(ChatMode.resolveModeForSession("normal",true)),"total session forces total");
        ok(ChatMode.TOTAL_DIVISION.equals(ChatMode.resolveModeForSession(null,true)),"total session forces total no saved");
        ok(ChatMode.NORMAL.equals(ChatMode.resolveModeForSession("total_division",false)),"non-total saved total back normal");
        ok(ChatMode.DISCUSS.equals(ChatMode.resolveModeForSession("discuss",false)),"non-total keeps discuss");
        ok(ChatMode.NORMAL.equals(ChatMode.resolveModeForSession(null,false)),"new session default normal");

        // 3 新建 kind
        ok("total_division".equals(ChatMode.createKindForMode("total_division","chat")),"create in total mode total kind");
        ok("chat".equals(ChatMode.createKindForMode("normal","chat")),"create normal chat");
        ok("chat".equals(ChatMode.createKindForMode("discuss","chat")),"create discuss chat");
        ok("task".equals(ChatMode.createKindForMode("total_division","task")),"create task unaffected");

        // 4 selectChatMode 动作
        ok(ChatMode.selectModeAction("total_division",false,true)==ChatMode.MODE_ACTION_SWITCH_TOTAL,"select total switch existing");
        ok(ChatMode.selectModeAction("total_division",false,false)==ChatMode.MODE_ACTION_CREATE_TOTAL,"select total create when none");
        ok(ChatMode.selectModeAction("total_division",true,false)==ChatMode.MODE_ACTION_STAY,"select total already total stay");
        ok(ChatMode.selectModeAction("normal",true,true)==ChatMode.MODE_ACTION_SWITCH_GENERAL,"select normal in total back general");
        ok(ChatMode.selectModeAction("discuss",true,false)==ChatMode.MODE_ACTION_SWITCH_GENERAL,"select discuss in total back general");
        ok(ChatMode.selectModeAction("normal",false,false)==ChatMode.MODE_ACTION_STAY,"select normal stay");
        ok(ChatMode.selectModeAction("discuss",false,false)==ChatMode.MODE_ACTION_STAY,"select discuss stay");

        // 5 chief_split session_id
        ok(ChatMode.chiefSplitSessionId(9,true)==9,"chief split total session id");
        ok(ChatMode.chiefSplitSessionId(9,false)==0,"chief split normal no session id");
        ok(ChatMode.chiefSplitSessionId(0,true)==0,"chief split zero no session id");

        // 6 自动路由
        ok(ChatMode.routedSessionId(3,9)==9,"routed different switch");
        ok(ChatMode.routedSessionId(3,3)==0,"routed same no switch");
        ok(ChatMode.routedSessionId(3,0)==0,"routed missing no switch");
        ok(ChatMode.routedSessionId(0,9)==9,"routed from general");

        // 发送防线
        ok(ChatMode.TOTAL_DIVISION.equals(ChatMode.resolveSendMode("normal",true,true)),"send in total forced total");
        ok(ChatMode.NORMAL.equals(ChatMode.resolveSendMode("total_division",false,true)),"send total mode known normal back normal");
        ok(ChatMode.TOTAL_DIVISION.equals(ChatMode.resolveSendMode("total_division",false,false)),"send total unknown session keep for routing");
        ok(ChatMode.DISCUSS.equals(ChatMode.resolveSendMode("discuss",false,true)),"send discuss keep");

        // 隔离回归：普通/讨论/总分工互不混
        ok(ChatMode.partitionMatches("normal","normal"),"iso normal in normal");
        ok(!ChatMode.partitionMatches("normal","discuss"),"iso discuss not normal");
        ok(!ChatMode.partitionMatches("discussion","normal"),"iso normal not discussion");
        ok(ChatMode.partitionMatches("discussion","discuss"),"iso discuss in discussion");
        ok(!ChatMode.partitionMatches("total_division","discuss"),"iso discuss not total");
        ok(!ChatMode.partitionMatches("discussion","total_division"),"iso total not discussion");

        // 回复头真实挂钩
        ok("【模式：总分工｜任务：有｜跟踪：是｜任务名：语音控制】".equals(
            ReplyHeader.displayHeader("","total_division","语音控制",true,true,42)),"header from fields with task id");
        ok("【模式：普通｜任务：无｜跟踪：否｜任务名：无】".equals(
            ReplyHeader.displayHeader("","normal","",false,false,0)),"header no task explicit");
        ok("".equals(ReplyHeader.displayHeader("","",null,null,null,0)),"header no fields no guess");
        ok("【模式：普通｜任务：有｜跟踪：否｜任务名：X】".equals(
            ReplyHeader.displayHeader("【模式：普通｜任务：有｜跟踪：否｜任务名：X】","normal","X",true,false,7)),
            "server header verbatim single track");
        ok("【模式：普通｜任务：有｜跟踪：否｜任务名：X｜任务ID：#7】".equals(
            ReplyHeader.displayHeader("【模式：普通｜任务：有｜跟踪：否｜任务名：X｜任务ID：#7】","normal","X",true,false,7)),
            "server header with id unchanged");
        ok(ReplyHeader.displayHeader("","normal","",false,false,5).contains("任务：有")
            &&ReplyHeader.displayHeader("","normal","",false,false,5).contains("任务名：任务 #5"),
            "task id implies has task name fallback");
        ok(ReplyHeader.displayHeader("","", "某任务",null,null,0).contains("模式：未标注"),
            "header mode missing not guessed normal");
        ok("正文".equals(ReplyHeader.strip("【模式：普通｜任务：无｜跟踪：否｜任务名：无】\n正文")),
            "body strip header no dup");

        // 发送 task_id 上下文
        ok(ReplyHeader.sendTaskId(42,3,3)==42,"send task id same session");
        ok(ReplyHeader.sendTaskId(42,3,4)==0,"send task id cross session dropped");
        ok(ReplyHeader.sendTaskId(0,3,3)==0,"send no context no task id");

        // 额度手动口径回归
        ok(Math.abs(QuotaMath.totalYi(10,5)-15)<1e-9,"quota total weekly+gift");
        ok(Math.abs(QuotaMath.usedYi(50,10)-5)<1e-9,"quota used");
        ok(Math.abs(QuotaMath.remainingYi(50,10,5)-10)<1e-9,"quota remaining");
        ok(QuotaMath.line(-1,0,0).contains("待读取"),"quota unknown not fabricated");
        ok(QuotaMath.parseWeeklyYi("周额度 12亿")==12,"quota parse weekly");
        ok(QuotaMath.parseWeeklyYi("随便 12亿")==0,"quota parse no context no guess");

        // 成员可见性回归
        ok(MemberVisibility.isVisible(3,"member","卧龙",false,"",false,0,"","",false,"",false,"",false),
            "real member visible offline");
        ok(!MemberVisibility.isVisible(99,"member","占位",false,"",false,0,"","",false,"",false,"",false),
            "placeholder hidden");
        ok(MemberVisibility.isVisible(99,"member","新成员",true,"",false,0,"","",false,"",false,"",false),
            "verified new member visible");
        ok(!MemberVisibility.countedExternalMember(2,"member","助理",true,"",true,1,"","",true,"online",false,"",false),
            "assistant not counted external");

        // 版本显示
        ok(ChatMode.panelMeta("电脑服务器").startsWith(BuildVersion.LABEL+" ·"),"panel meta version single source");
        System.out.println("V2920 PASS "+passed);
    }
}
