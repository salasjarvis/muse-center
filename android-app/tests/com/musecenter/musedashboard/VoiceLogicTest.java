package com.musecenter.musedashboard;import java.util.*;
public class VoiceLogicTest{static int n=0;static void ok(boolean b,String m){n++;if(!b)throw new AssertionError(m);}
public static void main(String[]a){
 ok(VoiceLogic.sidFor("凤雏",null)>=58&&VoiceLogic.sidFor("凤雏",null)<=102,"male");
 ok(VoiceLogic.sidFor("子龙",null)>=58,"male2");
 int as=VoiceLogic.sidFor("助理",null);ok(as>=3&&as<=57,"assistant female");
 Set<Integer>s=new HashSet<>();for(String m:VoiceLogic.MEMBERS)s.add(VoiceLogic.sidFor(m,null));ok(s.size()==8,"distinct8");
 ok(VoiceLogic.isImportant("请老板拍板"),"important");ok(!VoiceLogic.isImportant("今天天气不错闲聊"),"chat skip");
 ok(VoiceLogic.speakText("凤雏","看 https://x.com/a 详情",null).contains("链接省略"),"url");
 ok(VoiceLogic.speakText("卧龙","", "报告.pdf").contains("报告.pdf"),"file");
 ok(VoiceLogic.speakText("颜良",String.join("",Collections.nCopies(50,"长消息内容。")),null).contains("已省略"),"long");
 ok("approve".equals(VoiceLogic.parseCommand("批准这个方案").type),"approve");
 ok("reject".equals(VoiceLogic.parseCommand("驳回重做").type),"reject");
 VoiceLogic.Cmd c=VoiceLogic.parseCommand("让潘凤处理测试");ok("assign".equals(c.type)&&"潘凤".equals(c.target),"assign");
 ok(VoiceLogic.progressReport(Arrays.<String[]>asList(new String[]{"凤雏","在线","拆分"}),2,3).contains("等您拍板"),"progress");
 ok(VoiceLogic.cycleSid("助理",57,1)==3,"cycleF");ok(VoiceLogic.cycleSid("凤雏",102,1)==58,"cycleM");
 System.out.println("VoiceLogicTest "+n+" passed");}}
