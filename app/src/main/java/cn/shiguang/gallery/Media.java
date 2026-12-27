package cn.shiguang.gallery;

import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import android.net.Uri;
import android.provider.MediaStore;
import android.os.Build;
import android.os.Bundle;
import org.json.*;
import java.util.*;
import java.io.*;
import java.text.SimpleDateFormat;

final class Media {
    Uri uri;
    String key,name,dir,mime;
    long time,size,duration,version,expires;
    int w,h;
    boolean video,trashed,inferredDate;
    volatile JSONObject meta=new JSONObject();
    String str(String field){return meta.optString(field,"");}
    String tags(){return str("tags");}
    long date(){return meta.optLong("date",time);}
    String place(){return str("place");}
    boolean motion(){return meta.optLong("motion")>0;}
    String stamp(){return size+"@"+version;}
    boolean needsFullFrame(){return w>0&&h>0&&Math.max(w,h)>=1.25*Math.min(w,h);}
    static String fmt(long time,String pattern){return new SimpleDateFormat(pattern,Locale.CHINA).format(new Date(time));}
    static String duration(long ms){return String.format(Locale.ROOT,"%d:%02d",ms/60000,ms/1000%60);}
    static String size(long n){return String.format(Locale.ROOT,n>1073741824?"%.2f GB":"%.1f MB",n>1073741824?n/1073741824.0:n/1048576.0);}
    static LinkedHashSet<String> split(String s){
        LinkedHashSet<String> set=new LinkedHashSet<>();
        for(String t:s.trim().split("[,，、;；\\s\u3000]+")) if(!t.isEmpty())set.add(t);
        return set;
    }
    static String join(Collection<String> set){return String.join(" ",set);}
    static void put(JSONObject obj,String k,Object value){
        try{obj.put(k,value);}catch(JSONException ex){throw new IllegalArgumentException(ex);}
    }
    static JSONObject json(String s){
        try{return new JSONObject(s);}catch(Exception e){return new JSONObject();}
    }
    static List<Media> list(Context ctx){return list(ctx,false);}
    static List<Media> list(Context ctx,boolean trashed){
        if(trashed&&Build.VERSION.SDK_INT<30)throw new UnsupportedOperationException();
        List<Media> result=new ArrayList<>();
        Store store=Store.get(ctx);
        Map<String,JSONObject> known=store.allMeta();
        for(boolean video:new boolean[]{false,true}){
            Uri collection=video?MediaStore.Video.Media.EXTERNAL_CONTENT_URI:MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            String[] fields={"_id","_display_name","bucket_display_name","mime_type","_size","datetaken","date_added","date_modified","width","height",video?"duration":"orientation","volume_name"};
            Bundle args=new Bundle();
            args.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,"_size>0");
            if(trashed){
                fields=Arrays.copyOf(fields,14);
                fields[12]=MediaStore.MediaColumns.IS_TRASHED;
                fields[13]=MediaStore.MediaColumns.DATE_EXPIRES;
                args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,MediaStore.MATCH_ONLY);
            }
            try(Cursor c=ctx.getContentResolver().query(collection,fields,args,null)){
                while(c!=null&&c.moveToNext()){
                    Media m=new Media();
                    if(trashed){
                        if(c.getInt(12)!=1)continue;
                        m.trashed=true;m.expires=c.getLong(13)*1000L;
                    }
                    m.video=video;
                    m.uri=ContentUris.withAppendedId(video?MediaStore.Video.Media.getContentUri(c.getString(11)):MediaStore.Images.Media.getContentUri(c.getString(11)),c.getLong(0));
                    m.key=m.uri.toString()+"#"+c.getLong(6);
                    m.name=c.isNull(1)?"未命名":c.getString(1);m.dir=c.isNull(2)?"其他":c.getString(2);m.mime=c.isNull(3)?"":c.getString(3);
                    m.size=c.getLong(4); m.time=c.getLong(5); m.inferredDate=m.time<=0;
                    if(m.inferredDate)m.time=c.getLong(6)*1000;
                    m.version=c.getLong(7);m.w=c.getInt(8);m.h=c.getInt(9);m.duration=video?c.getLong(10):0;
                    if(known.containsKey(m.key))m.meta=known.get(m.key);
                    result.add(m);
                }
            }catch(SecurityException ignore){}
        }
        if(trashed)result.sort((a,b)->Long.compare(b.expires,a.expires));
        else sort(result);
        return result;
    }
    /** A system approval can still leave individual items in the trash. Include restored items too. */
    static Set<String> confirmDeleted(Context context,Set<String> requested){
        Set<String> gone=new HashSet<>();
        if(Build.VERSION.SDK_INT<30)return gone;
        Bundle args=new Bundle();
        args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,MediaStore.MATCH_INCLUDE);
        for(String key:requested){
            int cut=key.lastIndexOf('#');
            if(cut<=0)continue;
            Uri uri=Uri.parse(key.substring(0,cut));
            if(!MediaStore.AUTHORITY.equals(uri.getAuthority()))continue;
            try(Cursor c=context.getContentResolver().query(uri,new String[]{MediaStore.MediaColumns.DATE_ADDED},args,null)){
                if(c!=null&&(!c.moveToFirst()||!key.equals(uri+"#"+c.getLong(0))))gone.add(key);
            }catch(RuntimeException unavailable){/* Keep local data if the provider cannot be queried. */}
        }
        return gone;
    }
    String remaining(long now){
        if(expires<=0)return "到期时间未知";
        long days=(expires-now+86399999L)/86400000L;
        return days<=0?"等待系统清理":"剩余 "+days+" 天";
    }
    static void sort(List<Media> list){list.sort((a,b)->Long.compare(b.date(),a.date()));}
    boolean writable(){return mime.equals("image/jpeg")||mime.equals("image/png")||mime.equals("image/webp")||mime.equals("video/mp4")||mime.equals("video/quicktime");}
    InputStream open(Context ctx,boolean original)throws IOException{
        Uri u=original?MediaStore.setRequireOriginal(uri):uri;
        InputStream s=ctx.getContentResolver().openInputStream(u);
        if(s==null)throw new IOException("无法读取文件");
        return s;
    }
    static final class Store extends SQLiteOpenHelper {
        static Store instance;
        static synchronized Store get(Context c){if(instance==null)instance=new Store(c.getApplicationContext());return instance;}
        Store(Context c){super(c,"gallery.sqlite",null,2);setWriteAheadLoggingEnabled(true);}
        public void onCreate(SQLiteDatabase d){
            d.execSQL("CREATE TABLE info (k TEXT PRIMARY KEY, v TEXT)");
            d.execSQL("CREATE TABLE features (k TEXT,kind TEXT,ms INTEGER,v BLOB,words TEXT, PRIMARY KEY(k,kind,ms))");
            d.execSQL("CREATE TABLE done (k TEXT,kind TEXT,stamp TEXT,PRIMARY KEY(k,kind))");
            createFeedback(d);
        }
        private void createFeedback(SQLiteDatabase d){
            // 只保存主动反馈的查询和媒体引用，不复制照片或向量。更新原件后旧反馈不再生效。
            d.execSQL("CREATE TABLE feedback (query TEXT,k TEXT,stamp TEXT,vote INTEGER,PRIMARY KEY(query,k))");
        }
        public void onUpgrade(SQLiteDatabase d,int old,int now){if(old<2)createFeedback(d);}
        synchronized void vote(String query,Media m,int vote){
            if(removed(m)||query.isEmpty())return;
            if(vote==0)getWritableDatabase().delete("feedback","query=? AND k=?",new String[]{query,m.key});
            else getWritableDatabase().execSQL("REPLACE INTO feedback VALUES (?,?,?,?)",new Object[]{query,m.key,m.stamp(),vote});
        }
        synchronized void resetVotes(String query){
            getWritableDatabase().delete("feedback","query=?",new String[]{query});
        }
        Map<Media,Integer> votes(String query,Map<String,Media> library){
            Map<Media,Integer> votes=new LinkedHashMap<>();
            try(Cursor c=getReadableDatabase().rawQuery("SELECT k,stamp,vote FROM feedback WHERE query=? ORDER BY rowid DESC",new String[]{query})){
                while(c.moveToNext()){
                    Media m=library.get(c.getString(0));
                    if(m!=null&&m.stamp().equals(c.getString(1)))votes.put(m,c.getInt(2));
                }
            }
            return votes;
        }
        void save(Media m){getWritableDatabase().execSQL("REPLACE INTO info VALUES (?,?)",new Object[]{m.key,m.meta.toString()});}
        Map<String,JSONObject> allMeta(){
            Map<String,JSONObject> map=new HashMap<>();
            try(Cursor c=getReadableDatabase().rawQuery("SELECT * FROM info",null)){
                while(c.moveToNext())map.put(c.getString(0),json(c.getString(1)));
            }return map;
        }
        // Never let an in-flight frame put a deleted item back into the index.
        private final Set<String> removed=new HashSet<>();
        synchronized void newSession(){removed.clear();}
        synchronized boolean removed(Media m){return removed.contains(m.key);}
        synchronized void begin(Media m,String kind){
            getWritableDatabase().delete("features","k=? AND kind=?",new String[]{m.key,kind});
            getWritableDatabase().delete("done","k=? AND kind=?",new String[]{m.key,kind});
        }
        synchronized void mark(Media m,String kind){
            if(removed(m))return;
            getWritableDatabase().execSQL("REPLACE INTO done VALUES (?,?,?)",new Object[]{m.key,kind,m.stamp()});
        }
        Map<String,String> done(String kind){
            Map<String,String> result=new HashMap<>();
            try(Cursor c=getReadableDatabase().rawQuery("SELECT k,stamp FROM done WHERE kind=?",new String[]{kind})){
                while(c.moveToNext())result.put(c.getString(0),c.getString(1));
            }return result;
        }
        synchronized void add(Media m,String kind,long ms,byte[] v,String words){
            if(removed(m))return;
            getWritableDatabase().execSQL("REPLACE INTO features VALUES (?,?,?,?,?)",new Object[]{m.key,kind,ms,v,words});
        }
        // 各通道都必须有完成标记，查询端再与当前媒体版本比对，避免搜到中断或已过期的数据。
        Cursor rows(String kind){return getReadableDatabase().rawQuery("SELECT f.k,f.ms,f.v,f.words,d.stamp FROM features f "+
                "JOIN done d ON d.k=f.k AND d.kind=f.kind WHERE f.kind=?",new String[]{kind});}
        Cursor visualRows(){
            // 按文件归并多视角，只保留一份最佳特征参与精排，避免视频帧数影响分布。
            return getReadableDatabase().rawQuery("SELECT f.k,f.ms,f.v,d.stamp,f.kind FROM features f "+
                    "JOIN done d ON d.k=f.k AND d.kind=f.kind WHERE f.kind IN ('visual','visualFull',?) ORDER BY f.k",new String[]{Indexer.DETAIL});
        }
        byte[] first(Media m,String kind){
            try(Cursor c=getReadableDatabase().rawQuery("SELECT f.v FROM features f JOIN done d ON d.k=f.k AND d.kind=f.kind "+
                    "WHERE f.k=? AND f.kind=? AND d.stamp=? ORDER BY f.ms LIMIT 1",new String[]{m.key,kind,m.stamp()})){
                return c.moveToFirst()?c.getBlob(0):null;
            }
        }
        synchronized void clearAnalysis(){
            SQLiteDatabase d=getWritableDatabase();
            d.beginTransaction();
            try{
                d.delete("features",null,null);d.delete("done",null,null);d.delete("feedback",null,null);
                d.setTransactionSuccessful();
            }finally{d.endTransaction();}
        }
        void removeAnalysis(Collection<String> keys){remove(keys,false);}
        void removePermanently(Collection<String> keys){remove(keys,true);}
        private synchronized void remove(Collection<String> keys,boolean permanent){
            if(keys.isEmpty())return;
            removed.addAll(keys);
            SQLiteDatabase d=getWritableDatabase();
            d.beginTransaction();
            try{
                for(String key:keys){
                    d.delete("features","k=?",new String[]{key});
                    d.delete("done","k=?",new String[]{key});
                    d.delete("feedback","k=?",new String[]{key});
                    if(permanent)d.delete("info","k=?",new String[]{key});
                }
                d.setTransactionSuccessful();
            }finally{d.endTransaction();}
        }
    }
}
