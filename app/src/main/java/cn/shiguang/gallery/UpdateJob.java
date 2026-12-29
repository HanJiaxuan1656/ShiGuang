package cn.shiguang.gallery;

import android.app.job.*;
import android.content.*;
import android.os.*;

public class UpdateJob extends JobService {
    static final int ID=78308;
    private volatile JobParameters current;
    static void schedule(Context c,boolean replace){
        JobScheduler scheduler=c.getSystemService(JobScheduler.class);
        if(scheduler==null)return;
        if(Updates.mode(c)==Updates.OFF){
            scheduler.cancel(ID);
            Updates.cancelAutomatic();
            return;
        }
        try{
            if(!replace&&scheduler.getPendingJob(ID)!=null)return;
            JobInfo.Builder b=new JobInfo.Builder(ID,new ComponentName(c,UpdateJob.class))
                .setPeriodic(Updates.DAY).setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresBatteryNotLow(true);
            if(Updates.mode(c)==Updates.AUTO)b.setRequiresDeviceIdle(true);
            if(scheduler.schedule(b.build())==JobScheduler.RESULT_SUCCESS)return;
        }catch(RuntimeException ignored){}
        if(replace)Updates.state(c,"系统未能安排后台检查，请使用手动检查");
    }
    public boolean onStartJob(JobParameters p){
        if(Updates.mode(this)==Updates.OFF)return false;
        current=p;
        boolean started=Updates.run(this,Updates.BACKGROUND,retry->new Handler(Looper.getMainLooper()).post(()->{
            if(current==p){current=null;jobFinished(p,retry);}
        }));
        if(!started)current=null;
        return started;
    }
    public boolean onStopJob(JobParameters p){
        if(current==p){current=null;Updates.cancelAutomatic();}
        return Updates.mode(this)!=Updates.OFF;
    }
}
