package com.musecenter.musedashboard;
public class V2940LogicTest {
 public static void main(String[] a){
  Throwable root=new ClassNotFoundException("org.chromium.support_lib_boundary.X");
  Throwable mid=new RuntimeException("glue failed",root);
  Throwable top=new ExceptionInInitializerError(mid);
  String s=OpenGuard.causeChain(top);
  assertTrue(s.contains("ExceptionInInitializerError"));
  assertTrue(s.contains("RuntimeException: glue failed"));
  assertTrue(s.contains("ClassNotFoundException: org.chromium.support_lib_boundary.X"));
  assertTrue(s.contains("at com.musecenter.musedashboard.V2940LogicTest"));
  System.out.println("V2940 OK");
 }
 static void assertTrue(boolean b){ if(!b) throw new AssertionError(); }
}
