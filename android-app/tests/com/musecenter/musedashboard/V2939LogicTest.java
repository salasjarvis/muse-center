package com.musecenter.musedashboard;
public class V2939LogicTest {
 public static void main(String[] a){
  // 槽位9/10（老板截图子龙卡）组件名与 manifest 逐字一致
  assertTrue("com.musecenter.musedashboard.Slot9Activity".equals(OpenGuard.classNameForSlot(9)));
  assertTrue("com.musecenter.musedashboard.Slot10Activity".equals(OpenGuard.classNameForSlot(10)));
  assertTrue("com.musecenter.musedashboard.Slot1Activity".equals(OpenGuard.classNameForSlot(1)));
  assertTrue(OpenGuard.classNameForSlot(0)==null);
  assertTrue(OpenGuard.classNameForSlot(11)==null);
  assertTrue(!OpenGuard.validSlot(-1)&&OpenGuard.validSlot(10));
  // 连点防抖：同槽位900ms内只开一次，超时/换槽位可开
  assertTrue(OpenGuard.shouldOpen(0,0,1000,9));
  assertTrue(!OpenGuard.shouldOpen(1000,9,1500,9));
  assertTrue(OpenGuard.shouldOpen(1000,9,1900,9));
  assertTrue(OpenGuard.shouldOpen(1000,9,1200,10));
  assertTrue(!OpenGuard.shouldOpen(0,0,1000,0));
  // 后缀已设置异常识别：重复打开同进程继续，真失败不放行
  assertTrue(OpenGuard.suffixAlreadySet("Data directory suffix already set"));
  assertTrue(!OpenGuard.suffixAlreadySet("WebView already initialized"));
  assertTrue(!OpenGuard.suffixAlreadySet(null));
  assertTrue(!OpenGuard.suffixAlreadySet(""));
  System.out.println("V2939 OK");
 }
 static void assertTrue(boolean b){ if(!b) throw new AssertionError(); }
}
