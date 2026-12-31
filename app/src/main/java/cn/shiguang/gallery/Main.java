package cn.shiguang.gallery;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import android.text.*;
import android.database.*;
import android.Manifest;
import java.io.*;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import static cn.shiguang.gallery.Media.*;

public class Main extends Ui {
    static final int DELETE_FOREVER=48;
    // 系统选择器可能在另一个窗口也已打开。只把窗口编号写入实例状态，避免大批 URI 撑满 Bundle。
    private String windowId;
    String deleteKey(){return "pendingPermanentDelete:"+windowId;}
    String trashKey(){return "trashRequest:"+windowId;}
    File pendingTextFile(){return new File(getCacheDir(),"pending-ocr-"+windowId+".txt");}
    static volatile boolean visible,changingFiles;
    private static int visibleWindows;
    private long loadedRevision,requestedRevision;
    private static final int GRANT_IMAGES=1,GRANT_VIDEOS=2,GRANT_LOCATION=4,ALL_MEDIA=GRANT_IMAGES|GRANT_VIDEOS;
    private int loadedGrants;
    private void setForeground(boolean on){
        synchronized(Indexer.class){
            if(foreground==on)return;
            foreground=on;visibleWindows+=on?1:-1;visible=visibleWindows>0;
            if(on&&Indexer.automatic)Indexer.stop=true;
        }
    }
    // 分享入口可以创建第二个 Main 实例。文件操作与换机、分析都要在同一把锁下互斥。
    static boolean beginFileOp(boolean allowDuringMove){
        synchronized(Indexer.class){
            if(changingFiles||Indexer.active||!allowDuringMove&&MoveActivity.running)return false;
            changingFiles=true;return true;
        }
    }
    static void endFileOp(){
        synchronized(Indexer.class){changingFiles=false;}
    }
    boolean searchPending;
    SharedPreferences p;
    Media.Store db;
    final TrashIndex trashIndex=new TrashIndex(this);
    List<Media> library=new ArrayList<>(),shown=new ArrayList<>();
    final Set<Media> selected=new LinkedHashSet<>();
    final Map<Media,Search.Hit> hits=new HashMap<>();
    Set<String> subset;
    enum AlbumKind { FIXED, FAVORITES, VIRTUAL, TAG, VIDEOS, MOTION, FOLDER, SMART }
    String folderKey;
    SmartAlbums.Rule smartRule;
    AlbumKind albumKind=AlbumKind.FIXED;
    int tab,filter,span,trashQuery,scrollY,scrollRow;
    int pictures,videos;
    private Timeline.Position pendingPosition;
    volatile int epoch,queryId;
    Search similar,lastSearch;
    String category="",query="",exactTag;
    boolean moreResults,hideScreenshots;
    boolean loaded,busy,showing=false,inTrash;
    List<Media> trashItems;
    String trashError;
    PhotoGrid grid;
    LinearLayout toolbar,nav;
    TextView progress;
    TextView trigger;
    private boolean indexExpanded;
    final CheckBox[] indexButtons=new CheckBox[Indexer.KINDS.length];
    String[] displayedCounts;
    void showCounts(String[] rows){
        if(rows==null||displayedCounts==rows)return;
        displayedCounts=rows;
        for(int i=0;i<rows.length;i++)if(indexButtons[i]!=null)indexButtons[i].setText("  "+rows[i]);
    }
    void updateIndexPanel(){
        if(wasIndexing&&!Indexer.active)refreshCounts();
        wasIndexing=Indexer.active;
        String status=Indexer.status.isEmpty()?p.getString("lastIndex","本机离线运行"):Indexer.status;
        progress.setText(Indexer.active&&Indexer.stop?"正在暂停…":status);
        trigger.setText(Indexer.active?"暂停分析":"开始 / 继续后台分析");
        trigger.setEnabled(!Indexer.active||!Indexer.stop);
        if(Indexer.active||Indexer.counts!=lastSeenCounts){
            lastSeenCounts=Indexer.counts;
            showCounts(lastSeenCounts);
        }
    }
    String[] lastSeenCounts;
    boolean wasIndexing;
    EditText input;
    Viewer viewer;
    Uri pendingImage;
    String pendingText;
    Cleanup cleanup;
    boolean fold;
    final Map<Media,List<Media>> folded=new HashMap<>();
    void foldBursts(){
        folded.clear();
        if(!fold||cleanup==null||subset!=null||filter!=0||tab!=0)return;
        Map<List<String>,List<Media>> groups=new IdentityHashMap<>();
        for(Media m:shown){
            List<String> keys=cleanup.stacks.get(m.key);
            if(keys!=null&&m.stamp().equals(cleanup.versions.get(m.key)))groups.computeIfAbsent(keys,k->new ArrayList<>()).add(m);
        }
        Set<Media> hide=new HashSet<>();
        for(Map.Entry<List<String>,List<Media>> group:groups.entrySet()){
            // 仅本机改日期不改变大小和修改时间。始终按最初的参考图重新核对两分钟窗口。
            List<Media> members=group.getValue();
            String key=group.getKey().get(0);
            Media reference=null;
            for(Media item:members)if(item.key.equals(key)){reference=item;break;}
            if(reference==null)continue;
            long date=reference.date();
            members.removeIf(item->!Cleanup.withinBurst(date,item.date()));
            if(members.size()>1){folded.put(members.get(0),members);hide.addAll(members.subList(1,members.size()));}
        }
        shown.removeAll(hide);
    }
    Runnable afterWrite,writeCancelled,delayed;
    final ExecutorService scan=Executors.newSingleThreadExecutor();
    // 相机会分多次写入同一张照片，先合并通知，再在后台读取已经发布的媒体。
    boolean foreground;
    private boolean watching,refreshDue,metadataDue;
    private volatile int libraryQuery;
    private Uri changedItem;
    private boolean fullRefresh,reading,readingFromDb,retryMetadata;
    private final ContentObserver changes=new ContentObserver(ui){
        @Override public void onChange(boolean self){onChange(self,(Uri)null,0);}
        @Override public void onChange(boolean self,Uri uri,int flags){
            if(!foreground)return;
            // 400 ms 内同一项的多次通知只读一次；不同来源合并、删除或来源不明确时走完整清单。
            if(!Media.singleChange(uri,flags)||changedItem!=null&&!changedItem.equals(uri))fullRefresh=true;
            else changedItem=uri;
            ui.removeCallbacks(refreshMedia);
            ui.postDelayed(refreshMedia,400);
        }
    };
    private boolean deferRefresh(){
        return busy||changingFiles||afterWrite!=null||showing||!selected.isEmpty()||grid!=null&&grid.selecting();
    }
    private final Runnable refreshMedia=()->{
        if(!foreground||isDestroyed()||!access())return;
        refreshDue=deferRefresh();
        if(refreshDue)return;
        if(inTrash){changedItem=null;fullRefresh=true;readTrash();}else load(true);
    };
    // 搜索模型只由 searchThread 访问，回收也在同一队列执行，避免在推理过程中关闭会话。
    private Engine textEngine;
    private final Runnable releaseSearch=()->{
        if(!searchThread.isShutdown())searchThread.execute(()->{
            if(textEngine!=null){textEngine.close();textEngine=null;}
        });
    };
    final Runnable tick=new Runnable(){
        public void run(){
            if(foreground&&metadataDue&&!deferRefresh()&&!inTrash){
                metadataDue=false;refreshMetadataView();
            }
            if(foreground&&!inTrash&&loaded&&!reading&&requestedRevision!=db.editRevision())refreshDue=true;
            if(foreground&&refreshDue&&!deferRefresh())refreshMedia.run();
            if(foreground&&progress!=null&&tab==3&&!showing){
                updateIndexPanel();
            }
            ui.postDelayed(this,900);
        }
    };
    public void onCreate(Bundle b){
        super.onCreate(b);p=getSharedPreferences("sg",0);db=Media.Store.get(this);
        windowId=b==null?null:b.getString("sg.window");
        if(windowId==null)windowId=UUID.randomUUID().toString();
        if(b==null)pendingImage=ImageQuery.shared(getIntent());
        Updates.startup(this);AutoIndexJob.schedule(this);
        WriteRecovery.checkOnStart(this);
        span=p.getInt("span",3);ui.post(tick);ShareFiles.sweep(this);render();
    }
    @Override protected void onSaveInstanceState(Bundle state){
        state.putString("sg.window",windowId);super.onSaveInstanceState(state);
    }
    @Override void finishSearch(){
        // 销毁时也先让正在扫描的任务结束再关闭 ONNX，不能直接丢弃队列中的 close。
        releaseSearch.run();searchThread.shutdown();
    }
    void updateScreen(){startActivity(new Intent(this,UpdateActivity.class));}
    boolean has(String name){return checkSelfPermission("android.permission."+name)==PackageManager.PERMISSION_GRANTED;}
    boolean access(){return Build.VERSION.SDK_INT>=33?has("READ_MEDIA_IMAGES")||has("READ_MEDIA_VIDEO")||has("READ_MEDIA_VISUAL_USER_SELECTED"):has("READ_EXTERNAL_STORAGE");}
    private int fullGrants(){
        int media=Build.VERSION.SDK_INT<33?(has("READ_EXTERNAL_STORAGE")?ALL_MEDIA:0):
                (has("READ_MEDIA_IMAGES")?GRANT_IMAGES:0)|(has("READ_MEDIA_VIDEO")?GRANT_VIDEOS:0);
        return media|(has("ACCESS_MEDIA_LOCATION")?GRANT_LOCATION:0);
    }
    private void discardLibrary(){
        libraryQuery++;reading=false;refreshDue=metadataDue=searchPending=false;
        if(viewer!=null)viewer.stop();
        viewer=null;epoch++;trashQuery++;showing=false;loaded=false;loadedGrants=0;inTrash=false;trashItems=null;similar=null;
        subset=null;category="";albumKind=AlbumKind.FIXED;folderKey=null;smartRule=null;exactTag=null;
        query="";moreResults=hideScreenshots=false;cleanup=null;fold=false;
        library=new ArrayList<>();shown=new ArrayList<>();hits.clear();selected.clear();images.evictAll();render();
    }
    // Android 14 的“仅所选照片”可以在权限位不变时缩小范围。大图和多选通常推迟刷新，
    // 但不能因此一直显示已撤销授权的项目。原有项目仍可读时保留用户的浏览位置与选择。
    private void recheckPartialAccess(){
        boolean trash=inTrash;int token=epoch;
        List<Media> prior=trash?trashItems:library;
        if(prior==null||prior.isEmpty())return;
        List<Media> snapshot=new ArrayList<>(prior);
        io.execute(()->{
            try{
                Set<String> missing=new HashSet<>();for(Media m:snapshot)missing.add(m.key);
                if(trash)missing.removeAll(Media.trashKeys(this));
                else for(Media m:Media.inventory(this))missing.remove(m.key);
                if(missing.isEmpty())return;
            }catch(RuntimeException unavailable){/* 无法确认旧清单仍可见时重新加载。 */}
            ui.post(()->{
                if(!foreground||isDestroyed()||token!=epoch||trash!=inTrash)return;
                discardLibrary();refreshMedia.run();
            });
        });
    }
    void grant(){
        ArrayList<String> req=new ArrayList<>();
        if(Build.VERSION.SDK_INT>=33){req.add(Manifest.permission.READ_MEDIA_IMAGES);req.add(Manifest.permission.READ_MEDIA_VIDEO);}
        else req.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        if(Build.VERSION.SDK_INT>=34)req.add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        req.add(Manifest.permission.ACCESS_MEDIA_LOCATION);
        requestPermissions(req.toArray(new String[0]),6);
    }
    public void onRequestPermissionsResult(int code,String[] perms,int[] result){
        super.onRequestPermissionsResult(code,perms,result);
        if(code==6||code==7){
            if(!access()||(loadedGrants&~fullGrants())!=0)discardLibrary();
            if(!access())toast("可在系统设置中授予照片与视频权限");
            if(code==7)toast(has("ACCESS_MEDIA_LOCATION")?"已获授权，请再次编辑":"未获原件权限，仍可使用仅本机编辑");
            load();
        }
    }
    public void onConfigurationChanged(Configuration c){
        Timeline.Position saved=capturePosition(Collections.emptyList());
        super.onConfigurationChanged(c);colors();
        int page=queryId;
        if(!showing)root.post(()->{if(!showing&&page==queryId)renderAt(saved);});
    }
    protected void onResume(){
        super.onResume();setForeground(true);fullRefresh=true;retryMetadata=true;
        int grants=fullGrants();
        if(!access()||(loadedGrants&~grants)!=0)discardLibrary();
        if(access()){
            if(!watching)try{
                // 同时覆盖 external、external_primary 和可移除存储卷的图片、视频及文件通知。
                getContentResolver().registerContentObserver(Uri.parse("content://media"),true,changes);
                watching=true;
            }catch(RuntimeException ignored){/* 部分系统只支持返回应用时重读。 */}
            refreshMedia.run();
            if((showing||!selected.isEmpty())&&Build.VERSION.SDK_INT>=34&&(grants&ALL_MEDIA)!=ALL_MEDIA
                    &&has("READ_MEDIA_VISUAL_USER_SELECTED"))recheckPartialAccess();
            // 某些相机在切回拾光后才结束写入，且未发送第二次通知。
            if(loaded)ui.postDelayed(refreshMedia,2000);
        }
    }
    protected void onPause(){
        setForeground(false);ui.removeCallbacks(refreshMedia);
        if(watching){getContentResolver().unregisterContentObserver(changes);watching=false;}
        super.onPause();if(viewer!=null&&viewer.video!=null)viewer.video.pause();
    }
    protected void onDestroy(){
        setForeground(false);epoch++;queryId++;scan.shutdownNow();if(viewer!=null)viewer.stop();
        if(isFinishing()){
            p.edit().remove(deleteKey()).remove(trashKey()).apply();pendingTextFile().delete();
        }
        super.onDestroy();
    }
    void load(){load(false);}
    private void load(boolean automatic){
        if(!access()){render();return;}
        // 恢复、撤销和补时间只修改本机数据库，系统媒体清单可能完全不变。不能让自动刷新
        // 用旧对象取代正在进行的数据库重读；把媒体通知留到新清单生效后再核对。
        if(automatic&&reading&&readingFromDb){refreshDue=true;fullRefresh=true;return;}
        // 较新的请求会作废前一个请求。两者有重叠时必须全量核对，否则可能漏掉前一次通知。
        long revision=db.editRevision();requestedRevision=revision;
        int grants=fullGrants();
        boolean reload=!automatic||revision!=loadedRevision||grants!=loadedGrants;
        Uri single=!reload&&!fullRefresh&&!reading?changedItem:null;
        reading=true;readingFromDb=reload;changedItem=null;fullRefresh=false;
        int request=++libraryQuery,started=epoch;
        // 手动重读（包括编辑后、授权变更后）始终以数据库为准；自动刷新只装载差量。
        List<Media> previous=!reload&&loaded?new ArrayList<>(library):null;
        io.execute(()->{
            if(request!=libraryQuery)return;
            List<Media> list;
            try{list=Media.refresh(this,previous,single);}catch(Exception e){
                ui.post(()->{if(request==libraryQuery){reading=false;fullRefresh=true;}});
                toast("媒体库读取失败，请检查权限后重试");return;
            }
            // 系统清空回收站不会改变正常图库，必须在 sameLibrary 的提前返回之前核对。
            try{trashIndex.libraryChanged(list);}catch(RuntimeException unavailable){/* 保留索引，下次刷新重试。 */}
            ui.post(()->{
                if(request!=libraryQuery||isDestroyed())return;
                reading=false;
                if(started!=epoch){fullRefresh=true;return;}
                if(automatic){
                    if(!foreground||deferRefresh()||inTrash){fullRefresh=true;refreshDue=true;return;}
                    if(!reload&&(list==previous||loaded&&Media.sameLibrary(library,list))){
                        // 相机处理、授权或文件暂不可读时，清单可能不变。每次回前台只额外补扫一轮，
                        // 不替换 Media 对象、不打断原扫描，也不让密集的媒体通知触发反复重试。
                        if(retryMetadata){retryMetadata=false;scanMetadata(new ArrayList<>(library),epoch);}
                        return;
                    }
                }
                retryMetadata=false;
                int token=++epoch;
                Timeline.Position position=capturePosition(Collections.emptyList());
                // 媒体发生变化或授权缩小时，不再展示旧检查中的文件引用。
                if(cleanup!=null&&!cleanup.valid(list)){cleanup=null;fold=false;}
                loaded=true;loadedGrants=grants;loadedRevision=revision;library=list;selected.clear();
                if(pendingImage!=null){
                    Uri requestImage=pendingImage;pendingImage=null;
                    ui.post(()->{if(!isDestroyed())ImageQuery.receive(this,requestImage);});
                }
                if(similar!=null){similar.refreshSimilar(list);syncSimilarKeys();}
                if(!showing&&(!automatic||tab!=3||subset!=null||similar!=null))renderAt(position);
                else if(!showing&&progress!=null)refreshCounts();
                scanMetadata(new ArrayList<>(list),token);
            });
        });
    }
    private void scanMetadata(List<Media> list,int token){
        if(scan.isShutdown())return;
        scan.execute(()->{
            boolean full=has("ACCESS_MEDIA_LOCATION");int updates=0;
            for(Media m:list){
                if(token!=epoch||isDestroyed())return;
                if(m.str("stamp").equals(Metadata.stamp(m,full)))continue;
                // 批量操作可能持续数分钟。等待它结束而非把其间尚未扫描的项目全部跳过。
                while(changingFiles){
                    if(token!=epoch||isDestroyed())return;
                    try{Thread.sleep(100);}catch(InterruptedException stopped){Thread.currentThread().interrupt();return;}
                }
                try{
                    org.json.JSONObject before=m.meta;
                    org.json.JSONObject q=Metadata.scan(this,m,full);
                    if(token!=epoch)return;
                    // 大图库首次扫描可能与本机编辑交错。若字段已经更新就放弃过期的读取结果。
                    if(db.saveScan(m,before,q)||m.meta!=before)updates++;
                }catch(Exception ignored){}
            }
            if(updates>0)ui.post(()->{
                if(token!=epoch||isDestroyed()||inTrash)return;
                if(showing||!selected.isEmpty()){metadataDue=true;return;}
                refreshMetadataView();
            });
        });
    }
    void refreshMetadataView(){
        metadataDue=false;
        Timeline.Position current=capturePosition(Collections.emptyList());sort(library);
        // 保留输入框、光标和键盘；搜索线程自己的序号会丢弃旧结果。
        if(tab==2&&input!=null&&subset==null){pendingPosition=current;runSearch(true);}
        else if(tab!=3||subset!=null)renderAt(current);
    }
    void remember(){
        // 刚重绘但尚未布局的 ListView 会报告第 0 行，不能用它覆盖待恢复的位置。
        if(grid!=null&&grid.getChildCount()>0&&!showing){
            scrollRow=grid.getFirstVisiblePosition();scrollY=grid.getChildAt(0).getTop()-grid.getListPaddingTop();
        }
    }
    Timeline.Position capturePosition(Collection<Media> moving){
        Set<String> skip=new HashSet<>();for(Media m:moving)skip.add(m.key);
        return positionExcept(skip);
    }
    private Timeline.Position positionExcept(Set<String> skip){
        // 搜索结果异步返回。中途的媒体库复查不能把尚未应用的锚点覆盖成第 0 行。
        if(grid==null&&pendingPosition!=null)return pendingPosition;
        remember();
        Timeline.Position result=new Timeline.Position(scrollRow,scrollY);
        // 本来就在最上方时继续显示最新照片，不能让自动刷新把新增的整天藏在屏幕上方。
        if(scrollRow==0&&scrollY==0)return result;
        if(grid!=null&&grid.getAdapter() instanceof Tiles){
            Tiles tiles=(Tiles)grid.getAdapter();
            result.capture(tiles.rows,shown,skip,Math.max(3,grid.getChildCount()));
        }
        return result;
    }
    void afterEdit(Timeline.Position position){
        if(showing)viewer.stop();
        showing=false;viewer=null;selected.clear();hideKeyboard();
        // 保持当前相册和筛选。先就地排序，系统回查和元数据二次排序也分别保留当时的位置。
        sort(library);renderAt(position);load();
    }
    void navigate(int page){navigate(page,false);}
    private void navigate(int page,boolean expandIndex){
        boolean leavingTrash=inTrash;
        indexExpanded=expandIndex;
        inTrash=false;trashItems=null;similar=null;albumKind=AlbumKind.FIXED;smartRule=null;folderKey=null;
        selected.clear();category="";subset=null;query="";exactTag=null;moreResults=hideScreenshots=false;hits.clear();tab=page;filter=0;scrollY=scrollRow=0;
        hideKeyboard();render();
        if(leavingTrash)refreshMedia.run();
    }
    void album(String title,Collection<Media> items,AlbumKind kind){
        similar=null;albumKind=kind;
        category=title;subset=new HashSet<>();for(Media m:items)subset.add(m.key);
        filter=0;scrollY=scrollRow=0;render();
    }
    void hideKeyboard(){getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(),0);}
    @Override public void onBackPressed(){
        if(showing)viewer.close();
        else if(!selected.isEmpty()){selected.clear();refreshSelection();}
        else if(subset!=null||inTrash)navigate(tab);
        else if(tab!=0)navigate(0);
        else super.onBackPressed();
    }
    void render(){renderAt(null);}
    private void renderAt(Timeline.Position position){
        if(isDestroyed())return;
        pendingPosition=position;
        if(position!=null){scrollRow=position.row;scrollY=position.offset;}
        lastSearch=null;queryId++;if(delayed!=null)ui.removeCallbacks(delayed);
        folded.clear();root.removeAllViews();window(false);grid=null;input=null;progress=null;
        if(!access()){
            LinearLayout l=col();l.setGravity(Gravity.CENTER_HORIZONTAL|Gravity.CENTER_VERTICAL);pad(l,30,22);
            ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.logo);l.addView(logo,dp(82),dp(82));space(l,20);
            l.addView(txt("拾光",32,ink,true),WRAP,WRAP);space(l,14);
            TextView desc=body("浏览手机里的照片和视频，给回忆加上标签。画面、文字和对白都在本机分析。");desc.setGravity(Gravity.CENTER);l.addView(desc);
            space(l,32);l.addView(primary("选择可访问的照片和视频",this::grant));space(l,12);
            l.addView(pill("打开应用权限设置",false,this::settings),WRAP,WRAP);space(l,24);
            TextView note=txt("编辑原件时需要读取原始位置权限\n不会自动上传照片或修改文件",12,muted,false);note.setGravity(Gravity.CENTER);l.addView(note);
            space(l,12);l.addView(pill("应用更新",false,this::updateScreen),WRAP,WRAP);
            fill(root,l);return;
        }
        toolbar=row();toolbar.setMinimumHeight(dp(54));toolbar.setPadding(dp(17),dp(4),dp(8),dp(4));root.addView(toolbar);
        nav=row();pad(nav,5,4);bars();
        if(inTrash)trashPage();
        else if(similar!=null){
            results=col();fill(root,results);displayResults(similar);
        }
        else if(subset!=null||tab==0)timeline();
        else if(tab==2)search();
        else {
            LinearLayout l=col();pad(l,18,4);
            if(tab==1)new CollectionsPage(this).albums(l);
            else{ScrollView sc=new ScrollView(this);sc.setVerticalScrollBarEnabled(false);sc.addView(l);fill(root,sc);tools(l);}
        }
        rule(root,0);
        root.addView(nav);
    }
    void settings(){startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));}
    // 每次点击都重新取当前界面的选择。旧工具栏、已折叠的结果和过期列表都不能提交操作。
    void withSelection(java.util.function.Consumer<List<Media>> action){
        if(selected.isEmpty()||!new HashSet<>(shown).containsAll(selected)){
            selected.clear();refreshSelection();toast("列表已变化，请重新选择");return;
        }
        action.accept(new ArrayList<>(selected));
    }
    void reconcileSelection(){
        if(!selected.isEmpty()&&selected.retainAll(new HashSet<>(shown))){bars();toast("已取消不在列表中的选择");}
    }
    void bars(){
        toolbar.removeAllViews();nav.removeAllViews();
        if(!selected.isEmpty()){
            toolbar.addView(icon("close","取消选择",ink,()->{selected.clear();refreshSelection();}));
            toolbar.addView(txt("已选 "+selected.size()+" 项",20,ink,true),weight());
            boolean all=selected.containsAll(shown);
            toolbar.addView(textAction(all?"全不选":"全选",()->{selected.clear();if(!all)selected.addAll(shown);refreshSelection();}));
            if(inTrash){
                trashActions(nav,new ArrayList<>(selected));
                return;
            }
            toolbar.addView(icon("more","文件操作",ink,()->withSelection(this::fileActions)));
            nav.addView(action("share","分享",ink,()->withSelection(this::share)),weight());
            nav.addView(action("edit","编辑信息",accent,()->withSelection(items->new Editor(this,items).open())),weight());
            nav.addView(action("albums","加入相册",ink,()->withSelection(items->new CollectionsPage(this).add(items))),weight());
            nav.addView(action("trash","回收站",warm,()->withSelection(this::trash)),weight());return;
        }
        if(inTrash){
            toolbar.addView(icon("back","返回相册",ink,()->navigate(1)));
            toolbar.addView(txt("最近删除",21,ink,true),weight());
            if(trashItems!=null&&!trashItems.isEmpty())
                toolbar.addView(textAction("全选",()->{selected.addAll(shown);refreshSelection();}));
            return;
        }
        if(subset!=null)toolbar.addView(icon("back","返回",ink,()->navigate(tab)));
        else if(tab==0){
            ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.logo);toolbar.addView(logo,dp(28),dp(28));space(toolbar,9);
        }
        TextView title=txt(subset!=null?category:new String[]{"拾光","相册","搜索","工具"}[tab],subset!=null?20:23,ink,true);
        title.setAccessibilityHeading(true);
        title.setSingleLine();title.setEllipsize(TextUtils.TruncateAt.END);toolbar.addView(title,weight());
        if(similar!=null){
            toolbar.addView(icon("search","搜索",ink,()->navigate(2)));
        }else if(subset!=null||tab==0){
            toolbar.addView(icon("calendar","跳转到日期",ink,this::dateJump));
            toolbar.addView(icon("search","搜索",ink,()->navigate(2)));
            toolbar.addView(icon("select","多选",ink,()->{if(!shown.isEmpty())toggle(shown.get(0));else toast("暂无可选媒体");}));
            toolbar.addView(icon("more","显示选项",ink,this::options));
        }else if(tab==1)toolbar.addView(icon("plus","新建相册",ink,()->new CollectionsPage(this).create()));
        else if(tab==2){
            if(!query.isEmpty())toolbar.addView(icon("filter","组合搜索",ink,()->SearchFilters.form(this)));
            toolbar.addView(textAction("索引管理",()->navigate(3,true)));
        }
        else toolbar.addView(icon("info","关于拾光",ink,this::about));
        String[] icons={"photo","albums","search","tools"},labels={"照片","相册","搜索","工具"};
        for(int i=0;i<4;i++){final int index=i;
            LinearLayout b=action(icons[i],labels[i],i==tab?accent:muted,()->navigate(index));
            b.setSelected(i==tab);
            if(i==tab)((TextView)b.getChildAt(1)).setTypeface(Typeface.DEFAULT_BOLD);
            nav.addView(b,weight());}
    }
    void dateJump(){
        Sheet sheet=new Sheet("跳转到日期");
        EditText field=field("例如 2026年6月、2024年 或 20260615","");
        field.setImeOptions(EditorInfo.IME_ACTION_GO);sheet.box.addView(field);
        sheet.box.addView(body("只填年份从 1 月 1 日开始，只填年月从当月 1 日开始。当天没有内容时，顺延到当前列表中下一个有内容的日期。"));
        Runnable go=()->{
            LocalDate target=Timeline.parse(field.getText().toString());
            if(target==null){field.setError("请输入有效的年份、年月或日期");return;}
            if(!jumpTo(target)){field.setError("当前列表在这天及之后没有照片或视频");return;}
            sheet.d.dismiss();
        };
        field.setOnEditorActionListener((v,id,event)->{go.run();return true;});
        sheet.confirm("跳转",go);sheet.open();field.requestFocus();
        field.post(()->{if(sheet.d.isShowing())getSystemService(InputMethodManager.class).showSoftInput(field,InputMethodManager.SHOW_IMPLICIT);});
    }
    boolean jumpTo(LocalDate target){
        if(grid==null||!(grid.getAdapter() instanceof Tiles))return false;
        // 时间线是倒序，但顺延按日历向未来找；只查当前筛选后的日期标题。
        Map.Entry<LocalDate,Integer> match=((Tiles)grid.getAdapter()).days.ceilingEntry(target);
        if(match==null)return false;
        scrollRow=match.getValue();scrollY=0;grid.setSelectionFromTop(scrollRow,0);
        toast((match.getKey().equals(target)?"已定位到 ":"当天没有内容，已顺延到 ")+match.getKey());
        return true;
    }
    void options(){
        Sheet s=new Sheet("浏览方式");
        s.box.addView(body("照片 "+pictures+"    ·    视频 "+videos));
        if(albumKind==AlbumKind.MOTION||filter==3)s.option("filter","动态片段筛选","在全部动态照片中按时长、分辨率、视频编码筛选",()->MotionTools.filter(this));
        if(cleanup!=null&&!cleanup.stacks.isEmpty()&&tab==0&&subset==null)
            s.option("albums",fold?"展开相似连拍":"折叠相似连拍","当前检查结果",()->{fold=!fold;render();});
        LinearLayout columns=row();s.box.addView(columns);
        for(int v:new int[]{2,3,4,5}){
            if(v!=2)space(columns,6);
            TextView choice=pill(v+" 列",v==span,()->{
                s.d.dismiss();if(v==span)return;
                Timeline.Position pos=capturePosition(Collections.emptyList());
                // 照片行随列数变高或变矮，保留露出的比例；日期行高度不变。
                if(!pos.header)pos.offset=Math.round(pos.offset*(float)span/v);
                span=v;p.edit().putInt("span",v).apply();renderAt(pos);
            });
            pad(choice,2,6);choice.setSelected(v==span);choice.setMinHeight(dp(44));columns.addView(choice,weight());
        }
        space(s.box,8);
        s.option("albums","刷新媒体库","重新读取系统图库",this::load);
        s.option("select","管理可见范围","授权更多照片或视频",this::grant);s.open();
    }
    void toggle(Media m){if(!selected.add(m))selected.remove(m);refreshSelection();}
    void refreshSelection(){bars();if(grid!=null)((BaseAdapter)grid.getAdapter()).notifyDataSetChanged();}
    void timeline(){
        shown=new ArrayList<>();pictures=videos=0;long now=System.currentTimeMillis(),since=smartRule==null?0:smartRule.since(now);
        for(Media m:library){
            // 收藏是动态条件。不能按标题判断，否则会误改名为“收藏”的虚拟相册或标签。
            switch(albumKind){
                case FOLDER: if(!SmartAlbums.folder(m).equals(folderKey))continue;break;
                case SMART: if(smartRule==null||!smartRule.matches(this,m,now,since))continue;break;
                case FAVORITES: if(!fav(m))continue;break;
                case VIDEOS: if(!m.video)continue;break;
                case MOTION: if(!m.motion())continue;break;
                case TAG: if(!split(m.tags()).contains(category))continue;break;
                default: if(subset!=null&&!subset.contains(m.key))continue;
            }
            if(m.video)videos++;else pictures++;
            if(filter==1&&m.video||filter==2&&!m.video||filter==3&&!m.motion()||filter==4&&!fav(m))continue;shown.add(m);
        }
        foldBursts();reconcileSelection();hits.clear();
        // 固定五个等宽入口，数量留给读屏和「浏览方式」，大图库也不挤掉收藏。
        LinearLayout filters=row();pad(filters,6,0);
        String[] labels={"全部","照片","视频","动态","收藏"};
        for(int i=0;i<labels.length;i++){
            int f=i;
            TextView tab=filterTab(labels[i],i==filter,()->{
                if(f==filter)return;
                // 工具栏会捕获选择快照，必须在重绘工具栏前清空，避免把隐藏项交给回收站、分享或编辑。
                if(!selected.isEmpty()){selected.clear();toast("已切换筛选，已取消多选");}
                filter=f;scrollRow=scrollY=0;render();
            });
            if(i==1||i==2)tab.setContentDescription(labels[i]+" "+(i==1?pictures:videos));
            filters.addView(tab,weight());
        }
        root.addView(filters);rule(root,0);
        if(!loaded){fill(root,center("正在读取本机媒体…"));return;}
        if(shown.isEmpty()){
            LinearLayout empty=col();empty.setGravity(Gravity.CENTER);pad(empty,28,12);
            empty.addView(center(filter==3?"暂未发现可识别的动态照片":"这里还没有内容"),MATCH,dp(75));
            if(library.isEmpty())empty.addView(pill("允许访问更多照片",true,this::grant),WRAP,WRAP);fill(root,empty);return;
        }
        FrameLayout holder=new FrameLayout(this);fill(root,holder);
        buildGrid(true,holder);
        grid.addEdgeButtons(holder);
    }
    TextView center(String s){TextView t=body(s);t.setGravity(Gravity.CENTER);return t;}
    boolean fav(Media m){return p.getBoolean("fav:"+m.key,false);}
    void buildGrid(boolean groups){buildGrid(groups,null);}
    void buildGrid(boolean groups,FrameLayout host){
        grid=new PhotoGrid(this);grid.setDivider(null);grid.setSelector(new ColorDrawable(0));
        Tiles tiles=new Tiles(groups);
        grid.setPadding(dp(4),0,dp(4),dp(10));grid.setAdapter(tiles);
        if(host!=null)host.addView(grid,MATCH,MATCH);
        else fill(groups||inTrash?root:results,grid);
        if(pendingPosition!=null){
            scrollRow=pendingPosition.restore(tiles.rows,shown);scrollY=pendingPosition.offset;pendingPosition=null;
        }else scrollRow=Math.min(scrollRow,Math.max(0,tiles.getCount()-1));
        grid.setSelectionFromTop(scrollRow,scrollY);
    }
    class Tiles extends BaseAdapter {
        List<int[]> rows=new ArrayList<>();
        final NavigableMap<LocalDate,Integer> days=new TreeMap<>();
        Tiles(boolean groups){
            ZoneId zone=ZoneId.systemDefault();
            for(int i=0;i<shown.size();){
                int j=i+1;
                if(groups){
                    LocalDate day=Timeline.day(shown.get(i),zone);
                    while(j<shown.size()&&Timeline.day(shown.get(j),zone).equals(day))j++;
                    days.putIfAbsent(day,rows.size());rows.add(new int[]{i,j,1});
                }else j=shown.size();
                for(int k=i;k<j;k+=span)rows.add(new int[]{k,Math.min(j,k+span),0});
                i=j;
            }
        }
        public int getCount(){return rows.size();}
        public Object getItem(int i){return rows.get(i);}
        public long getItemId(int i){return i;}
        public int getViewTypeCount(){return 2;}
        public int getItemViewType(int i){return rows.get(i)[2];}
        public View getView(int pos,View recycled,ViewGroup parent){
            int[] range=rows.get(pos);int start=range[0],end=range[1];
            LinearLayout line=recycled==null?row():(LinearLayout)recycled;
            if(range[2]==1){
                if(recycled==null){
                    line.setPadding(dp(12),dp(3),dp(2),dp(1));
                    TextView date=txt("",18,ink,true);date.setAccessibilityHeading(true);line.addView(date);space(line,9);
                    TextView caption=txt("",12,muted,false);caption.setSingleLine();caption.setEllipsize(TextUtils.TruncateAt.END);
                    line.addView(caption,weight());
                    FrameLayout check=new FrameLayout(Main.this);
                    View circle=glyph("empty",20,muted);circle.setAlpha(.67f);check.addView(circle,MATCH,MATCH);
                    check.addView(glyph("select",21,accent),MATCH,MATCH);line.addView(check,dp(44),dp(48));
                }
                Media m=shown.get(start);String where="";
                for(int n=start;n<end;n++)if(!shown.get(n).place().isEmpty()){where="  ·  "+shown.get(n).place();break;}
                boolean year=fmt(m.date(),"yyyy").equals(fmt(System.currentTimeMillis(),"yyyy"));
                ((TextView)line.getChildAt(0)).setText(fmt(m.date(),year?"M月d日":"yyyy年M月d日"));
                ((TextView)line.getChildAt(2)).setText(fmt(m.date(),"EEE")+where);
                FrameLayout check=(FrameLayout)line.getChildAt(3);
                List<Media> group=shown.subList(start,end);boolean picked=selected.containsAll(group);
                check.getChildAt(0).setVisibility(picked?View.GONE:View.VISIBLE);check.getChildAt(1).setVisibility(picked?View.VISIBLE:View.GONE);
                check.setContentDescription(picked?"取消选择这一天":"选择这一天");
                click(check,()->{if(picked)selected.removeAll(group);else selected.addAll(group);refreshSelection();});
                return line;
            }
            int available=parent.getWidth()>0?parent.getWidth():width()-root.getPaddingLeft()-root.getPaddingRight();
            int size=Math.max(1,(available-parent.getPaddingLeft()-parent.getPaddingRight())/span-2*dp(1.5f));
            for(int col=0;col<span;col++){
                if(recycled==null){
                    LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,size,1);
                    lp.setMargins(dp(1.5f),dp(1.5f),dp(1.5f),dp(1.5f));line.addView(new Tile((PhotoGrid)parent),lp);
                }
                Tile box=(Tile)line.getChildAt(col);box.getLayoutParams().height=size;
                box.bind(start+col<end?start+col:-1);
            }
            return line;
        }
        // 复用整格，包括角标和缩略图。点击时读取本次绑定的对象，不能闭包引用上次滚走的照片。
        final class Tile extends FrameLayout {
            final ImageView image=new ImageView(Main.this);
            final TextView label=txt("",11,Color.WHITE,true);
            final View check=glyph("check",15,Color.WHITE),empty=new View(Main.this),heart=glyph("heart",16,Color.WHITE);
            final GradientDrawable normal=bg(faint,4),chosen=bg(accent,6);
            Media item;
            Tile(PhotoGrid owner){
                super(Main.this);setClipToOutline(true);addView(image,MATCH,MATCH);
                for(View badge:new View[]{check,empty}){
                    GradientDrawable circle=bg(badge==check?0xff087465:0x46000000,13);circle.setStroke(dp(1.5f),Color.WHITE);badge.setBackground(circle);
                    FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(dp(23),dp(23),Gravity.END|Gravity.TOP);
                    lp.setMargins(0,dp(6),dp(6),0);addView(badge,lp);
                }
                addView(heart,new FrameLayout.LayoutParams(dp(32),dp(32),Gravity.START|Gravity.TOP));
                label.setMaxLines(1);label.setEllipsize(TextUtils.TruncateAt.END);pad(label,6,6);label.setShadowLayer(4,0,1,Color.BLACK);
                label.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0,0x91000000}));
                addView(label,new FrameLayout.LayoutParams(MATCH,WRAP,Gravity.BOTTOM));
                click(this,()->{
                    if(item==null||grid!=owner)return;
                    if(!selected.isEmpty())toggle(item);
                    else if(folded.containsKey(item))cleanup.review("相似连拍",folded.get(item),true);
                    else{remember();hideKeyboard();viewer=new Viewer(Main.this);viewer.show(item);}
                });
                setOnLongClickListener(v->{if(item==null||grid!=owner)return false;owner.beginSelection((int)getTag());return true;});
            }
            void bind(int index){
                if(index<0){
                    // 保留末行等宽占位，移除旧命中区和异步缩略图的回填凭据。
                    setVisibility(INVISIBLE);setTag(null);item=null;image.setTag(null);image.setImageDrawable(null);return;
                }
                item=shown.get(index);setVisibility(VISIBLE);setTag(index);image.setContentDescription(item.name);thumb(item,image);
                boolean picked=selected.contains(item),selecting=!selected.isEmpty();
                image.setAlpha(picked?.64f:1f);setBackground(picked?chosen:normal);pad(this,picked?3:0,picked?3:0);
                check.setVisibility(picked?VISIBLE:GONE);empty.setVisibility(selecting&&!picked?VISIBLE:GONE);
                heart.setVisibility(!selecting&&fav(item)?VISIBLE:GONE);
                String text=item.video?"▶ "+duration(item.duration):item.motion()?"◉ 动态":"";
                if(folded.containsKey(item))text="连拍 · "+folded.get(item).size()+" 张";
                Search.Hit hit=hits.get(item);if(hit!=null)text=hit.why+(item.video?" "+duration(hit.ms):"");
                if(inTrash)text=item.remaining(System.currentTimeMillis());
                label.setGravity(item.video&&hit==null&&!inTrash?Gravity.END:Gravity.START);
                label.setText(text);label.setVisibility(text.isEmpty()?GONE:VISIBLE);
            }
        }
    }
    LinearLayout results;
    void search(){
        LinearLayout l=row();l.setBackground(bg(faint,14));space(l,13);l.addView(glyph("search",20,muted));
        input=field(null,query);input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);input.setSelection(query.length());
        input.setContentDescription("搜索地点、标签、画面或对白");input.setBackground(null);pad(input,10,8);
        input.setOnEditorActionListener((v,a,e)->{
            if(e!=null&&e.getAction()!=KeyEvent.ACTION_DOWN)return true;
            new SearchShortcuts(this).submit(query);hideKeyboard();runSearch(true);return true;
        });
        View clear=icon("close","清空",muted,()->{input.setText("");input.requestFocus();});
        clear.setVisibility(query.isEmpty()?View.GONE:View.VISIBLE);l.addView(input,weight());l.addView(clear);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(MATCH,WRAP);lp.setMargins(dp(17),dp(5),dp(17),dp(8));root.addView(l,lp);
        results=col();fill(root,results);
        input.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void afterTextChanged(Editable e){}
            public void onTextChanged(CharSequence s,int start,int before,int count){
                clear.setVisibility(s.length()==0?View.GONE:View.VISIBLE);
                query=s.toString().trim();exactTag=null;moreResults=hideScreenshots=false;selected.clear();bars();pendingPosition=null;scrollRow=scrollY=0;runSearch(false);
            }
        });
        runSearch(!query.isEmpty());
    }
    void runSearch(boolean now){
        lastSearch=null;searchPending=false;int id=++queryId;
        if(delayed!=null)ui.removeCallbacks(delayed);
        results.removeAllViews();hits.clear();grid=null;shown=new ArrayList<>();
        if(!selected.isEmpty()){selected.clear();bars();toast("搜索结果已刷新，已取消多选");}
        if(query.isEmpty()){
            new SearchShortcuts(this).add(results);
            shown=new ArrayList<>(library);
            if(!shown.isEmpty())buildGrid(false);
            else results.addView(center("可搜索已授权的照片和视频"));
            return;
        }
        String term=query,tag=exactTag;List<Media> pool=new ArrayList<>(library);
        results.addView(center("正在本机查找…"));
        delayed=()->searchThread.execute(()->{
            if(queryId!=id)return;
            Search answer=new Search(this,pool);
            try{
                if(tag!=null)answer.exactTag(tag);
                else{
                    if(textEngine==null)textEngine=new Engine(getApplicationContext());
                    answer.typed(term,id,textEngine);
                }
            }catch(Throwable e){
                if(textEngine!=null){textEngine.close();textEngine=null;}
                answer.hint="画面查询失败，已保留文字结果";
            }
            if(tag==null&&queryId==id)answer.classifyScreenshots();
            ui.post(()->{
                if(queryId!=id||isDestroyed())return;
                if(showing){searchPending=true;return;}
                answer.expanded=moreResults;displayResults(answer);
            });
        });
        ui.removeCallbacks(releaseSearch);
        ui.postDelayed(delayed,now?0:380);
        ui.postDelayed(releaseSearch,30000);
    }
    void searchFeedback(Media m){
        Search current=lastSearch;
        if(current==null||current.feedbackKey.isEmpty())return;
        Sheet sheet=new Sheet("调整这次搜索");
        sheet.box.addView(body("反馈保存在本机，可随完整备份迁移。同样的搜索会参考相似画面调整排序，不修改文件或标签。"));
        boolean yes=current.votes.getOrDefault(m,0)>0;
        sheet.option("check",yes?"取消相关标记":"相关，优先显示","相似画面也更靠前",()->rate(current,m,yes?0:1));
        sheet.option("close","不相关，不再显示","仅对这个搜索词隐藏，可在搜索结果页重置",()->rate(current,m,-1));
        sheet.open();
    }
    void rate(Search current,Media item,int vote){
        work("保存搜索偏好…",()->{
            if(item==null)db.resetVotes(current.feedbackKey);else db.vote(current.feedbackKey,item,vote);
        },()->{
            if(lastSearch!=current)return;
            if(showing){viewer.searchPendingClear();viewer.close();}
            scrollRow=scrollY=0;runSearch(true);
        });
    }
    void displayResults(Search answer){
        lastSearch=answer;
        results.removeAllViews();grid=null;hits.clear();shown=answer.sorted();
        // 只筛选展示列表，原始候选和反馈不变。切换时无需再次打开模型或读取 SQLite。
        boolean canHide=input!=null&&exactTag==null&&similar==null;
        boolean hide=canHide&&hideScreenshots;
        int hidden=canHide?answer.screenshotCount():0;
        int related=answer.related.size()-(hide?answer.relatedScreenshots:0);
        if(hide)shown.removeIf(answer::isScreenshot);
        int matched=shown.size();
        for(Media m:shown)hits.put(m,answer.matches.get(m));
        if(answer.expanded)for(Media m:answer.sortedRelated())if(!hide||!answer.isScreenshot(m)){
            hits.put(m,answer.related.get(m));shown.add(m);
        }
        reconcileSelection();
        if(canHide)new SearchShortcuts(this).suggest(results,query);
        String text=matched==0?"未找到明确匹配":"匹配 "+matched+" 项";
        LinearLayout summary=row();pad(summary,16,5);results.addView(summary);
        if(!answer.votes.isEmpty()){
            TextView reset=pill("重置此搜索的反馈（"+answer.votes.size()+"）",false,()->{
                if(!selected.isEmpty()){toast("请先退出多选");return;}
                new AlertDialog.Builder(this).setTitle("重置此搜索的反馈？").setMessage("恢复隐藏的结果，并取消这个搜索词的相关标记。")
                    .setNegativeButton("取消",null).setPositiveButton("重置",(d,i)->rate(answer,null,0)).show();
            });
            results.addView(reset,WRAP,WRAP);
        }
        summary.addView(txt(text,13,muted,false),weight());
        if(hidden>0||hide){
            TextView toggle=pill(hide?"显示截图":"排除截图",hide,()->{
                if(!selected.isEmpty()){toast("请先退出多选");return;}
                hideScreenshots=!hide;scrollY=scrollRow=0;displayResults(answer);
            });
            pad(toggle,9,5);summary.addView(toggle);space(summary,5);
        }
        if(related>0){
            String label=answer.expanded?"收起更多结果":"更多相关 · "+related;
            summary.addView(pill(label,answer.expanded,()->{
                if(!selected.isEmpty()){toast("请先退出多选");return;}
                answer.expanded=!answer.expanded;if(answer!=similar)moreResults=answer.expanded;scrollY=scrollRow=0;displayResults(answer);
            }));
        }
        if(!answer.hint.isEmpty()){
            TextView hint=txt(answer.hint,12,muted,false);pad(hint,16,5);results.addView(hint);
        }
        if(!shown.isEmpty())buildGrid(false);
        else if(related>0)results.addView(center("可展开“更多相关”查看可能相符的项目"));
        else if(hide&&hidden>0)results.addView(center("已排除 "+hidden+" 张截图，点“显示截图”可恢复"));
        else results.addView(pill("检查本地索引",true,()->navigate(3,true)),WRAP,WRAP);
    }
    void showSimilar(Search answer){
        hideScreenshots=false;similar=answer;category="相似画面";albumKind=AlbumKind.FIXED;syncSimilarKeys();
        scrollRow=scrollY=0;render();
    }
    private void syncSimilarKeys(){
        subset=new HashSet<>();
        for(Media m:similar.matches.keySet())subset.add(m.key);
        for(Media m:similar.related.keySet())subset.add(m.key);
    }
    void refreshCounts(){
        displayedCounts=null;lastSeenCounts=Indexer.counts;
        if(!Indexer.active){
            int id=queryId,revision=epoch;List<Media> items=new ArrayList<>(library);
            String[] previous=Indexer.counts;
            io.execute(()->{
                String[] rows=new Indexer.Progress(items,db).rows;
                ui.post(()->{if(queryId==id&&revision==epoch&&!Indexer.active&&Indexer.counts==previous)showCounts(rows);});
            });
        }
    }
    void movePhone(){
        if(busy){toast("请先等待文件操作完成");return;}
        startActivityForResult(new Intent(this,MoveActivity.class),MoveActivity.REQUEST);
    }
    void tools(LinearLayout l){
        indexPanel(l);
        l.addView(heading("日常整理"));
        l.addView(menu("calendar","智能时间修复","补齐微信收图等缺失的拍摄时间",()->new TimeRepair(this).open()));rule(l,33);
        l.addView(menu("history","修改历史与撤销","查看最近 30 批编辑，撤销仅本机修改",()->EditHistory.open(this)));rule(l,33);
        l.addView(menu("albums","空间清理与选片","重复、相似、模糊照片与大文件",()->{
            if(cleanup!=null)new AlertDialog.Builder(this).setTitle("空间清理").setItems(new String[]{"重新检查","查看上次检查结果"},(d,i)->{
                if(i==0)new Cleanup(this).start();else cleanup.summary();
            }).show();else new Cleanup(this).start();
        }));
        l.addView(heading("备份与迁移"));
        if(WriteRecovery.pending(this))l.addView(menu("info","恢复中断的写入","另存为新文件，不覆盖当前原件",()->WriteRecovery.offer(this)));
        l.addView(menu("phone","换机与完整备份","原件、整理记录与索引",this::movePhone));rule(l,33);
        l.addView(menu("folder","备份与恢复","仅整理记录，不含照片和视频原件",()->new LibraryBackup(this).menu()));
        l.addView(heading("应用"));
        Updates.Release release=Updates.pending(this);
        l.addView(menu("update","应用更新",release==null?"当前 "+Updates.current(this)+"  ·  "+Updates.MODES[Updates.mode(this)]:"发现新版本 "+release.version,this::updateScreen));rule(l,33);
        l.addView(menu("info","关于拾光","模型与开源许可",this::about));rule(l,33);
        l.addView(menu("trash","清除分析结果","删除索引和分析进度，保留原件和手动标签",this::confirmClearIndex));space(l,14);
    }
    private void indexPanel(LinearLayout l){
        LinearLayout card=col();card.setBackground(bg(faint,17));l.addView(card);
        LinearLayout head=row();pad(head,15,14);card.addView(head);
        head.addView(glyph("spark",22,accent));space(head,11);
        LinearLayout text=col();text.addView(txt("本地智能索引",16,ink,true));space(text,4);
        progress=txt("",13,muted,false);text.addView(progress);head.addView(text,weight());
        View arrow=glyph("expand",18,muted);head.addView(arrow,dp(24),dp(32));
        LinearLayout panel=col();panel.setPadding(dp(15),0,dp(15),dp(14));card.addView(panel);
        if(Indexer.active)indexExpanded=true;
        Runnable update=()->{
            panel.setVisibility(indexExpanded?View.VISIBLE:View.GONE);arrow.setRotation(indexExpanded?180:0);
            head.setContentDescription("本地智能索引，"+(indexExpanded?"收起":"展开")+"分析选项");
        };
        click(head,()->{indexExpanded=!indexExpanded;update.run();});update.run();
        rule(panel,0);space(panel,9);
        panel.addView(txt("已完成 / 总数",13,muted,false));
        Arrays.fill(indexButtons,null);
        final CheckBox[] autoRef=new CheckBox[1];
        for(int i=0;i<Indexer.KINDS.length;i++){
            String kind=Indexer.KINDS[i];if(kind.equals("face")&&!Indexer.hasNames(p))continue;
            CheckBox ck=new CheckBox(this);indexButtons[i]=ck;
            ck.setTextColor(ink);ck.setTextSize(15);ck.setChecked(p.getBoolean("enable"+kind,i==0));
            ck.setMinHeight(dp(44));ck.setText("  "+Indexer.LABELS[i]);
            ck.setOnCheckedChangeListener((btn,v)->{
                p.edit().putBoolean("enable"+kind,v).apply();
                if(!v&&AutoIndexJob.enabled(this)){
                    boolean any=false;for(boolean flag:Indexer.enabled(p))any|=flag;
                    if(!any){
                        AutoIndexJob.set(this,false);
                        if(autoRef[0]!=null)autoRef[0].setChecked(false);
                        toast("已取消所有分析项，已关闭自动补建");
                    }
                }
            });panel.addView(ck);
        }
        refreshCounts();
        CheckBox charge=new CheckBox(this);charge.setText("  仅在充电时分析");charge.setTextColor(muted);charge.setChecked(p.getBoolean("charge",false));
        charge.setOnCheckedChangeListener((v,a)->p.edit().putBoolean("charge",a).apply());panel.addView(charge);
        CheckBox auto=autoRef[0]=new CheckBox(this);auto.setText("  充电且空闲时自动补建索引");auto.setTextColor(ink);
        auto.setChecked(AutoIndexJob.enabled(this));
        auto.setOnCheckedChangeListener((button,on)->{
            if(on){
                boolean any=false;for(boolean flag:Indexer.enabled(p))any|=flag;
                if(!any){toast("请先勾选分析内容");button.setChecked(false);return;}
            }
            if(!AutoIndexJob.set(this,on)){
                toast("系统未能安排任务，请使用手动分析");button.setChecked(false);
            }
        });
        panel.addView(auto);panel.addView(body("自动补建由系统安排，仅在充电且空闲时运行，无需联网。"));
        space(panel,10);
        trigger=primary("",()->{
            if(Indexer.active)Indexer.pause(this);
            else{
                if(changingFiles){toast("请等待文件操作完成后再开始分析");return;}
                boolean any=false;for(CheckBox box:indexButtons)if(box!=null&&box.isChecked())any=true;
                if(!any){toast("请先选择要分析的内容");return;}
                try{startForegroundService(new Intent(this,Indexer.class));}
                catch(Exception ex){toast("系统未允许启动后台任务，请稍后重试");return;}
                if(Build.VERSION.SDK_INT>=33&&!has("POST_NOTIFICATIONS"))requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},9);
            }
            trigger.setEnabled(false);
        });
        updateIndexPanel();panel.addView(trigger);
        panel.addView(body("先完成画面语义。补帧和长图识字更耗电，建议充电时补建，无需清除旧索引。"));
        panel.addView(body("切换应用或锁屏后可通过通知查看进度和暂停。若系统限制后台运行，请回到这里继续。"));
    }
    void confirmClearIndex(){
        if(Indexer.active){toast("请先暂停分析");return;}
        String text="清除后，自动补建会关闭，搜索反馈也会删除，需要重新分析才能按画面、画面文字和视频对白搜索。照片、视频、手动标签、收藏和相册都会保留。";
        if(Indexer.hasNames(p))text+="\n\n旧版人物分组中保存的姓名也会删除，重新分析无法恢复这些姓名。";
        new AlertDialog.Builder(this).setTitle("清除本机分析结果？").setMessage(text)
            .setNegativeButton("取消",null).setPositiveButton("清除",(d,i)->{
                if(Indexer.active){toast("请先暂停分析");return;}
                work("正在清除分析结果…",()->{
                    AutoIndexJob.set(this,false);
                    db.clearAnalysis();Indexer.clearFailures(this);Engine.clearTextCache();
                    SharedPreferences.Editor cleanup=p.edit();
                    for(String k:p.getAll().keySet())if(k.startsWith("person:"))cleanup.remove(k);
                    Indexer.counts=null;Indexer.status="索引已清除";cleanup.putString("lastIndex",Indexer.status).apply();
                },this::render);
            }).show();
    }
    void about(){
        try(BufferedReader br=new BufferedReader(new InputStreamReader(getAssets().open("NOTICE.txt"),"UTF-8"))){
            StringBuilder t=new StringBuilder();String a;while((a=br.readLine())!=null)t.append(a).append('\n');showText("拾光 "+Updates.current(this),t.toString());
        }catch(Exception e){showText("拾光","本地图库 · "+Updates.current(this));}
    }
    interface Job {void go()throws Exception;}
    void work(String title,Job job,Runnable next){
        work(title,job,next,null);
    }
    void work(String title,Job job,Runnable next,Runnable cancel){
        workStart(title,job,next,cancel,null);
    }
    boolean workStart(String title,Job job,Runnable next,Runnable cancel,Runnable onAbort){
        if(isFinishing()||isDestroyed()||io.isShutdown()){if(onAbort!=null)onAbort.run();return false;}
        if(busy||!beginFileOp(false)){toast("请等待上次操作或分析完成");if(onAbort!=null)onAbort.run();return false;}
        busy=true;
        ProgressDialog dlg=new ProgressDialog(this);dlg.setMessage(title);dlg.setCancelable(false);
        if(cancel!=null)dlg.setButton(DialogInterface.BUTTON_NEGATIVE,"停止",(dialog,i)->cancel.run());
        try{dlg.show();}catch(RuntimeException badToken){busy=false;endFileOp();if(onAbort!=null)onAbort.run();return false;}
        try{
            io.execute(()->{
                // 只有正常返回才允许继续。部分媒体提供程序抛出的异常没有内容，不能把空消息当作成功。
                String error=null;
                try{job.go();}catch(Throwable e){
                    error=e.getMessage();
                    if(error==null||error.trim().isEmpty())error="操作失败，请检查权限和可用空间";
                }
                endFileOp();
                final String message=error;
                ui.post(()->{
                    busy=false;
                    try{if(dlg.isShowing())dlg.dismiss();}catch(IllegalArgumentException ignored){}
                    if(isFinishing()||isDestroyed()){if(onAbort!=null)onAbort.run();return;}
                    if(message==null)next.run();else{if(onAbort!=null)onAbort.run();showText("操作未完成",message);}
                });
            });
            return true;
        }catch(java.util.concurrent.RejectedExecutionException closed){
            busy=false;endFileOp();try{if(dlg.isShowing())dlg.dismiss();}catch(IllegalArgumentException ignored){}
            if(onAbort!=null)onAbort.run();return false;
        }
    }
    boolean original(){
        if(has("ACCESS_MEDIA_LOCATION"))return true;
        requestPermissions(new String[]{Manifest.permission.ACCESS_MEDIA_LOCATION},7);return false;
    }
    void authorize(List<Media> items,Runnable task){
        authorize(items,task,null);
    }
    void authorize(List<Media> items,Runnable task,Runnable cancelled){
        if(Build.VERSION.SDK_INT<30){toast("Android 10 请使用另存新图");return;}
        ArrayList<Uri> uris=new ArrayList<>();for(Media m:items)uris.add(m.uri);
        try{
            PendingIntent pi=MediaStore.createWriteRequest(getContentResolver(),uris);afterWrite=task;writeCancelled=cancelled;
            startIntentSenderForResult(pi.getIntentSender(),44,null,0,0,0);
        }catch(Exception e){
            afterWrite=writeCancelled=null;toast("无法申请写入，请尝试另存或分批选择");
            if(cancelled!=null)cancelled.run();
        }
    }
    public void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==MoveActivity.REQUEST){
            span=p.getInt("span",3);cleanup=null;fold=false;epoch++;render();load();return;
        }
        if(request==LibraryBackup.EXPORT||request==LibraryBackup.IMPORT){
            if(result==RESULT_OK&&data!=null&&data.getData()!=null)new LibraryBackup(this).result(request,data.getData());
            return;
        }
        if(request==ImageQuery.PICK){
            if(result==RESULT_OK&&data!=null)ImageQuery.receive(this,data.getData());
            return;
        }
        if(request==ReadText.SAVE){
            String export=pendingText;pendingText=null;
            if(export==null&&result==RESULT_OK)export=ReadText.takePending(this);
            else pendingTextFile().delete();
            if(result==RESULT_OK&&export!=null&&data!=null)ReadText.export(this,data.getData(),export);
            else if(result==RESULT_OK&&export==null)toast("导出内容已失效，请重新提取文字");
            return;
        }
        if(request==44){
            Runnable next=afterWrite,cancel=writeCancelled;afterWrite=writeCancelled=null;
            if(result==RESULT_OK&&next!=null)next.run();
            else if(cancel!=null)cancel.run();
            else toast("已取消本次写入授权");
        }else if(request==DELETE_FOREVER){
            Set<String> keys=new HashSet<>(p.getStringSet(deleteKey(),Collections.emptySet()));
            p.edit().remove(deleteKey()).apply();
            if(result!=RESULT_OK)return;
            images.evictAll();afterRemoval(keys,true);
            if(keys.isEmpty()){readTrash();return;}
            work("正在核对删除结果…",()->{
                Set<String> deleted;
                try{deleted=trashIndex.confirmPermanent(keys);}
                catch(RuntimeException unavailable){toast("暂时无法核对永久删除结果，请稍后刷新回收站");return;}
                if(!deleted.isEmpty()){
                    try{
                        db.removePermanently(deleted);
                        forgetMemberships(deleted);
                    }catch(RuntimeException e){
                        toast("系统删除已完成，部分本地记录未清理");return;
                    }
                }
                toast(deleted.size()==keys.size()?"已永久删除 "+deleted.size()+" 项":
                        "已确认删除 "+deleted.size()+" 项，其余项目请检查系统回收站");
            },this::readTrash);
        }else if(request==45||request==47){
            Set<String> keys=new HashSet<>(p.getStringSet(trashKey(),Collections.emptySet()));
            p.edit().remove(trashKey()).apply();
            if(result!=RESULT_OK)return;
            afterRemoval(keys,request==47);
            if(request==45){
                if(!io.isShutdown())io.execute(()->{
                    try{
                        Set<String> confirmed=Media.trashKeys(this);
                        confirmed.retainAll(keys);
                        db.suspendAnalysis(confirmed);
                        toast(!confirmed.isEmpty()&&confirmed.size()==keys.size()?"已移入 Android 回收站":
                                "回收站已确认 "+confirmed.size()+" / "+keys.size()+" 项，请查看最近删除");
                    }catch(RuntimeException e){toast("暂时无法核对回收站，请在相册中查看");}
                });
                load();
            }else{
                toast("恢复后将自动复用已有索引");
                readTrash();load();
            }
        }
    }
    private void afterRemoval(Set<String> keys,boolean fromTrash){
        // 在关闭大图、修改清单之前记住仍留在屏幕上的邻居。系统回查后再按实际清单校正。
        Timeline.Position position=positionExcept(keys);
        epoch++;trashQuery++;searchPending=false;
        if(viewer!=null)viewer.stop();
        viewer=null;showing=false;selected.clear();
        if(fromTrash){
            tab=1;inTrash=true;
            if(trashItems!=null){trashItems=new ArrayList<>(trashItems);trashItems.removeIf(m->keys.contains(m.key));}
        }else{
            library.removeIf(m->keys.contains(m.key));
            if(similar!=null){similar.refreshSimilar(library);syncSimilarKeys();}
        }
        renderAt(position);
    }
    void reset(){if(showing)viewer.stop();showing=false;selected.clear();navigate(0);load();}
    void fileActions(List<Media> items){
        Sheet s=new Sheet("管理所选文件");
        if(items.stream().noneMatch(m->m.video))
            s.option("select","提取文字与识码","多图合并，复制或导出 TXT",()->new ReadText(this).open(items,""));
        s.option("select","管理标签","追加、删除、替换或合并",()->new Tags(this).edit(items));
        if(items.size()>1&&items.stream().noneMatch(m->m.video))
            s.option("photo","对比选片","同步缩放与标记",()->new Compare(this,new Cleanup(this),items).open());
        s.option("edit","重命名","保留每个文件的原始扩展名",()->rename(items));
        if(albumKind==AlbumKind.VIRTUAL&&p.contains("album:"+category))s.option("albums","从这个虚拟相册移除","保留系统图库中的文件",()->{
            Set<String> keys=new LinkedHashSet<>(p.getStringSet("album:"+category,Collections.emptySet()));
            for(Media m:items)keys.remove(m.key);
            p.edit().putStringSet("album:"+category,keys).apply();navigate(1);
        });
        s.open();
    }
    void rename(List<Media> items){
        if(Build.VERSION.SDK_INT<30){toast("Android 10 暂不支持原地重命名");return;}
        Sheet s=new Sheet(items.size()>1?"批量重命名":"重命名");
        s.box.addView(body(items.size()>1?"按选择顺序在名称后追加 _001、_002 等编号。系统可能自动处理重名。":"输入新名称，无需填写文件扩展名。"));
        EditText name=field("文件名，例如 洛阳旅行","");s.box.addView(name);
        s.confirm("重命名 "+items.size()+" 项",()->{
            String prefix=name.getText().toString().trim();
            if(prefix.isEmpty()||prefix.startsWith(".")||prefix.endsWith(".")||prefix.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>180||prefix.matches("(?s).*[\\\\/:*?\"<>|\\x00-\\x1f\\x7f].*")){toast("请填写有效文件名");return;}
            s.d.dismiss();int[] count={0};
            authorize(items,()->work("正在重命名…",()->{
                for(int i=0;i<items.size();i++){
                    Media m=items.get(i);int at=m.name.lastIndexOf('.');
                    String suffix=at<1?"":m.name.substring(at);
                    String number=items.size()==1?"":String.format(Locale.ROOT,"_%03d",i+1);
                    String target=prefix+number+suffix;
                    if(target.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>255)continue;
                    ContentValues val=new ContentValues();val.put("_display_name",target);
                    // 授权对话框可能停留很久。先逐项复核，再把身份条件带进更新，避免检查后记录又被替换。
                    if(!m.matchesRecord(this,m.size))continue;
                    String where="_id=? AND date_added=? AND _display_name=? AND _size=? AND is_pending=0 AND is_trashed=0";
                    String[] args={m.uri.getLastPathSegment(),Uri.parse(m.key).getFragment(),m.name,Long.toString(m.size)};
                    try{if(getContentResolver().update(m.uri,val,where,args)==1)count[0]++;}catch(RuntimeException ignored){}
                }
            },()->{toast("已重命名 "+count[0]+" / "+items.size()+" 项"+(count[0]==items.size()?"":"，已跳过变化、过长或无法写入的文件"));reset();}));
        });
        s.open();
    }
    void trashActions(LinearLayout row,List<Media> items){
        // 查看器只针对眼前这一项；批量工具栏则必须在点击时重新核对当前选择。
        boolean batch=row==nav;
        row.addView(primary("恢复到原位置",()->{if(batch)withSelection(this::trash);else trash(items);}),weight());
        space(row,10);
        TextView delete=primary("永久删除",()->{if(batch)withSelection(this::confirmDeletion);else confirmDeletion(items);});
        delete.setBackground(bg(0xffad3329,18));row.addView(delete,weight());
    }
    void confirmDeletion(List<Media> items){
        if(!inTrash||items.isEmpty()||Build.VERSION.SDK_INT<30)return;
        List<Media> targets=new ArrayList<>(items);
        for(Media m:targets)if(!m.trashed)return;
        String what=targets.size()==1?"「"+targets.get(0).name+"」":"选中的 "+targets.size()+" 项";
        AlertDialog confirm=new AlertDialog.Builder(this).setTitle("永久删除"+what+"？")
            .setMessage("照片或视频将从设备中永久删除，无法再从最近删除恢复。")
            .setNegativeButton("取消",null).setPositiveButton("永久删除",(d,i)->requestDeletion(targets)).show();
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(warm);
    }
    void requestDeletion(List<Media> items){
        if(!inTrash||items.isEmpty()||Build.VERSION.SDK_INT<30)return;
        List<Media> targets=new ArrayList<>(items);
        Set<String> keys=new LinkedHashSet<>();
        ArrayList<Uri> uris=new ArrayList<>();
        work("正在核对回收站…",()->{
            Media.requireCurrent(this,targets,true);
            for(Media m:targets){keys.add(m.key);uris.add(m.uri);}
        },()->{
            if(!inTrash)return;
            try{
                PendingIntent action=MediaStore.createDeleteRequest(getContentResolver(),uris);
                if(!p.edit().putStringSet(deleteKey(),keys).commit())throw new IllegalStateException("无法记录删除请求");
                startIntentSenderForResult(action.getIntentSender(),DELETE_FOREVER,null,0,0,0);
            }catch(RuntimeException|IntentSender.SendIntentException e){
                p.edit().remove(deleteKey()).apply();
                toast("无法申请永久删除，请尝试分批选择或用系统图库操作");
            }
        });
    }
    void forgetMemberships(Set<String> keys){
        SharedPreferences.Editor edit=p.edit();
        for(String k:keys)edit.remove("fav:"+k);
        for(String album:p.getAll().keySet())if(album.startsWith("album:")){
            Set<String> members=new LinkedHashSet<>(p.getStringSet(album,Collections.emptySet()));
            if(members.removeAll(keys))edit.putStringSet(album,members);
        }
        edit.apply();
    }
    void trash(List<Media> items){trash(items,null,()->{});}
    void trashOriginals(List<Metadata.Replacement> pairs){
        List<Media> originals=new ArrayList<>(),both=new ArrayList<>();
        for(Metadata.Replacement pair:pairs){
            originals.add(pair.original);both.add(pair.original);both.add(pair.copy);
        }
        trash(originals,both,()->{},()->{
            for(Metadata.Replacement pair:pairs)try{pair.verifyBeforeTrash(this);}
            catch(Exception unavailable){throw new IOException("无法确认「"+pair.original.name+"」的原件、副本和整理记录仍完整，已取消整批回收。",unavailable);}
        });
    }
    void trash(List<Media> items,List<Media> group,Runnable proceed){
        trash(items,group,proceed,null);
    }
    private void trash(List<Media> items,List<Media> group,Runnable proceed,Job verifyCopies){
        if(items.isEmpty())return;
        if(Build.VERSION.SDK_INT<30){toast("回收站需要 Android 11 或更高版本");return;}
        boolean restore=inTrash;
        List<Media> targets=new ArrayList<>(items);
        // 清理和对比选片还要复核保留项，避免它已经被其他图库移走后再移除最后一份。
        List<Media> check=group==null?targets:new ArrayList<>(group);
        if(group!=null&&(restore||!new HashSet<>(check).containsAll(targets)))return;
        work(verifyCopies==null?"正在核对所选文件…":"正在核对原件和新副本…",()->{
            if(verifyCopies!=null)verifyCopies.go();
            Media.requireCurrent(this,check,restore);
        },()->{
            if(restore!=inTrash)return;
            ArrayList<Uri> uris=new ArrayList<>();Set<String> keys=new HashSet<>();
            for(Media m:targets){uris.add(m.uri);keys.add(m.key);}
            try{
                PendingIntent action=MediaStore.createTrashRequest(getContentResolver(),uris,!restore);
                if(!p.edit().putStringSet(trashKey(),keys).commit())throw new IllegalStateException("无法记录回收请求");
                startIntentSenderForResult(action.getIntentSender(),restore?47:45,null,0,0,0);
            }catch(RuntimeException|IntentSender.SendIntentException ex){
                p.edit().remove(trashKey()).apply();
                toast("系统未能处理请求，请尝试分批选择或用系统图库操作");return;
            }
            proceed.run();
        });
    }
    void recentlyDeleted(){
        tab=1;inTrash=true;trashItems=null;trashError=null;scrollRow=scrollY=0;hits.clear();render();
        readTrash();
    }
    private void readTrash(){
        int id=++trashQuery;
        io.execute(()->{
            try{
                List<Media> list=Media.list(this,true);
                try{trashIndex.trashChanged(list);}catch(RuntimeException unavailable){/* 核对失败不影响浏览回收站。 */}
                ui.post(()->{
                    if(!inTrash||id!=trashQuery||isDestroyed())return;
                    if(deferRefresh()){refreshDue=true;return;}
                    if(trashError==null&&trashItems!=null&&Media.sameLibrary(trashItems,list))return;
                    Timeline.Position position=capturePosition(Collections.emptyList());
                    trashItems=list;trashError=null;renderAt(position);
                });
            }catch(RuntimeException ex){
                ui.post(()->{
                    if(!inTrash||id!=trashQuery||isDestroyed())return;
                    if(deferRefresh()){refreshDue=true;return;}
                    trashItems=null;trashError="无法读取 Android 回收站，请检查相册权限";render();
                });
            }
        });
    }
    void trashPage(){
        TextView hint=body("仅显示已授权项目，通常保留 30 天。恢复后自动复用已有索引。");
        pad(hint,18,8);root.addView(hint);
        shown=trashItems==null?Collections.emptyList():trashItems;
        if(shown.isEmpty())fill(root,center(trashError!=null?trashError:trashItems==null?"正在读取…":"暂无可见的已删除项目"));
        else buildGrid(false);
    }
    void share(List<Media> items){
        List<Media> targets=new ArrayList<>(items);
        Sheet s=new Sheet("分享 "+items.size()+" 项");
        s.box.addView(body("清理后只分享临时副本。图片转为静态 JPEG，最长边 5120 像素。视频仅保留音视频轨道。画面、声音和可见水印仍会保留。"));
        s.option("select","清除信息后分享","移除标签、GPS、设备等大部分元数据",()->{
            ArrayList<Uri> uris=new ArrayList<>();
            work("准备分享副本…",()->{
                Media.requireCurrent(this,targets,false);
                for(Media m:targets)uris.add(ShareFiles.clean(this,m));
                // 批量转码耗时较长，期间若换了原件，不交付这批来源已无法确认的副本。
                Media.requireCurrent(this,targets,false);
            },()->send(uris));
        });
        s.option("share","分享原件","可能包含位置、姓名等敏感信息",()->{
            ArrayList<Uri> uris=new ArrayList<>();for(Media m:targets)uris.add(m.uri);
            work("正在核对分享原件…",()->Media.requireCurrent(this,targets,false),()->send(uris));
        });s.open();
    }
    void send(ArrayList<Uri> uris){
        if(uris.isEmpty())return;
        try{startActivity(Intent.createChooser(shareIntent(uris),"分享至"));}
        catch(SecurityException denied){toast("分享权限已变化，请刷新后重新选择");}
        catch(RuntimeException unavailable){toast("无法分享，请检查文件和接收应用");}
    }
    private Intent shareIntent(ArrayList<Uri> uris){
        boolean many=uris.size()>1;
        Intent intent=new Intent(many?Intent.ACTION_SEND_MULTIPLE:Intent.ACTION_SEND);
        String kind=getContentResolver().getType(uris.get(0));
        ClipData clips=ClipData.newUri(getContentResolver(),"拾光",uris.get(0));
        for(int i=1;i<uris.size();i++){clips.addItem(new ClipData.Item(uris.get(i)));if(!Objects.equals(kind,getContentResolver().getType(uris.get(i))))kind="*/*";}
        intent.setType(kind==null?"*/*":kind);intent.setClipData(clips);intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(many)intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris);else intent.putExtra(Intent.EXTRA_STREAM,uris.get(0));
        return intent;
    }
}
