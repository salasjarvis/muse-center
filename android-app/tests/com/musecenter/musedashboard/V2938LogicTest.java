package com.musecenter.musedashboard;
import java.util.*;
public class V2938LogicTest {
 public static void main(String[] a){
  // P1 session0 上传放行、新建仍须>0、负数拦
  assertTrue(ChatMode.validUploadSessionId(0));
  assertTrue(ChatMode.validUploadSessionId(11));
  assertTrue(!ChatMode.validUploadSessionId(-1));
  assertTrue(!ChatMode.validSessionId(0));
  // P1 @无空格覆盖
  List<String> known=Arrays.asList("助理","潘凤","马超","凤雏");
  assertTrue(ChatMode.mentionedNames("@助理把代码发群里",known).equals(Arrays.asList("助理")));
  assertTrue(ChatMode.mentionedNames("@潘凤马超复测",known).equals(Arrays.asList("潘凤")));
  assertTrue(ChatMode.mentionedNames("@潘凤 @马超 复测",known).equals(Arrays.asList("潘凤","马超")));
  assertTrue(ChatMode.mentionedNames("@不存在的人 你好",known).isEmpty());
  assertTrue(ChatMode.mentionedNames("@助理把代码发群里",Collections.emptyList()).isEmpty());
  assertTrue(ChatMode.mentionedNames("没有艾特",known).isEmpty());
  System.out.println("V2938 OK");
 }
 static void assertTrue(boolean b){ if(!b) throw new AssertionError(); }
}
