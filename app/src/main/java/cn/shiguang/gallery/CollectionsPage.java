package cn.shiguang.gallery;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.util.*;
import static cn.shiguang.gallery.Media.*;
import static cn.shiguang.gallery.Ui.*;

final class CollectionsPage {
    Main a;
    CollectionsPage(Main a){this.a=a;}
    List<Media> members(String title){
        Set<String> keys=a.p.getStringSet("album:"+title,Collections.emptySet());List<Media> list=new ArrayList<>();
        for(Media m:a.library)if(keys.contains(m.key))list.add(m);return list;
    }
    void albums(LinearLayout l){
        Map<String,List<Media>> tags=new LinkedHashMap<>();
        List<Media> favs=new ArrayList<>(),videos=new ArrayList<>(),motion=new ArrayList<>();
        for(Media m:a.library){
            if(a.fav(m))favs.add(m);if(m.video)videos.add(m);if(m.motion())motion.add(m);
            for(String tag:split(m.tags()))tags.computeIfAbsent(tag,k->new ArrayList<>()).add(m);
        }
        LinearLayout row=a.row();l.addView(row);a.pad(row,0,9);
        row.addView(tile("heart","收藏",favs,Main.AlbumKind.FAVORITES),a.weight());a.space(row,8);
        row.addView(tile("play","视频",videos,Main.AlbumKind.VIDEOS),a.weight());a.space(row,8);
        row.addView(tile("photo","动态",motion,Main.AlbumKind.MOTION),a.weight());
        if(android.os.Build.VERSION.SDK_INT>=30)
            l.addView(a.menu("trash","最近删除","Android 回收站 · 通常保留 30 天",a::recentlyDeleted));
        l.addView(a.menu("albums","系统文件夹","相机、微信、截图、下载等实际存储位置",()->new SmartAlbums(a).folders()));
        l.addView(a.menu("filter","智能相册","按时间、来源、类型、大小和标签自动归类",()->new SmartAlbums(a).open()));
        l.addView(a.menu("select","全部标签",tags.size()+" 个标签",()->{
            Ui.Sheet s=a.new Sheet("全部标签");
            if(tags.isEmpty())s.box.addView(a.body("在照片详情中添加标签后，这里就会出现对应相册。"));
            for(String t:tags.keySet())s.option("photo",t,tags.get(t).size()+" 项",()->a.album(t,tags.get(t),Main.AlbumKind.TAG));s.open();
        }));
        l.addView(a.menu("edit","标签管理","合并、改名、分组和颜色",()->new Tags(a).center()));
        a.section(l,"我的相册");
        // 建一次成员位置表。避免对每个虚拟相册都遍历整座图库，长列表也只请求屏幕附近的封面。
        Map<String,?> prefs=a.p.getAll();List<String> names=new ArrayList<>();
        for(String k:prefs.keySet())if(k.startsWith("album:"))names.add(k.substring(6));
        Collections.sort(names);
        if(names.isEmpty()){
            l.addView(a.menu("plus","新建虚拟相册","保留原始文件位置",this::create));
            ScrollView scroll=new ScrollView(a);scroll.addView(l);a.fill(a.root,scroll);return;
        }
        Map<String,Integer> position=new HashMap<>();
        for(int i=0;i<a.library.size();i++)position.put(a.library.get(i).key,i);
        ListView list=new ListView(a);list.setDivider(null);list.addHeaderView(l,null,false);
        list.setAdapter(new BaseAdapter(){
            public int getCount(){return (names.size()+1)/2;}
            public Object getItem(int i){return names.get(i*2);}
            public long getItemId(int i){return i;}
            public View getView(int i,View recycled,ViewGroup parent){
                LinearLayout line=recycled==null?a.row():(LinearLayout)recycled;line.removeAllViews();a.pad(line,18,0);
                for(int col=0;col<2;col++){
                    if(col==1)a.space(line,12);
                    int index=i*2+col;
                    if(index>=names.size()){line.addView(new Space(a),a.weight());continue;}
                    String name=names.get(index);int count=0,first=Integer.MAX_VALUE;
                    for(String key:a.p.getStringSet("album:"+name,Collections.emptySet())){
                        Integer at=position.get(key);if(at!=null){count++;first=Math.min(first,at);}
                    }
                    line.addView(cover(name,count,count==0?null:a.library.get(first)),a.weight());
                }
                return line;
            }
        });
        a.fill(a.root,list);
    }
    View tile(String icon,String name,List<Media> list,Main.AlbumKind kind){
        LinearLayout l=a.col();l.setBackground(a.bg(a.tint,18));a.pad(l,12,13);l.addView(a.glyph(icon,22,a.accent),a.dp(28),a.dp(27));a.space(l,12);
        l.addView(a.txt(name+"  "+list.size(),14,a.accent,true));a.click(l,()->a.album(name,list,kind));return l;
    }
    View cover(String name,int count,Media first){
            LinearLayout card=a.col();
            ImageView image=new ImageView(a);image.setBackground(a.bg(a.faint,16));image.setClipToOutline(true);
            if(first!=null){a.thumb(first,image);image.setBackground(a.bg(a.faint,16));}
            card.addView(image,MATCH,Math.min(a.dp(165),a.width()/3));a.space(card,7);
            TextView label=a.txt(name+"  ·  "+count,14,a.ink,true);label.setSingleLine();label.setEllipsize(android.text.TextUtils.TruncateAt.END);card.addView(label);a.space(card,17);
            a.click(card,()->a.album(name,members(name),Main.AlbumKind.VIRTUAL));
            card.setOnLongClickListener(v->{
                new AlertDialog.Builder(a).setTitle("移除虚拟相册「"+name+"」？").setMessage("照片和视频仍保留在原位置。").setNegativeButton("取消",null).setPositiveButton("移除",(d,i)->{a.p.edit().remove("album:"+name).apply();a.render();}).show();return true;});
            return card;
    }
    void create(){nameAlbum(Collections.emptyList());}
    void nameAlbum(List<Media> items){
        Ui.Sheet s=a.new Sheet("新建虚拟相册");
        s.box.addView(a.body("仅保存关联，同一文件可放入多个相册。"));
        EditText name=a.field("输入相册名称","");s.box.addView(name);
        s.confirm("保存",()->{
            String title=name.getText().toString().trim();
            if(title.isEmpty()||title.length()>60||title.startsWith(".")||title.matches(".*[\\\\/:*?\"<>|].*")){a.toast("请使用有效名称");return;}
            if(a.p.contains("album:"+title)){a.toast("已有同名相册，请换个名称或直接加入");return;}
            s.d.dismiss();save(items,title);
        });s.open();
    }
    void save(List<Media> list,String name){
        save(list,name,true);
    }
    void save(List<Media> list,String name,boolean clearSelection){
        Set<String> keys=new LinkedHashSet<>(a.p.getStringSet("album:"+name,Collections.emptySet()));
        for(Media m:list)keys.add(m.key);
        a.p.edit().putStringSet("album:"+name,keys).apply();a.toast("已保存到「"+name+"」");
        if(clearSelection&&!a.showing&&a.tab!=2){a.selected.clear();a.render();}
    }
    void add(List<Media> list){
        add(list,true);
    }
    void add(List<Media> list,boolean clearSelection){
        Ui.Sheet s=a.new Sheet("加入相册");
        s.option("plus","新建虚拟相册","不占用额外照片空间",()->nameAlbum(list));
        List<String> keys=new ArrayList<>(a.p.getAll().keySet());Collections.sort(keys);
        for(String key:keys)if(key.startsWith("album:")){
            String name=key.substring(6);
            s.option("albums",name,"虚拟相册",()->save(list,name,clearSelection));
        }
        s.open();
    }
    void map(Media m){
        String raw=m.str("gps"),place=m.place();
        double[] xy=raw.isEmpty()?null:Metadata.coords(raw);
        String gps=xy==null?"":String.format(Locale.ROOT,"%.6f,%.6f",xy[0],xy[1]);
        String q=gps.isEmpty()?place:gps;
        if(q.isEmpty()){a.toast("没有可用的地点或坐标");return;}
        try{a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("geo:"+(gps.isEmpty()?"0,0":gps)+"?q="+Uri.encode(q))));}
        catch(Exception e){a.toast("未找到支持的地图应用");}
    }
}
