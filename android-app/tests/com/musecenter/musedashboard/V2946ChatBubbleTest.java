package com.musecenter.musedashboard;
public class V2946ChatBubbleTest {
 static int passed=0; static void ok(boolean c,String n){if(!c)throw new AssertionError(n);passed++;System.out.println("ok - "+n);}
 static boolean brownish(int c){int r=(c>>16)&255,g=(c>>8)&255,b=c&255;return r>g&&g>b&&r-b>40;}
 public static void main(String[]a){
  ok(BuildVersion.NAME.equals("2.9.46")&&BuildVersion.CODE==2127,"version");
  for(boolean dark:new boolean[]{true,false}){
   ok(UiTokens.chatOwnBubble(dark)==UiTokens.PRIMARY,"own solid primary dark="+dark);
   ok(!brownish(UiTokens.chatOwnBubble(dark)),"own not brown dark="+dark);
   ok(!brownish(UiTokens.chatOtherBubble(dark)),"other not brown dark="+dark);
   ok(UiTokens.chatStatusChip(dark,true)==UiTokens.OVERLAY_ON_DARK,"own status translucent dark="+dark);
   ok(UiTokens.chatStatusText(dark,true)==UiTokens.ON_HEADER_SUB,"own status text dark="+dark);
  }
  ok(UiTokens.chatOtherBubble(true)==0xFF232040,"other dark cool purple-black");
  System.out.println("V2946ChatBubbleTest PASS "+passed);
 }
}
