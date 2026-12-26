package com.musecenter.musedashboard;
import android.content.Context;
import org.json.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;
/**
 * 槽位归属账本：存 filesDir/slot_owners.json，主进程和槽位进程都能读
 * （SharedPreferences 多进程不可靠，所以用文件+原子替换）。
 * 结构：{"slot7":{"owner":123,"pendingClearFor":456}}
 * owner=该槽位网页登录归属的账号卡 id；pendingClearFor=复用待确认清除的新账号 id。
 */
public final class SlotLedger {
    private SlotLedger(){}
    // 本进程 WebView 数据目录后缀是否已成功设置（活动与服务同进程共享）
    private static volatile boolean suffixOk=false;
    public static void markSuffixOk(){suffixOk=true;}
    public static boolean suffixOk(){return suffixOk;}
    static File file(Context c){return new File(c.getFilesDir(),"slot_owners.json");}
    public static synchronized JSONObject read(Context c){
        try{
            File f=file(c);
            if(f.exists())return new JSONObject(new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8));
        }catch(Exception ignored){}
        return new JSONObject();
    }
    public static synchronized void write(Context c,JSONObject o){
        try{
            File tmp=new File(c.getFilesDir(),"slot_owners.tmp."+System.nanoTime());
            Files.write(tmp.toPath(),o.toString().getBytes(StandardCharsets.UTF_8));
            if(!tmp.renameTo(file(c))){Files.copy(tmp.toPath(),file(c).toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);tmp.delete();}
        }catch(Exception ignored){}
    }
    public static Set<Integer> everUsed(Context c){
        Set<Integer> s=new HashSet<>();JSONObject o=read(c);
        for(int i=1;i<=10;i++)if(o.has("slot"+i))s.add(i);
        return s;
    }
    public static long ownerOf(Context c,int slot){
        JSONObject e=read(c).optJSONObject("slot"+slot);
        return e==null?0:e.optLong("owner",0);
    }
    public static long pendingClearFor(Context c,int slot){
        JSONObject e=read(c).optJSONObject("slot"+slot);
        return e==null?0:e.optLong("pendingClearFor",0);
    }
    /** 分配槽位给新账号：从没用过直接归属；复用旧槽位只记待清除，确认后才归属。 */
    public static synchronized void allocate(Context c,int slot,long accountId,boolean reuse){
        if(slot<1||slot>10||accountId<=0)return;
        JSONObject o=read(c);JSONObject e=o.optJSONObject("slot"+slot);
        if(e==null)e=new JSONObject();
        try{
            if(reuse)e.put("pendingClearFor",accountId);
            else{e.put("owner",accountId);e.remove("pendingClearFor");}
            o.put("slot"+slot,e);
        }catch(Exception ignored){}
        write(c,o);
    }
    /** 老板在打开确认里选完（清除或保留）后调用：归属转到当前账号。 */
    public static synchronized void resolve(Context c,int slot,long accountId){
        if(slot<1||slot>10||accountId<=0)return;
        JSONObject o=read(c);JSONObject e=new JSONObject();
        try{e.put("owner",accountId);o.put("slot"+slot,e);}catch(Exception ignored){}
        write(c,o);
    }
    /** 手动要求清除某槽位登录：下次打开该账号时弹确认清除。 */
    public static synchronized void requestClear(Context c,int slot,long accountId){
        if(slot<1||slot>10||accountId<=0)return;
        JSONObject o=read(c);JSONObject e=o.optJSONObject("slot"+slot);
        if(e==null)e=new JSONObject();
        try{e.put("pendingClearFor",accountId);o.put("slot"+slot,e);}catch(Exception ignored){}
        write(c,o);
    }
    /** 旧版迁移：当前卡片的槽位归属先按现状登记，只登记没有记录的，不覆盖。 */
    public static synchronized void seedIfAbsent(Context c,int slot,long accountId){
        if(slot<1||slot>10||accountId<=0)return;
        JSONObject o=read(c);
        if(o.has("slot"+slot))return;
        JSONObject e=new JSONObject();
        try{e.put("owner",accountId);o.put("slot"+slot,e);}catch(Exception ignored){}
        write(c,o);
    }
    /** 复用槽位时把旧账号本地记录改名归档（不删），防新账号看到旧叠话历史/额度。 */
    public static void archiveLocalSlotFiles(Context c,int slot){
        String[] names={"quad_history_slot"+slot+".json","quota_slot"+slot+".txt",
            "localgroup_slot"+slot+".txt","quad_native_slot"+slot+".json"};
        for(String n:names){
            try{
                File f=new File(c.getFilesDir(),n);
                if(f.exists())f.renameTo(new File(c.getFilesDir(),
                    n+".archived."+System.currentTimeMillis()));
            }catch(Exception ignored){}
        }
    }
}
