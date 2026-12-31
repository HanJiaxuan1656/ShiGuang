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
    String key,name,dir,mime,relativePath;
    long time,added,size,duration,version,expires;
    // 保留换机前的时间线基准，不改 MediaStore 身份和文件时间。
    Long movedTime;
    String movedPath;
    boolean movedInferred;
    int w,h,orientation;
    boolean video,trashed,inferredDate;
    volatile JSONObject meta=new JSONObject();
    int displayWidth(){return !video&&(orientation==90||orientation==270)?h:w;}
    int displayHeight(){return !video&&(orientation==90||orientation==270)?w:h;}
    String str(String field){return meta.optString(field,"");}
    String tags(){return str("tags");}
    long baseTime(){return movedTime==null?time:movedTime;}
    boolean missingTime(){return movedTime==null?inferredDate:movedInferred;}
    long date(){return meta.optLong("date",baseTime());}
    // 时间线可以用系统添加日期占位，但参考图只能提供明确的文件、本机或系统拍摄时间。
    Long captureDate(){
        JSONObject snapshot=meta;
        if(snapshot.has("date"))return snapshot.optLong("date");
        return missingTime()||baseTime()==0?null:Long.valueOf(baseTime());
    }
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
    static boolean sameLibrary(List<Media> old,List<Media> next){
        if(old.size()!=next.size())return false;
        for(int i=0;i<old.size();i++){
            Media a=old.get(i),b=next.get(i);
            if(!sameRecord(a,b))return false;
        }
        return true;
    }
    private static boolean sameRecord(Media a,Media b){
        return a.key.equals(b.key)&&a.time==b.time&&a.version==b.version&&a.size==b.size&&
               a.expires==b.expires&&a.w==b.w&&a.h==b.h&&a.orientation==b.orientation&&a.duration==b.duration&&
               Objects.equals(a.name,b.name)&&Objects.equals(a.dir,b.dir)&&Objects.equals(a.relativePath,b.relativePath)&&
               Objects.equals(a.mime,b.mime)&&a.inferredDate==b.inferredDate;
    }
    // 系统清单仍是删除、撤销权限和离线存储卷的唯一依据；只为新增/变化项目取 SQLite 和解析 JSON。
    static List<Media> refresh(Context ctx,List<Media> previous){
        return hydrate(ctx,inventory(ctx),previous,false);
    }
    static List<Media> inventory(Context ctx){return list(ctx,false,false);}
    static boolean singleChange(Uri uri,int flags){
        if(Build.VERSION.SDK_INT<30||uri==null||!"content".equals(uri.getScheme())||!MediaStore.AUTHORITY.equals(uri.getAuthority()))return false;
        if((flags&(ContentResolver.NOTIFY_INSERT|ContentResolver.NOTIFY_UPDATE))==0||(flags&ContentResolver.NOTIFY_DELETE)!=0)return false;
        List<String> path=uri.getPathSegments();
        return path.size()==4&&MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(path.get(0))&&
            (path.get(1).equals("images")||path.get(1).equals("video"))&&path.get(2).equals("media")&&
            path.get(3).matches("[0-9]+")&&uri.getQuery()==null&&uri.getFragment()==null;
    }
    static List<Media> refresh(Context ctx,List<Media> previous,Uri item){
        // 仅信任明确的已发布单项。空结果可能是合成中、移入回收站或权限变化，不能直接删掉旧行。
        if(previous!=null&&item!=null){
            List<Media> rows;
            try{rows=list(ctx,false,false,item);}catch(RuntimeException unsupported){rows=Collections.emptyList();}
            if(rows.size()==1&&rows.get(0).size>0&&item.equals(rows.get(0).uri)){
                Media next=rows.get(0);List<Media> updated=new ArrayList<>(previous.size()+1);
                for(Media old:previous){
                    if(item.equals(old.uri)){
                        if(sameRecord(old,next))return previous;
                    }else updated.add(old);
                }
                Store.get(ctx).hydrate(rows);updated.add(next);sort(updated);return updated;
            }
        }
        return refresh(ctx,previous);
    }
    static List<Media> hydrate(Context ctx,List<Media> result,List<Media> previous,boolean trash){
        Map<String,Media> known=new HashMap<>();
        if(previous!=null)for(Media item:previous)known.put(item.key,item);
        List<Media> changed=new ArrayList<>();
        for(int i=0;i<result.size();i++){
            Media next=result.get(i),old=known.get(next.key);
            // 媒体对象属于各自清单，只复用只读的元数据快照，避免旧相似结果仍引用上一轮的操作对象。
            if(old!=null&&sameRecord(old,next)){
                next.meta=old.meta;next.added=old.added;next.movedTime=old.movedTime;next.movedPath=old.movedPath;next.movedInferred=old.movedInferred;
            }
            else changed.add(next);
        }
        if(previous!=null&&changed.isEmpty()&&previous.size()==result.size())return previous;
        if(!changed.isEmpty())Store.get(ctx).hydrate(changed);
        if(trash)result.sort((a,b)->Long.compare(b.expires,a.expires));else sort(result);
        return result;
    }
    static List<Media> list(Context ctx,boolean trashed){return list(ctx,trashed,true);}
    static Media published(Context ctx,Uri uri){
        List<Media> rows=list(ctx,false,false,uri,null,true);
        return rows.size()==1&&uri.equals(rows.get(0).uri)?rows.get(0):null;
    }
    static List<Media> forMove(Context ctx){return list(ctx,false,true,null,null,true);}
    static Set<String> trashKeys(Context ctx){
        // 刷新正常图库时只核对键，不再为回收站额外加载整库元数据或排序。
        Set<String> keys=new HashSet<>();
        for(Media m:list(ctx,true,false))keys.add(m.key);
        return keys;
    }
    // 多选和大图期间会推迟图库刷新。系统操作只接收 URI，必须先核对它仍指向选中的媒体。
    // 任一项不再可见、已被替换或状态变化时取消整批，不能悄悄改成操作其中的某几项。
    static void requireCurrent(Context ctx,List<Media> items,boolean trash)throws IOException{
        String message=trash?"回收站内容已变化，请重新打开最近删除并选择。":"文件已变化或不再可见，请刷新后重新选择。";
        if(items.isEmpty())throw new IOException(message);
        Map<String,Media> pending=new HashMap<>();Set<String> ids=new HashSet<>();
        for(Media m:items){
            if(m.trashed!=trash||pending.put(m.key,m)!=null)throw new IOException(message);
            ids.add(m.uri.getLastPathSegment());
        }
        // 小批量按 ID 查，跨卷同号仍由完整 URI 和添加时间区分。大批量只读一次清单，不加载 EXIF。
        String[] filter=ids.size()<=400?ids.toArray(new String[0]):null;
        for(Media current:list(ctx,trash,false,null,filter)){
            Media old=pending.remove(current.key);
            if(old!=null&&(!current.uri.equals(old.uri)||!current.name.equals(old.name)||!current.mime.equals(old.mime)
                    ||current.expires!=old.expires||!current.stamp().equals(old.stamp())))throw new IOException(message);
        }
        if(!pending.isEmpty())throw new IOException(message);
    }
    private static List<Media> list(Context ctx,boolean trashed,boolean metadata){return list(ctx,trashed,metadata,null);}
    private static List<Media> list(Context ctx,boolean trashed,boolean metadata,Uri item){return list(ctx,trashed,metadata,item,null);}
    private static List<Media> list(Context ctx,boolean trashed,boolean metadata,Uri item,String[] ids){
        return list(ctx,trashed,metadata,item,ids,false);
    }
    private static List<Media> list(Context ctx,boolean trashed,boolean metadata,Uri item,String[] ids,boolean strict){
        if(trashed&&Build.VERSION.SDK_INT<30)throw new UnsupportedOperationException();
        List<Media> result=new ArrayList<>();
        Set<Uri> seen=new HashSet<>();
        int readable=0,denied=0;
        // 部分系统在分类集合中隐藏了已删除项，但仍通过文件集合公开它们。
        // 两条查询路径都必须读到 IS_TRASHED=1，不能根据文件名或相册消失推断删除。
        for(int source=0;source<(trashed?3:2);source++){
            boolean files=source==2;
            Uri collection=files?MediaStore.Files.getContentUri("external"):
                    source==1?MediaStore.Video.Media.EXTERNAL_CONTENT_URI:MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            if(item!=null){
                List<String> segs=item.getPathSegments();
                if(segs.size()<2)continue;
                if((source==1)!=segs.get(1).equals("video"))continue;
                collection=item;
            }
            String[] fields={"_id","_display_name","bucket_display_name","mime_type","_size","datetaken","date_added","date_modified","width","height",source==0?"orientation":"duration","volume_name"};
            Bundle args=new Bundle();
            if(trashed){
                fields=Arrays.copyOf(fields,files?15:14);
                fields[12]=MediaStore.MediaColumns.IS_TRASHED;
                fields[13]=MediaStore.MediaColumns.DATE_EXPIRES;
                if(files){
                    fields[14]=MediaStore.Files.FileColumns.MEDIA_TYPE;
                    args.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,"is_trashed=1 AND media_type IN (1,3)");
                }
                args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,files?MediaStore.MATCH_INCLUDE:MediaStore.MATCH_ONLY);
            }else{
                // 同名目录可能分属不同路径或存储卷。保留桶名供旧搜索使用，另取 Android 10+ 的相对路径。
                fields=Arrays.copyOf(fields,13);fields[12]=MediaStore.MediaColumns.RELATIVE_PATH;
                args.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,"_size>0 AND is_pending=0"+
                    (Build.VERSION.SDK_INT>=30?" AND is_trashed=0":""));
            }
            if(ids!=null){
                String where=args.getString(ContentResolver.QUERY_ARG_SQL_SELECTION);
                args.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,(where==null?"":where+" AND ")+"_id IN ("+placeholders(ids.length)+")");
                args.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,ids);
            }
            try(Cursor c=queryCompat(ctx.getContentResolver(),collection,fields,args)){
                if(c==null){if(strict)throw new IllegalStateException("系统未返回完整媒体清单");continue;}
                while(c.moveToNext()){
                    int type=files?c.getInt(14):source==1?3:1;
                    if(type!=MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE&&type!=MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO)continue;
                    boolean video=type==MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO;
                    Media m=new Media();
                    if(trashed){
                        if(c.getInt(12)!=1)continue;
                        m.trashed=true;m.expires=c.getLong(13)*1000L;
                    }
                    if(c.isNull(11)||c.isNull(0)){
                        if(strict)throw new IllegalStateException("部分文件缺少存储卷或编号");continue;
                    }
                    m.video=video;
                    if(!trashed)m.relativePath=c.getString(12);
                    m.uri=ContentUris.withAppendedId(video?MediaStore.Video.Media.getContentUri(c.getString(11)):MediaStore.Images.Media.getContentUri(c.getString(11)),c.getLong(0));
                    if(trashed&&!seen.add(m.uri))continue;
                    m.key=m.uri.toString()+"#"+c.getLong(6);
                    m.name=c.isNull(1)?"未命名":c.getString(1);m.dir=c.isNull(2)?"其他":c.getString(2);m.mime=c.isNull(3)?"":c.getString(3);
                    m.size=c.getLong(4);m.added=c.getLong(6)*1000L; m.time=c.getLong(5); m.inferredDate=c.isNull(5)||m.time==0;
                    if(m.inferredDate)m.time=c.getLong(6)*1000;
                    m.version=c.getLong(7);m.w=c.getInt(8);m.h=c.getInt(9);m.orientation=video?0:c.getInt(10);m.duration=video?c.getLong(10):0;
                    result.add(m);
                }
                readable++;
            }catch(SecurityException ignore){
                denied++;
                if(strict)throw new IllegalStateException("无法访问全部照片和视频，请核对权限");
                // 只授予照片权限时，视频集合可能不可读。
            }catch(RuntimeException e){if(!trashed)throw e;}
        }
        if(trashed&&(readable==0||(denied>=2&&result.isEmpty())))throw new IllegalStateException("无法读取回收站");
        return metadata?hydrate(ctx,result,null,trashed):result;
    }
    // Android 10 (API 29) 会忽略 Bundle 中的 QUERY_ARG_SQL_SELECTION，需退回传统 selection 参数。
    private static Cursor queryCompat(ContentResolver cr,Uri uri,String[] fields,Bundle args){
        if(Build.VERSION.SDK_INT>=30)return cr.query(uri,fields,args,null);
        String sel=args.getString(ContentResolver.QUERY_ARG_SQL_SELECTION);
        String[] selArgs=args.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS);
        return cr.query(uri,fields,sel,selArgs,null);
    }
    // 外部批量移除时按卷和类型分组。集合查询必须完整读完才提交该批；失败或权限不明时宁可保留。
    // 部分 ROM 在分类集合隐藏回收站项，分类集合缺失时再查 MediaStore.Files 复核。
    static Set<String> confirmMissing(Context context,Set<String> requested){
        if(Build.VERSION.SDK_INT<30)return Collections.emptySet();
        if(requested.size()<2)return confirmDeleted(context,requested);
        Map<Uri,List<String>> groups=new HashMap<>();
        for(String key:requested){
            Uri uri=Uri.parse(key);
            if(!MediaStore.AUTHORITY.equals(uri.getAuthority())||uri.getFragment()==null)continue;
            try{ContentUris.parseId(uri);}catch(RuntimeException bad){continue;}
            Uri collection=ContentUris.removeId(uri.buildUpon().fragment(null).build());
            if(collection.getPathSegments().size()<2)continue;
            groups.computeIfAbsent(collection,k->new ArrayList<>()).add(key);
        }
        Set<String> gone=new HashSet<>();
        for(Map.Entry<Uri,List<String>> group:groups.entrySet()){
            List<String> keys=group.getValue();Uri collection=group.getKey();
            String volume=collection.getPathSegments().get(0);
            boolean video="video".equals(collection.getPathSegments().get(1));
            for(int start=0;start<keys.size();start+=300){
                List<String> batch=keys.subList(start,Math.min(start+300,keys.size()));
                String[] ids=new String[batch.size()];
                for(int i=0;i<ids.length;i++)ids[i]=Uri.parse(batch.get(i)).getLastPathSegment();
                Bundle args=new Bundle();
                args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,MediaStore.MATCH_INCLUDE);
                args.putInt(MediaStore.QUERY_ARG_MATCH_PENDING,MediaStore.MATCH_INCLUDE);
                args.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,"_id IN ("+placeholders(ids.length)+")");
                args.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,ids);
                Set<String> absent=new HashSet<>(batch);
                try(Cursor c=queryCompat(context.getContentResolver(),collection,new String[]{"_id","date_added"},args)){
                    if(!excludePresent(c,collection,ids,absent))continue;
                }catch(RuntimeException unavailable){continue;}
                if(absent.isEmpty())continue;
                if(Build.VERSION.SDK_INT>=30){
                    // 对分类集合未查到的 ID 再通过 Files 集合复核，防止部分 ROM 隐藏已删除项。
                    String[] missIds=new String[absent.size()];int idx=0;
                    for(String k:absent)missIds[idx++]=Uri.parse(k).getLastPathSegment();
                    Bundle fArgs=new Bundle();
                    fArgs.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,MediaStore.MATCH_INCLUDE);
                    fArgs.putInt(MediaStore.QUERY_ARG_MATCH_PENDING,MediaStore.MATCH_INCLUDE);
                    fArgs.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,"_id IN ("+placeholders(missIds.length)+") AND media_type=?");
                    String[] fSelArgs=Arrays.copyOf(missIds,missIds.length+1);
                    fSelArgs[missIds.length]=video?"3":"1";
                    fArgs.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,fSelArgs);
                    try(Cursor fc=context.getContentResolver().query(MediaStore.Files.getContentUri(volume),new String[]{"_id","date_added"},fArgs,null)){
                        if(!excludePresent(fc,collection,missIds,absent))continue;
                    }catch(RuntimeException unavailable){continue;}
                }
                gone.addAll(absent);
            }
        }
        return gone;
    }
    // 同一卷内每个 ID 只能出现一次。若提供程序忽略过滤条件或返回重复行，整批留到下次复核。
    private static boolean excludePresent(Cursor rows,Uri collection,String[] ids,Set<String> absent){
        if(rows==null)return false;
        Set<String> expected=new HashSet<>(Arrays.asList(ids));
        while(rows.moveToNext()){
            if(rows.isNull(0)||rows.isNull(1)||!expected.remove(rows.getString(0)))return false;
            absent.remove(ContentUris.withAppendedId(collection,rows.getLong(0))+"#"+rows.getLong(1));
        }
        return true;
    }
    static String placeholders(int count){return String.join(",",Collections.nCopies(count,"?"));}
    /** A system approval can still leave individual items in the trash. Include restored items too. */
    static Set<String> confirmDeleted(Context context,Set<String> requested){
        Set<String> gone=new HashSet<>();
        if(Build.VERSION.SDK_INT<30)return gone;
        Bundle args=new Bundle();
        args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,MediaStore.MATCH_INCLUDE);
        args.putInt(MediaStore.QUERY_ARG_MATCH_PENDING,MediaStore.MATCH_INCLUDE);
        for(String key:requested){
            int cut=key.lastIndexOf('#');
            if(cut<=0)continue;
            Uri uri=Uri.parse(key.substring(0,cut));
            if(!MediaStore.AUTHORITY.equals(uri.getAuthority()))continue;
            String[] fields={"_id","date_added"};
            try(Cursor c=context.getContentResolver().query(uri,fields,args,null)){
                if(c==null)continue;
                if(!absentOrReplaced(c,uri,key))continue;
                // 分类集合未命中时再查 MediaStore.Files，避免把仍在回收站中的项判为永久删除。
                List<String> path=uri.getPathSegments();
                if(path.size()!=4||!"media".equals(path.get(2)))continue;
                String volume=path.get(0);
                boolean video="video".equals(path.get(1));
                Bundle fArgs=new Bundle();
                fArgs.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,MediaStore.MATCH_INCLUDE);
                fArgs.putInt(MediaStore.QUERY_ARG_MATCH_PENDING,MediaStore.MATCH_INCLUDE);
                fArgs.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,"_id=? AND media_type=?");
                fArgs.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,new String[]{path.get(3),video?"3":"1"});
                try(Cursor fc=context.getContentResolver().query(MediaStore.Files.getContentUri(volume),fields,fArgs,null)){
                    if(fc!=null&&absentOrReplaced(fc,uri,key))gone.add(key);
                }
            }catch(RuntimeException unavailable){/* Keep local data if the provider cannot be queried. */}
        }
        return gone;
    }
    // 单项查询若缺少添加时间或返回多行，无法证明原记录已删除，保留其收藏和索引。
    private static boolean absentOrReplaced(Cursor c,Uri uri,String key){
        if(!c.moveToFirst())return true;
        return !c.isNull(0)&&!c.isNull(1)&&c.getLong(0)==ContentUris.parseId(uri)
                &&!key.equals(uri+"#"+c.getLong(1))&&!c.moveToNext();
    }
    String remaining(long now){
        if(expires<=0)return "到期时间未知";
        long days=(expires-now+86399999L)/86400000L;
        return days<=0?"等待系统清理":"剩余 "+days+" 天";
    }
    static void sort(List<Media> list){list.sort((a,b)->Long.compare(b.date(),a.date()));}
    boolean writable(){
        if(video)return "video/mp4".equals(mime)||"video/quicktime".equals(mime);
        // 这里只决定编辑入口是否可用。真正写入时仍要重新核对本次读到的原件，不能信任缓存。
        return supportedPhotoType(meta.optString("imageMime",mime));
    }
    static boolean supportedPhotoType(String type){
        return "image/jpeg".equals(type)||"image/png".equals(type)||"image/webp".equals(type);
    }
    // 多选期间不会刷新网格。相机可能在此时完成 HDR 合成，导致选中时的大小过期。
    // 仅在原记录、名称、类型和实际读取长度都能对上时接受新大小。
    boolean matchesCompletedPhoto(Context ctx,long bytes)throws InterruptedException{
        return !video&&bytes>0&&matchesRecord(ctx,bytes);
    }
    // 正常覆盖核对实际长度；失败回滚时文件可能已经被截断，只核对记录身份和发布状态。
    boolean matchesRecord(Context ctx,long bytes)throws InterruptedException{
        if(trashed||uri==null||!MediaStore.AUTHORITY.equals(uri.getAuthority()))return false;
        // Android 10 允许另存，但还没有 is_trashed 列；仍须核对身份、发布状态与大小。
        boolean supportsTrash=Build.VERSION.SDK_INT>=30;
        String[] fields={"_id","date_added","_display_name","mime_type","_size","is_pending","is_trashed"};
        if(!supportsTrash)fields=Arrays.copyOf(fields,6);
        for(int delay:new int[]{0,150,350,650}){
            if(delay>0)Thread.sleep(delay);
            try(Cursor c=ctx.getContentResolver().query(uri,fields,null,null,null)){
                if(c==null||c.getCount()!=1||!c.moveToFirst()||c.isNull(0)||c.isNull(1)||c.getLong(0)!=ContentUris.parseId(uri)
                        ||!key.equals(uri+"#"+c.getLong(1))||!name.equals(c.getString(2))
                        ||!mime.equals(c.getString(3))||supportsTrash&&(c.isNull(6)||c.getInt(6)!=0))return false;
                if(!c.isNull(5)&&c.getInt(5)==0&&(bytes<0||!c.isNull(4)&&c.getLong(4)==bytes))return true;
            }catch(RuntimeException unavailable){return false;}
        }
        return false;
    }
    InputStream open(Context ctx,boolean original)throws IOException{
        Uri u=original?MediaStore.setRequireOriginal(uri):uri;
        InputStream s=ctx.getContentResolver().openInputStream(u);
        if(s==null)throw new IOException("无法读取文件");
        return s;
    }
    static final class Store extends SQLiteOpenHelper {
        static Store instance;
        // 本机编辑不会触发 MediaStore 通知。供其他窗口判断是否还能复用原来的元数据快照。
        private volatile long editRevision;
        long editRevision(){return editRevision;}
        synchronized void edited(){editRevision++;}
        static synchronized Store get(Context c){if(instance==null)instance=new Store(c.getApplicationContext());return instance;}
        private final Context context;
        Store(Context c){super(c,"gallery.sqlite",null,7);context=c.getApplicationContext();setWriteAheadLoggingEnabled(true);}
        private boolean locationAllowed(){
            return context.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION)==android.content.pm.PackageManager.PERMISSION_GRANTED;
        }
        public void onCreate(SQLiteDatabase d){
            d.execSQL("CREATE TABLE info (k TEXT PRIMARY KEY, v TEXT)");
            d.execSQL("CREATE TABLE features (k TEXT,kind TEXT,ms INTEGER,v BLOB,words TEXT, PRIMARY KEY(k,kind,ms))");
            d.execSQL("CREATE TABLE done (k TEXT,kind TEXT,stamp TEXT,PRIMARY KEY(k,kind))");
            createFeedback(d);createIndexes(d);EditHistory.create(d);MoveBook.createTables(d);
        }
        private void createFeedback(SQLiteDatabase d){
            // 只保存主动反馈的查询和媒体引用，不复制照片或向量。更新原件后旧反馈不再生效。
            d.execSQL("CREATE TABLE feedback (query TEXT,k TEXT,stamp TEXT,vote INTEGER,PRIMARY KEY(query,k))");
        }
        private void createIndexes(SQLiteDatabase d){
            d.execSQL("CREATE INDEX IF NOT EXISTS features_by_kind ON features(kind,k,ms)");
            d.execSQL("CREATE INDEX IF NOT EXISTS done_by_kind ON done(kind,k,stamp)");
            d.execSQL("CREATE INDEX IF NOT EXISTS feedback_by_media ON feedback(k)");
        }
        public void onUpgrade(SQLiteDatabase d,int old,int now){
            if(old<2)createFeedback(d);
            if(old<3)createIndexes(d);
            if(old<4)EditHistory.create(d);
            if(old<5)MoveBook.createTables(d);
            else if(old<7)MoveJournal.create(d);
        }
        synchronized void vote(String query,Media m,int vote){
            // removed 仅用于拦截旧索引任务的迟到结果。恢复后用户可立即对当前媒体反馈，
            // 不必等下一次分析；回收站项自身仍不能参与反馈。
            if(m.trashed||hidden.contains(m.key)||query.isEmpty())return;
            if(vote!=0)track(m.key);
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
        synchronized boolean saveScan(Media m,JSONObject before,JSONObject scan){
            return !Main.changingFiles&&saveRead(m,before,scan);
        }
        // 导入、撤销和补时间通过新清单写入，旧清单中同一照片的 meta 引用可能完全没变。
        // 首次扫描只能插入，已有记录只能按读取前的快照条件更新，绝不无条件替换新记录。
        synchronized boolean saveRead(Media m,JSONObject before,JSONObject scan){
            if(m.meta!=before)return false;
            SQLiteDatabase db=getWritableDatabase();ContentValues values=new ContentValues();
            values.put("v",scan.toString());
            if(before.length()==0){
                values.put("k",m.key);
                if(db.insertWithOnConflict("info",null,values,SQLiteDatabase.CONFLICT_IGNORE)!=-1){
                    if(m.meta!=before)return false;
                    m.meta=scan;return true;
                }
                values.remove("k");
            }
            String raw;
            try(Cursor c=db.rawQuery("SELECT v FROM info WHERE k=?",new String[]{m.key})){
                if(!c.moveToFirst())return false;
                raw=c.getString(0);
            }
            // 旧版本机快照在加载时修正过日期和 stamp，核对修正后的内容，SQL 仍比较磁盘原文。
            if(!raw.equals(before.toString())){
                JSONObject current=cached(m,raw,locationAllowed());
                if(!EditHistory.same(current,before)){
                    if(m.meta==before)m.meta=current;
                    return false;
                }
            }
            if(m.meta!=before||db.update("info",values,"k=? AND v=?",new String[]{m.key,raw})!=1)return false;
            if(m.meta!=before)return false;
            m.meta=scan;return true;
        }
        private static JSONObject cached(Media m,String raw,boolean location){
            JSONObject cached=json(raw);
            if(cached.optBoolean("local")&&!cached.has("overrides")){
                // 升级仅修正旧版将添加时间写入快照的问题，不改原件。
                if(m.inferredDate&&cached.optLong("date")==m.time)cached.remove("date");
                cached.remove("stamp");
            }
            if(!location&&cached.has("gps")&&!Metadata.localChanges(m,cached).has("gps")){
                cached.remove("gps");cached.remove("stamp");
            }
            return cached;
        }
        synchronized void save(Media m){getWritableDatabase().execSQL("REPLACE INTO info VALUES (?,?)",new Object[]{m.key,m.meta.toString()});}
        // 恢复、撤销和编辑器可能各持有一份图库清单。只比较本机改动，允许后台扫描补全原图字段；
        // 比较失败时不能用旧对象覆盖数据库，更不能把旧值登记成下一次撤销的起点。
        synchronized JSONObject checkedSnapshot(Media m){
            try(Cursor c=getReadableDatabase().rawQuery("SELECT v FROM info WHERE k=?",new String[]{m.key})){
                if(c.moveToFirst()){
                    JSONObject saved=cached(m,c.getString(0),locationAllowed());
                    if(EditHistory.same(Metadata.localChanges(m,saved),Metadata.localChanges(m)))return saved;
                }else if(!m.meta.has("overrides"))return m.meta; // 首次编辑，尚无缓存行。
            }
            throw new IllegalStateException("本机信息已变化，请刷新后重新确认");
        }
        synchronized void saveFileEdit(Media m,JSONObject next){
            // 原件回读和本机写入之间也可能出现新编辑；与其他写入共用 Store 锁，不跨文件 I/O 持锁。
            checkedSnapshot(m);
            getWritableDatabase().execSQL("REPLACE INTO info VALUES (?,?)",new Object[]{m.key,next.toString()});
            m.meta=next;edited();
        }
        void hydrate(List<Media> changed){
            boolean location=locationAllowed();
            for(int start=0;start<changed.size();start+=400){
                Map<String,Media> target=new HashMap<>();
                for(Media m:changed.subList(start,Math.min(start+400,changed.size())))target.put(m.key,m);
                MoveBook.hydrateDates(getReadableDatabase(),target,placeholders(target.size()));
                String sql="SELECT k,v FROM info WHERE k IN ("+placeholders(target.size())+")";
                try(Cursor c=getReadableDatabase().rawQuery(sql,target.keySet().toArray(new String[0]))){
                    while(c.moveToNext()){
                        Media m=target.get(c.getString(0));m.meta=cached(m,c.getString(1),location);
                    }
                }
            }
        }
        Map<String,JSONObject> allMeta(){
            Map<String,JSONObject> map=new HashMap<>();
            try(Cursor c=getReadableDatabase().rawQuery("SELECT * FROM info",null)){
                while(c.moveToNext())map.put(c.getString(0),json(c.getString(1)));
            }return map;
        }
        // 冷启动只读索引键，不取向量、图片文字或视频帧。即使应用关闭期间回收站已被清空，
        // 仍能找出待核对的旧记录，包括中断后只留下部分帧的项目和只有反馈的项目。
        // 已跟踪集合只存键，不保留 Media、JSON 或向量。新增反馈、部分帧和运行中队列也必须纳入。
        private Set<String> indexed;
        synchronized void recheckIndexes(){indexed=null;}
        private final Set<String> queued=new HashSet<>();
        synchronized void queue(List<Media> items){for(Media item:items)queued.add(item.key);}
        synchronized void endSession(){queued.clear();}
        private void track(String key){if(indexed!=null)indexed.add(key);}
        synchronized Set<String> tracked(){
            if(indexed==null)indexed=analysisKeys();
            Set<String> keys=new HashSet<>(indexed);keys.addAll(queued);keys.addAll(hidden);return keys;
        }
        Set<String> analysisKeys(){
            Set<String> keys=new HashSet<>();
            try(Cursor c=getReadableDatabase().rawQuery("SELECT k FROM done UNION SELECT k FROM features UNION SELECT k FROM feedback",null)){
                while(c.moveToNext())keys.add(c.getString(0));
            }
            return keys;
        }
        // 隐藏与禁止旧任务写回是两件事。还原后立即允许搜索，但不能放行删除前未结束的任务。
        private final Set<String> hidden=new HashSet<>();
        private final Set<String> removed=new HashSet<>();
        synchronized Set<String> hiddenKeys(){return new HashSet<>(hidden);}
        synchronized void suspendAnalysis(Collection<String> keys){
            hidden.addAll(keys);removed.addAll(keys);
        }
        synchronized void resumeAnalysis(List<Media> active){
            if(!hidden.isEmpty())for(Media m:active)if(!m.trashed)hidden.remove(m.key);
        }
        synchronized void newSession(){removed.clear();}
        synchronized boolean removed(Media m){return m.trashed||removed.contains(m.key)||hidden.contains(m.key);}
        synchronized void begin(Media m,String kind){
            if(removed(m))return;
            getWritableDatabase().delete("features","k=? AND kind=?",new String[]{m.key,kind});
            getWritableDatabase().delete("done","k=? AND kind=?",new String[]{m.key,kind});
        }
        synchronized void mark(Media m,String kind){
            if(removed(m))return;
            track(m.key);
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
            track(m.key);
            getWritableDatabase().execSQL("REPLACE INTO features VALUES (?,?,?,?,?)",new Object[]{m.key,kind,ms,v,words});
        }
        // 各通道都必须有完成标记，查询端再与当前媒体版本比对，避免搜到中断或已过期的数据。
        // 少数候选时让 SQLite 直接取目标键，避免把整库向量拷入 CursorWindow。
        // 超过绑定参数上限前退回按通道流式读取，Java 层仍复核媒体键和版本。
        private Cursor features(String sql,String kind,Collection<String> keys,boolean visual){
            ArrayList<String> args=new ArrayList<>();args.add(kind);
            if(keys!=null&&keys.size()<=400){
                if(keys.isEmpty())sql+=" AND 0";
                else{sql+=" AND f.k IN ("+placeholders(keys.size())+")";args.addAll(keys);}
            }
            if(visual)sql+=" ORDER BY f.k";
            return getReadableDatabase().rawQuery(sql,args.toArray(new String[0]));
        }
        Cursor rows(String kind){return rows(kind,null);}
        Cursor rows(String kind,Collection<String> keys){
            return features("SELECT f.k,f.ms,f.v,f.words,d.stamp FROM features f "+
                "JOIN done d ON d.k=f.k AND d.kind=f.kind WHERE f.kind=?",kind,keys,false);
        }
        // 人脸匹配不需要拉取 f.words 中 112x112 头像 Base64，避免爆 CursorWindow。
        Cursor faceRows(Collection<String> keys){
            return features("SELECT f.k,f.ms,f.v,NULL,d.stamp FROM features f "+
                "JOIN done d ON d.k=f.k AND d.kind=f.kind WHERE f.kind=?", "face", keys, false);
        }
        Cursor visualRows(){return visualRows(null);}
        Cursor visualRows(Collection<String> keys){
            return features("SELECT f.k,f.ms,f.v,d.stamp,f.kind FROM features f "+
                "JOIN done d ON d.k=f.k AND d.kind=f.kind WHERE f.kind IN ('visual','visualFull',?)",Indexer.DETAIL,keys,true);
        }
        byte[] first(Media m,String kind){
            synchronized(this){if(m.trashed||hidden.contains(m.key))return null;}
            try(Cursor c=getReadableDatabase().rawQuery("SELECT f.v FROM features f JOIN done d ON d.k=f.k AND d.kind=f.kind "+
                    "WHERE f.k=? AND f.kind=? AND d.stamp=? ORDER BY f.ms LIMIT 1",new String[]{m.key,kind,m.stamp()})){
                return c.moveToFirst()?c.getBlob(0):null;
            }
        }
        synchronized void copyAnalysis(Media from,Media to){
            if(from==null||to==null||from.trashed||to.trashed||hidden.contains(from.key)||Objects.equals(from.key,to.key))return;
            String oldStamp=from.stamp(),newStamp=to.stamp();
            SQLiteDatabase d=getWritableDatabase();
            d.beginTransaction();
            try{
                List<String> kinds=new ArrayList<>();
                try(Cursor c=d.rawQuery("SELECT kind FROM done WHERE k=? AND stamp=?",new String[]{from.key,oldStamp})){
                    while(c.moveToNext())kinds.add(c.getString(0));
                }
                if(kinds.isEmpty())return;
                for(String kind:kinds){
                    // 仅补充新副本尚未分析过的通道，同时保留原件记录供取消回收或恢复时继续使用。
                    try(Cursor exists=d.rawQuery("SELECT 1 FROM done WHERE k=? AND kind=?",new String[]{to.key,kind})){
                        if(exists.moveToFirst())continue;
                    }
                    d.delete("features","k=? AND kind=?",new String[]{to.key,kind});
                    d.execSQL("INSERT INTO features(k,kind,ms,v,words) SELECT ?,kind,ms,v,words FROM features WHERE k=? AND kind=?",
                            new Object[]{to.key,from.key,kind});
                    d.execSQL("INSERT INTO done(k,kind,stamp) VALUES(?,?,?)",new Object[]{to.key,kind,newStamp});
                }
                d.setTransactionSuccessful();
                track(to.key);
            }finally{d.endTransaction();}
        }
        synchronized void clearAnalysis(){
            SQLiteDatabase d=getWritableDatabase();
            d.beginTransaction();
            try{
                d.delete("features",null,null);d.delete("done",null,null);d.delete("feedback",null,null);
                d.setTransactionSuccessful();
            }finally{d.endTransaction();}
            indexed=null;queued.clear();
        }
        void removeAnalysis(Collection<String> keys){remove(keys,false);}
        void removePermanently(Collection<String> keys){remove(keys,true);}
        private synchronized void remove(Collection<String> keys,boolean permanent){
            if(keys.isEmpty())return;
            removed.addAll(keys);
            SQLiteDatabase d=getWritableDatabase();
            d.beginTransaction();
            try{
                List<String> ids=new ArrayList<>(keys);
                for(int i=0;i<ids.size();i+=400){
                    String[] batch=ids.subList(i,Math.min(i+400,ids.size())).toArray(new String[0]);
                    String where="k IN ("+placeholders(batch.length)+")";
                    d.delete("features",where,batch);d.delete("done",where,batch);d.delete("feedback",where,batch);
                    if(permanent){d.delete("info",where,batch);d.delete("edit_history",where,batch);
                        d.delete("move_dates",where,batch);d.delete("move_files",where,batch);
                        d.delete("move_targets",where,batch);d.delete("move_merged",where,batch);d.delete("move_seen",where,batch);}
                }
                d.setTransactionSuccessful();
            }finally{d.endTransaction();}
            hidden.removeAll(keys);queued.removeAll(keys);if(indexed!=null)indexed.removeAll(keys);
            if(permanent)edited();
        }
    }
}
