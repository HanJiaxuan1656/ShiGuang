package cn.shiguang.gallery;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.net.*;
import android.os.Build;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.net.ssl.HttpsURLConnection;

/** Only public releases from this repository. No gallery, analytics, or account data. */
final class Updates {
    private Updates(){}
    static final String REPO="HanJiaxuan1656/ShiGuang";
    static final String WEB="https://github.com/"+REPO+"/releases";
    static final String API="https://api.github.com/repos/"+REPO+"/releases/latest";
    static final int OFF=0,REMIND=1,AUTO=2,NOTICE=481;
    static final long DAY=86400000L;
    static final String[] MODES={"仅手动检查","自动检查并提醒","自动下载并更新"};
    static final ExecutorService executor=Executors.newSingleThreadExecutor();
    static final AtomicBoolean running=new AtomicBoolean();
    static volatile int percent=-1;
    static volatile String progress="";
    static volatile boolean cancel,automatic;

    static SharedPreferences prefs(Context c){return c.getSharedPreferences("updates",Context.MODE_PRIVATE);}
    static int mode(Context c){return prefs(c).getInt("mode",REMIND);}
    static String current(Context c){
        try{return c.getPackageManager().getPackageInfo(c.getPackageName(),0).versionName;}
        catch(PackageManager.NameNotFoundException e){throw new IllegalStateException(e);}
    }
    static int compare(String a,String b){
        if(!a.matches("[0-9]{1,8}\\.[0-9]{1,8}\\.[0-9]{1,8}")||!b.matches("[0-9]{1,8}\\.[0-9]{1,8}\\.[0-9]{1,8}"))
            throw new IllegalArgumentException("版本号不正确");
        String[] x=a.split("\\."),y=b.split("\\.");
        for(int i=0;i<3;i++){int cmp=Integer.compare(Integer.parseInt(x[i]),Integer.parseInt(y[i]));if(cmp!=0)return cmp;}
        return 0;
    }
    static final class Release {
        final String version,url,digest,notes;
        final long size;
        Release(String version,String url,String digest,long size,String notes){
            this.version=version;this.url=url;this.digest=digest;this.size=size;this.notes=notes;
        }
        static Release parse(String body)throws Exception{
            JSONObject obj=new JSONObject(body);
            String tag=obj.getString("tag_name");
            if(obj.optBoolean("draft",true)||obj.optBoolean("prerelease",true)||!tag.matches("v[0-9]{1,8}\\.[0-9]{1,8}\\.[0-9]{1,8}"))
                throw new IOException("没有可用的正式版");
            String version=tag.substring(1);
            String name="ShiGuang-"+version+".apk";
            String expected=WEB+"/download/"+tag+"/"+name;
            JSONArray files=obj.getJSONArray("assets");
            for(int i=0;i<files.length();i++){
                JSONObject asset=files.getJSONObject(i);
                if(!name.equals(asset.optString("name"))||!"uploaded".equals(asset.optString("state")))continue;
                String sha=asset.optString("digest");
                long bytes=asset.optLong("size");
                if(!expected.equals(asset.optString("browser_download_url"))||!sha.matches("sha256:[a-f0-9]{64}")||bytes<=0||bytes>1500000000L)
                    throw new IOException("发行文件地址、长度或摘要不符合要求");
                String notes=obj.optString("body","").trim();
                return new Release(version,expected,sha.substring(7),bytes,notes.substring(0,Math.min(notes.length(),1600)));
            }
            throw new IOException("发行版没有完整安装包");
        }
    }
    static Release pending(Context c){
        try{
            Release r=Release.parse(prefs(c).getString("release",""));
            if(compare(r.version,current(c))>0)return r;
        }catch(Exception ignored){}
        return null;
    }
    static File part(Context c){return new File(c.getCacheDir(),"sg-partial.apk");}
    static File apk(Context c){return new File(c.getCacheDir(),"sg-update.apk");}
    static boolean ready(Context c,Release r){
        return r!=null&&apk(c).length()==r.size&&r.digest.equals(prefs(c).getString("verified",""));
    }
    static void state(Context c,String s){prefs(c).edit().putString("status",s).apply();}
    static boolean allowedHost(URL u){
        String h=u.getHost();
        return "https".equals(u.getProtocol())&&u.getUserInfo()==null&&(u.getPort()==-1||u.getPort()==443)
            &&("api.github.com".equals(h)||"github.com".equals(h)||"release-assets.githubusercontent.com".equals(h)
                ||"objects.githubusercontent.com".equals(h)||"github-releases.githubusercontent.com".equals(h));
    }
    static HttpsURLConnection connect(String address,long resume)throws IOException{
        URL url=new URL(address);
        for(int hop=0;hop<5;hop++){
            if(!allowedHost(url))throw new IOException("已拦截非官方更新来源");
            HttpsURLConnection conn=(HttpsURLConnection)url.openConnection();
            conn.setInstanceFollowRedirects(false);conn.setConnectTimeout(16000);conn.setReadTimeout(30000);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent","ShiGuang-Android");
            conn.setRequestProperty("Accept-Encoding","identity");
            if(resume>0)conn.setRequestProperty("Range","bytes="+resume+"-");
            try{
                int code=conn.getResponseCode();
                if(code==200||code==206)return conn;
                if(code==301||code==302||code==303||code==307||code==308){
                    String location=conn.getHeaderField("Location");
                    if(location==null)throw new IOException("下载地址缺失");
                    url=new URL(url,location);conn.disconnect();continue;
                }
                if(code==403||code==429)throw new IOException("GitHub 暂时限制访问，请稍后重试");
                throw new IOException("GitHub 请求失败（"+code+"）");
            }catch(IOException ex){conn.disconnect();throw ex;}
        }
        throw new IOException("更新地址重定向过多");
    }
    static Release check(Context c)throws Exception{
        progress="正在检查 GitHub 正式版…";
        HttpsURLConnection conn=connect(API,0);
        String body;
        try(InputStream in=conn.getInputStream();ByteArrayOutputStream buf=new ByteArrayOutputStream()){
            byte[] b=new byte[8192];int n;
            while((n=in.read(b))!=-1){if(buf.size()+n>1024*1024)throw new IOException("发行说明过长");buf.write(b,0,n);}
            body=new String(buf.toByteArray(),StandardCharsets.UTF_8);
        }finally{conn.disconnect();}
        Release r=Release.parse(body);
        if(cancel)throw new InterruptedIOException();
        SharedPreferences p=prefs(c);
        boolean newer=compare(r.version,current(c))>0;
        SharedPreferences.Editor edit=p.edit().putLong("last",System.currentTimeMillis()).putString("release",body);
        if(!newer||!r.digest.equals(p.getString("source",""))){
            part(c).delete();apk(c).delete();
            edit.remove("verified").remove("deferred").putString("source",r.digest);
        }
        edit.putString("status",newer?("发现新版本 "+r.version):"已经是最新版本").apply();
        if(!newer)c.getSystemService(NotificationManager.class).cancel(NOTICE);
        return newer?r:null;
    }
    static boolean unmetered(Context c){
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
        return cm.getActiveNetwork()!=null&&!cm.isActiveNetworkMetered();
    }
    static void ensureActive(Context c)throws IOException{
        if(cancel||Thread.currentThread().isInterrupted()||automatic&&(mode(c)!=AUTO||!unmetered(c)))throw new InterruptedIOException();
    }
    static void download(Context c,Release r)throws Exception{
        File tmp=part(c),dest=apk(c);
        if(ready(c,r)){verify(c,dest,r);return;}
        ensureActive(c);
        if(!r.digest.equals(prefs(c).getString("source",""))||tmp.length()>r.size)tmp.delete();
        if(tmp.getParentFile().getUsableSpace()<2*r.size-tmp.length()+67108864L)throw new IOException("空间不足，请预留至少两份安装包的空间");
        progress="正在连接 GitHub…";
        long start=tmp.length();
        if(start<r.size){
            HttpsURLConnection conn=connect(r.url,start);
            try{
                if(conn.getResponseCode()==206){
                    String range=conn.getHeaderField("Content-Range");
                    if(range==null||!range.startsWith("bytes "+start+"-")||!range.endsWith("/"+r.size))throw new IOException("续传位置不一致");
                }else start=0;
                long length=conn.getContentLengthLong();
                if(length>=0&&length!=r.size-start)throw new IOException("下载大小不一致");
                try(InputStream in=conn.getInputStream();FileOutputStream out=new FileOutputStream(tmp,start>0)){
                    byte[] block=new byte[65536];int n;long total=start,checked=0;
                    while((n=in.read(block))!=-1){
                        if(cancel||System.currentTimeMillis()-checked>1500){ensureActive(c);checked=System.currentTimeMillis();}
                        if(total+n>r.size)throw new IOException("下载内容异常");
                        out.write(block,0,n);total+=n;
                        int pc=(int)(total*100/r.size);
                        if(pc!=percent){percent=pc;progress="正在下载 "+r.version+"   "+pc+"%";}
                    }
                    out.getFD().sync();
                }
            }finally{conn.disconnect();}
        }
        percent=-1;progress="正在核对完整性和签名…";
        if(tmp.length()!=r.size)throw new IOException("下载中断，可继续下载");
        ensureActive(c);
        try{verify(c,tmp,r);}catch(Exception e){tmp.delete();throw e;}
        if(!tmp.renameTo(dest))throw new IOException("无法保存安装包");
        prefs(c).edit().putString("verified",r.digest).putString("status","更新已下载并验证").apply();
    }
    static boolean sameApp(PackageInfo installed,PackageInfo candidate,Release r){
        if(candidate==null||!installed.packageName.equals(candidate.packageName)||!r.version.equals(candidate.versionName)
            ||candidate.getLongVersionCode()<=installed.getLongVersionCode()||compare(r.version,installed.versionName)<=0
            ||candidate.signingInfo==null||installed.signingInfo==null)return false;
        android.content.pm.Signature[] ours=installed.signingInfo.getApkContentsSigners();
        android.content.pm.Signature[] theirs=candidate.signingInfo.getApkContentsSigners();
        return ours!=null&&ours.length>0&&Arrays.equals(ours,theirs);
    }
    static String sha(File file)throws Exception{
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        try(FileInputStream in=new FileInputStream(file)){
            byte[] b=new byte[131072];int n;while((n=in.read(b))!=-1)md.update(b,0,n);
        }
        StringBuilder s=new StringBuilder();for(byte b:md.digest())s.append(String.format(Locale.ROOT,"%02x",b&255));
        return s.toString();
    }
    static void verify(Context c,File file,Release r)throws Exception{
        if(file.length()!=r.size||!sha(file).equals(r.digest))throw new SecurityException("安装包完整性校验未通过");
        PackageManager pm=c.getPackageManager();
        PackageInfo here=pm.getPackageInfo(c.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);
        PackageInfo next=pm.getPackageArchiveInfo(file.getPath(),PackageManager.GET_SIGNING_CERTIFICATES);
        if(!sameApp(here,next,r))throw new SecurityException("应用名、签名或版本校验未通过");
    }

