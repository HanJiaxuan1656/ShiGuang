package cn.shiguang.gallery;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.util.*;

public class UpdateActivity extends Ui {
    static volatile boolean active;
    SharedPreferences settings;
    TextView version,summary,description,last,check,apply,cancelButton,permission,noticeButton;
    ProgressBar bar;
    TextView[] choices=new TextView[3];
    private String cachedReleaseRaw;
    private Updates.Release cachedRelease;
    private int lastMode=-1;
    private Boolean lastIndeterminate;
    final Runnable tick=new Runnable(){
        public void run(){refresh();ui.postDelayed(this,450);}
    };
    public void onCreate(Bundle b){
        super.onCreate(b);
        settings=Updates.prefs(this);Updates.startup(this);
        LinearLayout head=row();pad(head,10,8);
        head.addView(icon("back","返回",ink,this::finish));head.addView(txt("应用更新",21,ink,true),weight());root.addView(head);
        ScrollView scroll=new ScrollView(this);LinearLayout l=col();pad(l,20,6);scroll.addView(l);fill(root,scroll);
        LinearLayout panel=col();panel.setBackground(bg(tint,22));pad(panel,17,17);
        LinearLayout intro=row();ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.logo);intro.addView(logo,dp(54),dp(54));space(intro,12);
        LinearLayout labels=col();version=txt("拾光  "+Updates.current(this),21,ink,true);labels.addView(version);space(labels,4);
        last=txt("",12,muted,false);labels.addView(last);intro.addView(labels,weight());panel.addView(intro);space(panel,16);
        summary=txt("",15,accent,true);panel.addView(summary);space(panel,6);
        bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);bar.setMax(100);panel.addView(bar,MATCH,dp(8));
        description=body("");panel.addView(description);
        apply=primary("下载更新",this::action);panel.addView(apply);space(panel,6);
        check=primary("手动检查更新",()->run(Updates.CHECK));panel.addView(check);
        cancelButton=pill("暂停下载",true,()->{Updates.cancelCurrent();cancelButton.setEnabled(false);cancelButton.setText("正在暂停…");});panel.addView(cancelButton);
        l.addView(panel);section(l,"更新方式");
        for(int i=0;i<3;i++){
            int v=i;TextView choice=txt("",16,ink,true);choices[i]=choice;pad(choice,14,13);
            click(choice,()->choose(v));l.addView(choice);space(l,6);
        }
        l.addView(body("系统每天最多安排一轮常规检查，自动任务只在非计费网络且电量充足时运行。自动安装还需要设备空闲及系统授权，可能需要你点按确认。"));
        permission=pill("允许拾光安装更新",true,this::allowInstall);l.addView(permission);
        space(l,8);noticeButton=pill("允许更新提醒",false,this::requestNotices);l.addView(noticeButton);
        section(l,"来源与隐私");
        l.addView(body("仅连接 GitHub 查询和下载拾光正式版，不上传相册、标签或索引。更新前会校验文件摘要、签名、包名和版本。选择仅手动检查可关闭自动联网。"));
        l.addView(menu("next","在 GitHub 上查看版本","HanJiaxuan1656 / ShiGuang",()->{
            try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(Updates.WEB)));}
            catch(ActivityNotFoundException e){toast("没有找到浏览器");}
        }));
        refresh();
    }
    boolean hasNotificationPermission(){return getSystemService(NotificationManager.class).areNotificationsEnabled();}
    public void onRequestPermissionsResult(int code,String[] perms,int[] result){
        super.onRequestPermissionsResult(code,perms,result);
        if(code==80){toast(hasNotificationPermission()?"已允许更新提醒":"未开启通知权限，可在系统设置中开启");refresh();}
    }
    void requestNotices(){
        if(Build.VERSION.SDK_INT>=33&&!hasNotificationPermission())
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},80);
    }
    void choose(int mode){
        settings.edit().putInt("mode",mode).apply();
        UpdateJob.schedule(this,true);
        if(mode!=Updates.OFF)requestNotices();
        else getSystemService(NotificationManager.class).cancel(Updates.NOTICE);
        refresh();
    }
    void allowInstall(){
        try{startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+getPackageName())));}
        catch(RuntimeException e){toast("请在系统设置中允许拾光安装应用");}
    }
    protected void onResume(){super.onResume();active=true;ui.post(tick);}
    protected void onPause(){active=false;ui.removeCallbacks(tick);super.onPause();}
    void action(){
        Updates.Release r=Updates.pending(this);
        if(r==null||Updates.running.get())return;
        if(Updates.ready(this,r)){
            if(!getPackageManager().canRequestPackageInstalls())allowInstall();
            else if(Indexer.active||Main.changingFiles)toast("请先暂停分析并等待文件操作完成");
            else run(Updates.INSTALL);
        }else if(!Updates.hasNetwork(this)){
            toast("当前无网络连接，请联网后重试");
        }else if(!Updates.unmetered(this)){
            new AlertDialog.Builder(this).setTitle("使用当前网络下载？")
                .setMessage("安装包约 "+Media.size(r.size)+"，可能消耗移动流量。")
                .setNegativeButton("取消",null).setPositiveButton("继续下载",(d,i)->run(Updates.DOWNLOAD)).show();
        }else run(Updates.DOWNLOAD);
    }
    void run(int task){
        if(!Updates.run(this,task,null))toast("正在处理另一项更新任务");
        refresh();
    }
    void refresh(){
        boolean busy=Updates.running.get();int pc=Updates.percent;
        String rawRelease=settings.getString("release","");
        if(!rawRelease.equals(cachedReleaseRaw)){
            cachedReleaseRaw=rawRelease;cachedRelease=Updates.pending(this);
        }
        Updates.Release r=cachedRelease;
        boolean canInstall=getPackageManager().canRequestPackageInstalls();
        boolean ready=Updates.ready(this,r);
        long date=settings.getLong("last",0);
        last.setText(date==0?"尚未检查更新":"上次检查  "+Media.fmt(date,"M月d日 HH:mm"));
        summary.setText(busy?Updates.progress:settings.getString("status","当前安装的是 "+Updates.current(this)));
        bar.setVisibility(busy?View.VISIBLE:View.GONE);
        boolean indet=pc<0;
        if(lastIndeterminate==null||lastIndeterminate!=indet){bar.setIndeterminate(indet);lastIndeterminate=indet;}
        if(pc>=0)bar.setProgress(pc);
        apply.setVisibility(!busy&&r!=null?View.VISIBLE:View.GONE);
        description.setVisibility(r!=null?View.VISIBLE:View.GONE);
        if(r!=null){
            description.setText("拾光 "+r.version+"   ·   "+Media.size(r.size)+"\n"+r.notes);
            apply.setText(ready?canInstall?"安装已验证的更新":"允许安装更新":
                Updates.part(this).length()>0?"继续下载":"下载更新");
        }
        check.setVisibility(busy?View.GONE:View.VISIBLE);
        boolean cancelling=Updates.isCancelling();
        cancelButton.setVisibility(busy?View.VISIBLE:View.GONE);
        cancelButton.setEnabled(!cancelling);
        cancelButton.setText(cancelling?"正在暂停…":pc>=0?"暂停下载":"取消");
        int mode=Updates.mode(this);
        if(mode!=lastMode){
            lastMode=mode;
            for(int i=0;i<3;i++){
                boolean on=i==mode;
                choices[i].setText((on?"●   ":"○   ")+Updates.MODES[i]);
                choices[i].setTextColor(on?accent:muted);choices[i].setBackground(bg(on?tint:faint,14));
                choices[i].setSelected(on);
            }
        }
        boolean showApplyAllow=!busy&&r!=null&&ready&&!canInstall;
        permission.setVisibility(mode==Updates.AUTO&&!canInstall&&!showApplyAllow?View.VISIBLE:View.GONE);
        if(noticeButton!=null)noticeButton.setVisibility(Build.VERSION.SDK_INT>=33&&!hasNotificationPermission()?View.VISIBLE:View.GONE);
    }
}
