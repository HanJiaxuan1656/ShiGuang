package cn.shiguang.gallery;

import android.app.AlertDialog;
import android.content.*;
import android.net.Uri;
import org.json.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;
import static cn.shiguang.gallery.Media.*;

/** 便携备份只包含整理记录。媒体 URI/ID 不可跨设备信任，匹配必须凭文件字节。 */
final class LibraryBackup {
    static final int EXPORT=71,IMPORT=72;
    static final int LIMIT=16*1024*1024,MAX_ITEMS=50000,MAX_LIST=2000;
    private static final String FORMAT="ShiGuang.Library";
    final Main a;
    LibraryBackup(Main a){this.a=a;}
    void menu(){
        Ui.Sheet s=a.new Sheet("备份与恢复");
        s.option("share","换机与完整备份","包括照片和视频原件，可在两台手机之间直接传输",a::movePhone);
        s.box.addView(a.body("备份包含收藏、虚拟相册、智能相册、标签分组与颜色、仅保存在拾光内的编辑。\n不包含照片/视频、识别索引或修改历史。备份未加密，可能含标签和拍摄地点。请保存到可信位置。照片匹配需要读取原件位置权限。"));
        if(!a.has("ACCESS_MEDIA_LOCATION"))s.box.addView(a.menu("pin","允许读取照片原件位置","用于核对完整文件；授权后请重新打开备份与恢复",a::original));
        s.option("share","导出整理记录","只处理当前授权范围内的媒体；先另行备份原件",()->pick(true));
        s.option("albums","打开备份并预览","先核对内容，确认后才合并，不覆盖现有冲突值",()->pick(false));
        s.open();
    }
    private void pick(boolean export){
        // 由用户选择文件和目的地。不申请文件目录权限，也不向网络服务发送备份。
        Intent i=new Intent(export?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(export?"application/json":"*/*");
        if(export)i.putExtra(Intent.EXTRA_TITLE,"拾光备份-"+fmt(System.currentTimeMillis(),"yyyyMMdd-HHmmss")+".json");
        try{a.startActivityForResult(i,export?EXPORT:IMPORT);}
        catch(ActivityNotFoundException missing){a.toast("找不到系统文件选择器");}
    }
    void result(int request,Uri uri){
        if(!a.access()){a.toast("请先授权拾光访问需要备份或恢复的媒体");return;}
        if(request==EXPORT){
            Export[] saved={null};a.work("正在核对文件并导出备份…",()->{
                saved[0]=export(Media.list(a));
                // 先生成完整、经过自身格式校验的备份，再打开目的地。导出中断的文件不会通过导入校验。
                byte[] bytes=saved[0].json.toString().getBytes(StandardCharsets.UTF_8);
                if(bytes.length>LIMIT)throw new IOException("备份超过 16 MB，请减少本次授权的媒体范围");
                parse(new ByteArrayInputStream(bytes));
                try(OutputStream out=a.getContentResolver().openOutputStream(uri,"wt")){
                    if(out==null)throw new IOException("无法写入选中的备份文件");out.write(bytes);out.flush();
                }
                try(InputStream check=a.getContentResolver().openInputStream(uri)){
                    if(check==null)throw new IOException("备份保存后无法回读校验");
                    String expected=MoveTransfer.digest(bytes),actual=Metadata.hash(check,bytes.length);
                    if(!expected.equals(actual))throw new IOException("备份回读校验不一致，请换个位置重新导出");
                }
            },()->a.showText("备份已保存","已备份 "+saved[0].count+" 项媒体的整理记录。\n不可见或无法读取而跳过："+
                    saved[0].skipped+" 项。\n请另外保留照片和视频原件。"));
        }else{
            Plan[] p={null};a.work("正在校验备份并匹配本机文件…",()->{
                InputStream stream=a.getContentResolver().openInputStream(uri);
                if(stream==null)throw new IOException("无法读取选中的备份文件");
                p[0]=plan(parse(stream),Media.list(a));
            },()->preview(p[0]));
        }
    }
    static final class Record {
        final String name,digest;
        final long size;
        final boolean favorite;
        final Set<String> albums;
        final JSONObject edits;
        Record(String name,String digest,long size,boolean favorite,Set<String> albums,JSONObject edits){
            this.name=name;this.digest=digest;this.size=size;this.favorite=favorite;this.albums=albums;this.edits=edits;
        }
        String identity(){return size+":"+digest;}
    }
    static final class Data {
        final List<Record> records=new ArrayList<>();
        final Set<String> albums=new LinkedHashSet<>();
        final Map<String,Object> settings=new LinkedHashMap<>();
    }
    static final class Export {
        final JSONObject json;
        final int count,skipped;
        Export(JSONObject json,int count,int skipped){this.json=json;this.count=count;this.skipped=skipped;}
    }
    Export export(List<Media> library)throws Exception{
        Map<String,?> prefs=a.p.getAll();
        Set<String> want=new HashSet<>();Set<String> albumNames=new LinkedHashSet<>();
        Map<String,Set<String>> membership=new HashMap<>();JSONObject settings=new JSONObject();
        int skippedSettings=0;
        for(Map.Entry<String,?> e:prefs.entrySet()){
            String key=e.getKey();Object value=e.getValue();
            if(key.startsWith("album:")&&value instanceof Set){
                String album=key.substring(6);
                if(album.trim().isEmpty()||album.length()>60||album.indexOf('\0')>=0){skippedSettings++;continue;}
                albumNames.add(album);
                for(Object id:(Set<?>)value)if(id instanceof String){
                    want.add((String)id);membership.computeIfAbsent((String)id,k->new LinkedHashSet<>()).add(album);
                }
            }else if(key.startsWith("fav:")&&Boolean.TRUE.equals(value))want.add(key.substring(4));
            else if(setting(key,value))put(settings,key,value);
            else if(key.startsWith("tagGroup:")||key.startsWith("tagColor:")||key.startsWith(SmartAlbums.PREFIX))skippedSettings++;
            if(albumNames.size()>MAX_LIST||settings.length()>MAX_LIST)throw new IOException("相册或标签设置超过备份上限");
        }
        // 遍历缓存但只保留有本机修改的键，不复制整个图库的 EXIF JSON。
        try(android.database.Cursor c=a.db.getReadableDatabase().rawQuery("SELECT k,v FROM info WHERE v LIKE '%\"local\":true%' OR v LIKE '%\"overrides\":%'",null)){
            while(c.moveToNext()){
                JSONObject v=json(c.getString(1));JSONObject o=v.optJSONObject("overrides");
                if(v.optBoolean("local")||o!=null&&o.length()>0)want.add(c.getString(0));
            }
        }
        JSONArray albumsJson=new JSONArray(albumNames),rows=new JSONArray();int skipped=0;Set<String> found=new HashSet<>();
        boolean needLocation=!a.has("ACCESS_MEDIA_LOCATION")&&library.stream().anyMatch(m->!m.video);
        if(needLocation)throw new IOException("请先授予「读取照片原件位置」权限，再导出完整整理记录备份");
        // 预留封套、时间戳字段及分隔符空间，每累计一条即核算 UTF-8 体积，避免做出过大的内存备份。
        long total=256L+encodedLength(settings)+encodedLength(albumsJson);
        for(Media m:library){
            if(want.contains(m.key))found.add(m.key);
            JSONObject local=Metadata.localChanges(m);
            boolean favorite=Boolean.TRUE.equals(prefs.get("fav:"+m.key));
            Set<String> albums=membership.getOrDefault(m.key,Collections.emptySet());
            if(!favorite&&albums.isEmpty()&&local.length()==0)continue;
            if(rows.length()==MAX_ITEMS)throw new IOException("本次需备份的媒体超过 5 万项");
            String digest;
            try{digest=verifiedHash(m);}
            catch(InterruptedException stopped){Thread.currentThread().interrupt();throw stopped;}
            catch(Exception unavailable){skipped++;continue;}
            JSONObject row=new JSONObject();put(row,"name",m.name);put(row,"hash",digest);put(row,"size",m.size);
            put(row,"favorite",favorite);put(row,"albums",new JSONArray(albums));put(row,"local",local);
            total+=1L+encodedLength(row);
            if(total>LIMIT)throw new IOException("备份超过 16 MB，请减少本次授权的媒体范围");
            rows.put(row);
        }
        want.removeAll(found);
        JSONObject out=new JSONObject();put(out,"format",FORMAT);put(out,"version",1);put(out,"created",System.currentTimeMillis());
        put(out,"albums",albumsJson);put(out,"settings",settings);put(out,"items",rows);
        return new Export(out,rows.length(),skipped+want.size()+skippedSettings);
    }
    private static int encodedLength(Object json){return json.toString().getBytes(StandardCharsets.UTF_8).length;}
    private String verifiedHash(Media m)throws Exception{
        if(m.size<=0||!m.matchesRecord(a,m.size))throw new IOException("媒体记录不可用");
        String digest=hashCurrent(m);
        if(!m.matchesRecord(a,m.size))throw new IOException("媒体记录正在变化");
        return digest;
    }
    private String hashCurrent(Media m)throws Exception{
        // 媒体提供者可能为照片隐藏 GPS。能读原件时统一使用原始字节；受限时不接受可能经过重写的照片哈希。
        boolean full=a.has("ACCESS_MEDIA_LOCATION");
        if(!m.video&&!full)throw new IOException("请允许读取照片原件位置以核对完整文件");
        java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
        long length=0;
        try(InputStream in=m.open(a,full)){
            byte[] buf=new byte[128*1024];int read;
            while((read=in.read(buf))!=-1){
                if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                length+=read;if(length>m.size)throw new IOException("文件长度变化");
                digest.update(buf,0,read);
            }
        }
        if(length!=m.size)throw new IOException("文件长度变化");
        return android.util.Base64.encodeToString(digest.digest(),android.util.Base64.NO_WRAP);
    }
    static Data parse(InputStream input)throws IOException{
        try(InputStream in=input;ByteArrayOutputStream bytes=new ByteArrayOutputStream()){
            byte[] buf=new byte[32768];int n;
            while((n=in.read(buf))!=-1){
                if(bytes.size()+n>LIMIT)throw new IOException("备份大于 16 MB");
                bytes.write(buf,0,n);
            }
            String text=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
            // JSONObject 默认接受宽松语法。用严格流式解析预先拒绝截断、尾随内容和过深结构。
            try(android.util.JsonReader reader=new android.util.JsonReader(new StringReader(text))){
                reader.setLenient(false);validateSyntax(reader,0);
                if(reader.peek()!=android.util.JsonToken.END_DOCUMENT)throw new IOException("备份末尾出现多余数据");
            }
            JSONObject json=new JSONObject(text);Data out=new Data();
            if(!FORMAT.equals(json.get("format"))||!Integer.valueOf(1).equals(json.get("version")))throw new IOException("不支持的拾光备份格式或版本");
            out.albums.addAll(names(json.getJSONArray("albums"),MAX_LIST));
            JSONObject rules=json.getJSONObject("settings");
            if(rules.length()>MAX_LIST)throw new IOException("备份设置过多");
            for(Iterator<String> it=rules.keys();it.hasNext();){
                String key=it.next();Object value=rules.get(key);
                if(!setting(key,value))throw new IOException("备份含不支持的设置");
                out.settings.put(key,value);
            }
            JSONArray rows=json.getJSONArray("items");if(rows.length()>MAX_ITEMS)throw new IOException("备份媒体条数过多");
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.getJSONObject(i);
                String name=text(row,"name",512),digest=text(row,"hash",44);
                if(name.isEmpty()||!digest.matches("[A-Za-z0-9+/]{43}="))throw new IOException("无效媒体名称或校验值");
                long size=number(row.get("size"));if(size<=0)throw new IOException("无效媒体大小");
                Object favorite=row.get("favorite");if(!(favorite instanceof Boolean))throw new IOException("无效收藏标记");
                Set<String> albums=names(row.getJSONArray("albums"),MAX_LIST);
                if(!out.albums.containsAll(albums))throw new IOException("备份存在未定义的相册");
                JSONObject local=row.getJSONObject("local");
                for(Iterator<String> it=local.keys();it.hasNext();){
                    String key=it.next();if(!Arrays.asList(Metadata.EDITABLE).contains(key))throw new IOException("无效本机字段");
                    if(key.equals("date")){
                        long date=number(local.get(key));if(date<-62135596800000L||date>253402300799999L)throw new IOException("备份日期超出范围");
                    }else{
                        String val=text(local,key,32768);
                        if(val.indexOf('\0')>=0)throw new IOException("备份字段含非法字符");
                        if(key.equals("gps")&&!val.isEmpty()&&Metadata.coords(val)==null)throw new IOException("备份坐标格式无效");
                        if(key.equals("stars")&&!val.isEmpty()&&!val.matches("[1-5]"))throw new IOException("备份评分超出范围");
                    }
                }
                out.records.add(new Record(name,digest,size,(Boolean)favorite,albums,local));
            }
            return out;
        }catch(JSONException|IllegalStateException bad){throw new IOException("不是完整有效的拾光备份",bad);}
    }
    private static void validateSyntax(android.util.JsonReader r,int depth)throws IOException{
        if(depth>8)throw new IOException("备份结构过深");
        switch(r.peek()){
            case BEGIN_OBJECT:
                r.beginObject();Set<String> keys=new HashSet<>();
                while(r.hasNext()){
                    if(!keys.add(r.nextName()))throw new IOException("备份含重复字段");
                    validateSyntax(r,depth+1);
                }
                r.endObject();break;
            case BEGIN_ARRAY:
                r.beginArray();while(r.hasNext())validateSyntax(r,depth+1);r.endArray();break;
            case STRING: case NUMBER:r.nextString();break;
            case BOOLEAN:r.nextBoolean();break;
            case NULL:r.nextNull();break;
            default:throw new IOException("备份结构不完整");
        }
    }
    private static long number(Object value)throws IOException{
        if(value instanceof Integer||value instanceof Long)return ((Number)value).longValue();
        throw new IOException("无效整数");
    }
    private static String text(JSONObject obj,String key,int max)throws IOException,JSONException{
        Object value=obj.get(key);if(value instanceof String&&((String)value).length()<=max)return (String)value;
        throw new IOException("无效文本字段");
    }
    private static Set<String> names(JSONArray arr,int cap)throws IOException,JSONException{
        if(arr.length()>cap)throw new IOException("相册数量过多");
        Set<String> result=new LinkedHashSet<>();for(int i=0;i<arr.length();i++){
            Object item=arr.get(i);
            if(!(item instanceof String)||!name((String)item,60)||!result.add((String)item))throw new IOException("无效或重复相册名称");
        }
        return result;
    }
    private static boolean name(String s,int max){return !s.trim().isEmpty()&&s.length()<=max&&s.indexOf('\0')<0;}
    static boolean setting(String key,Object value){
        if(key.startsWith("tagGroup:")&&name(key.substring(9),256))return value instanceof String&&((String)value).length()<=256;
        if(key.startsWith("tagColor:")&&name(key.substring(9),256))return value instanceof Integer;
        if(key.startsWith(SmartAlbums.PREFIX)&&name(key.substring(SmartAlbums.PREFIX.length()),60)&&value instanceof String&&((String)value).length()<=512){
            try{SmartAlbums.Rule.decode(new JSONObject((String)value));return true;}catch(JSONException invalid){return false;}
        }
        return false;
    }
    static final class Plan {
        final Data data;
        final Map<Record,Media> matches=new LinkedHashMap<>();
        // 只记录预览时允许新增的字段，不保存对可变 Media.meta 的引用。
        final Map<Record,Set<String>> additions=new HashMap<>();
        final Set<String> newSettings=new HashSet<>();
        final List<String> examples=new ArrayList<>();
        final List<String> conflictExamples=new ArrayList<>();
        int unavailable,ambiguous,conflicts;
        Plan(Data data){this.data=data;}
        void conflict(String label){conflicts++;if(conflictExamples.size()<8)conflictExamples.add(label);}
    }
    Plan plan(Data data,List<Media> library)throws Exception{
        if(!a.has("ACCESS_MEDIA_LOCATION")&&library.stream().anyMatch(m->!m.video))
            throw new IOException("请先授予「读取照片原件位置」权限，再核对并恢复备份");
        Plan plan=new Plan(data);
        Set<Long> sizes=new HashSet<>(),unreadable=new HashSet<>();Map<String,Integer> seen=new HashMap<>();
        for(Record r:data.records){sizes.add(r.size);seen.put(r.identity(),seen.getOrDefault(r.identity(),0)+1);}
        Set<String> wanted=seen.keySet();Map<String,Media> byHash=new HashMap<>();Set<String> duplicate=new HashSet<>();
        for(Media m:library)if(sizes.contains(m.size)&&!m.trashed){
            try{
                String key=m.size+":"+verifiedHash(m);
                if(wanted.contains(key)&&byHash.putIfAbsent(key,m)!=null)duplicate.add(key);
            }catch(InterruptedException stop){Thread.currentThread().interrupt();throw stop;}
            catch(Exception unavailable){unreadable.add(m.size);}
        }
        for(Record r:data.records){
            String id=r.identity();Media m=byHash.get(id);
            if(duplicate.contains(id)||seen.get(id)>1){plan.ambiguous++;continue;}
            // 若同大小候选不可读，就不能确认唯一。不要靠同名或 MediaStore ID 猜测。
            if(m==null||unreadable.contains(r.size)){plan.unavailable++;continue;}
            plan.matches.put(r,m);
            if(plan.examples.size()<6)plan.examples.add(r.name+" → "+m.name);
            JSONObject local=Metadata.localChanges(m);
            for(Iterator<String> it=r.edits.keys();it.hasNext();){
                String key=it.next();
                if(!local.has(key))plan.additions.computeIfAbsent(r,ignored->new HashSet<>()).add(key);
                else if(!local.optString(key).equals(r.edits.optString(key)))plan.conflict(m.name+" · "+field(key));
            }
        }
        Map<String,?> prefs=a.p.getAll();
        data.settings.forEach((key,value)->{
            if(!prefs.containsKey(key))plan.newSettings.add(key);
            else if(!Objects.equals(prefs.get(key),value))plan.conflict(settingLabel(key));
        });
        return plan;
    }
    private static String field(String key){
        switch(key){case "date":return "拍摄时间";case "tags":return "标签";case "place":return "地点";default:return key;}
    }
    private static String settingLabel(String key){return key.startsWith(SmartAlbums.PREFIX)?"智能相册 · "+key.substring(6):"标签设置 · "+key.substring(9);}
    private void preview(Plan p){
        StringBuilder text=new StringBuilder("备份记录 "+p.data.records.size()+" 项，可唯一匹配 "+p.matches.size()+" 项。\n找不到或无法验证 "+p.unavailable+
                " 项，重复内容有歧义 "+p.ambiguous+" 项。\n虚拟相册 "+p.data.albums.size()+" 个，标签与智能相册设置 "+p.data.settings.size()+" 项。\n现有冲突值 "+p.conflicts+" 项将保留。\n\n收藏和同名虚拟相册会合并，不删除或改写媒体。还原本机字段后，可在修改历史中撤销这些字段。");
        if(!p.examples.isEmpty())text.append("\n\n匹配示例：\n").append(String.join("\n",p.examples));
        if(!p.conflictExamples.isEmpty())text.append("\n\n保留本机值：\n").append(String.join("\n",p.conflictExamples));
        Ui.Sheet sheet=a.new Sheet("恢复前预览");sheet.box.addView(a.body(text.toString()));
        sheet.confirm("确认合并备份",()->{
            sheet.d.dismiss();Restore[] result={null};a.work("正在重新核对并合并…",()->result[0]=restore(p,Media.list(a)),()->{
                a.load();Restore r=result[0];a.showText("恢复结果","已处理 "+r.matched+" 项匹配媒体，其中 "+r.edited+" 项补入本机字段。\n另有 "+r.skipped+" 项在确认时无法恢复。"+
                        (r.settingsSaved?"\n虚拟相册、收藏和设置已合并。":"\n部分相册、收藏或设置未能持久保存，请检查空间后重新导入。"));
            });
        });sheet.open();
    }
    static final class Restore {
        int matched,edited,skipped;
        boolean settingsSaved;
    }
    Restore restore(Plan before,List<Media> library)throws Exception{
        Plan current=plan(before.data,library);Restore result=new Restore();
        EditHistory history=new EditHistory(a,"恢复本机信息");
        Map<String,?> prefs=a.p.getAll();SharedPreferences.Editor prefsEdit=a.p.edit();
        Map<String,Set<String>> albums=new LinkedHashMap<>();
        Set<String> touchedAlbums=new LinkedHashSet<>();
        for(String album:before.data.albums)albums.put(album,new HashSet<>(a.p.getStringSet("album:"+album,Collections.emptySet())));
        List<Runnable> undoLog=new ArrayList<>();
        Map<String,JSONObject> priorInfo=new LinkedHashMap<>();
        for(Map.Entry<Record,Media> e:before.matches.entrySet()){
            Record r=e.getKey();Media m=current.matches.get(r),original=e.getValue();
            // 预览后媒体新增/变化、撤销权限时，只处理仍是当时预览的同一记录。新出现的项要重新预览。
            if(m==null||!m.key.equals(original.key)||!m.stamp().equals(original.stamp())||!m.name.equals(original.name)){
                result.skipped++;continue;
            }
            try{
                if(!m.matchesRecord(a,m.size)){result.skipped++;continue;}
                // 两次都缺失才补入。预览说要保留的字段即使随后被撤销，也不能改成导入备份值。
                JSONObject next=Metadata.localChanges(m);int oldCount=next.length();
                for(String key:before.additions.getOrDefault(r,Collections.emptySet()))
                    if(!next.has(key))put(next,key,r.edits.opt(key));
                if(next.length()!=oldCount){
                    priorInfo.put(m.key,m.meta);
                    history.local(m,next);result.edited++;
                    final Media item=m;final JSONObject oldMeta=priorInfo.get(m.key);
                    undoLog.add(()->{
                        try{
                            synchronized(a.db){
                                android.database.sqlite.SQLiteDatabase d=a.db.getWritableDatabase();
                                d.execSQL("REPLACE INTO info VALUES (?,?)",new Object[]{item.key,oldMeta.toString()});
                                d.execSQL("DELETE FROM edit_history WHERE batch=? AND k=?",new Object[]{history.batch,item.key});
                                item.meta=oldMeta;
                            }
                        }catch(RuntimeException ignored){}
                    });
                }
                if(r.favorite)prefsEdit.putBoolean("fav:"+m.key,true);
                for(String album:r.albums){albums.get(album).add(m.key);touchedAlbums.add(album);}
                result.matched++;
            }catch(InterruptedException stopped){Thread.currentThread().interrupt();result.skipped+=before.matches.size()-result.matched-result.skipped;break;}
            catch(Exception failure){result.skipped++;}
        }
        // 只写回实际匹配到媒体的相册，以及本机原本不存在的新空相册；避免无意义重写未变动相册。
        for(String album:before.data.albums){
            if(touchedAlbums.contains(album)||!prefs.containsKey("album:"+album))
                prefsEdit.putStringSet("album:"+album,albums.get(album));
        }
        before.data.settings.forEach((key,value)->{
            if(before.newSettings.contains(key)&&!prefs.containsKey(key)){
                if(value instanceof Integer)prefsEdit.putInt(key,(int)value);
                else prefsEdit.putString(key,(String)value);
            }
        });
        result.settingsSaved=prefsEdit.commit();
        if(!result.settingsSaved&&!undoLog.isEmpty()){
            // SharedPreferences 写入失败时尽力回滚本批 SQLite 改动，避免半提交不一致。
            for(int i=undoLog.size()-1;i>=0;i--)undoLog.get(i).run();
            result.edited=0;
        }
        return result;
    }
}
