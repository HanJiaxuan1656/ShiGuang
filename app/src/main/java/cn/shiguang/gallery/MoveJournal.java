package cn.shiguang.gallery;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** 文件发布、数据库合并、设置持久化是三个独立的完成点。断开连接不等于其中任何一步失败。 */
final class MoveJournal {
    private final SQLiteDatabase db;
    private final String source;
    private final Map<String,String> pendingPrefs=new LinkedHashMap<>();
    MoveJournal(Context c,String source){db=Media.Store.get(c).getWritableDatabase();this.source=source;}
    static void create(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS move_targets (ticket TEXT PRIMARY KEY,k TEXT NOT NULL,merged INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS move_merged (source TEXT PRIMARY KEY,hash TEXT NOT NULL,k TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS move_seen (token TEXT PRIMARY KEY,k TEXT NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS move_seen_key ON move_seen(k)");
        db.execSQL("CREATE INDEX IF NOT EXISTS move_target_key ON move_targets(k)");
        db.execSQL("CREATE INDEX IF NOT EXISTS move_merged_key ON move_merged(k)");
    }
    static String token(Object... parts)throws Exception{
        JSONArray data=new JSONArray();for(Object v:parts)data.put(v);
        return MoveTransfer.digest(data.toString().getBytes(StandardCharsets.UTF_8));
    }
    static String ticket(MoveBook.Item item,JSONObject changes)throws Exception{
        // 仅按源文件与本机字段确定版本。新增照片导致清单换序、切换索引选项都不影响此标识。
        JSONArray fields=new JSONArray();
        for(String key:Metadata.EDITABLE)if(changes.has(key)){fields.put(key);fields.put(changes.get(key));}
        return token(item.id,item.hash,fields);
    }
    void lookup(MoveBook.Item f){
        try(Cursor cur=db.rawQuery("SELECT k,merged FROM move_targets WHERE ticket=?",new String[]{f.ticket})){
            if(cur.moveToFirst()){f.previous=cur.getString(0);f.merged=cur.getInt(1)==1;return;}
        }
        // 新 ticket 未命中时，查是否曾合并过同一来源原件，避免新机撤销后被旧机新版本覆盖。
        try(Cursor cur=db.rawQuery("SELECT k FROM move_merged WHERE source=? AND hash=?",new String[]{f.id,f.hash})){
            if(cur.moveToFirst()){f.previous=cur.getString(0);f.everMerged=true;}
        }
        // 旧版本的回执仅证明原件出现过，不能据此跳过尚未提交的编辑。
        if(f.previous==null)try(Cursor cur=db.rawQuery("SELECT k FROM move_files WHERE source=? AND digest=?",new String[]{f.id,f.hash})){
            if(cur.moveToFirst())f.previous=cur.getString(0);
        }
        if(f.previous!=null&&f.appliedBatch!=null){
            // 从 0.8.0 升级时，已导入的同一批历史可证明用户的后续撤销不能被旧备份覆盖。
            try(Cursor cur=db.rawQuery("SELECT applied FROM edit_history WHERE k=? AND batch=? AND applied IS NOT NULL",new String[]{f.previous,f.appliedBatch})){
                while(cur.moveToNext())if(EditHistory.same(f.overrides,Media.json(cur.getString(0)))){f.merged=true;f.everMerged=false;break;}
            }
        }
    }
    void beforePublish(MoveBook.Item f,String key){
        db.execSQL("REPLACE INTO move_targets VALUES(?,?,0)",new Object[]{f.ticket,key});
    }
    void fileReady(MoveBook.Item f){
        if(!f.merged)beforePublish(f,f.dst.key);
    }
    void markMerged(MoveBook.Item f){
        db.execSQL("REPLACE INTO move_targets VALUES(?,?,1)",new Object[]{f.ticket,f.dst.key});
        db.execSQL("INSERT OR REPLACE INTO move_merged VALUES(?,?,?)",new Object[]{f.id,f.hash,f.dst.key});
        db.delete("move_files","source=?",new String[]{f.id});
    }
    private boolean seen(String token){
        try(Cursor cur=db.rawQuery("SELECT 1 FROM move_seen WHERE token=?",new String[]{token})){return cur.moveToFirst();}
    }
    private void mark(String token,String key){db.execSQL("INSERT OR IGNORE INTO move_seen VALUES(?,?)",new Object[]{token,key});}
    boolean firstRow(MoveBook.Item item,JSONArray row)throws Exception{
        // 跳过清单中的序号：它会随图库排序变化。与业务表同一 SQLite 事务提交。
        // 搜索反馈按来源原件+内容+目标去重，不绑定 item.ticket，避免旧机改字段后复活已删反馈。
        String kind=row.getString(0),key=item.dst.key;
        JSONArray values=new JSONArray();for(int i=2;i<row.length();i++)values.put(row.get(i));
        String scope="vote".equals(kind)?item.id+item.hash:item.ticket;
        String token=token(scope,key,kind,values);
        if(seen(token))return false;mark(token,key);return true;
    }
    boolean firstPreference(MoveBook.Item f,String name,Object value)throws Exception{
        String key=f==null?"":f.dst.key;
        String token=token("pref",f==null?source:f.id+f.hash,key,name,value);
        if(seen(token))return false;
        pendingPrefs.put(token,key);return true;
    }
    void preferencesSaved(){
        db.beginTransaction();
        try{pendingPrefs.forEach(this::mark);db.setTransactionSuccessful();}finally{db.endTransaction();}
    }
    // 在系统发布前保留实际分配的 URI 和添加时间。回调丢失后也能精确区分内容相同的两份文件。
    static String pendingKey(Context c,Uri uri)throws IOException{
        String[] fields={"_id","date_added","_display_name","mime_type","_size","is_pending"};
        try(Cursor cur=c.getContentResolver().query(uri,fields,null,null,null)){
            if(cur==null||cur.getCount()!=1||!cur.moveToFirst()||cur.isNull(0)||cur.isNull(1)||cur.getInt(5)!=1||cur.getLong(0)!=android.content.ContentUris.parseId(uri))
                throw new IOException("无法确认系统待发布项");
            return uri+"#"+cur.getLong(1);
        }
    }
}
