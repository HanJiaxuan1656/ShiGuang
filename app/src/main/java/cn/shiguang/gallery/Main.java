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
import java.util.*;
import java.util.concurrent.*;
import static cn.shiguang.gallery.Media.*;

public class Main extends Ui {
    static volatile boolean visible,changingFiles;
    SharedPreferences p;
    Media.Store db;
    List<Media> library=new ArrayList<>(),shown=new ArrayList<>();
    final Set<Media> selected=new LinkedHashSet<>();
    final Map<Media,Search.Hit> hits=new HashMap<>();
    Set<String> subset;
    int tab,filter,span,queryId,scrollY,scrollRow;
    volatile int epoch;
    String category="",query="";
    boolean loaded,busy,showing=false;
    ListView grid;
    LinearLayout toolbar,nav;
    TextView progress;
    TextView trigger;
    EditText input;
    Viewer viewer;
    Runnable afterWrite,delayed;
    final ExecutorService scan=Executors.newSingleThreadExecutor();
    final Runnable tick=new Runnable(){
        public void run(){
            if(progress!=null&&tab==3&&!showing){
                progress.setText(Indexer.status.isEmpty()?p.getString("last","本机离线运行"):Indexer.status);
                if(trigger!=null)trigger.setText(Indexer.active?"暂停分析":"开始 / 继续分析");
            }
            ui.postDelayed(this,900);
        }
    };
    public void onCreate(Bundle b){
        super.onCreate(b);p=getSharedPreferences("sg",0);db=Media.Store.get(this);
        Updates.startup(this);
        span=p.getInt("span",3);ui.post(tick);ShareFiles.sweep(this);render();
    }
    void updateScreen(){startActivity(new Intent(this,UpdateActivity.class));}
    boolean has(String name){return checkSelfPermission("android.permission."+name)==PackageManager.PERMISSION_GRANTED;}
    boolean access(){return Build.VERSION.SDK_INT>=33?has("READ_MEDIA_IMAGES")||has("READ_MEDIA_VIDEO")||has("READ_MEDIA_VISUAL_USER_SELECTED"):has("READ_EXTERNAL_STORAGE");}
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
            if(!access())toast("可在系统设置中授予照片与视频权限");
            if(code==7)toast(has("ACCESS_MEDIA_LOCATION")?"已获授权，请再次编辑":"未获原件权限，仍可使用仅本机编辑");
            load();
        }
    }
    public void onConfigurationChanged(Configuration c){super.onConfigurationChanged(c);colors();if(!showing)root.post(this::render);}
    protected void onResume(){
        super.onResume();visible=true;if(busy||afterWrite!=null)return;
        if(!access()){if(showing)viewer.stop();showing=false;library.clear();selected.clear();images.evictAll();render();}
        else if(!loaded||!showing&&selected.isEmpty()&&tab==0&&subset==null)load();
    }
    protected void onPause(){visible=false;super.onPause();if(viewer!=null&&viewer.video!=null)viewer.video.pause();}
    protected void onDestroy(){epoch++;scan.shutdownNow();if(viewer!=null)viewer.stop();super.onDestroy();}
    void load(){
        if(!access()){render();return;}
        int token=++epoch;
        io.execute(()->{
            List<Media> list;
            try{list=Media.list(this);}catch(Exception e){toast("媒体库读取失败，请检查权限后重试");return;}
            ui.post(()->{
                if(token!=epoch||isDestroyed())return;
                if(grid!=null)remember();
                loaded=true;library=list;selected.clear();if(!showing)render();
                if(scan.isShutdown())return;
                scan.execute(()->{
                    boolean full=has("ACCESS_MEDIA_LOCATION");int updates=0;
                    for(Media m:list){
                        if(token!=epoch||isDestroyed())return;
                        if(m.meta.optBoolean("local")||m.str("stamp").equals(m.stamp()+(full?"*":"")))continue;
                        try{
                            org.json.JSONObject q=Metadata.scan(this,m,full);
                            if(token!=epoch)return;
                            m.meta=q;db.save(m);updates++;
                        }catch(Exception ignored){}
                    }
                    if(updates>0)ui.post(()->{
                        if(token==epoch&&!showing&&tab==0&&selected.isEmpty()){sort(library);remember();render();}
                    });
                });
            });
        });
    }
    void remember(){
        if(grid!=null){scrollRow=grid.getFirstVisiblePosition();scrollY=grid.getChildCount()==0?0:grid.getChildAt(0).getTop();}
    }
    void navigate(int page){
        selected.clear();category="";subset=null;query="";hits.clear();tab=page;filter=0;scrollY=scrollRow=0;
        hideKeyboard();render();
    }
    void album(String title,Collection<Media> items){
        category=title;subset=new HashSet<>();for(Media m:items)subset.add(m.key);
        filter=0;scrollY=scrollRow=0;render();
    }
    void hideKeyboard(){getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(),0);}
    @Override public void onBackPressed(){
        if(showing)viewer.close();
        else if(!selected.isEmpty()){selected.clear();refreshSelection();}
        else if(subset!=null)navigate(tab);
        else if(tab!=0)navigate(0);
        else super.onBackPressed();
    }
    void render(){
        if(isDestroyed())return;
        queryId++;if(delayed!=null)ui.removeCallbacks(delayed);
        root.removeAllViews();window(false);grid=null;input=null;progress=null;
        if(!access()){
            LinearLayout l=col();l.setGravity(Gravity.CENTER_HORIZONTAL|Gravity.CENTER_VERTICAL);pad(l,30,22);
            ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.logo);l.addView(logo,dp(82),dp(82));space(l,20);
            l.addView(txt("拾光",32,ink,true),WRAP,WRAP);space(l,14);
            TextView desc=body("浏览手机里的照片和视频，给回忆加上标签。画面、文字和对白都在本机分析。");desc.setGravity(Gravity.CENTER);l.addView(desc);
            space(l,32);l.addView(primary("选择可访问的照片和视频",this::grant));space(l,12);
            l.addView(pill("打开应用权限设置",false,this::settings),WRAP,WRAP);space(l,24);
            TextView note=txt("编辑原件时需要读取原始位置权限\n不会上传照片，也不会自动修改文件",12,muted,false);note.setGravity(Gravity.CENTER);l.addView(note);
            space(l,12);l.addView(pill("应用更新",false,this::updateScreen),WRAP,WRAP);
            fill(root,l);return;
        }
        toolbar=row();toolbar.setMinimumHeight(dp(64));toolbar.setPadding(dp(18),dp(8),dp(8),dp(5));root.addView(toolbar);
        nav=row();nav.setBackgroundColor(surface);pad(nav,4,5);bars();
        if(subset!=null||tab==0)timeline();
        else if(tab==2)search();
        else {
            ScrollView sc=new ScrollView(this);LinearLayout l=col();pad(l,18,4);sc.addView(l);fill(root,sc);
            if(tab==1)new CollectionsPage(this).albums(l);else tools(l);
        }
        root.addView(nav);
    }
    void settings(){startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));}
    void bars(){
        toolbar.removeAllViews();nav.removeAllViews();
        if(!selected.isEmpty()){
            toolbar.addView(icon("close","取消选择",ink,()->{selected.clear();refreshSelection();}));
            toolbar.addView(txt("已选 "+selected.size()+" 项",20,ink,true),weight());
            boolean all=selected.containsAll(shown);
            toolbar.addView(pill(all?"全不选":"全选",false,()->{selected.clear();if(!all)selected.addAll(shown);refreshSelection();}));
            toolbar.addView(icon("more","文件操作",ink,()->fileActions(new ArrayList<>(selected))));
            List<Media> picks=new ArrayList<>(selected);
            nav.addView(action("share","分享",ink,()->share(picks)),weight());
            nav.addView(action("edit","编辑信息",accent,()->new Editor(this,picks).open()),weight());
            nav.addView(action("albums","加入相册",ink,()->new CollectionsPage(this).add(picks)),weight());
            nav.addView(action("trash","回收站",ink,()->trash(picks)),weight());return;
        }
        if(subset!=null)toolbar.addView(icon("back","返回",ink,()->navigate(tab)));
        else if(tab==0){
            ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.logo);toolbar.addView(logo,dp(33),dp(33));space(toolbar,10);
        }
        TextView title=txt(subset!=null?category:new String[]{"拾光","相册","搜索","工具"}[tab],subset!=null?21:27,ink,true);
        title.setSingleLine();title.setEllipsize(TextUtils.TruncateAt.END);toolbar.addView(title,weight());
        if(subset!=null||tab==0){
            toolbar.addView(icon("search","搜索",ink,()->navigate(2)));
            toolbar.addView(icon("select","多选",ink,()->{if(!shown.isEmpty())toggle(shown.get(0));else toast("暂无可选媒体");}));
            toolbar.addView(icon("filter","显示选项",ink,this::options));
        }else if(tab==1)toolbar.addView(icon("plus","新建相册",ink,()->new CollectionsPage(this).create()));
        else if(tab==2)toolbar.addView(pill("索引管理",false,()->navigate(3)));
        else toolbar.addView(icon("info","关于拾光",ink,this::about));
        String[] icons={"photo","albums","search","tools"},labels={"照片","相册","搜索","工具"};
        for(int i=0;i<4;i++){final int index=i;
            LinearLayout b=action(icons[i],labels[i],i==tab?accent:muted,()->navigate(index));
            if(i==tab)b.getChildAt(0).setBackground(bg(tint,15));nav.addView(b,weight());}
    }
    void options(){
        Sheet s=new Sheet("浏览方式");
        for(int v:new int[]{2,3,4,5})s.option("tools",v+" 列"+(v==span?"  ✓":""),"",()->{span=v;p.edit().putInt("span",v).apply();scrollRow=0;render();});
        s.option("albums","刷新媒体库","重新读取系统图库",this::load);
        s.option("select","管理可见范围","授权更多照片或视频",this::grant);s.open();
    }
    void toggle(Media m){if(!selected.add(m))selected.remove(m);refreshSelection();}
    void refreshSelection(){bars();if(grid!=null)((BaseAdapter)grid.getAdapter()).notifyDataSetChanged();}
    void timeline(){
        shown=new ArrayList<>();int pictures=0,videos=0;
        for(Media m:library){
            if(subset!=null&&!subset.contains(m.key))continue;
            if(m.video)videos++;else pictures++;
            if(filter==1&&m.video||filter==2&&!m.video||filter==3&&!m.motion()||filter==4&&!fav(m))continue;shown.add(m);
        }
        hits.clear();
        HorizontalScrollView hs=new HorizontalScrollView(this);hs.setHorizontalScrollBarEnabled(false);
        LinearLayout l=row();pad(l,16,6);hs.addView(l);
        String[] labels={"全部","照片 "+pictures,"视频 "+videos,"动态","收藏"};
        for(int i=0;i<labels.length;i++){int f=i;l.addView(pill(labels[i],i==filter,()->{filter=f;scrollRow=scrollY=0;render();}));space(l,7);}
        root.addView(hs);
        if(!loaded){fill(root,center("正在读取本机媒体…"));return;}
        if(shown.isEmpty()){
            LinearLayout empty=col();empty.setGravity(Gravity.CENTER);pad(empty,28,12);
            empty.addView(center(filter==3?"暂未发现可识别的动态照片":"这里还没有内容"),MATCH,dp(75));
            if(library.isEmpty())empty.addView(pill("允许访问更多照片",true,this::grant),WRAP,WRAP);fill(root,empty);return;
        }
        buildGrid(true);
    }
    TextView center(String s){TextView t=body(s);t.setGravity(Gravity.CENTER);return t;}
    boolean fav(Media m){return p.getBoolean("fav:"+m.key,false);}
    void buildGrid(boolean groups){
        grid=new ListView(this);grid.setDivider(null);grid.setSelector(new ColorDrawable(0));grid.setVerticalScrollBarEnabled(false);grid.setFastScrollEnabled(shown.size()>80);
        grid.setPadding(dp(3),0,dp(3),dp(12));grid.setAdapter(new Tiles(groups));fill(tab==2&&subset==null?results:root,grid);grid.setSelectionFromTop(scrollRow,scrollY);
    }
    class Tiles extends BaseAdapter {
        List<int[]> rows=new ArrayList<>();
        Tiles(boolean groups){
            for(int i=0;i<shown.size();){
                int j=i+1;
                if(groups){
                    String day=fmt(shown.get(i).date(),"yyyyMMdd");
                    while(j<shown.size()&&fmt(shown.get(j).date(),"yyyyMMdd").equals(day))j++;
                    rows.add(new int[]{i,j,1});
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
            int[] range=rows.get(pos);LinearLayout row=row();int i=range[0],j=range[1];Media m=shown.get(i);
            if(range[2]==1){
                row.setPadding(dp(14),dp(7),dp(4),dp(3));
                boolean year=fmt(m.date(),"yyyy").equals(fmt(System.currentTimeMillis(),"yyyy"));
                row.addView(txt(fmt(m.date(),year?"M月d日":"yyyy年M月d日"),17,ink,true));
                space(row,8);String where="";
                for(int n=i;n<j;n++)if(!shown.get(n).place().isEmpty()){where="  ·  "+shown.get(n).place();break;}
                TextView caption=txt(fmt(m.date(),"EEE")+where,12,muted,false);caption.setSingleLine();caption.setEllipsize(TextUtils.TruncateAt.END);row.addView(caption,weight());
                List<Media> group=shown.subList(i,j);boolean picked=selected.containsAll(group);
                row.addView(icon(picked?"check":"select","选择这一天",picked?accent:muted,()->{if(picked)selected.removeAll(group);else selected.addAll(group);refreshSelection();}));
                return row;
            }
            int size=(Math.max(parent.getWidth(),width()-dp(6)))/span;
            for(int n=i;n<i+span;n++){
                if(n>=j){row.addView(new Space(Main.this),new LinearLayout.LayoutParams(0,size,1));continue;}
                Media item=shown.get(n);
                FrameLayout box=new FrameLayout(Main.this);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,size-dp(3),1);lp.setMargins(dp(1.5f),dp(1.5f),dp(1.5f),dp(1.5f));row.addView(box,lp);
                box.setBackground(bg(faint,5));box.setClipToOutline(true);
                ImageView img=new ImageView(Main.this);img.setContentDescription(item.name);box.addView(img,MATCH,MATCH);thumb(item,img);
                boolean chosen=selected.contains(item);
                if(chosen){img.setAlpha(.64f);box.setBackground(bg(accent,6));pad(box,3,3);}
                if(!selected.isEmpty()){
                    View badge=glyph(chosen?"check":" ",15,Color.WHITE);
                    if(!chosen)badge=new View(Main.this);
                    GradientDrawable circle=bg(chosen?0xff087465:0x46000000,13);circle.setStroke(dp(1.5f),Color.WHITE);badge.setBackground(circle);
                    FrameLayout.LayoutParams par=new FrameLayout.LayoutParams(dp(23),dp(23),Gravity.END|Gravity.TOP);
                    par.setMargins(0,dp(6),dp(6),0);box.addView(badge,par);
                }else if(fav(item)){
                    View heart=glyph("heart",16,Color.WHITE);box.addView(heart,new FrameLayout.LayoutParams(dp(32),dp(32),Gravity.END|Gravity.TOP));
                }
                String label=item.video?"▶ "+duration(item.duration):item.motion()?"◉ 动态":"";
                Search.Hit hit=hits.get(item);if(hit!=null)label=hit.why+(item.video?" "+duration(hit.ms):"");
                if(!label.isEmpty()){
                    TextView badge=txt(label,11,Color.WHITE,true);badge.setSingleLine();pad(badge,6,6);
                    badge.setShadowLayer(4,0,1,Color.BLACK);badge.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0,0x91000000}));
                    box.addView(badge,new FrameLayout.LayoutParams(MATCH,WRAP,Gravity.BOTTOM));
                }
                click(box,()->{if(!selected.isEmpty())toggle(item);else{remember();hideKeyboard();viewer=new Viewer(Main.this);viewer.show(item);}});
                box.setOnLongClickListener(v->{toggle(item);return true;});
            }return row;
        }
    }
    LinearLayout results;
    void search(){
        LinearLayout l=row();l.setBackground(bg(faint,20));space(l,14);l.addView(glyph("search",21,muted));
        input=field("标签、地点，或描述一幅画面",query);input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);input.setSelection(query.length());
        input.setOnEditorActionListener((v,a,e)->{hideKeyboard();runSearch(true);return true;});
        l.addView(input,weight());l.addView(icon("close","清空",muted,()->{input.setText("");input.requestFocus();}));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(MATCH,WRAP);lp.setMargins(dp(17),dp(6),dp(17),dp(8));root.addView(l,lp);
        results=col();fill(root,results);
        input.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void afterTextChanged(Editable e){}
            public void onTextChanged(CharSequence s,int start,int before,int count){
                query=s.toString().trim();selected.clear();bars();scrollRow=scrollY=0;runSearch(false);
            }
        });
        runSearch(!query.isEmpty());
    }
    void runSearch(boolean now){
        int id=++queryId;
        if(delayed!=null)ui.removeCallbacks(delayed);
        results.removeAllViews();hits.clear();grid=null;
        if(query.isEmpty()){
            ScrollView sc=new ScrollView(this);LinearLayout l=col();pad(l,18,0);sc.addView(l);fill(results,sc);
            section(l,"我的标签");Map<String,Integer> tags=new LinkedHashMap<>();
            for(Media m:library)for(String t:split(m.tags()))tags.put(t,tags.getOrDefault(t,0)+1);
            if(tags.isEmpty())l.addView(body("长按照片或视频，选择「编辑信息」即可批量加标签。"));
            else{
                LinearLayout r=null;int n=0;
                for(Map.Entry<String,Integer> e:tags.entrySet()){
                    if(n++%3==0){r=row();space(l,6);l.addView(r);}String k=e.getKey();
                    r.addView(pill(k+" · "+e.getValue(),true,()->input.setText(k)),weight());space(r,5);
                }
            }
            section(l,"试试搜索");for(String example:new String[]{"穿着汉服的女生","海边的日落","朋友一起吃火锅"})
                l.addView(menu("search",example,"",()->input.setText(example)));
            l.addView(menu("spark","建立本地索引","开启画面、文字、人物与对白检索",()->navigate(3)));return;
        }
        String term=query;List<Media> pool=new ArrayList<>(library);
        results.addView(center("正在本机查找…"));
        delayed=()->searchThread.execute(()->{
            Search answer=new Search(this,pool);
            try{answer.find(term,null);}catch(Throwable e){answer.hint="画面查询失败，已保留文字结果";}
            ui.post(()->{if(queryId!=id||showing||isDestroyed())return;displayResults(answer);});
        });
        ui.postDelayed(delayed,now?0:380);
    }
    void displayResults(Search answer){
        results.removeAllViews();hits.clear();hits.putAll(answer.matches);shown=answer.sorted();
        String text=answer.hint.isEmpty()?"共 "+shown.size()+" 项  ·  按匹配程度排列":answer.hint;
        TextView msg=txt(text,13,muted,false);pad(msg,18,9);results.addView(msg);
        if(!shown.isEmpty())buildGrid(false);
        else{results.addView(center("没有找到匹配项"));results.addView(pill("检查本地索引",true,()->navigate(3)),WRAP,WRAP);}
    }
    void tools(LinearLayout l){
        Updates.Release release=Updates.pending(this);
        l.addView(menu("next","应用更新",release==null?"当前 "+Updates.current(this)+"  ·  "+Updates.MODES[Updates.mode(this)]:"发现新版本 "+release.version,this::updateScreen));
        LinearLayout panel=col();panel.setBackground(bg(tint,22));pad(panel,17,14);
        panel.addView(txt("本地智能索引",19,accent,true));space(panel,5);progress=body(Indexer.status.isEmpty()?p.getString("last","离线运行 · 模型已内置"):Indexer.status);panel.addView(progress);
        for(int i=0;i<4;i++){
            int idx=i;String kind=Indexer.KINDS[i];boolean on=p.getBoolean("enable"+kind,i==0);
            CheckBox ck=new CheckBox(this);ck.setTextColor(ink);ck.setTextSize(15);ck.setChecked(on);ck.setMinHeight(dp(44));ck.setText("  "+Indexer.LABELS[i]);
            ck.setOnCheckedChangeListener((btn,v)->p.edit().putBoolean("enable"+kind,v).apply());panel.addView(ck);
            List<Media> items=library;
            io.execute(()->{
                Map<String,String> done=db.done(kind);int completed=0,total=0;
                for(Media m:items){if(idx==3&&!m.video)continue;total++;if(m.stamp().equals(done.get(m.key)))completed++;}
                String title="  "+Indexer.LABELS[idx]+"     "+completed+" / "+total;
                ui.post(()->ck.setText(title));
            });
        }
        CheckBox charge=new CheckBox(this);charge.setText("  仅在充电时分析");charge.setTextColor(muted);charge.setChecked(p.getBoolean("charge",false));
        charge.setOnCheckedChangeListener((v,a)->p.edit().putBoolean("charge",a).apply());panel.addView(charge);
        space(panel,10);
        trigger=primary(Indexer.active?"暂停分析":"开始 / 继续分析",()->{
            if(Indexer.active){Indexer.stop=true;toast("保存进度后暂停");}
            else {
                if(Build.VERSION.SDK_INT>=33&&!has("POST_NOTIFICATIONS"))requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},9);
                try{startForegroundService(new Intent(this,Indexer.class));}catch(Exception ex){toast("请在前台重试");}
            }
            ui.postDelayed(()->{if(tab==3&&!showing)render();},650);
        });
        panel.addView(trigger);l.addView(panel);
        l.addView(body("勾选的项目将在下一轮分析时生效。分析视频可能耗时较长。完成后刷新本页可查看计数。"));
        section(l,"管理");
        l.addView(menu("albums","刷新媒体库",library.size()+" 个本机项目",()->{navigate(0);load();}));
        l.addView(menu("edit","批量编辑","回到时间线，长按第一张后继续多选",()->navigate(0)));
        l.addView(menu("info","原件备份","覆盖前保留原件，可撤销或另存恢复",this::history));
        l.addView(menu("select","相册与位置权限","更改可见范围或允许读取原件",this::grant));
        l.addView(menu("trash","清除分析结果","删除本地向量、人脸、自动分组命名和文字索引，保留原件",()->{
            if(Indexer.active){toast("请先暂停分析");return;}
            new AlertDialog.Builder(this).setTitle("清除所有本地分析结果？").setMessage("下次使用智能搜索需要重新分析。").setNegativeButton("取消",null).setPositiveButton("清除",(d,i)->{
                db.getWritableDatabase().delete("features",null,null);db.getWritableDatabase().delete("done",null,null);
                SharedPreferences.Editor cleanup=p.edit();
                for(String k:p.getAll().keySet())if(k.startsWith("person:"))cleanup.remove(k);
                cleanup.apply();Indexer.status="索引已清除";render();
            }).show();
        }));
        l.addView(menu("info","关于拾光",Updates.current(this)+"   ·   本地分析",this::about));
    }
    void about(){
        try(BufferedReader br=new BufferedReader(new InputStreamReader(getAssets().open("NOTICE.txt"),"UTF-8"))){
            StringBuilder t=new StringBuilder();String a;while((a=br.readLine())!=null)t.append(a).append('\n');showText("拾光 "+Updates.current(this),t.toString());
        }catch(Exception e){showText("拾光","本地图库 · "+Updates.current(this));}
    }
    interface Job {void go()throws Exception;}
    void work(String title,Job job,Runnable next){
        if(busy){toast("请等待上次操作完成");return;}
        busy=true;changingFiles=true;
        ProgressDialog dlg=new ProgressDialog(this);dlg.setMessage(title);dlg.setCancelable(false);dlg.show();
        io.execute(()->{
            String error="";
            try{job.go();}catch(Throwable e){error=e.getMessage()==null?"操作失败，请检查权限和可用空间":e.getMessage();}
            changingFiles=false;
            final String message=error;
            ui.post(()->{
                busy=false;if(isDestroyed())return;
                dlg.dismiss();if(message.isEmpty())next.run();else showText("操作未完成",message);
            });
        });
    }
    boolean original(){
        if(has("ACCESS_MEDIA_LOCATION"))return true;
        requestPermissions(new String[]{Manifest.permission.ACCESS_MEDIA_LOCATION},7);return false;
    }
    void authorize(List<Media> items,Runnable task){
        if(Build.VERSION.SDK_INT<30){toast("Android 10 请使用另存新图");return;}
        ArrayList<Uri> uris=new ArrayList<>();for(Media m:items)uris.add(m.uri);
        try{
            PendingIntent pi=MediaStore.createWriteRequest(getContentResolver(),uris);afterWrite=task;
            startIntentSenderForResult(pi.getIntentSender(),44,null,0,0,0);
        }catch(Exception e){afterWrite=null;toast("无法申请写入，请尝试另存或分批选择");}
    }
    public void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==46&&result==RESULT_OK&&data!=null&&exportFile!=null){
            File src=exportFile;
            work("导出备份",()->{try(InputStream in=new FileInputStream(src);OutputStream out=getContentResolver().openOutputStream(data.getData())){Metadata.copy(in,out);}},()->toast("已导出备份"));
        }else if(request==44){
            Runnable next=afterWrite;afterWrite=null;
            if(result==RESULT_OK&&next!=null)next.run();else toast("已取消，没有改动原件");
        }else if(request==45&&result==RESULT_OK)reset();
    }
    void reset(){if(showing)viewer.stop();showing=false;selected.clear();navigate(0);load();}
    void fileActions(List<Media> items){
        Sheet s=new Sheet("管理所选文件");
        s.option("edit","重命名","保留每个文件的原始扩展名",()->rename(items));
        if(subset!=null&&p.contains("album:"+category))s.option("albums","从这个虚拟相册移除","保留系统图库中的文件",()->{
            Set<String> keys=new LinkedHashSet<>(p.getStringSet("album:"+category,Collections.emptySet()));
            for(Media m:items)keys.remove(m.key);
            p.edit().putStringSet("album:"+category,keys).apply();navigate(1);
        });
        s.open();
    }
    void rename(List<Media> items){
        Sheet s=new Sheet(items.size()>1?"批量重命名":"重命名");
        s.box.addView(body(items.size()>1?"按选择顺序在名称后追加 _001、_002 等编号。系统可能自动处理重名。":"输入新名称，无需填写文件扩展名。"));
        EditText name=field("文件名，例如 洛阳旅行","");s.box.addView(name);
        s.confirm("重命名 "+items.size()+" 项",()->{
            String prefix=name.getText().toString().trim();
            if(prefix.isEmpty()||prefix.startsWith(".")||prefix.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>180||prefix.matches(".*[\\\\/:*?\"<>|].*")){toast("请填写有效文件名");return;}
            s.d.dismiss();int[] count={0};
            authorize(items,()->work("正在重命名…",()->{
                for(int i=0;i<items.size();i++){
                    Media m=items.get(i);int at=m.name.lastIndexOf('.');
                    String suffix=at<1?"":m.name.substring(at);
                    String number=items.size()==1?"":String.format(Locale.ROOT,"_%03d",i+1);
                    ContentValues val=new ContentValues();val.put("_display_name",prefix+number+suffix);
                    try{if(getContentResolver().update(m.uri,val,null,null)>0)count[0]++;}catch(RuntimeException ignored){}
                }
            },()->{toast("已重命名 "+count[0]+" / "+items.size()+" 项");reset();}));
        });
        s.open();
    }
    void trash(List<Media> items){
        if(Build.VERSION.SDK_INT<30){toast("请在系统图库中操作回收站");return;}
        ArrayList<Uri> uris=new ArrayList<>();for(Media m:items)uris.add(m.uri);
        try{startIntentSenderForResult(MediaStore.createTrashRequest(getContentResolver(),uris,true).getIntentSender(),45,null,0,0,0);}
        catch(Exception ex){toast("请在系统图库中操作回收站");}
    }
    void history(){
        SharedPreferences records=getSharedPreferences("history",0);Sheet s=new Sheet("原件备份");
        File[] files=Metadata.backupDir(this).listFiles((dir,n)->n.endsWith(".bak"));
        if(files==null||files.length==0)s.box.addView(body("覆盖文件后，可在这里恢复原件。"));
        else{
            Arrays.sort(files,(a,b)->Long.compare(b.lastModified(),a.lastModified()));
            for(File f:files){
                String id=f.getName();org.json.JSONObject rec=json(records.getString(id,"{}"));
                String name=rec.optString("name",id);
                s.option("photo",name,fmt(f.lastModified(),"M月d日 HH:mm")+"  ·  "+size(f.length()),()->{
                    Media current=null;for(Media m:library)if(m.key.equals(rec.optString("key")))current=m;
                    final Media m=current;Sheet choice=new Sheet("恢复原件");
                    if(m!=null)choice.option("edit","撤销此次覆盖","文件若已再次改动将停止恢复",()->{if(original())authorize(Collections.singletonList(m),()->work("恢复中",()->Metadata.restore(this,m,id,rec,false),this::reset));});
                    if(m!=null)choice.option("albums","恢复为新文件","原文件不变",()->work("恢复中",()->Metadata.restore(this,m,id,rec,true),this::reset));
                    choice.option("share","导出原始备份","选择其他位置保存原文件",()->exportBackup(f,name));
                    choice.option("trash","删除这份备份","只删除拾光中的备份",()->new AlertDialog.Builder(this).setTitle("永久删除这份备份？").setNegativeButton("取消",null).setPositiveButton("删除",(d,i)->{if(f.delete())records.edit().remove(id).apply();}).show());
                    choice.open();
                });
            }
        }
        s.open();
    }
    File exportFile;
    void exportBackup(File file,String name){
        exportFile=file;
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,name),46);
    }
    void share(List<Media> items){
        Sheet s=new Sheet("分享 "+items.size()+" 项");
        s.box.addView(body("清理后只分享临时副本。图片转为静态 JPEG，最长边 5120 像素。视频仅保留音视频轨道。画面、声音和可见水印仍会保留。"));
        s.option("select","清除信息后分享","移除标签、GPS、设备等大部分元数据",()->{
            ArrayList<Uri> uris=new ArrayList<>();
            work("准备分享副本…",()->{for(Media m:items)uris.add(ShareFiles.clean(this,m));},()->send(uris));
        });
        s.option("share","分享原件","可能包含位置、姓名等敏感信息",()->{
            ArrayList<Uri> uris=new ArrayList<>();for(Media m:items)uris.add(m.uri);send(uris);
        });s.open();
    }
    void send(ArrayList<Uri> uris){
        boolean many=uris.size()>1;
        Intent intent=new Intent(many?Intent.ACTION_SEND_MULTIPLE:Intent.ACTION_SEND);
        String kind=getContentResolver().getType(uris.get(0));
        ClipData clips=ClipData.newUri(getContentResolver(),"拾光",uris.get(0));
        for(int i=1;i<uris.size();i++){clips.addItem(new ClipData.Item(uris.get(i)));if(!Objects.equals(kind,getContentResolver().getType(uris.get(i))))kind="*/*";}
        intent.setType(kind==null?"*/*":kind);intent.setClipData(clips);intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(many)intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris);else intent.putExtra(Intent.EXTRA_STREAM,uris.get(0));
        try{startActivity(Intent.createChooser(intent,"分享至"));}catch(Exception e){toast("没有找到支持分享的应用");}
    }
}
