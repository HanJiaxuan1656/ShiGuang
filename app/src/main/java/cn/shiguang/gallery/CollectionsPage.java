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
        row.addView(tile("play","视频",videos,Main.AlbumKind.FIXED),a.weight());a.space(row,8);
        row.addView(tile("photo","动态",motion,Main.AlbumKind.FIXED),a.weight());
        if(android.os.Build.VERSION.SDK_INT>=30)
            l.addView(a.menu("trash","最近删除","Android 回收站 · 通常保留 30 天",a::recentlyDeleted));
        l.addView(a.menu("select","全部标签",tags.size()+" 个标签",()->{
            Ui.Sheet s=a.new Sheet("全部标签");
            if(tags.isEmpty())s.box.addView(a.body("在照片详情中添加标签后，这里就会出现对应相册。"));
            for(String t:tags.keySet())s.option("photo",t,tags.get(t).size()+" 项",()->a.album(t,tags.get(t),Main.AlbumKind.FIXED));s.open();
        }));
        a.section(l,"我的相册");
        Map<String,List<Media>> albums=new TreeMap<>();
        for(String k:a.p.getAll().keySet())if(k.startsWith("album:"))albums.put(k.substring(6),members(k.substring(6)));
        if(albums.isEmpty())l.addView(a.menu("plus","新建虚拟相册","保留原始文件位置",this::create));else covers(l,albums);
    }
    View tile(String icon,String name,List<Media> list,Main.AlbumKind kind){
        LinearLayout l=a.col();l.setBackground(a.bg(a.tint,18));a.pad(l,12,13);l.addView(a.glyph(icon,22,a.accent),a.dp(28),a.dp(27));a.space(l,12);
        l.addView(a.txt(name+"  "+list.size(),14,a.accent,true));a.click(l,()->a.album(name,list,kind));return l;
    }
    void covers(LinearLayout l,Map<String,List<Media>> groups){
        int n=0;LinearLayout r=null;
        for(String name:groups.keySet()){
            if(n++%2==0){r=a.row();l.addView(r);}else a.space(r,12);
            List<Media> list=groups.get(name);LinearLayout card=a.col();
            ImageView image=new ImageView(a);image.setBackground(a.bg(a.faint,16));image.setClipToOutline(true);
            if(!list.isEmpty()){a.thumb(list.get(0),image);image.setBackground(a.bg(a.faint,16));}
            card.addView(image,MATCH,Math.min(a.dp(165),a.width()/3));a.space(card,7);
            TextView label=a.txt(name+"  ·  "+list.size(),14,a.ink,true);label.setSingleLine();card.addView(label);a.space(card,17);
            a.click(card,()->a.album(name,list,Main.AlbumKind.VIRTUAL));
            card.setOnLongClickListener(v->{
                new AlertDialog.Builder(a).setTitle("移除虚拟相册「"+name+"」？").setMessage("照片和视频仍保留在原位置。").setNegativeButton("取消",null).setPositiveButton("移除",(d,i)->{a.p.edit().remove("album:"+name).apply();a.render();}).show();return true;});
            r.addView(card,a.weight());
        }if(n%2==1)r.addView(new Space(a),a.weight());
    }
    void create(){nameAlbum(Collections.emptyList());}
    void nameAlbum(List<Media> items){
        Ui.Sheet s=a.new Sheet("新建虚拟相册");
        s.box.addView(a.body("仅保存关联，同一文件可放入多个相册。"));
        EditText name=a.field("输入相册名称","");s.box.addView(name);
        s.confirm("保存",()->{
            String title=name.getText().toString().trim();
            if(title.isEmpty()||title.length()>60||title.startsWith(".")||title.matches(".*[\\\\/:*?\"<>|].*")){a.toast("请使用有效名称");return;}
            s.d.dismiss();save(items,title);
        });s.open();
    }
    void save(List<Media> list,String name){
        Set<String> keys=new LinkedHashSet<>(a.p.getStringSet("album:"+name,Collections.emptySet()));
        for(Media m:list)keys.add(m.key);
        a.p.edit().putStringSet("album:"+name,keys).apply();a.toast("已保存到「"+name+"」");
        if(!a.showing){a.selected.clear();a.render();}
    }
    void add(List<Media> list){
        Ui.Sheet s=a.new Sheet("加入相册");
        s.option("plus","新建虚拟相册","不占用额外照片空间",()->nameAlbum(list));
        for(String key:a.p.getAll().keySet())if(key.startsWith("album:")){
            String name=key.substring(6);
            s.option("albums",name,"虚拟相册",()->save(list,name));
        }
        s.open();
    }
    void map(Media m){
        String gps=m.str("gps"),place=m.place();String q=gps.isEmpty()?place:gps;
        try{a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("geo:"+(gps.isEmpty()?"0,0":gps)+"?q="+Uri.encode(q))));}
        catch(Exception e){a.toast("未找到支持的地图应用");}
    }
}
