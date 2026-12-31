package cn.shiguang.gallery;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Base64;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** 换机清单：只携带可迁移的逻辑记录，不复制旧手机的数据库、URI 或系统任务状态。 */
final class MoveBook {
    static final int MAX_FILES=200000, MAX_ROW=2*1024*1024, MAX_LIST=2000, MAX_OVERRIDES=65536;
    static final long MAX_BOOK=2L<<30;
    static final String MODEL="sg-clip-ocr-sface-vosk-1";
    private static final Set<String> CHANNELS=new HashSet<>(Arrays.asList(Indexer.KINDS));
    static {CHANNELS.add("visualFull");}
    final List<Item> items=new ArrayList<>();
    final Map<String,Object> settings=new LinkedHashMap<>();
    final Set<String> albums=new LinkedHashSet<>();
    long total;
    int videos,edits,history,features,feedback,excluded;
    boolean includeAI;
    String model,source="legacy";
    private String sourceState;
    MoveJournal journal;
    static final class Item {
        String id,name,mime,path,hash,ticket,previous,appliedBatch;
        boolean merged,everMerged;
        long size;
        boolean video;
        Media src,dst;
        JSONObject overrides;
    }
    static void createTables(SQLiteDatabase db){
        MoveJournal.create(db);
        db.execSQL("CREATE TABLE IF NOT EXISTS move_files (source TEXT PRIMARY KEY, digest TEXT NOT NULL, k TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS move_dates (k TEXT PRIMARY KEY, saved INTEGER, base INTEGER, inferred INTEGER, stamp TEXT, path TEXT)");
        db.execSQL("CREATE INDEX IF NOT EXISTS history_move ON edit_history(batch,k)");
    }
    static void hydrateDates(SQLiteDatabase db,Map<String,Media> rows,String args){
        try(Cursor c=db.rawQuery("SELECT k,saved,base,inferred,stamp,path FROM move_dates WHERE k IN ("+args+")",rows.keySet().toArray(new String[0]))){
            while(c.moveToNext()){
                Media m=rows.get(c.getString(0));m.added=c.getLong(1);m.movedPath=c.getString(5);
                if(m.stamp().equals(c.getString(4))||m.inferredDate){m.movedTime=c.getLong(2);m.movedInferred=c.getInt(3)!=0;}
            }
        }
    }
    static void check(boolean ok)throws IOException{if(!ok)throw new IOException("换机清单损坏或版本不兼容");}
    static void active()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("已停止迁移");
    }
    private static boolean setting(String k,Object v){
        if(LibraryBackup.setting(k,v))return true;
        if(v instanceof Boolean)return k.equals("motionMute")||k.equals("motionLoop")||k.equals("charge")||k.equals("autoIndex")||
                k.equals("historyOn")||k.startsWith("enable")&&CHANNELS.contains(k.substring(6));
        if(k.equals("span"))return v instanceof Integer&&(int)v>=2&&(int)v<=5;
        if(k.equals("updateMode"))return v instanceof Integer&&(int)v>=0&&(int)v<=2;
        if(!(v instanceof String))return false;
        if(k.equals("tagRecent"))return ((String)v).length()<=2048;
        if(k.equals("history"))try{
            JSONArray a=new JSONArray((String)v);if(a.length()>24)return false;
            for(int i=0;i<a.length();i++)if(!(a.get(i) instanceof String)||a.getString(i).length()>200)return false;
            return true;
        }catch(JSONException bad){return false;}
        if(k.startsWith("person:")&&k.length()<2048){
            String encoded=k.substring(7);
            if(!encoded.matches("[A-Za-z0-9+/]+={0,2}"))return false;
            try{return Base64.decode(encoded,Base64.NO_WRAP).length==128;}
            catch(IllegalArgumentException bad){return false;}
        }
        return false;
    }
    private static void row(DataOutputStream out,Object... fields)throws Exception{
        active();JSONArray data=new JSONArray();for(Object v:fields)data.put(v==null?JSONObject.NULL:v);
        byte[] bytes=data.toString().getBytes(StandardCharsets.UTF_8);check(bytes.length<=MAX_ROW);
        out.writeInt(bytes.length);out.write(bytes);
    }
    private static String binary(byte[] bytes){return bytes==null?null:Base64.encodeToString(bytes,Base64.NO_WRAP);}
    private static String nullable(JSONArray r,int i)throws JSONException{return r.isNull(i)?null:r.getString(i);}
    private static JSONObject changes(JSONObject j)throws Exception{
        check(j.toString().getBytes(StandardCharsets.UTF_8).length<=MAX_OVERRIDES);
        for(Iterator<String> keys=j.keys();keys.hasNext();){
            String k=keys.next();Object value=j.get(k);check(Arrays.asList(Metadata.EDITABLE).contains(k));
            if(k.equals("date")){
                check(value instanceof Long||value instanceof Integer);
                long ms=((Number)value).longValue();
                check(ms>=-62135596800000L&&ms<=253402300799999L);
            }else check(value instanceof String&&((String)value).length()<=32768);
        }
        return j;
    }
    // 传输期间可能从另一窗口更改收藏、相册或历史。只比较可迁移的状态，忽略后台任务状态。
    static String state(Context c)throws Exception{
        java.security.MessageDigest hash=java.security.MessageDigest.getInstance("SHA-256");
        for(Map.Entry<String,?> e:new TreeMap<>(c.getSharedPreferences("sg",0).getAll()).entrySet()){
            String k=e.getKey();Object v=e.getValue();
            if(k.startsWith("album:")&&v instanceof Set)v=new JSONArray(new TreeSet<>((Set<?>)v));
            else if(!k.startsWith("fav:")&&!setting(k,v))continue;
            hash.update(MoveJournal.token(k,v).getBytes(StandardCharsets.UTF_8));
        }
        hash.update((byte)Updates.mode(c));
        for(String query:new String[]{"SELECT query,k,stamp,vote FROM feedback ORDER BY rowid","SELECT id,undone FROM edit_history ORDER BY id"}){
            try(Cursor cur=Media.Store.get(c).getReadableDatabase().rawQuery(query,null)){
                while(cur.moveToNext()){
                    active();JSONArray row=new JSONArray();for(int j=0;j<cur.getColumnCount();j++)row.put(cur.getString(j));
                    hash.update(row.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
        }
        return binary(hash.digest());
    }
    void checkState(Context c)throws Exception{
        if(!sourceState.equals(state(c)))throw new IOException("传输期间收藏、相册或整理记录已变化，请重新迁移");
    }
    // 先生成索引和记录清单。大型向量库逐行处理，不转成一整份内存 JSON。
    static MoveBook write(Context c,File file,List<Media> library,boolean ai,MoveTransfer.Status status)throws Exception{
        Media.Store store=Media.Store.get(c);SQLiteDatabase db=store.getReadableDatabase();
        String sourceState=state(c);SharedPreferences p=c.getSharedPreferences("sg",0);Map<String,?> prefs=p.getAll();
        String origin=p.getString("moveOrigin",null);
        if(origin==null){origin=UUID.randomUUID().toString();if(!p.edit().putString("moveOrigin",origin).commit())throw new IOException("无法记录迁移编号");}
        Map<String,Integer> ids=new HashMap<>();Map<String,List<String>> memberships=new HashMap<>();
        Set<String> referenced=new HashSet<>();check(library.size()<=MAX_FILES);
        try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file)))){
            row(out,"header",MODEL,ai,library.size(),MoveJournal.token(origin));
            for(Map.Entry<String,?> e:prefs.entrySet()){
                String k=e.getKey();Object v=e.getValue();
                if(k.equals("history")&&!Boolean.TRUE.equals(prefs.get("historyOn")))continue;
                if(k.startsWith("album:")&&v instanceof Set){
                    String album=k.substring(6);row(out,"album",album);
                    for(Object key:(Set<?>)v){referenced.add((String)key);memberships.computeIfAbsent((String)key,x->new ArrayList<>()).add(album);}
                }else if(k.startsWith("fav:")&&Boolean.TRUE.equals(v))referenced.add(k.substring(4));
                else if(setting(k,v)&&!k.equals("updateMode"))row(out,"pref",k,v);
                else if(k.startsWith("person:")||k.startsWith("smart:")||k.startsWith("tagGroup:")||k.startsWith("tagColor:"))
                    throw new IOException("发现无法迁移的旧设置，请先检查人物、标签和智能相册");
            }
            row(out,"pref","updateMode",Updates.mode(c));
            try(Cursor cur=db.rawQuery("SELECT k,v FROM info WHERE v LIKE '%\"overrides\":%' OR v LIKE '%\"local\":true%'",null)){
                while(cur.moveToNext()){
                    JSONObject v=Media.json(cur.getString(1));JSONObject o=v.optJSONObject("overrides");
                    if(v.optBoolean("local")||o!=null&&o.length()>0)referenced.add(cur.getString(0));
                }
            }
            int n=0;
            for(Media m:library){
                active();status.show("核对原件  "+(++n)+" / "+library.size()+"\n"+m.name,n-1,library.size());
                check(ids.put(m.key,n-1)==null);referenced.remove(m.key);
                String digest=MoveTransfer.original(c,m);
                String id=MoveTransfer.digest((origin+":"+m.key).getBytes(StandardCharsets.UTF_8));
                row(out,"file",id,m.name,m.mime,Objects.toString(m.relativePath,""),m.size,m.video,digest,m.added,m.baseTime(),m.missingTime(),
                    p.getBoolean("fav:"+m.key,false),new JSONArray(memberships.getOrDefault(m.key,Collections.emptyList())),Metadata.localChanges(m),
                    m.movedPath==null?SmartAlbums.path(m):m.movedPath);
            }
            status.show("整理修改历史和搜索记录…",0,0);
            try(Cursor cur=db.rawQuery("SELECT k,query,stamp,vote FROM feedback ORDER BY rowid",null)){
                while(cur.moveToNext()){
                    Integer i=ids.get(cur.getString(0));if(i==null){referenced.add(cur.getString(0));continue;}
                    if(library.get(i).stamp().equals(cur.getString(2)))row(out,"vote",i,cur.getString(1),cur.getInt(3));
                }
            }
            try(Cursor cur=db.rawQuery("SELECT k,batch,created,title,stamp,name,method,detail,prior,applied,undone FROM edit_history ORDER BY id",null)){
                while(cur.moveToNext()){
                    Integer i=ids.get(cur.getString(0));if(i==null){referenced.add(cur.getString(0));continue;}
                    Media m=library.get(i);boolean valid=m.stamp().equals(cur.getString(4))&&m.name.equals(cur.getString(5));
                    row(out,"log",i,cur.getString(1),cur.getLong(2),cur.getString(3),valid,cur.getString(5),cur.getString(6),cur.getString(7),
                        cur.getString(8),cur.getString(9),cur.getInt(10));
                }
            }
            if(ai){
                status.show("整理已完成的本地索引…",0,0);
                try(Cursor cur=db.rawQuery("SELECT d.k,d.stamp,d.kind,f.ms,f.v,f.words FROM done d LEFT JOIN features f ON d.k=f.k AND d.kind=f.kind ORDER BY d.k,d.kind,f.ms",null)){
                    String lastKind=null;int last=-1;
                    while(cur.moveToNext()){
                        Integer i=ids.get(cur.getString(0));String kind=cur.getString(2);
                        if(i==null||!library.get(i).stamp().equals(cur.getString(1))||!CHANNELS.contains(kind))continue;
                        if(last!=i||!kind.equals(lastKind)){row(out,"done",i,kind);last=i;lastKind=kind;}
                        if(!cur.isNull(3))row(out,"feature",i,kind,cur.getLong(3),binary(cur.getBlob(4)),cur.getString(5));
                    }
                }
            }
            row(out,"end",referenced.size());
        }
        MoveBook book=read(file);book.sourceState=sourceState;for(int i=0;i<book.items.size();i++)book.items.get(i).src=library.get(i);
        return book;
    }
    private interface Reader {void accept(JSONArray row)throws Exception;}
    private static void rows(File file,Reader reader)throws Exception{
        check(file.length()>0&&file.length()<=MAX_BOOK);
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(file)))){
            while(true){
                active();int len=in.readInt();check(len>0&&len<=MAX_ROW);byte[] bytes=new byte[len];in.readFully(bytes);
                String text=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                JSONArray r=new JSONArray(text);reader.accept(r);
                if("end".equals(r.getString(0))){check(in.read()==-1);return;}
            }
        }
    }
    static MoveBook read(File file)throws Exception{
        MoveBook b=new MoveBook();Set<String> seen=new HashSet<>();
        class Validator implements Reader {
            int expected=-1,last=-1;String channel;
            int extraRows=0;boolean recordsStarted=false;
            final Set<String> seenChannels=new HashSet<>();
            Set<Long> seenMs=new HashSet<>();
            private void requireText(JSONArray r,int i,int max)throws Exception{check(!r.isNull(i)&&r.get(i) instanceof String&&r.getString(i).length()<=max);}
            public void accept(JSONArray r)throws Exception{
                String kind=r.getString(0);
                if(expected<0){check(kind.equals("header"));b.model=r.getString(1);b.includeAI=r.getBoolean(2);
                    if(r.length()>4){b.source=r.getString(4);check(b.source.matches("[A-Za-z0-9+/]{43}="));}
                    expected=r.getInt(3);check(expected>=0&&expected<=MAX_FILES);return;}
                switch(kind){
                    case "pref":{check(!recordsStarted);String key=r.getString(1);Object v=r.get(2);check(b.settings.size()<MAX_LIST&&setting(key,v)&&b.settings.put(key,v)==null);break;}
                    case "album":{check(!recordsStarted);String name=r.getString(1);check(b.albums.size()<MAX_LIST&&!name.trim().isEmpty()&&name.length()<=60&&b.albums.add(name));break;}
                    case "file":{
                        check(!recordsStarted);
                        Item item=new Item();item.id=r.getString(1);item.name=r.getString(2);item.mime=r.getString(3);item.path=r.getString(4);
                        item.size=r.getLong(5);item.video=r.getBoolean(6);item.hash=r.getString(7);
                        check(b.items.size()<expected&&seen.add(item.id)&&item.id.matches("[A-Za-z0-9+/]{43}=")&&item.hash.matches("[A-Za-z0-9+/]{43}="));
                        check(item.size>0&&item.size<=(1L<<44)&&item.name.length()<=512&&!item.name.isEmpty()&&!item.name.equals(".")&&!item.name.equals("..")&&
                                !item.name.matches("(?s).*[\\\\/\\x00].*")&&item.path.length()<=4096&&item.mime.matches((item.video?"video":"image")+"/[a-zA-Z0-9.+_-]+"));
                        long added=r.getLong(8),baseTime=r.getLong(9);
                        check(added>=-62135596800000L&&added<=253402300799999L&&baseTime>=-62135596800000L&&baseTime<=253402300799999L);
                        r.getBoolean(10);r.getBoolean(11);
                        JSONArray names=r.getJSONArray(12);for(int j=0;j<names.length();j++)check(b.albums.contains(names.getString(j)));
                        JSONObject overrides=changes(r.getJSONObject(13));check(r.getString(14).length()<=4096);
                        item.ticket=MoveJournal.ticket(item,overrides);
                        if(overrides.length()>0){item.overrides=overrides;b.edits++;}
                        b.items.add(item);if(item.video)b.videos++;b.total=Math.addExact(b.total,item.size);break;
                    }
                    case "end":check(expected==b.items.size());b.excluded=r.getInt(1);check(b.excluded>=0);break;
                    default:{
                        recordsStarted=true;
                        check(++extraRows<=2_000_000);
                        int id=r.getInt(1);check(id>=0&&id<b.items.size());
                        if(kind.equals("vote")){requireText(r,2,2048);check(Math.abs(r.getInt(3))==1&&!r.getString(2).isEmpty());b.feedback++;}
                        else if(kind.equals("log")){
                            requireText(r,2,128);requireText(r,4,512);requireText(r,6,512);requireText(r,7,128);requireText(r,8,65536);
                            check(r.getInt(11)==0||r.getInt(11)==1);r.getBoolean(5);r.getLong(3);
                            if(!r.isNull(9)){requireText(r,9,65536);if(!r.getString(9).isEmpty())changes(new JSONObject(r.getString(9)));}
                            if(!r.isNull(10)){
                                requireText(r,10,65536);
                                JSONObject applied=changes(new JSONObject(r.getString(10)));
                                Item item=b.items.get(id);
                                if(r.getBoolean(5)&&r.getInt(11)==0&&item.overrides!=null&&EditHistory.same(item.overrides,applied))item.appliedBatch=r.getString(2);
                            }
                            b.history++;
                        }else if(kind.equals("done")){
                            last=id;channel=r.getString(2);
                            check(b.includeAI&&(!MODEL.equals(b.model)||CHANNELS.contains(channel))&&seenChannels.add(id+"\0"+channel));
                            seenMs=new HashSet<>();
                        }else if(kind.equals("feature")){
                            check(id==last&&r.getString(2).equals(channel)&&seenMs.add(r.getLong(3)));
                            if(!r.isNull(5))requireText(r,5,262144);
                            if(MODEL.equals(b.model)){
                                boolean text=channel.equals("ocr")||channel.equals("voice")||channel.equals(Indexer.STRIPS);
                                if(text)check(r.isNull(4)&&!r.isNull(5));
                                else check(Base64.decode(r.getString(4),Base64.NO_WRAP).length==(channel.equals("face")?128:512));
                            }
                            b.features++;
                        }else check(false);
                    }
                }
            }
        }
        rows(file,new Validator());return b;
    }
    String summary(){
        return "照片 "+(items.size()-videos)+" 张，视频 "+videos+" 个，共 "+Media.size(total)+"\n仅本机修改 "+edits+" 项，虚拟相册 "+albums.size()+" 个\n修改历史 "+history+" 条，搜索反馈 "+feedback+" 条\n"+
                (!includeAI?"未包含 AI 索引":!MODEL.equals(model)?"模型版本不同，需重新分析":"含 "+features+" 条索引特征")+
                (excluded==0?"":"\n注意：另有 "+excluded+" 个媒体引用不在正常图库（可能在回收站或离线），其关联记录未包含。");
    }
    static final class Result {
        int copied,reused,conflicts,renamed,excluded,separate,retained;
        final List<String> details=new ArrayList<>();
        void conflict(String label){conflicts++;if(details.size()<10)details.add(label);}
        boolean complete(){return conflicts==0&&excluded==0;}
        String message(){
            return "已核对原件 "+(copied+reused)+" 项：新复制 "+copied+"，复用 "+reused+"。"+
                (retained==0?"":"\n已合并过的记录沿用新机后续修改或撤销："+retained+" 项。")+
                (separate==0?"":"\n为保留两边不同的本机编辑，单独复制 "+separate+" 项。")+
                (renamed==0?"":"\n名称或目录不同："+renamed+" 项，关联按实际文件保存。")+
                (excluded==0?"":"\n旧机正常图库外的关联记录未迁移："+excluded+" 项。")+
                (conflicts==0?"":"\n保留新机原值或需处理："+conflicts+" 项。\n"+String.join("\n",details));
        }
    }
    void apply(Context c,File file,Result result)throws Exception{
        SharedPreferences prefs=c.getSharedPreferences("sg",0);SharedPreferences.Editor edit=prefs.edit();
        Map<String,?> existing=prefs.getAll();Map<String,Set<String>> members=new HashMap<>();
        for(String name:albums){
            if(journal.firstPreference(null,"album:"+name,true))members.put(name,new HashSet<>(prefs.getStringSet("album:"+name,Collections.emptySet())));
        }
        result.excluded=excluded;
        if(includeAI&&!MODEL.equals(model))result.conflict("索引模型不兼容，请重新分析");
        for(Map.Entry<String,Object> e:settings.entrySet()){
            String key=e.getKey();Object v=e.getValue();if(key.equals("updateMode"))continue;
            if(existing.containsKey(key)&&!v.equals(existing.get(key))){
                result.conflict(key.startsWith("person:")?"人物命名":"偏好或规则："+key);continue;
            }
            if(key.equals("history")&&(Boolean.FALSE.equals(existing.get("historyOn"))||!Boolean.TRUE.equals(settings.get("historyOn")))){result.conflict("搜索历史已关闭");continue;}
            if(!journal.firstPreference(null,key,v)||existing.containsKey(key))continue;
            if(v instanceof String)edit.putString(key,(String)v);
            else if(v instanceof Boolean)edit.putBoolean(key,(Boolean)v);
            else edit.putInt(key,(Integer)v);
        }
        Media.Store store=Media.Store.get(c);SQLiteDatabase db=store.getWritableDatabase();
        // 先写数据库。文件和记录都有稳定标识，提交设置失败后可以重试，不追加重复历史。
        synchronized(store){
            db.beginTransaction();
            try{
                class Importer implements Reader {
                    int index;boolean skipChannel;final Set<String> blocked=new HashSet<>();
                    void media(JSONArray r)throws Exception{
                        Item item=items.get(index++);Media m=item.dst;check(item.id.equals(r.getString(1)));
                        JSONObject saved=store.checkedSnapshot(m),local=Metadata.localChanges(m,saved),incoming=r.getJSONObject(13);
                        boolean changed=false;
                        if((item.merged||item.everMerged)&&!EditHistory.same(local,incoming)){result.retained++;blocked.add(m.key);}
                        for(Iterator<String> keys=incoming.keys();!item.merged&&!item.everMerged&&keys.hasNext();){
                            String k=keys.next();
                            if(local.has(k)&&!local.optString(k).equals(incoming.optString(k))){result.conflict(m.name+" · "+k);blocked.add(m.key);}
                        }
                        if(!item.merged&&!item.everMerged&&!blocked.contains(m.key)){
                            for(Iterator<String> keys=incoming.keys();keys.hasNext();){
                                String k=keys.next();
                                if(!local.has(k)){local.put(k,incoming.get(k));changed=true;}
                            }
                        }
                        if(changed){
                            String json=Metadata.withLocal(saved,local).toString();
                            db.execSQL("REPLACE INTO info(k,v) VALUES(?,?)",new Object[]{m.key,json});
                            try(Cursor check=db.rawQuery("SELECT v FROM info WHERE k=?",new String[]{m.key})){
                                if(!check.moveToFirst()||!json.equals(check.getString(0)))throw new IOException("本机编辑未保存："+m.name);
                            }
                        }
                        db.execSQL("INSERT OR IGNORE INTO move_dates VALUES(?,?,?,?,?,?)",new Object[]{m.key,r.getLong(8),r.getLong(9),r.getBoolean(10)?1:0,m.stamp(),r.getString(14)});
                        if(r.getBoolean(11)&&journal.firstPreference(item,"favorite",true))edit.putBoolean("fav:"+m.key,true);
                        JSONArray list=r.getJSONArray(12);
                        for(int i=0;i<list.length();i++){
                            String name=list.getString(i);
                            if(journal.firstPreference(item,"album:"+name,true))
                                members.computeIfAbsent(name,n->new HashSet<>(prefs.getStringSet("album:"+n,Collections.emptySet()))).add(m.key);
                        }
                        journal.markMerged(item);
                    }
                    @Override public void accept(JSONArray r)throws Exception{
                        String type=r.getString(0);
                        if(type.equals("file")){media(r);return;}
                        if(type.equals("header")||type.equals("album")||type.equals("pref")||type.equals("end"))return;
                        Item item=items.get(r.getInt(1));Media m=item.dst;
                        if(type.equals("log")&&!journal.firstRow(item,r))return;
                        if(type.equals("log")){
                            boolean valid=r.getBoolean(5)&&!blocked.contains(m.key);
                            String batch=r.getString(2),method=r.getString(7),detail=r.getString(8);
                            db.execSQL("INSERT INTO edit_history(batch,created,title,k,stamp,name,method,detail,prior,applied,undone) "+
                                "SELECT ?,?,?,?,?,?,?,?,?,?,? WHERE NOT EXISTS (SELECT 1 FROM edit_history WHERE batch=? AND k=? AND method=? AND detail=?)",
                                new Object[]{batch,r.getLong(3),r.getString(4),m.key,valid?m.stamp():"expired",valid?m.name:r.getString(6),method,detail,
                                nullable(r,9),valid?nullable(r,10):null,r.getInt(11),batch,m.key,method,detail});
                        }else if(type.equals("vote")){
                            String q=r.getString(2);
                            try(Cursor old=db.rawQuery("SELECT stamp,vote FROM feedback WHERE query=? AND k=?",new String[]{q,m.key})){
                                if(old.moveToFirst()&&m.stamp().equals(old.getString(0))&&old.getInt(1)!=r.getInt(3)){
                                    result.conflict(m.name+" · 搜索反馈");return;
                                }
                            }
                            if(!journal.firstRow(item,r))return;
                            db.execSQL("REPLACE INTO feedback VALUES(?,?,?,?)",new Object[]{q,m.key,m.stamp(),r.getInt(3)});
                        }else if(MODEL.equals(model)){
                            String kind=r.getString(2);
                            if(type.equals("done")){
                                try(Cursor done=db.rawQuery("SELECT stamp FROM done WHERE k=? AND kind=?",new String[]{m.key,kind})){
                                    skipChannel=done.moveToFirst()&&m.stamp().equals(done.getString(0));
                                }
                                if(skipChannel)return;
                                db.delete("features","k=? AND kind=?",new String[]{m.key,kind});
                                db.execSQL("REPLACE INTO done VALUES(?,?,?)",new Object[]{m.key,kind,m.stamp()});
                            }else if(type.equals("feature")&&!skipChannel){
                                byte[] bytes=r.isNull(4)?null:Base64.decode(r.getString(4),Base64.NO_WRAP);
                                db.execSQL("INSERT INTO features VALUES(?,?,?,?,?)",new Object[]{m.key,kind,r.getLong(3),bytes,nullable(r,5)});
                            }
                        }
                    }
                }
                rows(file,new Importer());active();db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            store.recheckIndexes();store.edited();
        }
        for(Map.Entry<String,Set<String>> e:members.entrySet())edit.putStringSet("album:"+e.getKey(),e.getValue());
        if(!edit.commit())throw new IOException("整理设置未保存，请检查空间后重新迁移");
        for(Map.Entry<String,Set<String>> e:members.entrySet())if(!e.getValue().equals(prefs.getStringSet("album:"+e.getKey(),null)))
            throw new IOException("相册成员核对失败："+e.getKey());
        SharedPreferences updates=Updates.prefs(c);Integer mode=(Integer)settings.get("updateMode");
        if(mode!=null){
            if(updates.contains("mode")){if(Updates.mode(c)!=mode)result.conflict("应用更新方式");}
            else if(journal.firstPreference(null,"updateMode",mode)){
                if(!updates.edit().putInt("mode",mode).commit())throw new IOException("更新设置未保存，请重新迁移");
                UpdateJob.schedule(c,true);
            }
        }
        journal.preferencesSaved();
        if(AutoIndexJob.enabled(c)&&!AutoIndexJob.schedule(c))result.conflict("系统未能安排自动分析，请在工具页重新开启");
        Indexer.counts=null;
    }
}
