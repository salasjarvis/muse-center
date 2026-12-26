package com.musecenter.musedashboard;
/**
 * 账号卡打开对话的纯逻辑（v2.9.39，老板反馈账号9/10子龙卡点「打开对话」无反应）。
 * 旧路径失败全是静默的：startActivity 抛异常直接崩、槽位进程 onCreate 崩了闪回看板、
 * 连点叠两个槽位页，表面都是「点了没反应」。这里把判定抽成纯逻辑可单测：
 * 槽位->组件名直拼 manifest 名（不依赖混淆后的类引用）、同槽位连点防抖、
 * WebView 数据目录后缀「已设置」异常识别（同进程重复打开属正常，不能误报隔离失败）。
 */
public final class OpenGuard {
    private OpenGuard(){}
    public static final long DEBOUNCE_MS=900;
    /** 槽位合法性：1..10 才有独立进程/数据目录。 */
    public static boolean validSlot(int slot){return slot>=1&&slot<=10;}
    /** 槽位 Activity 组件全名，与 AndroidManifest 声明逐字一致；非法槽位返回 null。 */
    public static String classNameForSlot(int slot){
        return validSlot(slot)?"com.musecenter.musedashboard.Slot"+slot+"Activity":null;
    }
    /** 同一槽位 900ms 内重复点击只开一次，防叠两个槽位页/返回落到旧页像没反应。 */
    public static boolean shouldOpen(long lastOpenMs,int lastSlot,long nowMs,int slot){
        if(!validSlot(slot))return false;
        if(lastSlot==slot&&lastOpenMs>0&&nowMs-lastOpenMs<DEBOUNCE_MS)return false;
        return true;
    }
    /**
     * setDataDirectorySuffix 在同进程第二次调用抛 IllegalStateException，
     * 讯息含 already（如 "Data directory suffix already set"）= 本进程已正确设置，
     * 应继续打开；其他讯息（WebView 已无后缀初始化等）才是真隔离失败。
     */
    /** 错误页完整 cause 链：顶层异常+每一层 cause+首帧，防只显示 ExceptionInInitializerError null。 */
    public static String causeChain(Throwable e){
        StringBuilder sb=new StringBuilder(); java.util.Set<Throwable> seen=new java.util.HashSet<>();
        for(Throwable t=e;t!=null&&seen.add(t);t=t.getCause()){
            if(sb.length()>0)sb.append("\n\u2190 ");
            sb.append(t.getClass().getName());
            if(t.getMessage()!=null)sb.append(": ").append(t.getMessage());
            StackTraceElement[] st=t.getStackTrace();
            if(st!=null&&st.length>0)sb.append("\n  at ").append(st[0]);
        }
        return sb.toString();
    }
    public static boolean suffixAlreadySet(String msg){
        if(msg==null)return false; String m=msg.toLowerCase();
        return m.contains("suffix")&&m.contains("already");
    }
}
