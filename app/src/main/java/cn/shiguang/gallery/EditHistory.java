package cn.shiguang.gallery;

import android.app.AlertDialog;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.widget.ArrayAdapter;
import java.util.*;
import org.json.JSONObject;
import static cn.shiguang.gallery.Media.*;

/** 一次预览确认对应一个批次；补授权和按项兼容保存仍归入原批次。历史不保存原文件。 */
final class EditHistory {
    // v0.7.0 已将操作类型按这两个固定值持久化。副本历史仍归入来源照片，
    // 但不会改动其本机字段，也不应成为永远不能撤销的后续编辑。
    static final String COPY="另存新文件",STILL_COPY="另存静态图",REBUILD="另存并回收原件";
    private static final String CAN_UNDO="h.applied IS NOT NULL AND h.undone=0 AND NOT EXISTS ("+
            "SELECT 1 FROM edit_history newer WHERE newer.k=h.k AND newer.id>h.id AND newer.undone=0 "+
            "AND COALESCE(newer.method,'') NOT IN (?,?,?) "+
            "AND COALESCE(newer.method,'') NOT LIKE '另存%（本机记录未更新）')";
    final Main a;
    final String batch=UUID.randomUUID().toString(),title;
    final long created=System.currentTimeMillis();
    boolean started,logFailed;
    EditHistory(Main a,String title){this.a=a;this.title=title;}
    static void create(SQLiteDatabase d){
        d.execSQL("CREATE TABLE IF NOT EXISTS edit_history (id INTEGER PRIMARY KEY AUTOINCREMENT, batch TEXT, created INTEGER, title TEXT, k TEXT, stamp TEXT, name TEXT, method TEXT, detail TEXT, prior TEXT, applied TEXT, undone INTEGER DEFAULT 0)");
        d.execSQL("CREATE INDEX IF NOT EXISTS edit_by_batch ON edit_history(batch,id)");
        d.execSQL("CREATE INDEX IF NOT EXISTS edit_by_key ON edit_history(k,id)");
    }
    static boolean same(JSONObject left,JSONObject right){
        if(left.length()!=right.length())return false;
        for(Iterator<String> keys=left.keys();keys.hasNext();){
            String key=keys.next();
            if(!right.has(key)||!left.optString(key).equals(right.optString(key)))return false;
        }
        return true;
    }
    private static String value(JSONObject values,String key){
        if(!values.has(key)||values.optString(key).isEmpty())return "未设置";
        if(key.equals("date"))return fmt(values.optLong(key),"yyyy-MM-dd HH:mm:ss.SSS");
        String text=values.optString(key);
        return text.length()>160?text.substring(0,160)+"…":text;
    }
    static String details(JSONObject before,JSONObject after){
        String[] names={"标签","地点","坐标","标题","描述","摄影者","设备","评分","拍摄时间","人物"};
        StringBuilder changes=new StringBuilder();
        for(int i=0;i<Metadata.EDITABLE.length;i++){
            String key=Metadata.EDITABLE[i];
            if(!Objects.equals(before.optString(key,""),after.optString(key,"")))
                changes.append("\n").append(names[i]).append("：").append(value(before,key)).append(" → ").append(value(after,key));
        }
        return changes.length()==0?"\n显示值未变":changes.toString();
    }
    private void append(SQLiteDatabase d,Media m,String method,String detail,String prior,String applied){
        d.execSQL("INSERT INTO edit_history(batch,created,title,k,stamp,name,method,detail,prior,applied) VALUES(?,?,?,?,?,?,?,?,?,?)",
                new Object[]{batch,created,title,m.key,m.stamp(),m.name,method,detail,prior,applied});
        if(!started)d.execSQL("DELETE FROM edit_history WHERE batch NOT IN (SELECT batch FROM edit_history GROUP BY batch ORDER BY MAX(id) DESC LIMIT 30)");
    }
    void local(Media m,JSONObject next){local(m,next,null);}
    void local(Media m,JSONObject next,JSONObject freshFile){local(m,next,freshFile,null);}
    void local(Media m,JSONObject next,JSONObject freshFile,String expectedTags){
        synchronized(a.db){
            JSONObject old=Metadata.localChanges(m),after;
            SQLiteDatabase d=a.db.getWritableDatabase();d.beginTransaction();
            try{
                JSONObject saved=a.db.checkedSnapshot(m);
                // 追加、删除和合并标签依赖预览时的整栏旧值，其他窗口的扫描也可能更新它。
                if(expectedTags!=null&&!expectedTags.equals(saved.optString("tags","")))
                    throw new IllegalStateException("标签在预览后发生变化，请重新选择");
                if(same(old,next))return;
                JSONObject base=freshFile==null?saved:freshFile;
                JSONObject before=Metadata.withLocal(base,old);
                after=Metadata.withLocal(base,next);
                // 只有信息和撤销快照都成功时才发布内存对象，防止数据库写满后留下不可撤销的半次修改。
                d.execSQL("REPLACE INTO info VALUES (?,?)",new Object[]{m.key,after.toString()});
                append(d,m,"仅本机",details(before,after),old.toString(),next.toString());
                d.setTransactionSuccessful();
            }finally{d.endTransaction();}
            m.meta=after;started=true;a.db.edited();
        }
    }
    void file(Media m,JSONObject before,JSONObject after,String method){
        try{
            synchronized(a.db){append(a.db.getWritableDatabase(),m,method,details(before,after),null,null);started=true;}
        }catch(RuntimeException failed){logFailed=true;}
    }
    static final class Group {
        final String id,label;final int available;
        Group(Cursor c){
            id=c.getString(0);available=c.getInt(4);
            label=fmt(c.getLong(1),"MM-dd HH:mm")+"  "+c.getString(2)+" · "+c.getInt(3)+" 项\n"+
                    (available==0?"仅查看":"可尝试撤销 "+available+" 项");
        }
        @Override public String toString(){return label;}
    }
    static List<Group> groups(Main a){
        List<Group> groups=new ArrayList<>();
        String sql="SELECT batch,created,title,COUNT(*),SUM(CASE WHEN "+CAN_UNDO+" THEN 1 ELSE 0 END) "+
                "FROM edit_history h GROUP BY batch ORDER BY MAX(id) DESC";
        try(Cursor c=a.db.getReadableDatabase().rawQuery(sql,new String[]{COPY,STILL_COPY,REBUILD})){
            while(c.moveToNext())groups.add(new Group(c));
        }
        return groups;
    }
    static void open(Main a){
        List<Group> groups=new ArrayList<>();
        a.work("正在读取修改历史…",()->groups.addAll(groups(a)),()->{
            if(groups.isEmpty()){a.showText("修改历史","还没有编辑记录。仅本机的信息修改可以按批撤销，覆盖原件和另存仅供查看。");return;}
            new AlertDialog.Builder(a).setTitle("最近的修改 · 最多 30 批")
                .setAdapter(new ArrayAdapter<>(a,android.R.layout.simple_list_item_1,groups),(d,i)->show(a,groups.get(i)))
                .setNegativeButton("关闭",null).setNeutralButton("清空历史",(d,i)->new AlertDialog.Builder(a)
                    .setTitle("清空全部修改历史？").setMessage("不会改动照片或当前信息，清空后不能再撤销这些修改。")
                    .setNegativeButton("取消",null).setPositiveButton("清空",(w,j)->a.work("正在清空…",()->a.db.getWritableDatabase().delete("edit_history",null,null),()->a.toast("历史已清空"))).show()).show();
        });
    }
    private static final class Entry {
        final String key,text;
        final Media media;
        Entry(String key,String text,Media media){this.key=key;this.text=text;this.media=media;}
    }
    private static void show(Main a,Group group){
        List<Entry> details=new ArrayList<>();
        a.work("正在读取本批修改…",()->{
            Map<String,Media> current=new HashMap<>();for(Media m:a.library)current.put(m.key,m);
            try(Cursor c=a.db.getReadableDatabase().rawQuery("SELECT k,name,method,detail,undone FROM edit_history WHERE batch=? ORDER BY id",new String[]{group.id})){
                while(c.moveToNext()){
                    String k=c.getString(0);
                    details.add(new Entry(k,c.getString(1)+" · "+c.getString(2)+(c.getInt(4)==1?"（已撤销）":"")+c.getString(3),current.get(k)));
                }
            }
        },()->{
            android.widget.BaseAdapter adapter=new android.widget.BaseAdapter(){
                public int getCount(){return details.size();}
                public Object getItem(int i){return details.get(i);}
                public long getItemId(int i){return i;}
                public android.view.View getView(int i,android.view.View recycled,android.view.ViewGroup parent){
                    Entry item=details.get(i);
                    android.widget.LinearLayout row;android.widget.ImageView pic;android.widget.TextView label;
                    if(recycled instanceof android.widget.LinearLayout){
                        row=(android.widget.LinearLayout)recycled;
                        pic=(android.widget.ImageView)row.getChildAt(0);
                        label=(android.widget.TextView)row.getChildAt(2);
                    }else{
                        row=a.row();a.pad(row,16,10);row.setGravity(android.view.Gravity.TOP);
                        pic=new android.widget.ImageView(a);pic.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                        row.addView(pic,a.dp(52),a.dp(52));a.space(row,12);
                        label=a.txt("",14,a.ink,false);row.addView(label,a.weight());
                    }
                    label.setText(item.text);
                    if(item.media!=null)a.thumb(item.media,pic);
                    else{pic.setTag(null);pic.setImageResource(R.drawable.logo);pic.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);pic.setBackgroundColor(a.faint);}
                    return row;
                }
            };
            AlertDialog.Builder b=new AlertDialog.Builder(a).setTitle("修改明细 · "+details.size()+" 项")
                .setAdapter(adapter,null).setNegativeButton("返回",(d,i)->open(a));
            if(group.available>0)b.setPositiveButton("撤销本机修改",(d,i)->new AlertDialog.Builder(a).setTitle("撤销本批本机修改？")
                .setMessage("最多 "+group.available+" 项。文件已变化、失去权限或之后又编辑过的项目将跳过。不会改写原件、删除副本或撤销收藏和相册归类。")
                .setNegativeButton("取消",null).setPositiveButton("确认撤销",(w,j)->{
                    int[] count={0};a.work("正在逐项核对…",()->count[0]=undo(a,group.id,Media.list(a)),()->{
                        a.load();a.showText("撤销结果","已撤销 "+count[0]+" 项，跳过 "+(group.available-count[0])+" 项。未撤销项可稍后重试。");
                    });
                }).show());
            b.show();
        });
    }
    static int undo(Main a,String batch,List<Media> library){
        Map<String,Media> current=new HashMap<>();for(Media m:library)current.put(m.key,m);
        SQLiteDatabase d=a.db.getWritableDatabase();int count=0;
        // 不能越过尚未撤销的新修改。即使两次输入恰好相同，也只允许从后向前撤销。
        String sql="SELECT id FROM edit_history h WHERE batch=? AND "+CAN_UNDO+" ORDER BY id DESC";
        // 先固定待处理 ID。写 undone 时会改变查询集合，不能一边写一边让游标重新填窗导致跳项。
        List<String> rows=new ArrayList<>();
        try(Cursor c=d.rawQuery(sql,new String[]{batch,COPY,STILL_COPY,REBUILD})){while(c.moveToNext())rows.add(c.getString(0));}
        for(String id:rows)try{
            Media m;JSONObject applied,prior;
            try(Cursor c=d.rawQuery("SELECT k,stamp,name,prior,applied FROM edit_history WHERE id=? AND undone=0",new String[]{id})){
                if(!c.moveToFirst())continue;
                m=current.get(c.getString(0));
                if(m==null||!m.stamp().equals(c.getString(1))||!m.name.equals(c.getString(2)))continue;
                prior=new JSONObject(c.getString(3));applied=new JSONObject(c.getString(4));
            }
            if(!same(Metadata.localChanges(m),applied)||!m.matchesRecord(a,m.size))continue;
            // 必须从文件重建底稿，不能从已叠加的快照中简单移除 overrides，否则旧标签会残留。
            boolean full=a.has("ACCESS_MEDIA_LOCATION");
            JSONObject base=Metadata.readFile(a,m,full);
            // 缓存中的坐标可能正是要撤销的本机值。仅从可读文件和 prior 还原坐标。
            if(!full&&!base.has("motion")&&m.meta.has("motion"))put(base,"motion",m.meta.opt("motion"));
            JSONObject restored=Metadata.withLocal(base,prior);
            put(restored,"stamp",Metadata.stamp(m,full));
            if(!m.matchesRecord(a,m.size))continue;
            synchronized(a.db){
                d.beginTransaction();
                try{
                    try(Cursor saved=d.rawQuery("SELECT v FROM info WHERE k=?",new String[]{m.key})){
                        if(!saved.moveToFirst()||!same(applied,Metadata.localChanges(m,json(saved.getString(0)))))continue;
                    }
                    android.content.ContentValues v=new android.content.ContentValues();v.put("undone",1);
                    if(d.update("edit_history",v,"id=? AND undone=0",new String[]{id})!=1)continue;
                    d.execSQL("REPLACE INTO info VALUES (?,?)",new Object[]{m.key,restored.toString()});d.setTransactionSuccessful();
                }finally{d.endTransaction();}
                m.meta=restored;count++;a.db.edited();
            }
        }catch(InterruptedException stop){Thread.currentThread().interrupt();break;}
        catch(Exception unavailable){/* 单项读不到时保留其历史，其他项仍可撤销。 */}
        return count;
    }
}
