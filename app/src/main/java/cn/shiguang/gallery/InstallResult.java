package cn.shiguang.gallery;

import android.app.NotificationManager;
import android.content.*;
import android.content.pm.PackageInstaller;
import android.os.Build;

/** Receives an explicit callback from the install session created by this app. */
public class InstallResult extends BroadcastReceiver {
    @Override public void onReceive(Context c,Intent intent){
        if(intent==null)return;
        if(Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())){Updates.startup(c);return;}
        SharedPreferences p=Updates.prefs(c);
        int session=p.getInt("session",-1);
        if(session<0||!(c.getPackageName()+".INSTALL."+session).equals(intent.getAction()))return;
        int status=intent.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE);
        if(status==PackageInstaller.STATUS_PENDING_USER_ACTION){
            Intent prompt=Build.VERSION.SDK_INT>=33?intent.getParcelableExtra(Intent.EXTRA_INTENT,Intent.class):intent.getParcelableExtra(Intent.EXTRA_INTENT);
            Updates.state(c,"请确认系统安装提示");
            if(prompt!=null){
                prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if(UpdateActivity.active){
                    try{c.startActivity(prompt);}catch(RuntimeException ignored){}
                }
            }
            Updates.notifyUser(c,"需要确认拾光更新","点按继续安装",prompt);
            return;
        }
        NotificationManager nm=c.getSystemService(NotificationManager.class);
        if(nm!=null)nm.cancel(Updates.NOTICE);
        if(status==PackageInstaller.STATUS_SUCCESS){
            Updates.apk(c).delete();Updates.part(c).delete();
            p.edit().remove("session").remove("verified").remove("deferred").remove("release").remove("reminded")
                .remove("source").putString("status","更新完成").apply();
        }else{
            SharedPreferences.Editor edit=p.edit().remove("session");
            // 非用户主动取消的临时失败清除 deferred，避免后续后台检查永久跳过该版本。
            if(status!=PackageInstaller.STATUS_FAILURE_ABORTED)edit.remove("deferred");
            edit.apply();
            String msg=intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            String detail=msg!=null&&!msg.trim().isEmpty()?"："+msg.trim().substring(0,Math.min(msg.trim().length(),100)):"";
            Updates.state(c,status==PackageInstaller.STATUS_FAILURE_ABORTED?"已取消安装，稍后可重试":"系统未完成安装，请检查权限与剩余空间"+detail);
        }
    }
}
