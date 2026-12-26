package com.musecenter.musedashboard;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.util.*;

// 生成内容全能直接看：图片缩略图点开大图、SVG/HTML 动画内嵌预览播放点开全屏、
// 视频内嵌播放（封面/进度/全屏）、音频试听、文档/文件卡打开下载。
// media 项：{kind,name,mime,file?(shared/ 下文件名),url?,error?}
//
// 生命周期（v2.5.9 复查修复）：调用方普遍用 removeAllViews() 重渲染且
// 不一定调用 release()（叠话就没调），旧代码的内嵌 WebView/VideoView/
// MediaPlayer 因此一直不释放、动画和声音在后台继续跑。现在每个
// WebView/VideoView/音频控件都挂分离监听：从窗口分离即停播并销毁；
// release() 释放本实例当前全部视图/播放器/弹窗/图片任务，之后仍可
// addAll 复用。图片加载走有界线程池并限大小采样解码，不再一图一线程
// 全尺寸解码。
public class MediaViews {
    final Activity act; final boolean dark;
    final int TEXT,SUB,INPUT,LINE,VIOLET=UiTokens.PRIMARY,AMBER=UiTokens.AMBER;
    final Handler handler=new Handler(Looper.getMainLooper());
    MediaPlayer player; SeekBar audioBar; Runnable audioTick;
    // Live views owned by this instance, for release()/detach cleanup.
    final java.util.Set<WebView> webViews=
        java.util.Collections.newSetFromMap(new java.util.WeakHashMap<WebView,Boolean>());
    final java.util.Set<VideoView> videoViews=
        java.util.Collections.newSetFromMap(new java.util.WeakHashMap<VideoView,Boolean>());
    final java.util.Map<VideoView,MediaController> videoControllers=
        new java.util.WeakHashMap<>();
    final java.util.Set<AlertDialog> dialogs=new java.util.HashSet<>();
    final java.util.Map<ImageView,java.util.concurrent.Future<?>> imageTasks=
        new java.util.WeakHashMap<>();
    volatile boolean released;
    String audioKey=""; Button audioPlay; int audioGeneration;
    // Shared bounded image loader: 2 threads, bounded queue, daemon.
    static final java.util.concurrent.ThreadPoolExecutor IMAGE_EXEC=
        new java.util.concurrent.ThreadPoolExecutor(2,2,30,
            java.util.concurrent.TimeUnit.SECONDS,
            new java.util.concurrent.ArrayBlockingQueue<Runnable>(24),
            r->{Thread t=new Thread(r,"media-thumb");t.setDaemon(true);return t;},
            new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
    static final int MAX_MEDIA_ITEMS=24;

    public MediaViews(Activity act,boolean dark,int text,int sub,int input,int line){
        this.act=act;this.dark=dark;TEXT=text;SUB=sub;INPUT=input;LINE=line;}
    int dp(float v){return Math.round(v*0.86f*act.getResources().getDisplayMetrics().density);}
    GradientDrawable bg(int c,int r){GradientDrawable g=new GradientDrawable();
        g.setColor(c);g.setCornerRadius(dp(r));return g;}
    GradientDrawable bg(int c,int r,int stroke){GradientDrawable g=bg(c,r);
        if(stroke!=0)g.setStroke(dp(1),stroke);return g;}
    TextView tv(String t,float s,int c,boolean bold){TextView v=new TextView(act);
        v.setText(t);v.setTextSize(UiTokens.textSize(s));v.setTextColor(c);
        if(bold)v.setTypeface(Typeface.DEFAULT_BOLD);v.setIncludeFontPadding(false);return v;}
    Button btn(String t,int bgc,int tc){Button b=new Button(act);b.setText(t);
        b.setTextColor(tc);b.setTextSize(UiTokens.textSize(12.5f));b.setAllCaps(false);b.setSingleLine(true);
        b.setIncludeFontPadding(false);b.setGravity(Gravity.CENTER);
        b.setBackground(bg(bgc,12));b.setPadding(dp(6),0,dp(6),0);
        b.setMinWidth(0);b.setMinimumWidth(0);b.setMinHeight(0);b.setMinimumHeight(0);
        b.setStateListAnimator(null);b.setElevation(0);return b;}
    void toast(String t){
        if(act.isFinishing()||act.isDestroyed())return;
        Toast.makeText(act,t,Toast.LENGTH_LONG).show();}
    boolean alive(){return !released&&!act.isFinishing()&&!act.isDestroyed();}
    int dlgTheme(){return dark?R.style.DialogDark:R.style.DialogLight;}

    File sharedFile(String name){
        File base=act.getExternalFilesDir(null);
        if(base==null)base=act.getFilesDir();
        File dir=new File(base,"shared");
        try{File f=new File(dir,name==null?"":name);
            String cd=dir.getCanonicalPath(),cf=f.getCanonicalPath();
            if(!cf.equals(cd)&&!cf.startsWith(cd+File.separator))return new File(dir,"__invalid__");
            return f;}catch(Exception e){return new File(dir,"__invalid__");}}
    String kindLabel(String kind){
        if("image".equals(kind))return "🖼 图片"; if("svg".equals(kind))return "🎨 SVG动画";
        if("html".equals(kind))return "🌐 网页/动画"; if("video".equals(kind))return "🎬 视频";
        if("audio".equals(kind))return "🎵 音频"; if("document".equals(kind))return "📄 文档";
        return FilePreview.label(kind);}
    String sizeText(File f){
        if(f==null||!f.exists())return "";
        long n=f.length();
        if(n<1024)return n+" B"; if(n<1024*1024)return (n/1024)+" KB";
        return String.format(Locale.US,"%.1f MB",n/1048576.0);}

    public void addAll(LinearLayout wrap,JSONArray media,boolean compact){
        if(media==null)return;
        released=false; // release() frees current views; instance is reusable
        int limit=Math.min(media.length(),MAX_MEDIA_ITEMS);
        for(int i=0;i<limit;i++){
            JSONObject m=media.optJSONObject(i);if(m==null)continue;
            addOne(wrap,m,compact);
        }
        if(media.length()>limit){
            TextView more=tv("还有 "+(media.length()-limit)
                +" 个生成文件未显示（单条最多显示 "+MAX_MEDIA_ITEMS+" 个）",
                12,SUB,false);
            LinearLayout.LayoutParams mp=new LinearLayout.LayoutParams(-1,-2);
            mp.topMargin=dp(6);wrap.addView(more,mp);
        }
    }
    void addOne(LinearLayout wrap,final JSONObject m,boolean compact){
        final String kind=FilePreview.normalizeMediaKind(m.optString("kind","file"),m.optString("name",""),m.optString("mime",""));
        final String name=m.optString("name","生成文件");
        final String url=m.optString("url");
        final String fileName=m.optString("file");
        final File file=fileName.isEmpty()?null:sharedFile(fileName);
        final boolean hasFile=file!=null&&file.isFile();
        String error=m.optString("error");
        LinearLayout box=new LinearLayout(act);box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(bg(INPUT,12,LINE));box.setPadding(dp(8),dp(7),dp(8),dp(8));
        LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(-1,-2);bp.topMargin=dp(7);
        wrap.addView(box,bp);
        TextView head=tv(kindLabel(kind)+" · "+name
            +(hasFile?"（"+sizeText(file)+"）":""),12,TEXT,true);
        head.setSingleLine(true);head.setEllipsize(android.text.TextUtils.TruncateAt.END);
        box.addView(head);
        if(!hasFile&&url.isEmpty()){if(error.isEmpty())error="生成文件未保存，重新发送可再次生成";}
        if(!error.isEmpty()&&!hasFile&&url.isEmpty()){
            TextView e=tv("⚠ "+error,12,UiTokens.DANGER,false);
            LinearLayout.LayoutParams ep=new LinearLayout.LayoutParams(-1,-2);ep.topMargin=dp(5);
            box.addView(e,ep);return;
        }
        if("image".equals(kind)){
            ImageView iv=new ImageView(act);iv.setAdjustViewBounds(true);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setBackground(bg(dark?UiTokens.browserSurface(true):UiTokens.ON_PRIMARY,10,LINE));
            iv.setContentDescription(name);
            LinearLayout.LayoutParams ip=new LinearLayout.LayoutParams(-1,dp(compact?150:230));
            ip.topMargin=dp(6);box.addView(iv,ip);
            if(hasFile)loadFileThumb(iv,file);else loadUrlThumb(iv,url);
            iv.setOnClickListener(v->showImage(m,file,url,name));
            box.addView(actionRow(m,file,url,name,"查看大图",
                v->showImage(m,file,url,name)));
        }else if("svg".equals(kind)||"html".equals(kind)){
            WebView wv=makeWebView();
            LinearLayout.LayoutParams wp=new LinearLayout.LayoutParams(-1,dp(compact?170:250));
            wp.topMargin=dp(6);box.addView(wv,wp);
            loadWeb(wv,file,url);
            box.addView(actionRow(m,file,url,name,"全屏打开",
                v->showWebFullscreen(file,url,name)));
        }else if("video".equals(kind)){
            final VideoView vv=new VideoView(act);
            vv.setBackgroundColor(UiTokens.MEDIA_BG);
            LinearLayout.LayoutParams vp=new LinearLayout.LayoutParams(-1,dp(compact?170:230));
            vp.topMargin=dp(6);box.addView(vv,vp);
            MediaController mc=new MediaController(act);mc.setAnchorView(vv);
            vv.setMediaController(mc);
            registerVideo(vv,mc);
            try{
                if(hasFile)vv.setVideoPath(file.getAbsolutePath());
                else vv.setVideoURI(Uri.parse(url));
                // 封面：定位到首帧暂停
                vv.setOnPreparedListener(mp->{mp.setLooping(false);
                    try{vv.seekTo(120);}catch(Exception ignored){}});
                vv.setOnErrorListener((mp,w,e)->{
                    toast("视频播放失败（格式可能不支持），可点下载");return true;});
            }catch(Exception e){toast("视频加载失败："+e.getMessage());}
            LinearLayout row=new LinearLayout(act);row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(-1,dp(42));rp.topMargin=dp(6);
            final Button play=btn("▶ 播放",VIOLET,UiTokens.ON_PRIMARY);
            play.setOnClickListener(v->{
                if(vv.isPlaying()){vv.pause();play.setText("▶ 继续播放");}
                else{vv.start();play.setText("⏸ 暂停");}});
            row.addView(play,new LinearLayout.LayoutParams(0,dp(42),1));
            Button full=btn("全屏",INPUT,TEXT);
            full.setOnClickListener(v->showVideoFullscreen(file,url,name));
            LinearLayout.LayoutParams flp=new LinearLayout.LayoutParams(0,dp(42),1);
            flp.leftMargin=dp(6);row.addView(full,flp);
            Button dl=btn("下载",INPUT,TEXT);
            dl.setOnClickListener(v->download(m,file,url,name));
            LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(0,dp(42),1);
            dlp.leftMargin=dp(6);row.addView(dl,dlp);
            Button cp=btn("复制链接",INPUT,TEXT);
            cp.setOnClickListener(v->copyLink(url,name));
            LinearLayout.LayoutParams cplp=new LinearLayout.LayoutParams(0,dp(42),1);
            cplp.leftMargin=dp(6);row.addView(cp,cplp);
            box.addView(row,rp);
            vv.setOnCompletionListener(mp->play.setText("▶ 播放"));
        }else if("audio".equals(kind)){
            final SeekBar bar=new SeekBar(act);
            LinearLayout.LayoutParams sbp=new LinearLayout.LayoutParams(-1,dp(36));
            sbp.topMargin=dp(4);box.addView(bar,sbp);
            LinearLayout row=new LinearLayout(act);row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(-1,dp(42));rp.topMargin=dp(4);
            final Button play=btn("▶ 播放",VIOLET,UiTokens.ON_PRIMARY);
            play.setOnClickListener(v->toggleAudio(file,url,play,bar));
            row.addView(play,new LinearLayout.LayoutParams(0,dp(42),1));
            Button dl=btn("下载",INPUT,TEXT);
            dl.setOnClickListener(v->download(m,file,url,name));
            LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(0,dp(42),1);
            dlp.leftMargin=dp(6);row.addView(dl,dlp);
            Button cp=btn("复制链接",INPUT,TEXT);
            cp.setOnClickListener(v->copyLink(url,name));
            LinearLayout.LayoutParams cplp=new LinearLayout.LayoutParams(0,dp(42),1);
            cplp.leftMargin=dp(6);row.addView(cp,cplp);
            Button ext=btn("外部打开",INPUT,TEXT);
            ext.setOnClickListener(v->openExternal(m,file,url,name));
            LinearLayout.LayoutParams extlp=new LinearLayout.LayoutParams(0,dp(42),1);
            extlp.leftMargin=dp(6);row.addView(ext,extlp);
            box.addView(row,rp);
            final String aKey=file!=null?file.getAbsolutePath():String.valueOf(url);
            bar.setTag(aKey);
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(SeekBar s,int p,boolean fromUser){
                    // Only the bar of the currently loaded audio may seek it.
                    if(fromUser&&player!=null&&aKey.equals(audioKey)){
                        try{player.seekTo(p);}catch(Exception ignored){}}}
                public void onStartTrackingTouch(SeekBar s){}
                public void onStopTrackingTouch(SeekBar s){}});
            play.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
                public void onViewAttachedToWindow(View v){}
                public void onViewDetachedFromWindow(View v){
                    if(aKey.equals(audioKey))releasePlayer();
                }});
        }else{
            TextView hint=tv(FilePreview.label(kind)+"：点「打开」查看，或下载/复制链接/外部打开。",12,SUB,false);
            LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(-1,-2);hp.topMargin=dp(5);
            box.addView(hint,hp);
            box.addView(actionRow(m,file,url,name,"打开",
                v->openExternal(m,file,url,name)));
        }
    }
    void copyLink(String url,String name){
        String text=url!=null&&!url.isEmpty()?url:name;
        try{
            ClipboardManager cm=(ClipboardManager)act.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("link",text));
            toast(url!=null&&!url.isEmpty()?"链接已复制":"文件名已复制");
        }catch(Exception e){toast("复制失败");}
    }
    LinearLayout actionRow(final JSONObject m,final File file,final String url,
                           final String name,String mainText,View.OnClickListener main){
        LinearLayout row=new LinearLayout(act);row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(-1,dp(42));rp.topMargin=dp(6);
        Button b1=btn(mainText,VIOLET,UiTokens.ON_PRIMARY);b1.setOnClickListener(main);
        row.addView(b1,new LinearLayout.LayoutParams(0,dp(42),1));
        Button b2=btn("下载",INPUT,TEXT);
        b2.setOnClickListener(v->download(m,file,url,name));
        LinearLayout.LayoutParams p2=new LinearLayout.LayoutParams(0,dp(42),1);p2.leftMargin=dp(6);
        row.addView(b2,p2);
        Button b3=btn("外部打开",INPUT,TEXT);
        b3.setOnClickListener(v->openExternal(m,file,url,name));
        LinearLayout.LayoutParams p3=new LinearLayout.LayoutParams(0,dp(42),1);p3.leftMargin=dp(6);
        row.addView(b3,p3);
        Button b4=btn("复制链接",INPUT,TEXT);
        b4.setOnClickListener(v->copyLink(url,name));
        LinearLayout.LayoutParams p4=new LinearLayout.LayoutParams(0,dp(42),1);p4.leftMargin=dp(6);
        row.addView(b4,p4);
        row.setLayoutParams(rp);
        return row;
    }
    // ---- lifecycle: detach = release (callers re-render via removeAllViews) ----

    void destroyWebView(WebView wv){
        if(wv==null||!webViews.remove(wv))return;
        try{wv.stopLoading();}catch(Exception ignored){}
        try{wv.setWebViewClient(null);}catch(Exception ignored){}
        try{wv.setWebChromeClient(null);}catch(Exception ignored){}
        ViewParent parent=wv.getParent();
        if(parent instanceof ViewGroup)((ViewGroup)parent).removeView(wv);
        try{wv.removeAllViews();}catch(Exception ignored){}
        try{wv.destroy();}catch(Exception ignored){}
    }
    void registerVideo(final VideoView vv,MediaController mc){
        videoViews.add(vv);
        if(mc!=null)videoControllers.put(vv,mc);
        vv.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(View v){}
            public void onViewDetachedFromWindow(View v){destroyVideo(vv);}
        });
    }
    void destroyVideo(VideoView vv){
        if(vv==null||!videoViews.remove(vv))return;
        MediaController mc=videoControllers.remove(vv);
        if(mc!=null)try{mc.hide();}catch(Exception ignored){}
        try{vv.stopPlayback();}catch(Exception ignored){}
        try{vv.setMediaController(null);}catch(Exception ignored){}
        try{vv.setOnPreparedListener(null);vv.setOnCompletionListener(null);
            vv.setOnErrorListener(null);}catch(Exception ignored){}
    }
    void pauseAllPlayback(){
        for(VideoView vv:new java.util.ArrayList<>(videoViews)){
            try{if(vv.isPlaying())vv.pause();}catch(Exception ignored){}
        }
        releasePlayer();
    }
    AlertDialog trackDialog(AlertDialog dlg){
        dialogs.add(dlg);
        dlg.setOnDismissListener(d->dialogs.remove(dlg));
        return dlg;
    }

    WebView makeWebView(){
        final WebView wv=new WebView(act);
        WebSettings s=wv.getSettings();
        s.setJavaScriptEnabled(true);s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);s.setUseWideViewPort(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setAllowFileAccess(true);
        wv.setWebViewClient(new WebViewClient(){
            @Override public void onReceivedError(WebView v,WebResourceRequest req,
                                                WebResourceError err){
                if(req!=null&&req.isForMainFrame())
                    toast("网页预览加载失败（"+err.getDescription()+"），可点下载");}});
        webViews.add(wv);
        wv.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(View v){}
            public void onViewDetachedFromWindow(View v){destroyWebView(wv);}
        });
        return wv;
    }
    void loadWeb(WebView wv,File file,String url){
        if(!webViews.contains(wv))return; // already destroyed
        try{
            if(file!=null&&file.exists())wv.loadUrl(Uri.fromFile(file).toString());
            else if(url!=null&&!url.isEmpty())wv.loadUrl(url);
        }catch(Exception e){toast("网页加载失败："+e.getMessage());}
    }

    void submitImageTask(final ImageView iv,Runnable task){
        iv.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(View v){}
            public void onViewDetachedFromWindow(View v){
                java.util.concurrent.Future<?> f=imageTasks.remove(iv);
                if(f!=null)f.cancel(true);
                iv.setImageDrawable(null);
            }});
        try{
            java.util.concurrent.Future<?> f=IMAGE_EXEC.submit(task);
            imageTasks.put(iv,f);
        }catch(Exception rejected){
            toast("图片加载繁忙，可点下载");
        }
    }
    void publishBitmap(final ImageView iv,final Bitmap bmp,String failMsg){
        handler.post(()->{
            // Detach/release removes the task first; a late bitmap for a
            // view that is gone must be recycled, not set. Parent check
            // (not window-attach) so loads finishing before first attach
            // still display.
            boolean stillTracked=imageTasks.remove(iv)!=null;
            if(bmp!=null&&alive()&&stillTracked&&iv.getParent()!=null){
                iv.setImageBitmap(bmp);
            }else{
                if(bmp!=null&&!bmp.isRecycled())bmp.recycle();
                if(bmp==null&&alive()&&stillTracked&&iv.getParent()!=null)
                    toast(failMsg);
            }
        });
    }
    static int sampleFor(int w,int h,int max){
        int sample=1;
        if(w<=0||h<=0)return 1;
        while(w/sample>max||h/sample>max)sample*=2;
        return sample;
    }
    void loadFileThumb(final ImageView iv,final File file){
        submitImageTask(iv,()->{
            Bitmap bmp=null;
            try{
                BitmapFactory.Options o=new BitmapFactory.Options();
                o.inJustDecodeBounds=true;
                BitmapFactory.decodeFile(file.getAbsolutePath(),o);
                BitmapFactory.Options o2=new BitmapFactory.Options();
                o2.inSampleSize=sampleFor(o.outWidth,o.outHeight,900);
                bmp=BitmapFactory.decodeFile(file.getAbsolutePath(),o2);
            }catch(Exception ignored){}
            publishBitmap(iv,bmp,"图片显示失败，可点下载");
        });
    }
    void loadUrlThumb(final ImageView iv,final String url){
        submitImageTask(iv,()->{
            Bitmap bmp=null;
            java.net.HttpURLConnection c=null;
            try{
                c=(java.net.HttpURLConnection)new java.net.URL(url).openConnection();
                c.setConnectTimeout(8000);c.setReadTimeout(15000);
                // Bounded read: a huge/never-ending response must not OOM
                // or pin a loader thread; decode sampled from bytes.
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                try(InputStream is=c.getInputStream()){
                    byte[] buf=new byte[16384];int n;
                    while((n=is.read(buf))>0){
                        if(Thread.currentThread().isInterrupted())return;
                        out.write(buf,0,n);
                        if(out.size()>10*1024*1024)throw new IOException("图片太大");
                    }
                }
                byte[] data=out.toByteArray();
                BitmapFactory.Options o=new BitmapFactory.Options();
                o.inJustDecodeBounds=true;
                BitmapFactory.decodeByteArray(data,0,data.length,o);
                BitmapFactory.Options o2=new BitmapFactory.Options();
                o2.inSampleSize=sampleFor(o.outWidth,o.outHeight,900);
                bmp=BitmapFactory.decodeByteArray(data,0,data.length,o2);
            }catch(Exception ignored){
            }finally{
                if(c!=null)c.disconnect();
            }
            publishBitmap(iv,bmp,"图片加载失败，可点下载或外部打开");
        });
    }
    void showImage(final JSONObject m,final File file,final String url,String name){
        ImageView iv=new ImageView(act);iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setBackgroundColor(UiTokens.MEDIA_BG_SOFT);
        if(file!=null&&file.exists())loadFileThumb(iv,file);else loadUrlThumb(iv,url);
        ScrollView sv=new ScrollView(act);sv.addView(iv,
            new ScrollView.LayoutParams(-1,-2));
        AlertDialog dlg=new AlertDialog.Builder(act,dlgTheme()).setTitle(name)
            .setView(sv)
            .setPositiveButton("下载",(d,w)->download(m,file,url,name))
            .setNeutralButton("外部打开",(d,w)->openExternal(m,file,url,name))
            .setNegativeButton("关闭",null).create();
        trackDialog(dlg);
        dlg.setOnDismissListener(d->{
            dialogs.remove(dlg);
            java.util.concurrent.Future<?> f=imageTasks.remove(iv);
            if(f!=null)f.cancel(true);
            iv.setImageDrawable(null);
        });
        dlg.show();
    }
    void showWebFullscreen(final File file,final String url,String name){
        pauseAllPlayback();
        final WebView wv=makeWebView();loadWeb(wv,file,url);
        AlertDialog dlg=new AlertDialog.Builder(act,dlgTheme())
            .setTitle(name).setView(wv)
            .setNegativeButton("关闭",null).create();
        trackDialog(dlg);
        dlg.setOnDismissListener(d->{dialogs.remove(dlg);destroyWebView(wv);});
        dlg.show();
        if(dlg.getWindow()!=null)dlg.getWindow().setLayout(-1,-1);
    }
    void showVideoFullscreen(File file,String url,String name){
        pauseAllPlayback();
        final VideoView vv=new VideoView(act);vv.setBackgroundColor(UiTokens.MEDIA_BG);
        MediaController mc=new MediaController(act);mc.setAnchorView(vv);
        vv.setMediaController(mc);
        registerVideo(vv,mc);
        try{
            if(file!=null&&file.exists())vv.setVideoPath(file.getAbsolutePath());
            else vv.setVideoURI(Uri.parse(url));
        }catch(Exception e){toast("视频加载失败："+e.getMessage());}
        vv.setOnErrorListener((mp,w,e)->{toast("视频播放失败，可点下载");return true;});
        AlertDialog dlg=new AlertDialog.Builder(act,dlgTheme())
            .setTitle(name).setView(vv)
            .setNegativeButton("关闭",null).create();
        trackDialog(dlg);
        dlg.setOnDismissListener(d->{dialogs.remove(dlg);destroyVideo(vv);});
        dlg.show();
        if(dlg.getWindow()!=null)dlg.getWindow().setLayout(-1,-1);
        vv.start();
    }
    void releasePlayer(){
        audioGeneration++;
        stopAudioTick();
        if(player!=null){
            try{player.stop();}catch(Exception ignored){}
            try{player.release();}catch(Exception ignored){}
            player=null;
        }
        if(audioPlay!=null)audioPlay.setText("▶ 播放");
        audioPlay=null;audioBar=null;audioKey="";
    }
    void toggleAudio(File file,String url,final Button play,final SeekBar bar){
        String key=file!=null?file.getAbsolutePath():String.valueOf(url);
        if(player!=null&&!key.equals(audioKey))releasePlayer();
        audioKey=key;audioPlay=play;audioBar=bar;
        try{
            if(player!=null&&player.isPlaying()){
                player.pause();play.setText("▶ 继续播放");stopAudioTick();return;}
            if(player==null){
                final int gen=++audioGeneration;
                final MediaPlayer mp=new MediaPlayer();
                player=mp;
                if(file!=null&&file.exists())mp.setDataSource(file.getAbsolutePath());
                else mp.setDataSource(url);
                mp.setOnPreparedListener(p->{
                    // Stale prepare (switched/released meanwhile) must not start.
                    if(gen!=audioGeneration||player!=mp)return;
                    bar.setMax(Math.max(p.getDuration(),1));p.start();
                    play.setText("⏸ 暂停");startAudioTick(bar,play);});
                mp.setOnCompletionListener(p->{
                    if(gen!=audioGeneration||player!=mp)return;
                    play.setText("▶ 播放");bar.setProgress(0);stopAudioTick();});
                mp.setOnErrorListener((p,w,e)->{
                    if(gen==audioGeneration&&player==mp){
                        toast("音频播放失败，可点下载");
                        releasePlayer();
                    }
                    return true;});
                mp.prepareAsync();play.setText("加载中…");
            }else{
                player.start();play.setText("⏸ 暂停");startAudioTick(bar,play);
            }
        }catch(Exception e){
            releasePlayer();
            toast("音频播放失败："+e.getMessage()+"，可点下载");
        }
    }
    void startAudioTick(final SeekBar bar,final Button play){
        stopAudioTick();
        final int gen=audioGeneration;
        audioTick=new Runnable(){public void run(){
            if(player!=null&&gen==audioGeneration){
                try{bar.setProgress(player.getCurrentPosition());}
                catch(Exception ignored){}
                handler.postDelayed(this,500);}}};
        handler.postDelayed(audioTick,500);
    }
    void stopAudioTick(){
        if(audioTick!=null)handler.removeCallbacks(audioTick);
        audioTick=null;
    }
    /** Releases every live view/player/dialog/task owned by this instance. */
    public void release(){
        released=true;
        for(AlertDialog dlg:new java.util.ArrayList<>(dialogs)){
            try{dlg.dismiss();}catch(Exception ignored){}
        }
        dialogs.clear();
        for(WebView wv:new java.util.ArrayList<>(webViews))destroyWebView(wv);
        for(VideoView vv:new java.util.ArrayList<>(videoViews))destroyVideo(vv);
        releasePlayer();
        for(java.util.concurrent.Future<?> f:
                new java.util.ArrayList<>(imageTasks.values())){
            if(f!=null)f.cancel(true);
        }
        imageTasks.clear();
        handler.removeCallbacksAndMessages(null);
    }
    Uri contentUri(File file){
        return Uri.parse("content://com.musecenter.musedashboard.files/shared/"
            +Uri.encode(file.getName()));}
    void openExternal(JSONObject m,File file,String url,String name){
        try{
            Intent it=new Intent(Intent.ACTION_VIEW);
            if(file!=null&&file.exists()){
                it.setDataAndType(contentUri(file),
                    m.optString("mime","application/octet-stream"));
                it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }else{
                it.setData(Uri.parse(url));
            }
            act.startActivity(it);
        }catch(Exception e){
            toast("没有能打开的应用，已改下载保存");
            download(m,file,url,name);
        }
    }
    void download(final JSONObject m,final File file,final String url,final String name){
        if(file==null||!file.exists()){
            try{
                DownloadManager dm=(DownloadManager)act.getSystemService(
                    Context.DOWNLOAD_SERVICE);
                DownloadManager.Request req=new DownloadManager.Request(Uri.parse(url));
                req.setTitle(name);
                req.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                req.setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS,name);
                dm.enqueue(req);toast("已开始下载到「下载」文件夹");
            }catch(Exception e){toast("下载失败："+e.getMessage());}
            return;
        }
        Thread dlThread=new Thread(()->{
            try{
                ContentValues cv=new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME,name);
                cv.put(MediaStore.Downloads.MIME_TYPE,
                    m.optString("mime","application/octet-stream"));
                Uri uri=act.getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,cv);
                if(uri==null)throw new IOException("无法写入下载文件夹");
                try(OutputStream os=act.getContentResolver().openOutputStream(uri);
                    InputStream is=new FileInputStream(file)){
                    if(os==null)throw new IOException("无法写入下载文件夹");
                    byte[] buf=new byte[8192];int n;
                    while((n=is.read(buf))>0)os.write(buf,0,n);
                }
                handler.post(()->toast("已保存到「下载」文件夹："+name));
            }catch(final Exception e){
                handler.post(()->toast("保存失败："+e.getMessage()));}
        },"media-download");
        dlThread.setDaemon(true);
        dlThread.start();
    }
}
