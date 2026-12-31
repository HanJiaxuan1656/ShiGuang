package cn.shiguang.gallery;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.os.*;
import java.util.*;
import java.io.*;

public class Indexer extends Service {
    static volatile boolean stop,active,automatic;
    // 自动任务和前台服务共用一套完成标记、去重与停止逻辑。旧任务完全退出前不能重置 stop。
    static synchronized boolean claim(boolean auto){
        if(active||MoveActivity.running||Main.changingFiles||auto&&Main.visible)return false;
        automatic=auto;stop=false;counts=null;stage=-1;status="正在整理本机媒体";active=true;return true;
    }
    static synchronized void release(){stage=-1;automatic=false;active=false;}
    static boolean[] enabled(SharedPreferences p){
        boolean[] enabled=new boolean[KINDS.length];
        for(int i=0;i<KINDS.length;i++)enabled[i]=p.getBoolean("enable"+KINDS[i],i==0)
            &&(!"face".equals(KINDS[i])||hasNames(p));
        return enabled;
    }
    static volatile String status="";
    // 版本写入补充特征类型，升级分块/抽帧算法时可独立失效；旧版主向量继续兼容。
    static final String DETAIL="detail_v1",STRIPS="ocrTiles_v1";
    static final String[] KINDS={"visual","ocr","face","voice",DETAIL,STRIPS};
    static final String[] LABELS={"画面语义","画面文字","已命名人物","中文对白","局部画面与视频补帧","长图分段识字"};
    static final class Progress {
        final String[] rows=new String[KINDS.length];
        final List<List<Media>> pending=new ArrayList<>();
        final Set<String> extraOnly=new HashSet<>();
        private final int[] total=new int[KINDS.length],completed=new int[KINDS.length],failed=new int[KINDS.length];

