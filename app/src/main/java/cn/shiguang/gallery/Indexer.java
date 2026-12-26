package cn.shiguang.gallery;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.os.*;
import java.util.*;
import java.io.*;

public class Indexer extends Service {
    static volatile boolean stop,active;
    static volatile String status="";
    static final String[] KINDS={"visual","ocr","face","voice"};
    static final String[] LABELS={"画面语义","画面文字","人物分组","中文对白"};
    private NotificationManager nm;
    private long last;
    private Notification note(){
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,Main.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pause=PendingIntent.getService(this,1,new Intent(this,Indexer.class).setAction("pause"),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,"index").setContentTitle("拾光 · 本地分析").setContentText(status).setSmallIcon(R.drawable.logo)
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).addAction(new Notification.Action.Builder(null,"暂停",pause).build()).build();
    }
    public IBinder onBind(Intent intent){return null;}
    public int onStartCommand(Intent intent,int flags,int startId){
        if(intent==null||"pause".equals(intent.getAction())){stop=true;if(!active)stopSelf();return START_NOT_STICKY;}
        if(active)return START_NOT_STICKY;
        stop=false;active=true;status="正在整理本机媒体";
        nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("index","本地分析",NotificationManager.IMPORTANCE_LOW));
        startForeground(23,note());
        new Thread(()->{
            PowerManager power=getSystemService(PowerManager.class);
            PowerManager.WakeLock lock=power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"shiguang:index");
            try{lock.acquire(90*60*1000L);runIndex(power);}
            catch(Throwable e){status="分析暂停 · "+e.getClass().getSimpleName();}
            finally{getSharedPreferences("sg",0).edit().putString("last",status).apply();if(lock.isHeld())lock.release();active=false;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
        },"SG-index").start();
        return START_NOT_STICKY;
    }
    public void onTimeout(int startId,int fgsType){stop=true;stopSelf();}
    public void onDestroy(){stop=true;super.onDestroy();}
    private void runIndex(PowerManager power)throws Exception{
        List<Media> list=Media.list(this); Media.Store db=Media.Store.get(this);
        SharedPreferences p=getSharedPreferences("sg",0);
        int errors=0,success=0;
        for(int k=0;k<KINDS.length&&!stop;k++){
            String kind=KINDS[k];if(!p.getBoolean("enable"+kind,k==0))continue;
            Map<String,String> done=db.done(kind);
            int n=0,consecutive=0;
            try(Engine engine=new Engine(this);Speech voice=new Speech()){
                for(Media m:list){
                    if(stop)break;n++;
                    if(kind.equals("voice")&&!m.video||m.stamp().equals(done.get(m.key)))continue;
                    if(power.getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_SEVERE){status="温度较高，已暂停";return;}
                    if(p.getBoolean("charge",false)&&!getSystemService(BatteryManager.class).isCharging()){status="连接充电器后请继续分析";return;}
                    status=LABELS[k]+"   "+n+" / "+list.size()+"  ·  已完成 "+success;
                    if(SystemClock.elapsedRealtime()-last>1500){nm.notify(23,note());last=SystemClock.elapsedRealtime();}
                    db.begin(m,kind);
                    try{
                        if(kind.equals("voice"))voice.transcript(this,m,db);
                        else if(m.video){
                            MediaMetadataRetriever r=new MediaMetadataRetriever();
                            try{
                                r.setDataSource(this,m.uri);
                                long step=Math.max(5000L,m.duration/60);
                                int got=0;
                                for(long ms=0;ms<Math.max(m.duration,1L)&&!stop;ms+=step){
                                    Bitmap b=r.getScaledFrameAtTime(ms*1000,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,864,864);
                                    if(b!=null){frame(engine,db,m,kind,ms,b);got++;}
                                }
                                if(got==0&&!stop)throw new IOException();
                            }finally{r.release();}
                        }else frame(engine,db,m,kind,0,Engine.photo(this,m,kind.equals("visual")?512:1024));
                        if(!stop){db.mark(m,kind);success++;consecutive=0;}
                    }catch(Exception e){
                        errors++;
                        if(++consecutive>=8){status=LABELS[k]+" 暂停 · "+e.getClass().getSimpleName()+"，请重试";return;}
                    }
                }
            }
        }
        status=(stop?"已暂停":"本轮完成")+" · 新增 "+success+" 项"+(errors>0?" · 失败 "+errors+" 项":"");
    }
    private void frame(Engine e,Media.Store db,Media m,String kind,long ms,Bitmap b)throws Exception{
        try{
            if(kind.equals("visual"))db.add(m,kind,ms,e.visual(b),null);
            else if(kind.equals("ocr"))db.add(m,kind,ms,null,e.ocr(b));
            else e.faces(b,m,ms,db);
        }finally{b.recycle();}
    }
}
