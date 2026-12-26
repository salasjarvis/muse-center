package com.musecenter.musedashboard;
public class V2937LogicTest {
 public static void main(String[] a){
  String s="a".repeat(64);
  assertTrue(UpdateLogic.signatureOk(s,s.toUpperCase()));
  assertTrue(!UpdateLogic.signatureOk(s,"b".repeat(64)));
  assertTrue(!UpdateLogic.signatureOk(null,s));
  assertTrue(!UpdateLogic.packageOk(2117,2116,2116));
  assertTrue(UpdateLogic.packageOk(2118,2118,2117));
  System.out.println("V2937 OK");
 }
 static void assertTrue(boolean b){ if(!b) throw new AssertionError(); }
}
