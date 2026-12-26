package com.musecenter.musedashboard;
import java.util.*;
/** 成员专属语音纯逻辑 v2.9.24：声音映射/重要筛选/朗读文本/语音指令/进度汇报。可JVM单测。 */
public final class VoiceLogic{
  public static final String[] MEMBERS={"凤雏","卧龙","颜良","文丑","潘凤","马超","子龙","助理"};
  // 7男声zm(sid58-102)间隔取样区分明显；助理女声zf温柔
  public static final int[] DEFAULT_SID={58,65,72,79,86,93,100,40};
  public static int sidFor(String name,Map<String,Integer> custom){
    if(custom!=null&&custom.containsKey(name))return custom.get(name);
    for(int i=0;i<MEMBERS.length;i++)if(MEMBERS[i].equals(name))return DEFAULT_SID[i];
    if(name!=null&&name.contains("助理"))return DEFAULT_SID[7];
    int h=name==null?0:Math.abs(name.hashCode());return 58+(h%45);
  }
  public static boolean isAssistant(String n){return n!=null&&(n.equals("助理")||n.contains("助理"));}
  public static int cycleSid(String name,int cur,int dir){
    // 换声大步跳（男声+7/女声+5），相邻 sid 听不出差别的问题不再有
    if(isAssistant(name)){int v=cur+dir*5;if(v<3)v=57;if(v>57)v=3;return v;}
    int v=cur+dir*7;if(v<58)v=102;if(v>102)v=58;return v;
  }
  static final String[] VOICE_NAMES={"沉稳","清朗","浑厚","明亮","磁性","爽朗","温润","干练","醇厚","清亮"};
  /** 精选音色名：按 sid 映射好听的名字，不只显示数字。 */
  public static String voiceName(int sid){
    int i=Math.abs(sid)%VOICE_NAMES.length;
    return VOICE_NAMES[i]+(sid>=58?"男声":"女声");
  }
  static final String[] IMPORTANT={"拍板","批准","驳回","待确认","请确认","报错","错误","失败","异常","崩溃","卡住","阻塞","完成","已交付","验收","通过","不通过","风险","紧急","老板"};
  public static boolean isImportant(String body){
    if(body==null)return false;
    for(String k:IMPORTANT)if(body.contains(k))return true;
    return false;
  }
  /** 朗读文本：去链接/代码/回复头，长文只读要点 */
  public static String speakText(String name,String body,String fileName){
    if(fileName!=null&&!fileName.isEmpty()&&(body==null||body.trim().isEmpty()))
      return name+"发了文件："+fileName;
    String t=body==null?"":body;
    t=t.replaceAll("(?s)```.*?```","，代码省略，");
    t=t.replaceAll("https?://\\S+","，链接省略，");
    t=t.replaceAll("\\[模式[^\\]]*\\]","");
    t=t.replaceAll("[#>*`_~|]"," ").replaceAll("\\s+"," ").trim();
    if(t.length()>220)t=t.substring(0,220)+"。后面内容较长，已省略，请看文字。";
    if(t.isEmpty())t="发了一条消息";
    return t;
  }
  public static final class Cmd{public String type="",target="",text="";}
  public static Cmd parseCommand(String t){
    Cmd c=new Cmd();c.text=t==null?"":t.trim();
    String s=c.text;
    // 否定词优先：不批准/不通过/不同意/别批准/暂不批准绝不误判批准
    boolean negated=s.contains("不批准")||s.contains("不通过")||s.contains("不同意")
        ||s.contains("别批准")||s.contains("不要批准")||s.contains("暂不")||s.contains("先不批准")
        ||s.contains("不批")||s.contains("拒绝");
    if(negated||s.contains("驳回")||s.contains("退回"))c.type="reject";
    else if(s.contains("批准")||s.equals("同意")||s.contains("通过"))c.type="approve";
    else{for(String m:MEMBERS){if(s.contains("让"+m)||s.contains("叫"+m)||s.contains(m+"处理")||s.contains(m+"去")){c.type="assign";c.target=m;break;}}}
    if(c.type.isEmpty())c.type="reply";
    return c;
  }
  public static String commandMessage(Cmd c){
    if("approve".equals(c.type))return "@助理 老板语音批准："+c.text+"。请执行并回馈已收到/已执行/已完成。";
    if("reject".equals(c.type))return "@助理 老板语音驳回："+c.text+"。请退回整改并说明原因。";
    if("assign".equals(c.type))return "@"+c.target+" 老板语音安排："+c.text+"。请处理并汇报结果。";
    return c.text;
  }
  /** 长文按句分段（每段<=90字），先合成先出声。 */
  public static List<String> chunkText(String text){
    List<String> out=new ArrayList<>();
    String t=text==null?"":text.trim();
    if(t.length()<=90){if(!t.isEmpty())out.add(t);return out;}
    StringBuilder cur=new StringBuilder();
    for(String part:t.split("(?<=[。！？；])")){
      if(cur.length()+part.length()>90&&cur.length()>0){out.add(cur.toString());cur=new StringBuilder();}
      cur.append(part);
      while(cur.length()>90){out.add(cur.substring(0,90));cur=new StringBuilder(cur.substring(90));}
    }
    if(cur.length()>0)out.add(cur.toString());
    return out;
  }
  /** 进度汇报文本（助理女秘书读） */
  public static String progressReport(List<String[]> members,int bossPending,int unread){
    StringBuilder b=new StringBuilder("老板，我汇报一下任务进度。");
    if(members==null||members.isEmpty())b.append("暂时没有成员数据。");
    else for(String[] m:members){
      b.append(m[0]).append("，").append(m.length>1&&!m[1].isEmpty()?m[1]:"状态未知");
      if(m.length>2&&!m[2].isEmpty())b.append("，").append(m[2]);
      b.append("。");
    }
    if(bossPending>0)b.append("有").append(bossPending).append("件事等您拍板。");
    else b.append("暂时没有等您拍板的事。");
    if(unread>0)b.append("还有").append(unread).append("条未读消息。");
    b.append("汇报完毕。");
    return b.toString();
  }
}
