package cn.shiguang.gallery;

import android.Manifest;
import android.app.AlertDialog;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.SSLException;

/** 用户可见的前台迁移。离开或系统终止后重新配对，已验证的原件和未收完的字节可复用。 */
public final class MoveActivity extends Ui {
    static final int REQUEST=87,EXPORT=88,IMPORT=89,CAMERA=90,GRANT=91;
    static volatile boolean running;
    private MoveQr scanner;
    private LinearLayout page;
    private CheckBox include;
    private TextView message;
    private ProgressBar progress;
    private ImageView qr;
    private AlertDialog prompt;
    private volatile Thread worker;
    private volatile boolean cancelled;
    private boolean busy,scanning,away,exportAI=true;
    private MoveLink link;
    private long lastTick;
    private String lastTitle="";
    private final Runnable back=this::onBackPressed;
    public void onCreate(Bundle state){
        super.onCreate(state);getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if(state!=null)exportAI=state.getBoolean("exportAI",true);home();
    }
    protected void onSaveInstanceState(Bundle state){state.putBoolean("exportAI",exportAI);super.onSaveInstanceState(state);}
    private void screen(String title){
        root.removeAllViews();LinearLayout bar=row();pad(bar,10,8);bar.addView(icon("close","返回",ink,back));space(bar,6);bar.addView(txt(title,20,ink,true),weight());root.addView(bar);
        ScrollView scroll=new ScrollView(this);page=col();pad(page,22,8);scroll.addView(page);fill(root,scroll);
    }
    private void home(){
        closeScan();screen("换机与完整备份");
        page.addView(txt("将拾光带到新手机",24,ink,true));
        page.addView(body("两台手机安装同版拾光，连接同一 Wi-Fi 或手机热点。扫码后核对数字，确认后才发送。传输时请保持本页打开，建议接上电源。"));
        LinearLayout actions=col();actions.setBackground(bg(tint,20));pad(actions,16,6);page.addView(actions);
        actions.addView(menu("share","这是旧手机","显示一次性二维码，发送原件和记录",()->{if(canStart())host();}));
        actions.addView(menu("photo","这是新手机","扫描旧手机上的二维码，预览并接收",()->{if(canStart())scan();}));
        include=new CheckBox(this);include.setText("发送或导出时包含已完成的 AI 索引");include.setTextColor(ink);include.setChecked(exportAI);
        include.setOnCheckedChangeListener((v,on)->exportAI=on);space(page,12);page.addView(include);
        page.addView(body("仅迁移系统正常图库中的本地照片和视频。需要保留的回收站项目请先恢复，云端原件请先下载。收藏、相册、仅本机修改、历史、搜索反馈、人物和常用设置随原件迁移。"));
        section(page,"通过文件迁移");
        page.addView(menu("albums","导出完整备份","生成 .sgmove 文件，包含原件，保存后回读校验",()->{if(canStart())pick(true);}));
        page.addView(menu("next","从完整备份恢复","选择可信的 .sgmove 文件，核对后合并",()->{if(canStart())pick(false);}));
        page.addView(body("文件备份未加密，可能包含坐标、人物和搜索记录，请保存到可信的本地存储。直连传输使用 TLS 加密，不经过云服务器。"));
        page.addView(pill("管理照片与视频权限",false,this::permissions));
        File[] parts=parts();if(parts.length>0){
            long bytes=0;for(File f:parts)bytes+=f.length();space(page,12);
            page.addView(menu("trash","清理未传完的临时文件 · "+Media.size(bytes),"不删除图库原件，下次从该文件开头重传",()->{
                if(running)return;
                new AlertDialog.Builder(this).setTitle("清理未完成的传输？").setNegativeButton("保留",null).setPositiveButton("清理",(dialog,i)->{
                    if(!running)for(File f:parts())f.delete();home();}).show();
            }));
        }
    }
    private File[] parts(){File[] list=getNoBackupFilesDir().listFiles((dir,name)->name.startsWith("move-")&&name.endsWith(".part"));return list==null?new File[0]:list;}
    private boolean canStart(){
        try{new MoveTransfer(this,this::update).ready();}
        catch(IOException error){new AlertDialog.Builder(this).setTitle("开始前请检查").setMessage(error.getMessage()).setNegativeButton("返回",null)
            .setPositiveButton("申请权限",(d,i)->grant()).setNeutralButton("应用设置",(d,i)->permissions()).show();return false;}
        if(Indexer.active||Main.changingFiles||running){toast("请先暂停分析，等待其他操作完成");return false;}return true;
    }
    private void grant(){
        List<String> names=new ArrayList<>();
        if(Build.VERSION.SDK_INT>=33){names.add(Manifest.permission.READ_MEDIA_IMAGES);names.add(Manifest.permission.READ_MEDIA_VIDEO);}
        else names.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        if(Build.VERSION.SDK_INT>=34)names.add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        names.add(Manifest.permission.ACCESS_MEDIA_LOCATION);requestPermissions(names.toArray(new String[0]),GRANT);
    }
    private void permissions(){startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));}
    private void scan(){
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.CAMERA},CAMERA);return;}
        scanning=true;screen("扫描旧手机换机码");page.addView(body("请将旧手机的二维码对准画面中央，识别后请核对六位数字。"));
        scanner=new MoveQr(this);page.addView(scanner.view,MATCH,Math.min(dp(410),width()));
        page.addView(body("只在此页面使用摄像头识别换机码，不会保存照片。"));
    }
    void scanError(){home();showText("相机不可用","请检查相机权限、关闭占用相机的应用，或改用完整备份文件。");}
    void scanned(String code){
        closeScan();start("接收旧手机图库",job->{
            MoveBook.Result r=link.join(code,job,t->confirm("确认接收",t));return report(r);
        });
    }
    private void closeScan(){scanning=false;if(scanner!=null)scanner.close();scanner=null;}
    protected void onPause(){super.onPause();if(scanning){closeScan();away=true;}}
    protected void onResume(){super.onResume();if(away){away=false;home();}}
    public void onRequestPermissionsResult(int code,String[] names,int[] grant){
        super.onRequestPermissionsResult(code,names,grant);
        if(code==GRANT)toast("授权后请重新选择换机方式");
        if(code==CAMERA){if(grant.length>0&&grant[0]==PackageManager.PERMISSION_GRANTED)scan();else scanError();}
    }
    private void host(){
        start("旧手机 · 等待配对",job->link.host(job,exportAI,code->{
            try{
                android.graphics.Bitmap bitmap=MoveQr.encode(code);
                ui.post(()->{if(!busy||cancelled)return;qr.setImageBitmap(bitmap);qr.setVisibility(View.VISIBLE);
                    progress.setVisibility(View.GONE);message.setText("请用新手机的拾光扫描此码\n5 分钟内有效，仅限本次连接。请勿转发。");});
            }catch(Exception e){throw new IllegalStateException("无法生成换机码",e);}
        },text->confirm("确认发送",text)));
    }
    private void pick(boolean export){
        Intent i=new Intent(export?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT).setType(export?"application/octet-stream":"*/*")
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY,true);
        if(export)i.putExtra(Intent.EXTRA_TITLE,"拾光完整备份-"+Media.fmt(System.currentTimeMillis(),"yyyyMMdd-HHmmss")+".sgmove");
        try{startActivityForResult(i,export?EXPORT:IMPORT);}catch(ActivityNotFoundException error){toast("未找到系统文件选择器");}
    }
    public void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if((request!=EXPORT&&request!=IMPORT)||result!=RESULT_OK||data==null||data.getData()==null)return;
        Uri uri=data.getData();if(!"content".equals(uri.getScheme())||!canStart())return;
        if(request==EXPORT)start("导出完整备份",job->{
            MoveBook book;OutputStream sink=getContentResolver().openOutputStream(uri,"wt");if(sink==null)throw new IOException("无法打开备份位置");
            try(DataOutputStream out=MoveLink.output(sink)){book=job.send(out,null,exportAI);}
            try(DataInputStream in=read(uri)){job.verifyArchive(in);}
            return (book.excluded==0?"已导出并回读校验。":"备份已校验，部分关联未包含。")+"\n"+book.summary();
        });
        else start("恢复完整备份",job->{try(DataInputStream in=read(uri)){return report(job.receive(in,null,t->confirm("确认恢复",t)));}});
    }
    private DataInputStream read(Uri uri)throws IOException{
        InputStream stream=getContentResolver().openInputStream(uri);if(stream==null)throw new IOException("无法读取备份文件");return MoveLink.input(stream);
    }
    private String report(MoveBook.Result result){return (result.complete()?"原件与整理记录已核对。":"仍有项目需要核对。")+"\n"+result.message();}
    private interface Work {String run(MoveTransfer task)throws Exception;}
    private void start(String title,Work work){
        synchronized(Indexer.class){
            if(running||Indexer.active||Main.changingFiles){home();toast("请暂停分析并等待其他操作结束");return;}
            running=true;Main.changingFiles=true;
        }
        screen(title);busy=true;cancelled=false;link=new MoveLink();lastTick=0;lastTitle="";
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);page.setGravity(Gravity.CENTER_HORIZONTAL);
        qr=new ImageView(this);qr.setVisibility(View.GONE);int side=Math.min(width()-dp(58),dp(330));page.addView(qr,side,side);
        message=txt("正在准备…",17,ink,true);message.setGravity(Gravity.CENTER);pad(message,2,22);page.addView(message);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);progress.setIndeterminate(true);progress.setMax(1000);page.addView(progress,MATCH,dp(12));
        page.addView(body("请勿编辑或删除文件。中断后可重新扫码或重新选择同一备份，已校验的原件会复用。"));
        page.addView(pill("停止",false,back));
        io.execute(()->{
            worker=Thread.currentThread();String outcome;boolean finished=false;
            try{if(cancelled)throw new InterruptedIOException();outcome=work.run(new MoveTransfer(this,this::update));finished=true;}
            catch(Exception e){
                if(cancelled)outcome="已停止。";
                else if(e instanceof SocketTimeoutException)outcome="连接或等待超时，请重新扫码。";
                else if(e instanceof SSLException||e instanceof SocketException||e instanceof EOFException)outcome="连接中断、未收到回执或备份不完整。请检查两端结果和局域网，必要时重新开始。";
                else outcome=e.getMessage()==null?"请检查空间、媒体权限和备份文件后重试。":e.getMessage();
            }finally{
                worker=null;link.close();Thread.interrupted();synchronized(Indexer.class){running=false;Main.changingFiles=false;}
            }
            final String text=outcome;final boolean ok=finished;
            ui.post(()->{
                if(isDestroyed()||isFinishing())return;busy=false;getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if(prompt!=null)prompt.dismiss();screen(ok?"核对结果":"迁移未确认完成");
                page.addView(txt(text,16,ink,true));space(page,16);
                page.addView(body((ok?"":"已发布到新机的完整文件会保留。中断的文件备份请重新导出。\n")+"请在新机查看照片、视频、日期和相册。确认无误前，请勿卸载旧机拾光或清空旧手机。"));
                page.addView(primary(ok?"返回图库":"返回重试",ok?this::finish:this::home));
                if(ok){space(page,10);page.addView(pill("返回换机首页",false,this::home));}
            });
        });
    }
    private void update(String title,long done,long total){
        long now=SystemClock.elapsedRealtime();if(total>0&&lastTick!=0&&now-lastTick<200)return;
        if(title.equals(lastTitle)&&total==0)return;lastTick=now;lastTitle=title;
        ui.post(()->{if(!busy||cancelled||isDestroyed())return;
            qr.setVisibility(View.GONE);progress.setVisibility(View.VISIBLE);progress.setIndeterminate(total==0);
            if(total!=0)progress.setProgress((int)(1000d*done/total));
            message.setText(title+(total>0?"\n"+(int)(100d*done/total)+"%":""));
        });
    }
    private void confirm(String title,String text)throws Exception{
        CompletableFuture<Boolean> agreed=new CompletableFuture<>();
        ui.post(()->{
            if(isDestroyed()||cancelled){agreed.complete(false);return;}
            qr.setVisibility(View.GONE);message.setText(title);
            prompt=new AlertDialog.Builder(this).setTitle(title).setMessage(text).setNegativeButton("取消",(d,i)->agreed.complete(false))
                .setPositiveButton(title,(d,i)->agreed.complete(true)).setOnCancelListener(d->agreed.complete(false)).show();
        });
        if(!agreed.get(5,TimeUnit.MINUTES))throw new IOException("已取消本次操作");
        update("正在准备传输…",0,0);
    }
    private void stop(){
        cancelled=true;if(prompt!=null)prompt.dismiss();Thread t=worker;if(t!=null)t.interrupt();
        if(link!=null){MoveLink old=link;new Thread(old::close,"SG-close").start();}
        if(message!=null)message.setText("正在安全停止…");
    }
    @Override public void onBackPressed(){
        if(scanning){home();return;}
        if(!busy){finish();return;}
        if(!cancelled)new AlertDialog.Builder(this).setTitle("停止本次传输？").setMessage("已发布的原件不会删除，之后可以重新配对继续。")
            .setNegativeButton("继续传输",null).setPositiveButton("停止",(d,i)->stop()).show();
    }
    protected void onDestroy(){closeScan();if(busy)stop();super.onDestroy();}
}
