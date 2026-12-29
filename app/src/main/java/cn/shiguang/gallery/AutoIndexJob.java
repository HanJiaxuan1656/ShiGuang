package cn.shiguang.gallery;

import android.app.job.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import java.util.concurrent.TimeUnit;

/** 系统调度的离线补建。直接在 JobService 工作线程复用索引器，避免从后台拉起前台服务。 */
public final class AutoIndexJob extends JobService {
    static final int ID=78309;
    private JobParameters running;
    static boolean enabled(Context ctx){return ctx.getSharedPreferences("sg",0).getBoolean("autoIndex",false);}
    static boolean set(Context ctx,boolean on){
        ctx.getSharedPreferences("sg",0).edit().putBoolean("autoIndex",on).apply();
        if(!on&&Indexer.automatic)Indexer.stop=true;
        boolean ok=schedule(ctx);
        if(!ok)ctx.getSharedPreferences("sg",0).edit().putBoolean("autoIndex",false).apply();
        return ok;
    }
    static boolean schedule(Context ctx){
        try{
            JobScheduler jobs=ctx.getSystemService(JobScheduler.class);
            if(!enabled(ctx)){jobs.cancel(ID);return true;}
            if(jobs.getPendingJob(ID)!=null)return true;
            JobInfo info=new JobInfo.Builder(ID,new ComponentName(ctx,AutoIndexJob.class))
                .setPersisted(true).setPeriodic(TimeUnit.HOURS.toMillis(1)).setRequiresCharging(true)
                .setRequiresDeviceIdle(true).setRequiresStorageNotLow(true).setRequiresBatteryNotLow(true).build();
            return jobs.schedule(info)==JobScheduler.RESULT_SUCCESS;
        }catch(RuntimeException unavailable){return false;}
    }
    private boolean granted(String name){return checkSelfPermission("android.permission."+name)==PackageManager.PERMISSION_GRANTED;}
    private boolean hasLibrary(){
        return Build.VERSION.SDK_INT<33?granted("READ_EXTERNAL_STORAGE"):
            granted("READ_MEDIA_IMAGES")||granted("READ_MEDIA_VIDEO")||granted("READ_MEDIA_VISUAL_USER_SELECTED");
    }
    @Override public boolean onStartJob(JobParameters job){
        if(!enabled(this)||!hasLibrary()||!getSystemService(BatteryManager.class).isCharging())return false;
        SharedPreferences prefs=getSharedPreferences("sg",0);
        boolean[] kinds=Indexer.enabled(prefs);boolean any=false;for(boolean flag:kinds)any|=flag;
        if(!any||!Indexer.claim(true))return false;
        running=job;
        try{
            new Thread(()->{
                try{
                    Indexer.runIndex(this,kinds,progress->Indexer.counts=progress.rows.clone());
                }catch(Throwable error){Indexer.status="自动补建暂停 · "+error.getClass().getSimpleName();}
                finally{
                    new Handler(Looper.getMainLooper()).post(()->{
                        prefs.edit().putString("lastIndex",Indexer.status).apply();Indexer.release();
                        // onStopJob 返回后，任务已经由系统收回，不能再调用 jobFinished。
                        if(running==job){running=null;jobFinished(job,false);}
                    });
                }
            },"SG-auto-index").start();
        }catch(Throwable error){
            running=null;Indexer.release();return false;
        }
        return true;
    }
    @Override public boolean onStopJob(JobParameters job){
        if(running==job){running=null;Indexer.stop=true;}
        return false; // 已完成的媒体保留，未完成项目下个周期自动续建。
    }
}
