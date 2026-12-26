package com.musecenter.musedashboard;
/** v2.9.27：总分工入口不进空普通项目/服务器字段为准清误记/空项目落总聊天/总聊天新消息提醒。 */
public class V2927LogicTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    public static void main(String[]a){
        ok(BuildVersion.NAME.equals("2.9.34")&&BuildVersion.CODE==2115,"version 2.9.34/2115");
        // 服务器字段为准：普通项目即使本地误记 known，也不是总分工
        ok(!ChatMode.resolveTotalDivision(true,false,true),"server ordinary beats stale known");
        ok(ChatMode.resolveTotalDivision(true,true,false),"server total wins");
        ok(ChatMode.resolveTotalDivision(false,false,true),"not listed yet provisional known");
        ok(!ChatMode.resolveTotalDivision(false,false,false),"unknown not total");
        // 清理误记：已列出普通删、服务器总分工留、未列出暂留
        java.util.Set<Integer> known=new java.util.HashSet<>(java.util.Arrays.asList(7,8,9));
        java.util.Set<Integer> present=new java.util.HashSet<>(java.util.Arrays.asList(7,8));
        java.util.Set<Integer> serverTotal=new java.util.HashSet<>(java.util.Arrays.asList(8));
        java.util.Set<Integer> pruned=ChatMode.pruneKnownTotalDivision(known,present,serverTotal);
        ok(!pruned.contains(7),"prune misrecorded ordinary project");
        ok(pruned.contains(8),"keep server-confirmed total");
        ok(pruned.contains(9),"keep not-yet-listed provisional");
        // 空普通项目判定与默认落总聊天
        ok(ChatMode.isEmptyOrdinaryProject(0,0,false,false),"empty ordinary project");
        ok(!ChatMode.isEmptyOrdinaryProject(3,9,false,false),"project with messages not empty");
        ok(!ChatMode.isEmptyOrdinaryProject(0,0,true,false),"general not empty project");
        ok(!ChatMode.isEmptyOrdinaryProject(0,0,false,true),"total session not empty project");
        ok(ChatMode.landingChatSessionId(7,1,true,true)==1,"landing empty project to general");
        ok(ChatMode.landingChatSessionId(7,1,false,false)==1,"landing stale session to general");
        ok(ChatMode.landingChatSessionId(7,1,true,false)==7,"landing keep real project");
        ok(ChatMode.landingChatSessionId(1,1,true,false)==1,"landing keep general");
        ok(ChatMode.landingChatSessionId(0,1,false,false)==0,"landing keep main general 0");
        // 总聊天新消息提醒
        ok(ChatMode.sessionHasNew(10,9,false),"general has new");
        ok(!ChatMode.sessionHasNew(10,10,false),"seen no new");
        ok(!ChatMode.sessionHasNew(10,9,true),"viewing no new badge");
        ok("● 新消息 🏠 总聊天".equals(ChatMode.chipLabelWithNew("🏠 总聊天",true)),"chip new label");
        ok("🏠 总聊天".equals(ChatMode.chipLabelWithNew("🏠 总聊天",false)),"chip plain label");
        // 分区文案与隔离不串话
        ok(ChatMode.emptyPartitionHint("total_division").startsWith("总分工分区"),"total empty hint");
        ok(!ChatMode.emptyPartitionHint("total_division").contains("普通分区"),"total hint not normal");
        ok(ChatMode.PARTITION_TOTAL_DIVISION.equals(ChatMode.partitionForMode(ChatMode.TOTAL_DIVISION)),"total mode partition");
        ok("总分工模式".equals(ChatMode.label(ChatMode.TOTAL_DIVISION)),"total mode label");
        ok(!ChatMode.partitionMatches(ChatMode.PARTITION_NORMAL,"total_division"),"total not in normal");
        ok(!ChatMode.partitionMatches(ChatMode.PARTITION_TOTAL_DIVISION,"normal"),"normal not in total");
        ok(ChatMode.TOTAL_DIVISION.equals(ChatMode.resolveModeForSession("normal",true)),"total session forces total mode");
        ok(ChatMode.NORMAL.equals(ChatMode.resolveModeForSession("total_division",false)),"ordinary session drops total mode");
        // 群审查P0/P1：分区单轨/增量讨论/缺session/测试会话/换声/外链/发文件/否定词
        ok(ChatMode.PARTITION_NORMAL.equals(ChatMode.classifyPartition("/discuss 话题","normal",true)),"explicit normal beats discuss body");
        ok(ChatMode.PARTITION_TOTAL_DIVISION.equals(ChatMode.classifyPartition("/discuss 话题","total_division",false)),"explicit total beats body");
        ok(ChatMode.PARTITION_DISCUSSION.equals(ChatMode.classifyPartition("普通回复",null,true)),"discussion incremental stays discussion");
        ok(ChatMode.PARTITION_NORMAL.equals(ChatMode.explicitPartitionPriority("normal","total_division","discussion")),"partition field highest priority");
        ok(ChatMode.PARTITION_TOTAL_DIVISION.equals(ChatMode.explicitPartitionPriority("","total_division","normal")),"channel beats type category");
        ok(ChatMode.PARTITION_DISCUSSION.equals(ChatMode.explicitPartitionPriority(null,null,null,"discuss","normal")),"mode before type");
        ok(!ChatMode.messageBelongsToSession(false,-1,7),"missing session not default project");
        ok(ChatMode.messageBelongsToSession(true,7,7),"message belongs");
        ok(!ChatMode.messageBelongsToSession(true,8,7),"other session excluded");
        ok(ChatMode.isTestSessionTitle("v1.5.17真测"),"test session title");
        ok(!ChatMode.isTestSessionTitle("总分工"),"real total title not test");
        ok(VoiceLogic.cycleSid("凤雏",58,1)==65,"voice change big step");
        ok(VoiceLogic.cycleSid("助理",40,1)==45,"assistant voice big step");
        ok(!VoiceLogic.voiceName(58).isEmpty(),"voice curated name");
        ok("reject".equals(VoiceLogic.parseCommand("不批准").type),"negation not approve");
        ok("reject".equals(VoiceLogic.parseCommand("这个不通过").type),"not pass reject");
        ok("reject".equals(VoiceLogic.parseCommand("别批准").type),"dont approve reject");
        ok("approve".equals(VoiceLogic.parseCommand("批准通过").type),"approve still approve");
        ok("total_division".equals(ChatMode.partitionForUploadMode("total_division")),"upload total partition");
        ok("total_division".equals(ChatMode.channelForUploadMode("chief")),"upload total channel");
        ok("discussion".equals(ChatMode.partitionForUploadMode("discuss")),"upload discuss partition");
        ok(!ChatMode.isTrustedMediaUrl("https://example.com/a.mp4","你的服务器地址.example.com"),"external no token");
        ok(ChatMode.isTrustedMediaUrl("https://你的服务器地址.example.com/x.mp4","你的服务器地址.example.com"),"pc media trusted");
        ok(ChiefSplitFlow.isChiefMode("total_division"),"chief flow total_division");
        ok(ChiefSplitFlow.stageIndex("pending_summary",3,1,false)==ChiefSplitFlow.STAGE_PARALLEL,"empty summary not wait summary");
        ok(ChiefSplitFlow.stageIndex("completed",0,0,false)==ChiefSplitFlow.STAGE_WAIT_SPLIT,"empty summary not summarized");
        ok(VoiceLogic.chunkText("这是一句比较长的汇报内容用来测试分段合成。".repeat(8)).size()>1,"tts chunk long text");
        System.out.println("V2927 PASS "+passed);
    }
}