    static final int CHECK=1,DOWNLOAD=2,INSTALL=3,BACKGROUND=4;
    interface Finished {void end(boolean retry);}
    static boolean run(Context context,int task,Finished finish){
        if(!running.compareAndSet(false,true))return false;
        Context c=context.getApplicationContext();
        cancel=false;automatic=task==BACKGROUND;percent=-1;progress="正在准备…";
        executor.execute(()->{
            boolean retry=false;
            try{
                if(task==BACKGROUND&&mode(c)==OFF)return;
                Release r=(task==CHECK||task==BACKGROUND)?check(c):pending(c);
                if(r==null||task==CHECK||cancel)return;
                if(task==BACKGROUND&&mode(c)==REMIND){notifyUser(c,"发现拾光 "+r.version,"点按查看新版和下载大小",null);return;}
                if(task==BACKGROUND&&r.digest.equals(prefs(c).getString("deferred","")))return;
                download(c,r);
                ensureActive(c);
                if(task==DOWNLOAD)return;
                if(!c.getPackageManager().canRequestPackageInstalls()){
                    state(c,"安装包已就绪，请在系统设置中允许拾光安装应用");
                    notifyUser(c,"更新准备就绪","点按授权并完成安装",null);return;
                }
                if(Indexer.active||Main.changingFiles||automatic&&Main.visible){
                    state(c,"已下载，请在相册空闲时安装");notifyUser(c,"拾光更新已下载","空闲时可在应用内安装",null);return;
                }
                install(c,r,automatic);
            }catch(Exception e){
                retry=!cancel&&e instanceof IOException;
                String reason=cancel?"已暂停，可继续下载":e instanceof SocketTimeoutException?"连接超时，请稍后重试":
                        e instanceof UnknownHostException||e instanceof ConnectException?"无法连接 GitHub，请检查网络":
                        e instanceof SecurityException?"校验失败，已阻止安装":
                        e instanceof InterruptedIOException?"已暂停，等待合适的网络条件":
                        e instanceof IOException&&e.getMessage()!=null&&!e.getMessage().contains("http")?e.getMessage():"检查或更新失败，请稍后重试";
                if(e instanceof SecurityException){apk(c).delete();part(c).delete();prefs(c).edit().remove("verified").apply();}
                state(c,reason);
            }finally{
                progress="";percent=-1;automatic=false;running.set(false);
                if(finish!=null)finish.end(retry);
            }
        });
        return true;
    }
    static void install(Context c,Release r,boolean background)throws Exception{
        progress="正在交给系统安装…";
        PackageInstaller installer=c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams options=new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        options.setAppPackageName(c.getPackageName());options.setSize(r.size);
        if(Build.VERSION.SDK_INT>=31)options.setRequireUserAction(background?
            PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED:PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        int sessionId=installer.createSession(options);
        try(PackageInstaller.Session session=installer.openSession(sessionId)){
            try(InputStream in=new FileInputStream(apk(c));OutputStream out=session.openWrite("base.apk",0,r.size)){
                Metadata.copy(in,out);session.fsync(out);
            }
            ensureActive(c);
            if(Main.changingFiles||Indexer.active||background&&Main.visible)throw new IOException("请稍后在工具中安装");
            Intent reply=new Intent(c,InstallResult.class).setAction(c.getPackageName()+".INSTALL."+sessionId);
            PendingIntent callback=PendingIntent.getBroadcast(c,sessionId,reply,PendingIntent.FLAG_UPDATE_CURRENT|
                (Build.VERSION.SDK_INT>=31?PendingIntent.FLAG_MUTABLE:0));
            prefs(c).edit().putString("status","等待系统安装").putString("deferred",r.digest).putInt("session",sessionId).commit();
            session.commit(callback.getIntentSender());
        }catch(Exception e){
            try{installer.abandonSession(sessionId);}catch(Exception ignored){}
            throw e;
        }
    }
    static void notifyUser(Context c,String title,String message,Intent confirmation){
        NotificationManager nm=c.getSystemService(NotificationManager.class);
        if(!nm.areNotificationsEnabled())return;
        nm.createNotificationChannel(new NotificationChannel("updates","应用更新",NotificationManager.IMPORTANCE_DEFAULT));
        Intent i=confirmation!=null?confirmation:new Intent(c,UpdateActivity.class);
        PendingIntent open=PendingIntent.getActivity(c,NOTICE,i,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification n=new Notification.Builder(c,"updates").setSmallIcon(R.drawable.logo)
            .setContentTitle(title).setContentText(message).setContentIntent(open).setAutoCancel(true).build();
        try{nm.notify(NOTICE,n);}catch(SecurityException ignored){}
    }
    static void startup(Context c){
        SharedPreferences p=prefs(c);
        if(!current(c).equals(p.getString("installed",""))){
            apk(c).delete();part(c).delete();
            p.edit().remove("release").remove("deferred").remove("verified").remove("session").remove("status")
                .remove("last").putString("installed",current(c)).apply();
            c.getSystemService(NotificationManager.class).cancel(NOTICE);
        }
        UpdateJob.schedule(c,false);
    }
}
