package com.musecenter.musedashboard;
import android.content.Context;import android.media.*;import java.io.File;import java.util.*;
import com.k2fsa.sherpa.onnx.*;
/** Kokoro离线朗读播放器：队列/暂停/继续/跳过/语速。合成后台线程，AudioTrack float播放。 */
public final class TtsPlayer{
  public interface Listener{void onItem(int idx,int total,String name);void onDone();void onError(String msg);}
  public static final class Item{public long id;public String name,text;public int sid;
    public Item(long i,String n,String t,int s){id=i;name=n;text=t;sid=s;}}
  private final Context ctx;private OfflineTts tts;private AudioTrack track;
  private volatile boolean playing=false,paused=false,stopFlag=false,skipFlag=false;
  private volatile float speed=1.0f;private List<Item> queue=new ArrayList<>();private int idx=0;
  private Listener listener;private Thread thread;private volatile int playGen=0;
  public TtsPlayer(Context c){ctx=c.getApplicationContext();}
  public void setSpeed(float s){speed=s;}
  public boolean isPlaying(){return playing;}
  public boolean isPaused(){return paused;}
  public File modelDir(){return new File(ctx.getFilesDir(),"voice/kokoro");}
  public boolean packInstalled(){File d=modelDir();return new File(d,"model.int8.onnx").exists()&&new File(d,"voices.bin").exists();}
  private synchronized OfflineTts engine()throws Exception{
    if(tts!=null)return tts;
    String dir=modelDir().getAbsolutePath();
    OfflineTtsKokoroModelConfig kokoro=OfflineTtsKokoroModelConfig.builder()
      .setModel(dir+"/model.int8.onnx").setVoices(dir+"/voices.bin").setTokens(dir+"/tokens.txt")
      .setLexicon(dir+"/lexicon-us-en.txt,"+dir+"/lexicon-zh.txt").build();
    OfflineTtsConfig config=OfflineTtsConfig.builder()
      .setModel(OfflineTtsModelConfig.builder().setKokoro(kokoro).setNumThreads(2).build())
      .setRuleFsts(dir+"/phone-zh.fst,"+dir+"/date-zh.fst,"+dir+"/number-zh.fst").build();
    tts=new OfflineTts(config);return tts;
  }
  /** 长文按句分段排队合成，先出声不等整段合成完。 */
  public static List<Item> chunkItems(List<Item> items){
    List<Item> out=new ArrayList<>();
    for(Item it:items)for(String part:VoiceLogic.chunkText(it.text))
      out.add(new Item(it.id,it.name,part,it.sid));
    return out;
  }
  public synchronized void play(List<Item> items,Listener l){
    stop();final int gen=++playGen;
    queue=chunkItems(items);idx=0;listener=l;stopFlag=false;paused=false;playing=true;
    thread=new Thread(()->runQueue(gen),"tts-queue");thread.start();
  }
  private void runQueue(int gen){
    try{
      OfflineTts e=engine();
      while(gen==playGen&&idx<queue.size()&&!stopFlag){
        Item it=queue.get(idx);skipFlag=false;
        if(listener!=null)listener.onItem(idx,queue.size(),it.name);
        GeneratedAudio a=e.generate(it.text,it.sid,speed);
        if(stopFlag||gen!=playGen)break;
        playSamples(a.getSamples(),a.getSampleRate(),gen);
        if(!stopFlag&&!skipFlag)idx++;
        else if(skipFlag)idx++;
        while(paused&&!stopFlag){Thread.sleep(200);}
      }
      if(gen==playGen){playing=false;if(listener!=null&&!stopFlag)listener.onDone();}
    }catch(Exception ex){if(gen==playGen){playing=false;
      if(listener!=null)listener.onError("朗读失败："+ex.getMessage());}}
  }
  private void playSamples(float[] s,int rate,int gen)throws Exception{
    int min=AudioTrack.getMinBufferSize(rate,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_FLOAT);
    track=new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
      .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build())
      .setBufferSizeInBytes(Math.max(min,rate*2)).setTransferMode(AudioTrack.MODE_STREAM).build();
    track.play();
    int off=0;while(off<s.length&&gen==playGen&&!stopFlag&&!skipFlag){
      while(paused&&!stopFlag&&!skipFlag){try{track.pause();}catch(Exception ignored){}Thread.sleep(150);}
      try{track.play();}catch(Exception ignored){}
      int n=Math.min(4096,s.length-off);
      int w=track.write(s,off,n,AudioTrack.WRITE_BLOCKING);
      if(w>0)off+=w;else Thread.sleep(20);
    }
    try{track.stop();track.release();}catch(Exception ignored){}track=null;
  }
  public void pause(){paused=true;}
  public void resume(){paused=false;}
  public void skip(){skipFlag=true;paused=false;}
  public synchronized void stop(){playGen++;stopFlag=true;paused=false;playing=false;
    if(track!=null){try{track.stop();track.release();}catch(Exception ignored){}track=null;}}
  public void tryVoice(String name,int sid){tryVoice(name,sid,null);}
  public void tryVoice(String name,int sid,Listener l){List<Item> l2=new ArrayList<>();
    l2.add(new Item(0,name,"老板好，我是"+name+"，这是我的专属声音。",sid));play(l2,l);}
}