        Progress(List<Media> library,Media.Store db){
            Map<String,String> full=db.done("visualFull");
            Set<String> hidden=db.hiddenKeys();
            for(int i=0;i<KINDS.length;i++){
                Map<String,String> done=db.done(KINDS[i]);
                List<Media> queue=new ArrayList<>();pending.add(queue);
                List<Media> extra=new ArrayList<>();
                for(Media m:library){
                    if(m.trashed||hidden.contains(m.key))continue;
                    if(!IndexViews.eligible(m,KINDS[i]))continue;
                    total[i]++;
                    if(m.stamp().equals(done.get(m.key))){
                        completed[i]++;
                        if(i==0&&m.needsFullFrame()&&!m.stamp().equals(full.get(m.key))){
                            extra.add(m);extraOnly.add(m.key);
                        }
                    }
                    else queue.add(m);
                }
                queue.addAll(extra);
                update(i);
            }
        }
        void update(int i){
            rows[i]=LABELS[i]+"    "+completed[i]+" / "+total[i]+("voice".equals(KINDS[i])?" 个视频":STRIPS.equals(KINDS[i])?" 张长图":" 项")
                    +(i==0&&!extraOnly.isEmpty()?"\n  待补充完整画面 "+extraOnly.size()+" 项":"")
                    +(failed[i]>0?" · 失败 "+failed[i]:"");
        }
        void finish(int i,boolean success){
            if(success)completed[i]++;else failed[i]++;
            update(i);
        }
        void finishExtra(Media m,boolean success){
            extraOnly.remove(m.key);
            if(!success)failed[0]++;
            update(0);
        }
    }
    // With the people album retired, only previously named faces can still be searched.
    static boolean hasNames(SharedPreferences prefs){
        for(String k:prefs.getAll().keySet())if(k.startsWith("person:")&&!prefs.getString(k,"").trim().isEmpty())return true;
        return false;
    }
    static volatile String[] counts;
    static volatile int stage=-1;
    private volatile boolean timedOut,ownsRun;
    private NotificationManager nm;
    private long last;
    private Notification note(){
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,Main.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pause=PendingIntent.getService(this,1,new Intent(this,Indexer.class).setAction("pause"),PendingIntent.FLAG_IMMUTABLE);
        String[] rows=counts;int current=stage;
        String text=rows!=null&&current>=0?rows[current]:status;
        return new Notification.Builder(this,"index").setContentTitle("拾光 · 正在后台分析").setContentText(text).setSmallIcon(R.drawable.ic_notice)
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).addAction(new Notification.Action.Builder(null,"暂停",pause).build()).build();
    }
    public IBinder onBind(Intent intent){return null;}
    static void pause(Context c){
        c.getSharedPreferences("sg",0).edit().putBoolean("indexRunning",false).apply();
        stop=true;
    }
    private void briefForeground(){
        try{
            if(nm==null)nm=getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("index","本地分析",NotificationManager.IMPORTANCE_LOW));
            startForeground(23,note());
        }catch(RuntimeException ignored){}
    }
    public int onStartCommand(Intent intent,int flags,int startId){
        SharedPreferences p=getSharedPreferences("sg",0);
        if(intent!=null&&"pause".equals(intent.getAction())||intent==null&&!p.getBoolean("indexRunning",false)){
            if(!automatic)pause(this);
            if(!ownsRun){briefForeground();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
            return START_NOT_STICKY;
        }
        if(!claim(false)){
            if(ownsRun)return START_STICKY;
            briefForeground();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();return START_NOT_STICKY;
        }
        ownsRun=true;timedOut=false;
        nm=getSystemService(NotificationManager.class);
        try{
            nm.createNotificationChannel(new NotificationChannel("index","本地分析",NotificationManager.IMPORTANCE_LOW));
            startForeground(23,note());
        }catch(RuntimeException e){
            ownsRun=false;p.edit().putBoolean("indexRunning",false).apply();release();
            status="系统未允许后台分析，请回到前台重试";stopSelf();return START_NOT_STICKY;
        }
        p.edit().putBoolean("indexRunning",true).apply();
        boolean[] enabled=enabled(p);
        try{
            new Thread(()->{
                PowerManager power=getSystemService(PowerManager.class);
                PowerManager.WakeLock lock=power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"shiguang:index");
                // Renew only during an active run, including long videos with the display off.
                lock.setReferenceCounted(false);
                Handler handler=new Handler(Looper.getMainLooper());
                Runnable renew=new Runnable(){
                    public void run(){
                        if(!stop&&active){lock.acquire(30*60*1000L);handler.postDelayed(this,20*60*1000L);}
                    }
                };
                try{renew.run();runIndex(this,enabled,this::publish);}
                catch(Throwable e){status="分析暂停 · "+e.getClass().getSimpleName();}
                finally{
                    handler.post(()->{
                        handler.removeCallbacks(renew);
                        if(lock.isHeld())lock.release();
                        if(timedOut)status="已达到系统后台时限，打开应用可继续分析";
                        p.edit().putString("lastIndex",status).putBoolean("indexRunning",false).apply();
                        ownsRun=false;release();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();
                    });
                }
            },"SG-index").start();
        }catch(Throwable error){
            ownsRun=false;p.edit().putBoolean("indexRunning",false).apply();release();
            status="系统资源不足，未能启动后台分析";stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }
    public void onTimeout(int startId,int fgsType){timedOut=true;pause(this);stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
    public void onDestroy(){if(ownsRun)stop=true;super.onDestroy();}
    private void publish(Progress progress){
        if(stop||timedOut)return;
        counts=progress.rows.clone();
        if(SystemClock.elapsedRealtime()-last>1500){
            if(stop||timedOut)return;
            nm.notify(23,note());last=SystemClock.elapsedRealtime();
        }
    }
    interface Reporter {void show(Progress progress);}
    static void runIndex(Context ctx,boolean[] enabled,Reporter reporter)throws Exception{
        Media.Store db=Media.Store.get(ctx);db.newSession();
        try{analyze(ctx,db,enabled,reporter);}finally{db.endSession();}
    }
    private static int failureCount(String record,Media item){
        if(record==null||!record.startsWith(item.stamp()+"|"))return 0;
        try{return Math.max(0,Integer.parseInt(record.substring(record.lastIndexOf('|')+1)));}
        catch(NumberFormatException invalid){return 0;}
    }
    static void clearFailures(Context ctx){ctx.getSharedPreferences("index_fails",0).edit().clear().apply();}
    private static void analyze(Context ctx,Media.Store db,boolean[] enabled,Reporter reporter)throws Exception{
        PowerManager power=ctx.getSystemService(PowerManager.class);
        // 索引只需要系统清单和版本，不反序列化标签、备注或 EXIF。先处理较新的文件。
        List<Media> activeMedia=Media.inventory(ctx);Media.sort(activeMedia);
        db.resumeAnalysis(activeMedia);
        Progress progress=new Progress(activeMedia,db);
        for(int k=0;k<KINDS.length;k++)if(enabled[k])db.queue(progress.pending.get(k));
        counts=progress.rows.clone();
        SharedPreferences p=ctx.getSharedPreferences("sg",0);
        SharedPreferences fails=ctx.getSharedPreferences("index_fails",0);
        int errors=0;
        for(int k=0;k<KINDS.length&&!stop;k++){
            if(!enabled[k]||progress.pending.get(k).isEmpty())continue;
            List<Media> queue=progress.pending.get(k);
            // 先做新文件和失败次数少的项目。连续坏图触发通道暂停时，下次仍能轮到其他照片。
            Map<Media,Integer> retries=new HashMap<>();
            for(Media m:queue){
                if(stop)break;
                String channel=k==0&&progress.extraOnly.contains(m.key)?"visualFull":KINDS[k];
                int count=failureCount(fails.getString(channel+":"+m.key,null),m);
                if(count>0)retries.put(m,count);
            }
            if(stop)break;
            if(!retries.isEmpty())queue.sort(Comparator.comparingInt(m->retries.getOrDefault(m,0)));
            int consecutive=0;
            stage=k;status="正在分析 · "+LABELS[k];reporter.show(progress);
            try(Engine engine=new Engine(ctx);Speech voice=new Speech()){
                for(Media m:queue){
                    if(stop)break;
                    if(db.removed(m))continue;
                    boolean extra=k==0&&progress.extraOnly.contains(m.key);
                    String kind=extra?"visualFull":KINDS[k];
                    boolean both=k==0&&!extra&&m.needsFullFrame();
                    String failKey=kind+":"+m.key;
                    int failCount=retries.getOrDefault(m,0);
                    // 仅自动补建暂缓反复失败的版本，手动点“继续”必须允许重试。
                    if(automatic&&failCount>=3){errors++;continue;}
                    if(extra)status="正在补充完整画面";
                    if(power.getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_SEVERE){status="温度较高，已暂停";return;}
                    if((automatic||p.getBoolean("charge",false))&&!ctx.getSystemService(BatteryManager.class).isCharging()){status="连接充电器后请继续分析";return;}
                    db.begin(m,kind);
                    if(both)db.begin(m,"visualFull");
                    try{
                        if(kind.equals("voice"))voice.transcript(ctx,m,db);
                        else if(m.video){
                            MediaMetadataRetriever r=new MediaMetadataRetriever();
                            try{
                                r.setDataSource(ctx,m.uri);
                                boolean detail=DETAIL.equals(kind);
                                long step=IndexViews.step(m.duration,detail);
                                int got=0;int[] prev=null;
                                for(long ms=IndexViews.start(m.duration,detail);ms<Math.max(m.duration,1L)&&!stop&&!db.removed(m);ms+=step){
                                    if(power.getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_SEVERE){status="温度较高，已暂停";return;}
                                    if((automatic||p.getBoolean("charge",false))&&!ctx.getSystemService(BatteryManager.class).isCharging()){status="连接充电器后请继续分析";return;}
                                    // 补帧需要最近的实际帧；只找关键帧会重复命中上一段画面。
                                    int mode=detail?MediaMetadataRetriever.OPTION_CLOSEST:MediaMetadataRetriever.OPTION_CLOSEST_SYNC;
                                    Bitmap b=r.getScaledFrameAtTime(ms*1000,mode,864,864);
                                    if(b==null)continue;
                                    try{
                                        if(detail||k==0){
                                            int[] thumb=IndexViews.thumbnail(b);
                                            if(IndexViews.duplicate(prev,thumb))continue;
                                            prev=thumb;
                                        }
                                        frame(engine,db,m,kind,ms,b);got++;
                                    }finally{b.recycle();}
                                }
                                if(got==0&&!stop)throw new IOException();
                            }finally{r.release();}
                        }else{
                            Bitmap photo=STRIPS.equals(kind)?Engine.photo(ctx,m,6144,5000000):Engine.photo(ctx,m,k==0?512:1024);
                            try{frame(engine,db,m,kind,0,photo);}finally{photo.recycle();}
                        }
                        if(!stop&&!db.removed(m)){
                            db.mark(m,kind);if(both)db.mark(m,"visualFull");
                            if(fails.contains(failKey))fails.edit().remove(failKey).apply();
                            if(extra)progress.finishExtra(m,true);else progress.finish(k,true);
                            reporter.show(progress);consecutive=0;
                        }
                    }catch(Exception|OutOfMemoryError e){
                        if(stop||db.removed(m))continue;
                        db.begin(m,kind);if(both)db.begin(m,"visualFull");
                        fails.edit().putString(failKey,m.stamp()+"|"+(failCount+1)).apply();
                        errors++;
                        if(extra)progress.finishExtra(m,false);else progress.finish(k,false);
                        reporter.show(progress);
                        // 当前通道连续失败 8 次时暂停该通道并继续后续通道，不再阻断整个队列。
                        if(++consecutive>=8){status=LABELS[k]+" 暂停 · "+e.getClass().getSimpleName()+"，已继续其他项目";break;}
                    }
                }
            }
        }
        status=stop?"已暂停，可继续分析":errors>0?"有项目分析失败，可继续重试":"所选分析已完成";
    }
    private static void frame(Engine e,Media.Store db,Media m,String kind,long ms,Bitmap b)throws Exception{
        if(kind.equals("visual")){
            db.add(m,kind,ms,e.visual(b),null);
            if(m.needsFullFrame()&&!stop)db.add(m,"visualFull",ms,e.fullFrame(b),null);
        }else if(kind.equals("visualFull")||m.video&&DETAIL.equals(kind))db.add(m,kind,ms,e.fullFrame(b),null);
        else if(DETAIL.equals(kind)||STRIPS.equals(kind))IndexViews.photo(e,db,m,b,kind);
        else if(kind.equals("ocr"))db.add(m,kind,ms,null,e.ocr(b));
        else e.faces(b,m,ms,db);
    }
}
