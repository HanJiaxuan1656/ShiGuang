package cn.shiguang.gallery;

import android.app.AlertDialog;
import android.widget.*;
import org.json.*;
import java.time.*;
import java.util.*;
import static cn.shiguang.gallery.Media.*;

/** 智能相册保存结构化条件而不是媒体 ID。打开时用当前可见图库实时计算，不移动系统文件。 */
final class SmartAlbums {
    static final String PREFIX="smart:";
    static final String[] TYPES={"全部媒体","照片","视频","动态照片","截图"},
            SOURCES={"所有来源","相机","微信","截图","下载"},
            DAYS={"不限保存时间","最近 7 天保存","最近 30 天保存","最近 90 天保存"},
            TAGS={"不限标签","无标签","有标签"},
            SIZES={"不限大小","大于 100 MB","大于 1 GB"};
    private static final int[] WINDOWS={0,7,30,90};
    final Main a;
    SmartAlbums(Main a){this.a=a;}
    static final class Rule {
        final int type,source,days,tags,size;
        final boolean missing,favorite;
        Rule(int type,int source,int days,int tags,int size,boolean missing,boolean favorite){
            this.type=type;this.source=source;this.days=days;this.tags=tags;this.size=size;this.missing=missing;this.favorite=favorite;
        }
        JSONObject encode(){
            JSONObject j=new JSONObject();put(j,"type",type);put(j,"source",source);put(j,"days",days);
            put(j,"tags",tags);put(j,"size",size);put(j,"missing",missing);put(j,"favorite",favorite);return j;
        }
        static Rule decode(JSONObject j)throws JSONException{
            return new Rule(index(j,"type",TYPES),index(j,"source",SOURCES),index(j,"days",DAYS),
                    index(j,"tags",TAGS),index(j,"size",SIZES),j.getBoolean("missing"),j.getBoolean("favorite"));
        }
        private static int index(JSONObject j,String key,String[] list)throws JSONException{
            Object v=j.get(key);if(!(v instanceof Integer)||(int)v<0||(int)v>=list.length)throw new JSONException("无效智能相册条件");
            return (int)v;
        }
        long since(long now){
            ZoneId zone=ZoneId.systemDefault();
            return days==0?Long.MIN_VALUE:Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
                    .minusDays(WINDOWS[days]-1).atStartOfDay(zone).toInstant().toEpochMilli();
        }
        boolean matches(Main a,Media m,long now,long since){
            if(m.trashed||type==1&&m.video||type==2&&!m.video||type==3&&!m.motion()||type==4&&!SearchFilters.screenshot(m))return false;
            if(days!=0&&(m.added<since||m.added>now))return false;
            if(tags!=0&&(m.tags().trim().isEmpty()!=(tags==1)))return false;
            if(size==1&&m.size<=100L*1024*1024||size==2&&m.size<=1024L*1024*1024)return false;
            if(missing&&!TimeRepair.missing(m)||favorite&&!a.fav(m))return false;
            if(source==0)return true;
            if(source==2)return wechat(m);
            if(source==3)return SearchFilters.screenshot(m);
            String path=sourcePath(m);
            return source==1?segment(path,"camera")||segment(path,"相机"):segment(path,"download")||segment(path,"downloads")||segment(path,"下载");
        }
        String summary(){
            return String.join(" · ",TYPES[type],SOURCES[source],DAYS[days],TAGS[tags],SIZES[size])+
                    (missing?" · 缺少拍摄时间":"")+(favorite?" · 仅收藏":"");
        }
    }
    private static String sourcePath(Media m){return "/"+(m.movedPath==null?path(m):m.movedPath).toLowerCase(Locale.ROOT)+"/";}
    private static boolean segment(String path,String name){return path.contains("/"+name+"/");}
    static boolean wechat(Media m){
        String path=sourcePath(m);
        return segment(path,"wechat")||segment(path,"micromsg")||segment(path,"com.tencent.mm")||segment(path,"微信")||segment(path,"weixin");
    }
    static String path(Media m){return m.relativePath==null||m.relativePath.isEmpty()?Objects.toString(m.dir,"其他"):m.relativePath;}
    static String volume(Media m){return m.uri==null||m.uri.getPathSegments().isEmpty()?"未知存储":m.uri.getPathSegments().get(0);}
    static String folder(Media m){return volume(m)+"\n"+path(m);}
    void folders(){
        Map<String,Integer> counts=new TreeMap<>();
        for(Media m:a.library)counts.put(folder(m),counts.getOrDefault(folder(m),0)+1);
        if(counts.isEmpty()){a.showText("系统文件夹","当前授权范围内没有照片或视频。");return;}
        List<String> keys=new ArrayList<>(counts.keySet()),labels=new ArrayList<>();
        for(String key:keys){String[] pair=key.split("\n",2);labels.add(pair[1]+" · "+counts.get(key)+" 项\n"+pair[0]);}
        new AlertDialog.Builder(a).setTitle("系统文件夹 · 按实际存储路径")
                .setAdapter(new ArrayAdapter<>(a,android.R.layout.simple_list_item_1,labels),(d,i)->{
                    a.folderKey=keys.get(i);a.album(a.folderKey.split("\n",2)[1],Collections.emptyList(),Main.AlbumKind.FOLDER);
                }).setNegativeButton("关闭",null).show();
    }
    void open(){
        Ui.Sheet s=a.new Sheet("智能相册");
        s.option("plus","新建智能相册","多条条件同时满足，打开时自动更新",()->form(null,null));
        a.section(s.box,"快速查看 · 不保存规则");
        option(s,"最近 30 天保存的微信图片",new Rule(1,2,2,0,0,false,false));
        option(s,"没有标签的照片",new Rule(1,0,0,1,0,false,false));
        option(s,"大于 100 MB 的视频",new Rule(2,0,0,0,1,false,false));
        option(s,"缺少拍摄时间的照片",new Rule(1,0,0,0,0,true,false));
        a.section(s.box,"我的智能相册");
        for(Map.Entry<String,?> e:new TreeMap<>(a.p.getAll()).entrySet())if(e.getKey().startsWith(PREFIX)&&e.getValue() instanceof String){
            String name=e.getKey().substring(PREFIX.length());
            try{
                Rule rule=Rule.decode(new JSONObject((String)e.getValue()));
                s.option("filter",name,rule.summary(),()->new AlertDialog.Builder(a).setTitle(name)
                        .setItems(new String[]{"打开相册","编辑条件","移除此规则"},(d,i)->{
                            if(i==0)show(name,rule);else if(i==1)form(name,rule);
                            else new AlertDialog.Builder(a).setTitle("移除智能相册？").setMessage("仅删除规则，照片和视频不受影响。")
                                    .setNegativeButton("取消",null).setPositiveButton("移除",(w,j)->{a.p.edit().remove(PREFIX+name).apply();open();}).show();
                        }).show());
            }catch(JSONException invalid){
                s.option("trash",name,"规则已损坏，点击移除",()->new AlertDialog.Builder(a).setTitle("移除损坏的规则？")
                        .setNegativeButton("取消",null).setPositiveButton("移除",(w,j)->{a.p.edit().remove(PREFIX+name).apply();open();}).show());
            }
        }
        s.open();
    }
    private void option(Ui.Sheet s,String name,Rule rule){s.option("filter",name,rule.summary(),()->show(name,rule));}
    private void show(String name,Rule rule){a.smartRule=rule;a.album(name,Collections.emptyList(),Main.AlbumKind.SMART);}
    private Spinner pick(Ui.Sheet s,String label,String[] values,int selected){
        a.section(s.box,label);Spinner p=new Spinner(a);p.setAdapter(a.spinnerAdapter(values));
        p.setSelection(selected);s.box.addView(p);return p;
    }
    private void form(String name,Rule before){
        Rule old=before==null?new Rule(0,0,0,0,0,false,false):before;
        Ui.Sheet s=a.new Sheet(before==null?"新建智能相册":"编辑智能相册");
        EditText title=a.field("名称",name==null?"":name);s.box.addView(title);
        Spinner type=pick(s,"媒体类型",TYPES,old.type),source=pick(s,"按路径识别来源",SOURCES,old.source),
                days=pick(s,"保存时间（系统添加日期）",DAYS,old.days),tags=pick(s,"标签",TAGS,old.tags),size=pick(s,"大小",SIZES,old.size);
        CheckBox missing=new CheckBox(a),favorite=new CheckBox(a);missing.setText("仅缺少拍摄时间的照片");favorite.setText("仅收藏");
        missing.setTextColor(a.ink);favorite.setTextColor(a.ink);
        missing.setChecked(old.missing);favorite.setChecked(old.favorite);s.box.addView(missing);s.box.addView(favorite);
        s.confirm("保存规则",()->{
            String next=title.getText().toString().trim();
            if(next.isEmpty()||next.length()>60){a.toast("名称须为 1–60 字符");return;}
            if(!next.equals(name)&&a.p.contains(PREFIX+next)){
                Object existing=a.p.getAll().get(PREFIX+next);
                boolean corrupt=false;
                if(existing instanceof String)try{Rule.decode(new JSONObject((String)existing));}catch(JSONException e){corrupt=true;}
                if(!corrupt){a.toast("已有同名智能相册");return;}
            }
            Rule rule=new Rule(type.getSelectedItemPosition(),source.getSelectedItemPosition(),days.getSelectedItemPosition(),
                    tags.getSelectedItemPosition(),size.getSelectedItemPosition(),missing.isChecked(),favorite.isChecked());
            android.content.SharedPreferences.Editor edit=a.p.edit();if(name!=null)edit.remove(PREFIX+name);
            edit.putString(PREFIX+next,rule.encode().toString()).apply();s.d.dismiss();show(next,rule);
        });s.open();
    }
}
