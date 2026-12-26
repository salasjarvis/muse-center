package com.musecenter.musedashboard;
import android.content.Context;import java.io.*;import java.net.*;import java.security.MessageDigest;import java.util.zip.*;
/** 语音包按需下载：8分片直链->合并->SHA256校验->解压到filesDir/voice/kokoro，可删除。 */
public final class VoicePack{
  static final String BASE=StrEnc.d("GxUYEQAXX04QCkEXQkFMXFFAA0NRVFsZTglKWUIWHF8bBBEYAxJUBU4IDgRDHA4CDwIdXhgOHg5eWx8IAA4AAABeCgMKHF8fTBUERBVUXRsFEV1dERMXWw==");
  static final int PARTS=8;static final long TOTAL=176297777L;
  static final String SHA="41fe3ba7042766bfbc83bdb98664b134489deb5f5116b5e133a16a2f384afe7f";
  public interface Cb{void onProgress(int pct,String msg);void onDone(boolean ok,String msg);}
  public static File dir(Context c){return new File(c.getFilesDir(),"voice/kokoro");}
  public static boolean installed(Context c){File d=dir(c);
    return new File(d,"model.int8.onnx").length()>100000000&&new File(d,"voices.bin").exists();}
  public static long usedBytes(Context c){long s=0;File[] f=dir(c).listFiles();
    if(f!=null)for(File x:f)s+=x.length();return s;}
  public static void delete(Context c){File[] f=dir(c).listFiles();
    if(f!=null)for(File x:f)x.delete();dir(c).delete();}
  public static void download(Context c,Cb cb){
    new Thread(()->{try{
      File tmp=new File(c.getCacheDir(),"kokoro-voice.zip");
      MessageDigest md=MessageDigest.getInstance("SHA-256");long done=0;
      try(FileOutputStream out=new FileOutputStream(tmp)){
        for(int i=0;i<PARTS;i++){
          HttpURLConnection conn=(HttpURLConnection)new URL(BASE+i).openConnection();
          conn.setConnectTimeout(20000);conn.setReadTimeout(60000);
          try(InputStream in=conn.getInputStream()){byte[] buf=new byte[65536];int n;
            while((n=in.read(buf))>0){out.write(buf,0,n);md.update(buf,0,n);done+=n;
              cb.onProgress((int)(done*90/TOTAL),"下载语音包 "+(done/1048576)+"/"+(TOTAL/1048576)+" MB");}}
        }}
      StringBuilder hex=new StringBuilder();for(byte b:md.digest())hex.append(String.format("%02x",b));
      if(!SHA.equals(hex.toString())){cb.onDone(false,"语音包校验失败，请重试");return;}
      cb.onProgress(95,"校验通过，正在解压…");
      File d=dir(c);d.mkdirs();
      try(ZipInputStream zin=new ZipInputStream(new FileInputStream(tmp))){
        ZipEntry e;while((e=zin.getNextEntry())!=null){
          String name=new File(e.getName()).getName();
          try(FileOutputStream out=new FileOutputStream(new File(d,name))){
            byte[] buf=new byte[65536];int n;while((n=zin.read(buf))>0)out.write(buf,0,n);}}}
      tmp.delete();cb.onProgress(100,"语音包已就绪");
      cb.onDone(installed(c),installed(c)?"语音包下载完成，可离线朗读":"解压后文件不完整，请重试");
    }catch(Exception ex){cb.onDone(false,"下载失败："+ex.getMessage());}}).start();
  }
}
