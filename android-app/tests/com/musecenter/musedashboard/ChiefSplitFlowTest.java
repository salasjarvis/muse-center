package com.musecenter.musedashboard;
/** 总分工模式纯逻辑：状态文案/阶段/进度/校验/计数优先级。 */
public class ChiefSplitFlowTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    static void eq(String a,String b,String n){ok(b.equals(a),n+" ["+a+"]");}
    public static void main(String[]a){
        // 文案与入口
        eq(ChiefSplitFlow.ENTRY_LABEL,"总分工模式","entry label");
        ok(ChiefSplitFlow.INTRO.contains("凤雏"),"intro distinguishes fengchu split");
        ok(ChiefSplitFlow.INTRO.contains("全员并行")&&ChiefSplitFlow.INTRO.contains("助理汇总"),"intro chief parallel summary");
        ok(ChiefSplitFlow.HELP_LINE.contains("总分工模式"),"help line");
        eq(ChiefSplitFlow.SUCCESS_TOAST,"已交助理拆分，全员并行后由助理汇总","success toast");

        // 校验
        ok(!ChiefSplitFlow.validate("").isEmpty(),"empty rejected");
        ok(!ChiefSplitFlow.validate("   ").isEmpty(),"blank rejected");
        ok(!ChiefSplitFlow.validate(null).isEmpty(),"null rejected");
        eq(ChiefSplitFlow.validate("  做个汇总  "),"","valid demand");
        ok(!ChiefSplitFlow.validate("x".repeat(ChiefSplitFlow.MAX_BODY_LENGTH+1)).isEmpty(),"too long rejected");
        eq(ChiefSplitFlow.normalizeBody("  需求\n"),"需求","normalize trims");

        // mode 过滤
        ok(ChiefSplitFlow.isChiefMode("chief"),"chief mode");
        ok(ChiefSplitFlow.isChiefMode(""),"empty mode compat");
        ok(ChiefSplitFlow.isChiefMode(null),"null mode compat");
        ok(!ChiefSplitFlow.isChiefMode("fengchu"),"other mode filtered");

        // 四阶段
        eq(ChiefSplitFlow.statusLabel("pending",0,0,false),"待助理拆分","pending stage");
        eq(ChiefSplitFlow.statusLabel("",0,0,false),"待助理拆分","new stage");
        eq(ChiefSplitFlow.statusLabel("assigned",5,2,false),"已分派并行中","parallel stage");
        eq(ChiefSplitFlow.statusLabel("running",0,0,false),"已分派并行中","running no tasks yet");
        eq(ChiefSplitFlow.statusLabel("assigned",5,5,false),"待助理汇总","all done wait summary");
        eq(ChiefSplitFlow.statusLabel("awaiting_summary",5,3,false),"已分派并行中","empty summary unfinished not wait summary");
        eq(ChiefSplitFlow.statusLabel("assigned",5,5,true),"已汇总","summary present");
        eq(ChiefSplitFlow.statusLabel("summarized",5,5,false),"已汇总","server summarized");
        eq(ChiefSplitFlow.statusLabel("done",5,5,false),"已汇总","done all tasks");
        eq(ChiefSplitFlow.statusLabel("done",5,3,false),"已分派并行中","done flag but tasks unfinished not summarized");
        eq(ChiefSplitFlow.statusLabel("completed",0,0,false),"待助理拆分","completed no tasks no summary not summarized");
        eq(ChiefSplitFlow.statusLabel("processing",0,0,false),"待助理拆分","processing still splitting");
        eq(ChiefSplitFlow.statusLabel("failed",5,2,false),"失败","failed not a stage");
        eq(ChiefSplitFlow.statusLabel("cancelled",5,2,false),"已取消","cancelled not a stage");
        ok(ChiefSplitFlow.stageText(1).contains("◉ 已分派并行中"),"stage text current");
        ok(ChiefSplitFlow.stageText(3).contains("● 待助理汇总"),"stage text done");

        // 子任务状态
        eq(ChiefSplitFlow.taskStatusLabel("done"),"✅ 已完成","task done");
        eq(ChiefSplitFlow.taskStatusLabel("doing"),"🟡 执行中","task doing");
        eq(ChiefSplitFlow.taskStatusLabel("pending"),"⏳ 待执行","task pending");
        eq(ChiefSplitFlow.taskStatusLabel("assigned"),"已分派","task assigned");
        eq(ChiefSplitFlow.taskStatusLabel("failed"),"❌ 失败","task failed");
        eq(ChiefSplitFlow.taskStatusLabel("blocked"),"⛔ 卡住","task blocked");
        eq(ChiefSplitFlow.taskStatusLabel("custom_state"),"custom_state","unknown task status raw");

        // 计数：数组优先于 counts
        int[] c1=ChiefSplitFlow.resolveCounts(
            new String[]{"done","doing","pending","failed","completed"},99,99,99,99);
        ok(c1[0]==2&&c1[1]==5&&c1[2]==1&&c1[3]==1,"counts from tasks array wins");
        int[] c2=ChiefSplitFlow.resolveCounts(new String[0],5,2,1,0);
        ok(c2[0]==2&&c2[1]==5&&c2[2]==1&&c2[3]==0,"counts fallback");
        int[] c3=ChiefSplitFlow.resolveCounts(null,3,9,0,0);
        ok(c3[0]==3&&c3[1]==3,"counts done clamped");
        int[] c4=ChiefSplitFlow.resolveCounts(null,-1,-2,0,0);
        ok(c4[0]==0&&c4[1]==0,"counts negative clamped");

        // 进度文案
        eq(ChiefSplitFlow.progressText(0,0,0,0),"子任务：待助理拆分后显示","progress empty");
        ok(ChiefSplitFlow.progressText(2,5,1,1).contains("子任务完成 2/5"),"progress fraction");
        ok(ChiefSplitFlow.progressText(2,5,1,1).contains("40%"),"progress percent");
        ok(ChiefSplitFlow.progressText(2,5,1,1).contains("失败 1"),"progress failed");
        ok(ChiefSplitFlow.percent(5,5)==100&&ChiefSplitFlow.percent(0,0)==0,"percent bounds");

        // 负责人/截止/汇总兜底
        eq(ChiefSplitFlow.assigneeText(""),"未指定负责人","assignee fallback");
        eq(ChiefSplitFlow.assigneeText("卧龙"),"卧龙","assignee name");
        eq(ChiefSplitFlow.deadlineText(""),"截止：未填写","deadline empty");
        eq(ChiefSplitFlow.deadlineText("2026-12-26 18:00"),"截止：2026-12-26 18:00","deadline string raw");
        ok(ChiefSplitFlow.deadlineText("1798761600").matches("截止：\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}"),"deadline epoch formatted");
        eq(ChiefSplitFlow.summaryText("结论如下",3),"助理汇总：结论如下","summary shown");
        ok(ChiefSplitFlow.summaryText("",2).contains("待助理汇总"),"summary waiting honest");
        ok(ChiefSplitFlow.summaryText("",3).contains("未返回汇总文本"),"summary missing honest");
        eq(ChiefSplitFlow.shorten("123456",3),"123…","shorten");
        System.out.println("ChiefSplitFlow PASS "+passed);
    }
}
