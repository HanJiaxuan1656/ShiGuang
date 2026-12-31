package cn.shiguang.gallery;

import android.Manifest;
import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.*;
import android.app.*;
import android.view.View;
import android.provider.MediaStore;
import androidx.exifinterface.media.ExifInterface;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

/** 只使用临时照片和模拟 MediaStore。撤销、备份和补时间不允许产生原件写入。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w363dp-h800dp-420dpi")
public class OrganizerTest {
    Main a;
    Provider p;
    int next=21;
    final List<File> files=new ArrayList<>();
    final Map<Media,File> bytes=new IdentityHashMap<>();
    public static class Provider extends GalleryTest.ChangingProvider {
        final Map<Long,Media> media=new LinkedHashMap<>();
        final Map<Long,File> data=new HashMap<>();
        final Set<Long> replaced=new HashSet<>();
        int writes;
        @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
            if(!mode.equals("r")){writes++;throw new AssertionError("不得写入原件");}
            File f=data.get(ContentUris.parseId(uri));if(f==null)throw new FileNotFoundException();
            return ParcelFileDescriptor.open(f,ParcelFileDescriptor.MODE_READ_ONLY);
        }
        @Override public Cursor query(Uri uri,String[] fields,String filter,String[] args,String order){
            MatrixCursor c=new MatrixCursor(fields);long id=ContentUris.parseId(uri);
            Media m=media.get(id);if(m==null)return c;
            MatrixCursor.RowBuilder row=c.newRow();
            for(String field:fields)switch(field){
                case "_id":row.add(id);break;
                case "date_added":row.add(replaced.contains(id)?1234:1000);break;
                case "_display_name":row.add(m.name);break;
                case "mime_type":row.add(m.mime);break;
                case "_size":row.add(data.containsKey(id)?data.get(id).length():m.size);break;
                default:row.add(0);
            }
            return c;
        }
        @Override public Cursor query(Uri uri,String[] fields,Bundle args,CancellationSignal signal){
            if(fields.length==7)return query(uri,fields,null,null,null);
            MatrixCursor c=new MatrixCursor(fields);
            if(fields.length==13&&Arrays.asList(fields).contains("relative_path")&&uri.equals(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)){
                for(Media m:media.values())if(!m.video)c.addRow(new Object[]{ContentUris.parseId(m.uri),m.name,m.dir,m.mime,m.size,m.inferredDate?null:m.time,1000,m.version,m.w,m.h,0,m.uri.getPathSegments().get(0),m.relativePath});
                return c;
            }
            return c;
        }
    }
    public static class Documents extends ContentProvider {
        File file;
        boolean truncateOnRead;
        @Override public boolean onCreate(){return true;}
        @Override public String getType(Uri uri){return "application/json";}
        @Override public Cursor query(Uri uri,String[] projection,String filter,String[] args,String order){return null;}
        @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
        @Override public int delete(Uri uri,String filter,String[] args){throw new UnsupportedOperationException();}
        @Override public int update(Uri uri,ContentValues values,String filter,String[] args){throw new UnsupportedOperationException();}
        @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
            if(truncateOnRead&&mode.equals("r"))try(RandomAccessFile broken=new RandomAccessFile(file,"rw")){
                broken.setLength(1);
            }catch(IOException failure){throw new AssertionError(failure);}
            return ParcelFileDescriptor.open(file,ParcelFileDescriptor.parseMode(mode));
        }
    }
    @Before public void init(){
        a=Robolectric.buildActivity(Main.class).create().get();a.loaded=true;
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO,Manifest.permission.ACCESS_MEDIA_LOCATION);
        p=Robolectric.setupContentProvider(Provider.class,"media");
    }
    @After public void close()throws Exception{
        for(ExecutorService pool:Arrays.asList(a.io,a.scan,a.thumbs,a.searchThread)){pool.shutdown();assertTrue(pool.awaitTermination(15,TimeUnit.SECONDS));}
        if(Media.Store.instance!=null){Media.Store.instance.close();Media.Store.instance=null;}
        for(File f:files)f.delete();
    }
    private Media add(String name,String path,String volume,byte[] content)throws Exception{
        int id=next++;
        Media m=new Media();m.name=name;m.dir="同名目录";m.relativePath=path;m.mime="image/jpeg";
        m.uri=Uri.parse("content://media/"+volume+"/images/media/"+id);m.key=m.uri+"#1000";
        m.size=content.length;m.version=999;m.added=1000000;m.time=m.added;m.inferredDate=true;
        File f=File.createTempFile("sg-organizer-",".jpg");files.add(f);Files.write(f.toPath(),content);
        bytes.put(m,f);p.media.put((long)id,m);p.data.put((long)id,f);a.library.add(m);return m;
    }
    private Media add(String name,byte[] content)throws Exception{return add(name,"Pictures/WeChat/","external_primary",content);}
    private byte[] sample()throws Exception{return Files.readAllBytes(new File(System.getProperty("sample")).toPath());}
    private JSONObject edits(String key,Object value)throws Exception{return new JSONObject().put(key,value);}
    private LibraryBackup.Data decode(JSONObject json)throws Exception{
        return LibraryBackup.parse(new ByteArrayInputStream(json.toString().getBytes(StandardCharsets.UTF_8)));
    }
    @Test public void backupMatchesNewIdAndNameOnlyByContentAndPreservesCurrentValues()throws Exception{
        byte[] content=sample(),wrong=content.clone();wrong[wrong.length-1]^=1;
        Media old=add("original.jpg",content);new EditHistory(a,"准备旧手机").local(old,edits("tags","旅途").put("date",123456789L));
        a.p.edit().putBoolean("fav:"+old.key,true).putStringSet("album:旅行",Collections.singleton(old.key))
                .putStringSet("album:空册",Collections.emptySet()).putString("tagGroup:旅途","外出")
                .putInt("tagColor:旅途",Tags.shades[1]).putString(SmartAlbums.PREFIX+"微信",new SmartAlbums.Rule(1,2,2,1,0,false,false).encode().toString())
                .putBoolean("autoIndex",true).apply();
        LibraryBackup backup=new LibraryBackup(a);LibraryBackup.Export out=backup.export(Collections.singletonList(old));
        assertEquals(1,out.count);assertFalse(out.json.toString().contains(old.key));LibraryBackup.Data safe=decode(out.json);
        assertFalse(safe.settings.containsKey("autoIndex"));assertTrue(safe.albums.contains("空册"));assertTrue(safe.settings.containsKey("smart:微信"));
        a.p.edit().clear().putString("tagGroup:旅途","本机分组").apply();
        Media sameName=add("original.jpg",wrong),moved=add("renamed.jpg",content);
        new EditHistory(a,"已修改").local(moved,edits("tags","本机原值"));
        LibraryBackup.Plan plan=backup.plan(safe,Arrays.asList(sameName,moved));
        assertEquals(Collections.singleton(moved),new HashSet<>(plan.matches.values()));assertEquals(2,plan.conflicts);
        LibraryBackup.Restore done=backup.restore(plan,Arrays.asList(sameName,moved));
        assertTrue(done.settingsSaved);assertEquals(1,done.matched);assertEquals(1,done.edited);
        assertEquals("本机原值",moved.tags());assertEquals(123456789L,moved.date());assertTrue(a.fav(moved));assertFalse(a.fav(sameName));
        assertEquals("本机分组",a.p.getString("tagGroup:旅途",null));assertEquals(Tags.shades[1],a.p.getInt("tagColor:旅途",0));
        assertEquals(Collections.singleton(moved.key),a.p.getStringSet("album:旅行",null));assertTrue(a.p.contains("album:空册"));
        assertTrue(a.p.contains("smart:微信"));assertEquals(0,p.writes);assertArrayEquals(content,Files.readAllBytes(bytes.get(moved).toPath()));
        assertEquals(0,backup.restore(plan,Arrays.asList(sameName,moved)).edited);
    }
    @Test public void restoreCannotAddFieldsOrSettingsExcludedByThePreview()throws Exception{
        byte[] content=sample();Media source=add("old.jpg",content),target=add("new.jpg",content);
        new EditHistory(a,"旧手机").local(source,edits("tags","备份标签").put("note","允许恢复的备注"));
        a.p.edit().putString("tagGroup:旅行","备份分组").apply();LibraryBackup backup=new LibraryBackup(a);
        LibraryBackup.Data data=decode(backup.export(Collections.singletonList(source)).json);
        a.p.edit().putString("tagGroup:旅行","本机分组").apply();
        EditHistory local=new EditHistory(a,"新手机");local.local(target,edits("tags","本机标签"));
        LibraryBackup.Plan preview=backup.plan(data,Collections.singletonList(target));assertEquals(2,preview.conflicts);
        // 确认前在另一张清单里撤销了标签、移除了分组。预览没有授权恢复这两个值。
        assertEquals(1,EditHistory.undo(a,local.batch,Media.list(a)));a.p.edit().remove("tagGroup:旅行").apply();
        List<Media> fresh=Media.list(a);fresh.removeIf(m->!m.key.equals(target.key));
        assertEquals(1,backup.restore(preview,fresh).edited);JSONObject saved=Metadata.localChanges(fresh.get(0));
        assertEquals("允许恢复的备注",saved.getString("note"));assertFalse(saved.has("tags"));
        assertFalse(a.p.contains("tagGroup:旅行"));assertEquals(0,p.writes);
    }
    @Test public void cleanupDoesNotCallMatchingPartialStreamsExactDuplicates()throws Exception{
        Media first=add("first.mp4",new byte[]{1,2,3}),second=add("second.mp4",new byte[]{1,2,3});
        // 模拟两条宣称 1000 字节的记录都只返回相同的 3 字节文件头，不触发图片解码。
        for(Media item:a.library){item.video=true;item.size=1000;item.mime="video/mp4";}
        Cleanup scan=new Cleanup(a);scan.original=true;scan.scan(new ProgressDialog(a));
        assertTrue(scan.exact.isEmpty());assertEquals(2,scan.skipped);
        first.size=second.size=3;Cleanup complete=new Cleanup(a);complete.original=true;complete.scan(new ProgressDialog(a));
        assertEquals(1,complete.exact.size());assertEquals(Arrays.asList(first,second),complete.exact.get(0));
    }
    private void settle()throws Exception{
        for(int i=0;i<2;i++){
            a.io.submit(()->{}).get(5,TimeUnit.SECONDS);Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }
    // 用闩锁模拟首轮扫描前面还有其他照片。先完成另一份清单的编辑，再放行旧清单，
    // 最后才让界面处理完成回调和重载；不依赖线程调度速度或 sleep 碰运气。
    private void finishOldScanAfter(Main.Job change)throws Exception{
        CountDownLatch resume=new CountDownLatch(1);
        Future<Boolean> gate=a.scan.submit(()->resume.await(15,TimeUnit.SECONDS));
        try{
            a.load();settle();assertEquals(1,a.library.size());assertFalse(a.library.get(0).meta.has("stamp"));
            a.work("核对中",change,a::load);a.io.submit(()->{}).get(5,TimeUnit.SECONDS);
        }finally{resume.countDown();}
        assertTrue(gate.get(5,TimeUnit.SECONDS));
        for(int i=0;i<2;i++){a.scan.submit(()->{}).get(5,TimeUnit.SECONDS);settle();}
        assertEquals(0,p.writes);
    }
    @Test public void delayedFirstScanDoesNotEraseRestoredTags()throws Exception{
        Media m=add("restored.jpg",sample());new EditHistory(a,"旧手机").local(m,edits("tags","洛阳旅拍"));
        LibraryBackup b=new LibraryBackup(a);LibraryBackup.Data data=decode(b.export(a.library).json);
        a.db.getWritableDatabase().delete("info",null,null);a.db.getWritableDatabase().delete("edit_history",null,null);
        LibraryBackup.Plan plan=b.plan(data,Media.list(a));int[] count={0};
        finishOldScanAfter(()->count[0]=b.restore(plan,Media.list(a)).edited);
        assertEquals(1,count[0]);assertEquals("洛阳旅拍",Media.list(a).get(0).tags());
        assertEquals("洛阳旅拍",a.library.get(0).tags());assertEquals(1,EditHistory.groups(a).get(0).available);
    }
    @Test public void automaticRefreshCannotCancelPendingDatabaseReload()throws Exception{
        Media m=add("same.jpg",sample());m.meta=Metadata.scan(a,m,true);a.db.save(m);
        Media fresh=Media.list(a).get(0);new EditHistory(a,"恢复").local(fresh,edits("tags","恢复的标签"));
        // 数据库已变，但系统 ID、大小和修改时间都没变。回到前台不能跳过手动重读。
        a.load();a.onResume();
        try{settle();assertEquals("恢复的标签",a.library.get(0).tags());}
        finally{a.onPause();}
    }
    @Test public void delayedRescanDoesNotResurrectUndoneTags()throws Exception{
        Media m=add("holiday.jpg",sample());EditHistory h=new EditHistory(a,"本机");h.local(m,edits("tags","待撤销"));
        int[] count={0};finishOldScanAfter(()->count[0]=EditHistory.undo(a,h.batch,Media.list(a)));
        assertEquals(1,count[0]);assertEquals(0,EditHistory.groups(a).get(0).available);
        assertNotEquals("待撤销",Media.list(a).get(0).tags());assertFalse(Metadata.localChanges(a.library.get(0)).has("tags"));
    }
    @Test public void delayedFirstScanDoesNotUndoDateRepair()throws Exception{
        Media m=add("wx.jpg",sample());File f=bytes.get(m);ExifInterface exif=new ExifInterface(f);
        for(String key:Arrays.asList(ExifInterface.TAG_DATETIME_ORIGINAL,ExifInterface.TAG_DATETIME_DIGITIZED,
                ExifInterface.TAG_DATETIME,ExifInterface.TAG_XMP))exif.setAttribute(key,null);
        exif.saveAttributes();m.size=f.length();long target=1715504889000L;int[] count={0};
        finishOldScanAfter(()->count[0]=new TimeRepair(a).apply(Collections.singletonMap(m,target),Media.list(a)));
        assertEquals(1,count[0]);assertEquals(target,Media.list(a).get(0).date());assertEquals(target,a.library.get(0).date());
        assertEquals(1,EditHistory.undo(a,EditHistory.groups(a).get(0).id,Media.list(a)));
        assertTrue(TimeRepair.missing(Media.list(a).get(0)));
    }
    @Test public void scanAcceptsNormalizedLegacySnapshotButNotNewerEdits()throws Exception{
        Media source=add("legacy.jpg",sample());
        source.meta=edits("local",true).put("stamp","旧版").put("date",source.added).put("tags","旧版标签");a.db.save(source);
        Media first=Media.list(a).get(0),stale=Media.list(a).get(0);
        assertFalse(first.meta.has("date"));assertFalse(first.meta.has("stamp"));
        assertTrue(a.db.saveScan(first,first.meta,Metadata.scan(a,first,true)));
        assertEquals("旧版标签",Metadata.localChanges(Media.list(a).get(0)).getString("tags"));
        new EditHistory(a,"新增标签").local(first,edits("tags","新标签"));
        assertFalse(a.db.saveScan(stale,stale.meta,Metadata.scan(a,stale,true)));
        assertEquals("新标签",Media.list(a).get(0).tags());assertEquals("新标签",stale.tags());
    }
    @Test public void oldEditorCannotEraseNewerLocalChangesOrBlockTheirUndo()throws Exception{
        add("holiday.jpg",sample());Media stale=Media.list(a).get(0),fresh=Media.list(a).get(0);
        EditHistory latest=new EditHistory(a,"恢复备份");latest.local(fresh,edits("tags","新手机上的标签"));
        // 旧页面和恢复流程使用不同的 Media 对象，两张快照仍指向同一个媒体键。
        Editor editor=new Editor(a,Collections.singletonList(stale));editor.save=2;
        Editor.Batch batch=editor.new Batch(editor.items,Collections.singletonMap("note","旧页的备注"),false,false);
        batch.write(0,true);
        assertEquals("新手机上的标签",Media.list(a).get(0).tags());assertTrue(batch.errors.containsKey(0));
        assertEquals(1,EditHistory.groups(a).size());assertEquals(1,EditHistory.undo(a,latest.batch,Media.list(a)));
        assertEquals(0,p.writes);
    }
    @Test public void oldEditorCannotReinstateAnUndo()throws Exception{
        Media m=add("holiday.jpg",sample());EditHistory edit=new EditHistory(a,"修改标签");edit.local(m,edits("tags","应撤销"));
        Media stale=Media.list(a).get(0);assertEquals(1,EditHistory.undo(a,edit.batch,Media.list(a)));
        Editor editor=new Editor(a,Collections.singletonList(stale));editor.save=2;
        Editor.Batch batch=editor.new Batch(editor.items,Collections.singletonMap("note","旧备注"),false,false);
        batch.write(0,true);assertTrue(batch.errors.containsKey(0));
        assertEquals(0,Metadata.localChanges(Media.list(a).get(0)).length());assertEquals(1,EditHistory.groups(a).size());
    }
    @Test public void scanCompletingOnAnotherListIsNotALocalEditConflict()throws Exception{
        add("holiday.jpg",sample());Media editor=Media.list(a).get(0),scan=Media.list(a).get(0);
        JSONObject file=Metadata.scan(a,scan,true).put("title","原片标题");
        assertTrue(a.db.saveRead(scan,scan.meta,file));
        new EditHistory(a,"添加标签").local(editor,edits("tags","本机标签"));
        Media result=Media.list(a).get(0);assertEquals("原片标题",result.str("title"));
        assertEquals("本机标签",result.tags());assertFalse(Metadata.localChanges(result).has("title"));
        assertEquals(1,EditHistory.groups(a).size());assertEquals(0,p.writes);
    }
    @Test public void recordsExportCannotTruncateANonemptyDocument()throws Exception{
        File file=File.createTempFile("existing-backup-",".json");files.add(file);
        byte[] before="之前的备份".getBytes(StandardCharsets.UTF_8);Files.write(file.toPath(),before);
        Robolectric.setupContentProvider(Documents.class,"sg.test.docs").file=file;
        new LibraryBackup(a).result(LibraryBackup.EXPORT,Uri.parse("content://sg.test.docs/backup"));settle();
        assertArrayEquals(before,Files.readAllBytes(file.toPath()));
    }
    @Test public void truncatedExportIsNotReportedAsSuccess()throws Exception{
        File file=File.createTempFile("short-export-",".txt");files.add(file);
        Documents docs=Robolectric.setupContentProvider(Documents.class,"sg.test.docs");docs.file=file;docs.truncateOnRead=true;
        assertThrows(IOException.class,()->NewDocument.write(a,Uri.parse("content://sg.test.docs/text"),"识别文字".getBytes(StandardCharsets.UTF_8)));
        assertEquals(1,file.length());
    }
    @Test public void textExportOnlyWritesNewDocuments()throws Exception{
        File file=File.createTempFile("existing-text-",".txt");files.add(file);
        Robolectric.setupContentProvider(Documents.class,"sg.test.docs").file=file;
        Uri uri=Uri.parse("content://sg.test.docs/text");
        ReadText.export(a,uri,"识别的文字");settle();
        assertEquals("识别的文字",Files.readString(file.toPath()));
        ReadText.export(a,uri,"另一张图片");settle();
        assertEquals("识别的文字",Files.readString(file.toPath()));
    }
    private void pickText(Main window,String text){
        new ReadText(window).show(null,text,"");
        Dialog sheet=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        GalleryAuditTest.label(sheet.getWindow().getDecorView(),"导出 TXT").performClick();sheet.dismiss();
    }
    @Test public void recreatedTextPickerNeverExportsAnotherWindowsOcr()throws Exception{
        File file=File.createTempFile("window-ocr-",".txt");files.add(file);
        Robolectric.setupContentProvider(Documents.class,"sg.test.docs").file=file;
        org.robolectric.android.controller.ActivityController<Main> first=Robolectric.buildActivity(Main.class).create();
        pickText(first.get(),"第一个窗口的文字");Bundle state=new Bundle();first.saveInstanceState(state).destroy();
        org.robolectric.android.controller.ActivityController<Main> other=Robolectric.buildActivity(Main.class).create();
        org.robolectric.android.controller.ActivityController<Main> restored=Robolectric.buildActivity(Main.class).create(state);
        try{
            pickText(other.get(),"另一个窗口的文字");
            restored.get().onActivityResult(ReadText.SAVE,Activity.RESULT_OK,new Intent().setData(Uri.parse("content://sg.test.docs/text")));
            restored.get().io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals("第一个窗口的文字",Files.readString(file.toPath()));
        }finally{other.get().onActivityResult(ReadText.SAVE,Activity.RESULT_CANCELED,null);restored.destroy();other.destroy();}
    }
    @Test public void documentPickerRoundTripWaitsForExplicitConfirmation()throws Exception{
        Media m=add("saf.jpg",sample());a.p.edit().putBoolean("fav:"+m.key,true).apply();
        File file=File.createTempFile("sg-backup-",".json");files.add(file);
        Documents docs=Robolectric.setupContentProvider(Documents.class,"sg.test.docs");docs.file=file;
        Uri chosen=Uri.parse("content://sg.test.docs/backup");Intent data=new Intent().setData(chosen);
        new LibraryBackup(a).menu();Dialog menu=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        View export=GalleryAuditTest.label(menu.getWindow().getDecorView(),"导出整理记录");assertNotNull(export);
        ((View)export.getParent().getParent()).performClick();
        org.robolectric.shadows.ShadowActivity.IntentForResult start=Shadows.shadowOf(a).getNextStartedActivityForResult();
        assertEquals(Intent.ACTION_CREATE_DOCUMENT,start.intent.getAction());assertEquals(LibraryBackup.EXPORT,start.requestCode);
        a.onActivityResult(LibraryBackup.EXPORT,Activity.RESULT_OK,data);settle();
        assertEquals(1,LibraryBackup.parse(new FileInputStream(file)).records.size());
        org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().dismiss();
        a.p.edit().remove("fav:"+m.key).apply();a.onActivityResult(LibraryBackup.IMPORT,Activity.RESULT_CANCELED,data);settle();assertFalse(a.fav(m));
        a.onActivityResult(LibraryBackup.IMPORT,Activity.RESULT_OK,data);settle();assertFalse(a.fav(m));
        Dialog preview=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        View confirm=GalleryAuditTest.label(preview.getWindow().getDecorView(),"确认合并备份");assertNotNull(confirm);confirm.performClick();
        settle();assertTrue(a.fav(m));assertEquals(0,p.writes);
    }
    @Test public void duplicateAndUnreadableOrReplacedMediaNeverReceiveBackup()throws Exception{
        Media old=add("from.jpg",sample());a.p.edit().putBoolean("fav:"+old.key,true).apply();
        LibraryBackup backup=new LibraryBackup(a);LibraryBackup.Data data=decode(backup.export(Collections.singletonList(old)).json);
        Media one=add("one.jpg",sample()),two=add("two.jpg",sample());
        assertEquals(1,backup.plan(data,Arrays.asList(one,two)).ambiguous);
        p.data.remove(ContentUris.parseId(two.uri));assertEquals(1,backup.plan(data,Arrays.asList(one,two)).unavailable);
        LibraryBackup.Plan clear=backup.plan(data,Collections.singletonList(one));assertEquals(1,clear.matches.size());
        // 同 URI、大小不变但添加时间不同：不得把恢复记录套到替代项上。
        p.replaced.add(ContentUris.parseId(one.uri));LibraryBackup.Restore r=backup.restore(clear,Collections.singletonList(one));
        assertEquals(1,r.skipped);assertFalse(a.fav(one));assertEquals(0,p.writes);
        // 导入不把预览时没出现的新记录自动加入。
        LibraryBackup.Plan empty=backup.plan(data,Collections.emptyList());p.replaced.clear();
        assertEquals(0,backup.restore(empty,Collections.singletonList(one)).matched);
    }
    @Test public void truncatedUnsupportedAndUntrustedBackupIsRejectedBeforeMutation()throws Exception{
        Media m=add("from.jpg",sample());a.p.edit().putBoolean("fav:"+m.key,true).apply();
        JSONObject out=new LibraryBackup(a).export(Collections.singletonList(m)).json;
        String valid=out.toString();List<String> bad=new ArrayList<>();bad.add(valid.substring(0,valid.length()-2));bad.add(valid+" {}");
        bad.add(valid.replace("\"version\":1","\"version\":1,\"version\":1"));bad.add(valid.replace("\"version\":1","\"version\":7"));
        bad.add(new JSONObject(valid).put("settings",edits("autoIndex",true)).toString());
        JSONObject wrong=new JSONObject(valid);wrong.getJSONArray("items").getJSONObject(0).put("local",edits("date","not-an-integer"));bad.add(wrong.toString());
        for(String text:bad)try{LibraryBackup.parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));fail(text);}
        catch(IOException expected){assertFalse(a.p.getBoolean("autoIndex",false));}
    }
    @Test public void undoRespectsOrderAndRestoresUnderlyingFileNotCachedOverlay()throws Exception{
        Media m=add("IMG_0.jpg",sample());a.db.save(m);String original=Metadata.readFile(a,m,true).optString("tags");
        EditHistory first=new EditHistory(a,"第一次");first.local(m,edits("tags","第一次"));
        EditHistory second=new EditHistory(a,"第二次");second.local(m,edits("tags","第二次"));
        assertEquals(0,EditHistory.groups(a).get(1).available);
        assertEquals(0,EditHistory.undo(a,first.batch,a.library));assertEquals("第二次",m.tags());
        assertEquals(1,EditHistory.undo(a,second.batch,a.library));assertEquals("第一次",m.tags());
        assertEquals(1,EditHistory.groups(a).get(1).available);
        assertEquals(1,EditHistory.undo(a,first.batch,a.library));assertEquals(original,m.tags());assertEquals(0,Metadata.localChanges(m).length());
        assertEquals(0,EditHistory.undo(a,first.batch,a.library));assertEquals(0,p.writes);
    }
    @Test public void noLocationPermissionHidesFileAndCachedGpsButNotManualCoordinates()throws Exception{
        Media m=add("location.jpg",sample());File file=bytes.get(m);
        ExifInterface exif=new ExifInterface(file);exif.setLatLong(34.5,112.5);
        exif.setAttribute(ExifInterface.TAG_XMP,Metadata.xml(edits("gps","34.5,112.5"),null));exif.saveAttributes();
        m.size=file.length();m.meta=Metadata.scan(a,m,true);a.db.save(m);assertTrue(m.meta.has("gps"));
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);
        Media visible=Media.list(a).get(0);assertFalse(visible.meta.has("gps"));
        assertFalse(Metadata.readFile(a,visible,false).has("gps"));
        new EditHistory(a,"手填位置").local(visible,edits("gps","31,121"));
        assertEquals("31,121",Media.list(a).get(0).str("gps"));
        assertEquals("31,121",Metadata.scan(a,visible,false).getString("gps"));
    }
    @Test public void aTagPlanCannotDiscardNewFileTagsReadThroughAnotherList()throws Exception{
        Media m=add("tagged.jpg",sample());m.meta.put("tags","旅行");a.db.save(m);
        Editor editor=new Editor(a,Collections.singletonList(m));editor.save=2;
        editor.previousTags=Collections.singletonMap(m,"旅行");editor.plannedTags=Collections.singletonMap(m,"旅行 家人");
        Media fresh=Media.list(a).get(0);fresh.meta.put("tags","旅行 朋友");a.db.save(fresh);
        Editor.Batch job=editor.new Batch(editor.items,Collections.emptyMap(),false,false);job.write(0,true);
        assertTrue(job.errors.containsKey(0));assertEquals("旅行 朋友",Media.list(a).get(0).tags());assertTrue(EditHistory.groups(a).isEmpty());
    }
    @Test public void undoWithoutOriginalPermissionCannotTurnALocalCoordinateIntoFileData()throws Exception{
        Media m=add("地点.jpg",sample());
        ExifInterface exif=new ExifInterface(bytes.get(m));
        exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE,null);exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE,null);
        exif.setAttribute(ExifInterface.TAG_XMP,null);exif.saveAttributes();m.size=bytes.get(m).length();
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);
        assertFalse(a.has("ACCESS_MEDIA_LOCATION"));assertFalse(Metadata.readFile(a,m,false).has("gps"));
        EditHistory first=new EditHistory(a,"添加坐标");first.local(m,edits("gps","31,121"));
        EditHistory second=new EditHistory(a,"更改坐标");second.local(m,edits("gps","35,112"));
        assertEquals(1,EditHistory.undo(a,second.batch,a.library));assertEquals("31,121",m.str("gps"));
        assertEquals(1,EditHistory.undo(a,first.batch,a.library));assertFalse(m.meta.has("gps"));
        assertFalse(Media.list(a).get(0).meta.has("gps"));assertEquals(0,p.writes);
    }
    @Test public void undoSkipsChangedVersionAndDoesNotUndoFileEdits()throws Exception{
        Media m=add("m.jpg",sample());EditHistory l=new EditHistory(a,"本机");l.local(m,edits("tags","保留"));
        m.version++;assertEquals(0,EditHistory.undo(a,l.batch,a.library));m.version--;
        EditHistory file=new EditHistory(a,"覆盖");file.file(m,new JSONObject(),edits("tags","原件"),"覆盖原件");
        assertEquals(0,EditHistory.groups(a).get(0).available);
        assertEquals(0,EditHistory.undo(a,file.batch,a.library));assertEquals(0,EditHistory.undo(a,l.batch,a.library));assertEquals("保留",m.tags());
    }
    @Test public void historyFailureRollsBackLocalInfoAndTrimsOnlyOldBatches()throws Exception{
        Media m=add("m.jpg",sample());JSONObject before=m.meta;
        a.db.getWritableDatabase().execSQL("CREATE TRIGGER reject_history BEFORE INSERT ON edit_history BEGIN SELECT RAISE(ABORT, 'test'); END");
        try{new EditHistory(a,"失败").local(m,edits("tags","不会保存"));fail();}catch(android.database.SQLException expected){}
        assertSame(before,m.meta);assertFalse(a.db.allMeta().containsKey(m.key));assertTrue(EditHistory.groups(a).isEmpty());
        a.db.getWritableDatabase().execSQL("DROP TRIGGER reject_history");
        for(int i=0;i<32;i++)new EditHistory(a,"批次"+i).local(m,edits("tags","标签"+i));
        assertEquals(30,EditHistory.groups(a).size());assertTrue(EditHistory.groups(a).get(0).label.contains("批次31"));
    }
    @Test public void upgradedStorePreservesMetadataAndIndexes()throws Exception{
        Media m=add("m.jpg",sample());m.meta=edits("tags","旧值");a.db.save(m);
        a.db.add(m,"visual",0,new byte[]{1,2},null);a.db.mark(m,"visual");
        android.database.sqlite.SQLiteDatabase db=a.db.getWritableDatabase();db.execSQL("DROP TABLE edit_history");db.setVersion(3);
        a.db.close();Media.Store.instance=null;a.db=Media.Store.get(a);
        assertEquals("旧值",a.db.allMeta().get(m.key).getString("tags"));assertArrayEquals(new byte[]{1,2},a.db.first(m,"visual"));
        assertTrue(EditHistory.groups(a).isEmpty());assertEquals(7,a.db.getReadableDatabase().getVersion());
    }
    @Test public void dateRepairRejectsSaveTimeAndChecksFileBeforeApplying()throws Exception{
        byte[] original=sample();
        File plain=File.createTempFile("sg-no-date-",".jpg");files.add(plain);
        Files.write(plain.toPath(),original);ExifInterface exif=new ExifInterface(plain);
        exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,"2024:05:12 07:08:09");exif.saveAttributes();
        Media hiddenDate=add("with-exif.jpg",Files.readAllBytes(plain.toPath()));
        exif=new ExifInterface(plain);
        for(String key:Arrays.asList(ExifInterface.TAG_DATETIME_ORIGINAL,ExifInterface.TAG_DATETIME_DIGITIZED,ExifInterface.TAG_DATETIME,ExifInterface.TAG_XMP))exif.setAttribute(key,null);
        exif.saveAttributes();
        Media missing=add("IMG_20240512_070809.jpg",Files.readAllBytes(plain.toPath()));missing.added=1716000000000L;
        long now=1730000000000L;Long named=TimeRepair.nameTime(missing,now);assertNotNull(named);
        String ok=missing.name;missing.name="mmexport1716000000000.jpg";assertNull(TimeRepair.nameTime(missing,now));
        missing.name="IMG_20240230_070809.jpg";assertNull(TimeRepair.nameTime(missing,now));
        missing.name=ok;assertTrue(TimeRepair.missing(missing));assertTrue(Metadata.readFile(a,hiddenDate,true).has("date"));
        Map<Media,Long> edits=new LinkedHashMap<>();edits.put(hiddenDate,named);edits.put(missing,named);
        assertEquals(1,new TimeRepair(a).apply(edits,a.library));assertTrue(TimeRepair.missing(hiddenDate));
        assertEquals(named.longValue(),missing.date());assertFalse(TimeRepair.missing(missing));
        assertEquals(0,new TimeRepair(a).apply(edits,a.library));assertEquals(0,p.writes);
        assertEquals(1,EditHistory.undo(a,EditHistory.groups(a).get(0).id,a.library));assertTrue(TimeRepair.missing(missing));
    }
    @Test public void unsupportedPhotosStayInMissingAlbumButNotInRepairSelection()throws Exception{
        Media gif=add("wx.gif",Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw=="));gif.mime="image/gif";
        assertTrue(TimeRepair.missing(gif));assertFalse(TimeRepair.candidate(gif));
        TimeRepair repair=new TimeRepair(a);repair.open();
        AlertDialog msg=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(Shadows.shadowOf(msg).getMessage().toString().contains("仅保存在拾光内"));msg.dismiss();
        Media photo=add("wx.jpg",sample());assertTrue(TimeRepair.candidate(photo));repair.open();
        AlertDialog list=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(1,list.getListView().getCount());assertSame(photo,list.getListView().getItemAtPosition(0));list.dismiss();
        // 媒体库把其他格式报成 JPEG 时，优先相信已完成的文件探测结果。
        gif.mime="image/jpeg";gif.meta.put("stamp",Metadata.stamp(gif,true));assertFalse(TimeRepair.candidate(gif));
        assertEquals(0,p.writes);
    }
    @Test public void suggestionsOnlyUseReferenceEvidenceNotLocalDateOrAddedFallback()throws Exception{
        Media target=add("wx.jpg",sample()),ref=add("ref.jpg",sample()),local=add("local.jpg",sample());
        target.meta=edits("tags","洛阳");ref.meta=edits("tags","洛阳").put("date",123456L);ref.added=0;
        new EditHistory(a,"人工日期").local(local,edits("date",123456L));
        assertEquals(Collections.singletonList(ref),TimeRepair.references(a.library,target));assertNull(TimeRepair.referenceTime(local));
        assertNull(TimeRepair.referenceTime(target));assertEquals(Long.valueOf(123456),TimeRepair.referenceTime(ref));
    }
    @Test public void foldersSeparateSameNamesAndSmartAlbumUpdatesWithRealRules()throws Exception{
        Media match=add("one.jpg","Pictures/WeChat/","external_primary",sample());
        Media otherPath=add("two.jpg","DCIM/WeChat/","external_primary",sample());
        Media otherVolume=add("three.jpg","Pictures/WeChat/","ABCD-1234",sample());
        List<Media> inventory=Media.inventory(a);assertEquals(3,inventory.size());
        Set<String> folders=new HashSet<>();for(Media m:inventory)folders.add(SmartAlbums.folder(m));assertEquals(3,folders.size());
        a.folderKey=SmartAlbums.folder(match);a.album("WeChat",Collections.emptyList(),Main.AlbumKind.FOLDER);
        assertEquals(Collections.singletonList(match),a.shown);
        long now=System.currentTimeMillis();match.added=now-30000;otherPath.added=now-90L*86400000;otherVolume.added=now-30000;
        otherVolume.meta=edits("tags","已有");
        SmartAlbums.Rule rule=SmartAlbums.Rule.decode(new SmartAlbums.Rule(1,2,2,1,0,false,false).encode());
        a.smartRule=rule;a.album("最近没标签的微信图",Collections.emptyList(),Main.AlbumKind.SMART);
        assertEquals(Collections.singletonList(match),a.shown);
        match.meta=edits("tags","新标签");a.render();assertTrue(a.shown.isEmpty());
        otherVolume.meta=new JSONObject();a.render();assertEquals(Collections.singletonList(otherVolume),a.shown);
    }
    @Test public void copyAnalysisPreservesOriginalAndLegacyLocalSnapshotCanUndo()throws Exception{
        Media original=add("orig.jpg",sample()),copy=add("SG_orig.jpg",sample());
        byte[] vec={3,4,5};
        a.db.add(original,"visual",0,vec,null);a.db.mark(original,"visual");
        a.db.copyAnalysis(original,copy);
        assertArrayEquals(vec,a.db.first(original,"visual"));
        assertArrayEquals(vec,a.db.first(copy,"visual"));
        assertEquals(copy.stamp(),a.db.done("visual").get(copy.key));
        // 模拟旧版仅保存 local:true 但缺少 overrides 键的记录。
        JSONObject legacy=edits("tags","旧本机标签").put("local",true);
        original.meta=legacy;a.db.save(original);
        JSONObject applied=Metadata.localChanges(original);
        android.database.sqlite.SQLiteDatabase db=a.db.getWritableDatabase();
        db.execSQL("INSERT INTO edit_history(batch,created,title,k,stamp,name,method,detail,prior,applied,undone) VALUES(?,?,?,?,?,?,?,?,?,?,0)",
                new Object[]{"legacy-batch",1000L,"旧编辑",original.key,original.stamp(),original.name,"仅本机","旧标签","{}",applied.toString()});
        List<Media> current=Media.list(a);
        assertEquals(1,EditHistory.undo(a,"legacy-batch",current));
        Media after=current.stream().filter(m->m.key.equals(original.key)).findFirst().get();
        assertEquals(0,Metadata.localChanges(after).length());
    }
}
