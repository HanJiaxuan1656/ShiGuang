package cn.shiguang.gallery;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.net.Uri;
import android.util.Base64;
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
        Map<String,List<Media>> folders=new LinkedHashMap<>();
        Map<String,List<Media>> tags=new LinkedHashMap<>();
        List<Media> favs=new ArrayList<>(),videos=new ArrayList<>(),motion=new ArrayList<>();
        for(Media m:a.library){
            folders.computeIfAbsent(m.dir,k->new ArrayList<>()).add(m);
            if(a.fav(m))favs.add(m);if(m.video)videos.add(m);if(m.motion())motion.add(m);
            for(String tag:split(m.tags()))tags.computeIfAbsent(tag,k->new ArrayList<>()).add(m);
        }
        LinearLayout row=a.row();l.addView(row);a.pad(row,0,9);
        row.addView(tile("heart","收藏",favs),a.weight());a.space(row,8);row.addView(tile("play","视频",videos),a.weight());a.space(row,8);row.addView(tile("photo","动态",motion),a.weight());
        l.addView(a.menu("face","人物相册","按人脸分组，或浏览已标注的人物",this::people));
        l.addView(a.menu("pin","地点相册","本地坐标分布与拍摄地",this::locations));
        l.addView(a.menu("select","全部标签",tags.size()+" 个标签",()->{
            Ui.Sheet s=a.new Sheet("全部标签");
            if(tags.isEmpty())s.box.addView(a.body("在照片详情中添加标签后，这里就会出现对应相册。"));
            for(String t:tags.keySet())s.option("photo",t,tags.get(t).size()+" 项",()->a.album(t,tags.get(t)));s.open();
        }));
        a.section(l,"我的相册");
        Map<String,List<Media>> albums=new TreeMap<>();
        for(String k:a.p.getAll().keySet())if(k.startsWith("album:"))albums.put(k.substring(6),members(k.substring(6)));
        if(albums.isEmpty())l.addView(a.menu("plus","新建虚拟相册","保留原始文件位置",this::create));else covers(l,albums,true);
        a.section(l,"设备文件夹");covers(l,folders,false);
    }
    View tile(String icon,String name,List<Media> list){
        LinearLayout l=a.col();l.setBackground(a.bg(a.tint,18));a.pad(l,12,13);l.addView(a.glyph(icon,22,a.accent),a.dp(28),a.dp(27));a.space(l,12);
        l.addView(a.txt(name+"  "+list.size(),14,a.accent,true));a.click(l,()->a.album(name,list));return l;
    }
    void covers(LinearLayout l,Map<String,List<Media>> groups,boolean virtual){
        int n=0;LinearLayout r=null;
        for(String name:groups.keySet()){
            if(n++%2==0){r=a.row();l.addView(r);}else a.space(r,12);
            List<Media> list=groups.get(name);LinearLayout card=a.col();
            ImageView image=new ImageView(a);image.setBackground(a.bg(a.faint,16));image.setClipToOutline(true);
            if(!list.isEmpty()){a.thumb(list.get(0),image);image.setBackground(a.bg(a.faint,16));}
            card.addView(image,MATCH,Math.min(a.dp(165),a.width()/3));a.space(card,7);
            TextView label=a.txt(name+"  ·  "+list.size(),14,a.ink,true);label.setSingleLine();card.addView(label);a.space(card,17);
            a.click(card,()->a.album(name,list));
            if(virtual)card.setOnLongClickListener(v->{
                new AlertDialog.Builder(a).setTitle("移除虚拟相册「"+name+"」？").setMessage("照片和视频仍保留在原位置。").setNegativeButton("取消",null).setPositiveButton("移除",(d,i)->{a.p.edit().remove("album:"+name).apply();a.render();}).show();return true;});
            r.addView(card,a.weight());
        }if(n%2==1)r.addView(new Space(a),a.weight());
    }
    void create(){nameAlbum(Collections.emptyList(),false);}
    void nameAlbum(List<Media> items,boolean real){
        Ui.Sheet s=a.new Sheet(real?"复制到设备文件夹":"新建虚拟相册");
        s.box.addView(a.body(real?"复制原件到 DCIM 下的指定文件夹，原位置不变，会占用额外空间。":"仅保存关联，同一文件可放入多个相册。"));
        EditText name=a.field("输入相册名称","");s.box.addView(name);
        s.confirm(real?"复制文件":"保存",()->{
            String title=name.getText().toString().trim();
            if(title.isEmpty()||title.length()>60||title.startsWith(".")||title.matches(".*[\\\\/:*?\"<>|].*")){a.toast("请使用有效名称");return;}
            if(real&&!a.original())return;
            s.d.dismiss();
            if(real){
                int[] copied={0};
                a.work("复制文件…",()->{for(Media m:items)try{Metadata.duplicate(a,m,null,title,m.name);copied[0]++;}catch(Exception ignored){}},
                  ()->{a.reset();a.toast("成功复制 "+copied[0]+" / "+items.size());});
            }else save(items,title);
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
        s.option("plus","新建虚拟相册","不占用额外照片空间",()->nameAlbum(list,false));
        s.option("albums","复制到设备文件夹","其他图库也能浏览",()->nameAlbum(list,true));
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
    void locations(){
        Ui.Sheet s=a.new Sheet("地点相册");
        Map<String,List<Media>> places=new LinkedHashMap<>();List<Media> gps=new ArrayList<>();
        for(Media m:a.library){
            String key=m.place();double[] ll=Metadata.coords(m.str("gps"));
            if(ll!=null){gps.add(m);if(key.isEmpty())key=String.format(Locale.ROOT,"%.2f, %.2f",ll[0],ll[1]);}
            if(!key.isEmpty())places.computeIfAbsent(key,x->new ArrayList<>()).add(m);
        }
        if(!gps.isEmpty()){
            s.box.addView(a.body("坐标分布 · 上北下南，点击标记查看附近影像"));
            s.box.addView(new Plot(gps,s),MATCH,a.dp(186));
        }
        if(places.isEmpty())s.box.addView(a.body("没有读取到位置。请检查原始位置权限，或在编辑信息中手动添加地点。"));
        for(String name:places.keySet()){
            List<Media> group=places.get(name);
            LinearLayout row=a.row();row.addView(a.menu("photo",name,group.size()+" 项",()->{s.d.dismiss();a.album(name,group);}),a.weight());
            row.addView(a.icon("pin","打开地图",a.accent,()->map(group.get(0))));s.box.addView(row);
        }
        s.box.addView(a.body("点击地点右侧的图标，会将选中地点交给系统地图应用。"));s.open();
    }
    class Plot extends View {
        List<Media> list;Ui.Sheet s;List<PointF> pts=new ArrayList<>();
        Plot(List<Media> list,Ui.Sheet sheet){super(a);this.list=list;s=sheet;setBackground(a.bg(a.tint,16));}
        protected void onDraw(Canvas c){
            Paint p=new Paint(3);p.setColor(a.line);int w=getWidth(),h=getHeight();pts.clear();
            for(int i=1;i<6;i++)c.drawLine(w*i/6,0,w*i/6,h,p);
            for(int i=1;i<4;i++)c.drawLine(0,h*i/4,w,h*i/4,p);
            double la=90,lo=180,ma=-90,mo=-180;
            for(Media m:list){double[] ll=Metadata.coords(m.str("gps"));la=Math.min(la,ll[0]);ma=Math.max(ma,ll[0]);lo=Math.min(lo,ll[1]);mo=Math.max(mo,ll[1]);}
            double k=Math.min((w-a.dp(40))/Math.max(.0001,mo-lo),(h-a.dp(40))/Math.max(.0001,ma-la));
            for(Media m:list){double[] ll=Metadata.coords(m.str("gps"));float x=(float)(w*.5+(ll[1]-(lo+mo)/2)*k),y=(float)(h*.5-(ll[0]-(la+ma)/2)*k);
                pts.add(new PointF(x,y));p.setColor(a.accent);c.drawCircle(x,y,a.dp(6),p);p.setColor(a.surface);c.drawCircle(x,y,a.dp(2),p);}
        }
        public boolean onTouchEvent(MotionEvent e){
            if(e.getAction()==MotionEvent.ACTION_UP){
                List<Media> near=new ArrayList<>();
                for(int i=0;i<pts.size();i++)if(Math.hypot(pts.get(i).x-e.getX(),pts.get(i).y-e.getY())<a.dp(19))near.add(list.get(i));
                if(!near.isEmpty()){s.d.dismiss();a.album("附近影像",near);}
            }return true;
        }
    }
    static class Person {
        byte[] v;String pic,name;Set<Media> members=new LinkedHashSet<>();
    }
    void people(){
        List<Person> groups=new ArrayList<>();Map<String,Media> keys=new HashMap<>();
        Map<String,List<Media>> named=new LinkedHashMap<>();
        for(Media m:a.library){keys.put(m.key,m);for(String t:split(m.str("people")))named.computeIfAbsent(t,k->new ArrayList<>()).add(m);}
        a.work("整理人物…",()->{
            try(Cursor c=a.db.rows("face")){
                while(c.moveToNext()){
                    Media m=keys.get(c.getString(0));if(m==null)continue;byte[] v=c.getBlob(2);Person best=null;double score=.47;
                    for(Person g:groups){double sim=Engine.sim(g.v,v);if(sim>score){best=g;score=sim;}}
                    if(best==null){best=new Person();best.v=v;best.pic=c.getString(3);best.name=a.p.getString("person:"+Base64.encodeToString(v,2),"");groups.add(best);}
                    best.members.add(m);
                }
            }
            groups.sort((x,y)->y.members.size()-x.members.size());
        },()->{
            Ui.Sheet s=a.new Sheet("人物相册");s.box.addView(a.body("自动分组可能不准，点击头像查看，长按可命名。姓名只保存在本机。"));
            for(String name:named.keySet())s.option("face",name,named.get(name).size()+" 项 · 手动标注",()->a.album(name,named.get(name)));
            if(groups.isEmpty())s.option("spark","尚未发现人脸","在工具页勾选人物分组并开始分析",()->a.navigate(3));
            for(Person person:groups){
                LinearLayout row=a.row();a.pad(row,0,6);ImageView img=new ImageView(a);byte[] photo=Base64.decode(person.pic,2);
                img.setImageBitmap(BitmapFactory.decodeByteArray(photo,0,photo.length));img.setBackground(a.bg(a.faint,28));img.setClipToOutline(true);row.addView(img,a.dp(54),a.dp(54));a.space(row,12);
                String title=person.name.isEmpty()?"未命名":person.name;row.addView(a.txt(title+"  ·  "+person.members.size()+" 项",16,a.ink,true),a.weight());
                a.click(row,()->{s.d.dismiss();a.album(title,person.members);});
                row.setOnLongClickListener(v->{
                    s.d.dismiss();Ui.Sheet edit=a.new Sheet("人物名称");EditText name=a.field("名字或昵称",person.name);edit.box.addView(name);
                    edit.confirm("保存",()->{a.p.edit().putString("person:"+Base64.encodeToString(person.v,2),name.getText().toString().trim()).apply();edit.d.dismiss();people();});edit.open();return true;
                });s.box.addView(row);
            }s.open();
        });
    }
}
