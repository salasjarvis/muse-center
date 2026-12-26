package com.musecenter.musedashboard;
public class V2945GroupStatusTest {
 static int passed=0; static void ok(boolean c,String n){if(!c)throw new AssertionError(n);passed++;System.out.println("ok - "+n);}
 public static void main(String[]a){
  ok(BuildVersion.NAME.equals("2.9.45")&&BuildVersion.CODE==2126,"version");
  for(String g:new String[]{"总群","技术组","测试组"}){
   MessageStatusFormat.Parsed p=MessageStatusFormat.parse("【消息状态】\n所在群："+g+"｜模式：普通｜状态：已回复\n\n【消息内容】\n正文");
   ok(g.equals(p.get("group")),"group "+g);
   ok(p.statusLine().indexOf("所在群")<p.statusLine().indexOf("模式"),"group first "+g);
  }
  MessageStatusFormat.Parsed old=MessageStatusFormat.parse("【消息状态】\n模式：普通\n\n【消息内容】\nx");
  old.putIfAbsent("group","技术组"); ok(old.statusLine().contains("所在群：技术组"),"fill old");
  System.out.println("V2945GroupStatusTest PASS "+passed);
 }
}
