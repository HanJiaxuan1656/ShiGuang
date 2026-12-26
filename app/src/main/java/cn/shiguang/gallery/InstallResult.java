package cn.shiguang.gallery;

import android.content.*;
import android.content.pm.PackageInstaller;

/** Receives an explicit callback from the install session created by this app. */
public class InstallResult extends BroadcastReceiver {
    @Override public void onReceive(Context c,Intent intent){
        SharedPreferences p=Updates.prefs(c);
        int session=p.getInt("session",-1);
        if(session<0||!(c.getPackageName()+".INSTALL."+session).equals(intent.getAction()))return;
        int status=intent.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE);
        if(status==PackageInstaller.STATUS_PENDING_USER_ACTION){
            Intent prompt=intent.getParcelableExtra(Intent.EXTRA_INTENT);
            Updates.state(c,"请确认系统安装提示");
            if(prompt!=null){
                prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if(UpdateActivity.active){
                    try{c.startActivity(prompt);return;}catch(RuntimeException ignored){}
                }
            }
            Updates.notifyUser(c,"需要确认拾光更新","点按继续安装",prompt);
            return;
        }
        p.edit().remove("session").apply();
        if(status==PackageInstaller.STATUS_SUCCESS){
            Updates.apk(c).delete();Updates.state(c,"更新完成");
        }else{
            Updates.state(c,status==PackageInstaller.STATUS_FAILURE_ABORTED?"已取消安装，稍后可重试":"系统未完成安装，请检查权限与剩余空间");
        }
    }
}
