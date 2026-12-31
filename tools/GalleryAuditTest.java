package cn.shiguang.gallery;

import android.app.*;
import android.view.*;
import android.widget.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.database.*;
import android.provider.MediaStore;
import android.content.res.Configuration;
import android.Manifest;
import androidx.exifinterface.media.ExifInterface;
import java.util.*;
import java.io.*;
import java.time.*;
import java.util.concurrent.*;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

/** 相册操作和页面状态回归。断言表达预期行为，测试只使用模拟媒体库与测试图的临时副本。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,shadows=PhotoDateTest.Scanner.class,qualifiers="w363dp-h800dp-560dpi")
public class GalleryAuditTest {
    Main a;
    @Before public void setup(){
        a=Robolectric.buildActivity(Main.class).setup().get();
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO,Manifest.permission.ACCESS_MEDIA_LOCATION);
        a.loaded=true;
    }
    @After public void finish() throws Exception {
        if(a.foreground)a.onPause();
        for(ExecutorService p:Arrays.asList(a.io,a.scan,a.thumbs,a.searchThread)){p.shutdown();assertTrue(p.awaitTermination(10,TimeUnit.SECONDS));}
        if(Media.Store.instance!=null){Media.Store.instance.close();Media.Store.instance=null;}
    }
    Media media(boolean video){
        int id=7+a.library.size();Media m=new Media();m.video=video;m.dir="Camera";m.name="IMG_"+(id-7)+(video?".mp4":".jpg");
        m.uri=Uri.parse("content://media/external_primary/"+(video?"video":"images")+"/media/"+id);m.key=m.uri+"#1000";
        m.mime=video?"video/mp4":"image/jpeg";m.time=1737849903000L;m.size=1000;m.version=123;
        a.library.add(m);return m;
    }
    void layout(int w,int h){a.root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));a.root.layout(0,0,w,h);}
    static TextView label(View v,String text){
        if(v instanceof TextView&&((TextView)v).getText().toString().equals(text))return (TextView)v;
        if(v instanceof ViewGroup){ViewGroup p=(ViewGroup)v;for(int i=0;i<p.getChildCount();i++){TextView found=label(p.getChildAt(i),text);if(found!=null)return found;}}
        return null;
    }
    void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    void settle() throws Exception {a.io.submit(()->{}).get();idle();a.scan.submit(()->{}).get();idle();}
    @Test public void sameSizeReplacedMediaMustNotBeWritten() throws Exception {
        BatchDateTest.Provider p=Robolectric.setupContentProvider(BatchDateTest.Provider.class,"media");
        File copy=File.createTempFile("audit-gallery-", ".jpg");
        try{
            try(InputStream in=new FileInputStream(System.getProperty("sample"));OutputStream os=new FileOutputStream(copy)){Metadata.copy(in,os);}
            Media m=media(false);p.photos.put(7L,copy);m.size=copy.length();m.meta=Metadata.scan(a,m,true);
            // 复用项目已有的“同一 URI，date_added 从 1000 变为 2000”的模拟，唯一差别是文件大小不变。
            p.replaced.add(7L);assertFalse(m.matchesCompletedPhoto(a,copy.length()));
            String before=Metadata.hash(new FileInputStream(copy));
            Editor e=new Editor(a,Collections.singletonList(m));e.day=1700000000000L;
            Editor.Batch batch=e.new Batch(e.items,Collections.emptyMap(),true,false);batch.write(0,true);
            String after=Metadata.hash(new FileInputStream(copy));
            assertTrue("attempts="+p.attempts+",bytesChanged="+!before.equals(after)+",errors="+batch.errors, !p.attempts.containsKey(7L)&&before.equals(after));
        }finally{copy.delete();}
    }
    private static EditText editField(View v,String hint){
        if(v instanceof EditText&&String.valueOf(((EditText)v).getHint()).startsWith(hint))return (EditText)v;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++){
                EditText found=editField(group.getChildAt(i),hint);if(found!=null)return found;
            }
        }
        return null;
    }
    private static void tapRow(View root,String title){
        View target=label(root,title);assertNotNull(title,target);
        while(!target.isClickable()&&target.getParent() instanceof View)target=(View)target.getParent();
        assertTrue(title,target.isShown());assertTrue(title,target.performClick());
    }
    @Test public void tagChipsAndHiddenFieldsUseTheSameEditsAsPreview()throws Exception{
        Media m=media(true);m.meta.put("tags","旅行 街景").put("place","青岛").put("title","保留");
        Editor e=new Editor(a,Collections.singletonList(m));e.form();View root=e.s.wrap;
        try{
            assertNotNull(label(root,"编辑视频信息"));assertTrue(e.changes().isEmpty());
            tapRow(root,"旅行  ×");assertEquals(Collections.singletonMap("tags","街景"),e.changes());
            tapRow(root,"添加标签");EditText tags=e.fields.get("tags");assertTrue(tags.hasFocus());
            tags.append("夜景，街景");tags.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            assertEquals("街景 夜景",e.changes().get("tags"));tapRow(root,"夜景  ×");tapRow(root,"街景  ×");
            assertEquals("",e.changes().get("tags"));assertTrue(tags.isShown());
            tags.setText("公园，日落");tapRow(root,"公园  ×");assertEquals("日落",e.changes().get("tags"));
            EditText gps=e.fields.get("gps"),stars=e.fields.get("stars");assertFalse(gps.isShown());
            tapRow(root,"更多信息");assertTrue(gps.isShown());gps.setText("300,10");stars.setText("7");
            tapRow(root,"更多信息");assertFalse(gps.isShown());e.preview();assertTrue(gps.isShown());assertNotNull(gps.getError());
            gps.setText("36.1,120.4");tapRow(root,"更多信息");e.preview();assertTrue(stars.isShown());assertNotNull(stars.getError());
            stars.setText("5");tapRow(root,"更多信息");assertFalse(stars.isShown());
            assertEquals("36.100000,120.400000",e.changes().get("gps"));assertEquals("5",e.changes().get("stars"));
            assertFalse(e.changes().containsKey("title"));assertEquals("旅行 街景",m.tags());
        }finally{e.s.d.dismiss();}
    }
    @Test public void editorCanShrinkAndReopenWithoutLosingFieldsOrSaveControls(){
        Editor e=new Editor(a,Collections.singletonList(media(false)));e.form();
        try{
            e.fields.get("place").setText("洛阳");
            for(int dp:new int[]{720,250,720}){
                View root=e.s.wrap;int w=a.dp(320),h=a.dp(dp);
                root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.AT_MOST));
                root.layout(0,0,w,root.getMeasuredHeight());
                assertTrue(e.s.footer.getBottom()<=h);assertTrue(((View)e.s.box.getParent()).getHeight()>=a.dp(48));
                assertTrue(label(root,"预览修改").getHeight()>=a.dp(44));assertTrue(e.saveButton.getWidth()>=a.dp(100));
                assertEquals(dp>250,e.saveHint.isShown());assertEquals("洛阳",e.changes().get("place"));
            }
        }finally{e.s.d.dismiss();}
    }
    @Test public void largeTextKeepsDateAndTimeIntactInNarrowEditor(){
        RuntimeEnvironment.setFontScale(1.35f);
        Editor e=new Editor(a,Collections.singletonList(media(true)));e.form();
        try{
            View root=e.s.wrap;int w=a.dp(320),h=a.dp(580);
            root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.AT_MOST));
            root.layout(0,0,w,root.getMeasuredHeight());
            assertEquals(1,e.dateButton.getLineCount());assertEquals(1,e.timeButton.getLineCount());
            assertTrue(e.dateButton.getWidth()>0&&e.timeButton.getWidth()>0);
            assertTrue(e.dateButton.getBottom()<=e.timeButton.getTop()||e.dateButton.getRight()<=e.timeButton.getLeft());
        }finally{e.s.d.dismiss();RuntimeEnvironment.setFontScale(1f);}
    }
    @Test public void videoFromViewerSavesTagsPlaceAndGpsWithoutOriginalAccessAndCanUndo()throws Exception{
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION,Manifest.permission.READ_MEDIA_IMAGES);
        MoveTest.Store provider=Robolectric.setupContentProvider(MoveTest.Store.class,"media");
        File file=new File(a.getFilesDir(),"video.webm");byte[] movie=new byte[72000];new Random(13).nextBytes(movie);
        java.nio.file.Files.write(file.toPath(),movie);
        provider.entries.put(7L,new MoveTest.Entry(7,file,"示例.webm","video/webm","Movies/"));
        a.p.edit().putInt("saveMethod",0).apply();a.load();settle();assertEquals(1,a.library.size());
        Media clip=a.library.get(0);assertTrue(clip.video);a.viewer=new Viewer(a);a.viewer.show(clip);
        ((View)label(a.viewer.dock,"编辑信息").getParent()).performClick();settle();
        Dialog sheet=org.robolectric.shadows.ShadowDialog.getLatestDialog();View root=sheet.getWindow().getDecorView();
        editField(root,"请添加标签").setText("假期,海边");editField(root,"地点名称").setText("青岛");
        tapRow(root,"更多信息");assertTrue(editField(root,"坐标").isShown());
        editField(root,"坐标").setText("36.06,120.38");editField(root,"人物").setText("小林");
        tapRow(root,"更多信息");assertFalse(editField(root,"人物").isShown());
        label(root,"预览修改").performClick();AlertDialog preview=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull("视频不能因格式不支持写入而阻止本机预览",preview);
        assertTrue(Shadows.shadowOf(preview).getMessage().toString().contains("仅保存在拾光内"));
        preview.getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();settle();settle();
        assertFalse(a.showing);assertNull(a.afterWrite);assertEquals(0,a.p.getInt("saveMethod",-1));
        Media saved=Media.list(a).get(0);assertEquals("假期 海边",saved.tags());assertEquals("青岛",saved.place());
        assertEquals("36.060000,120.380000",saved.str("gps"));assertEquals("小林",saved.str("people"));
        Search search=new Search(a,Collections.singletonList(saved));search.find("类型：视频 标签：海边 地点：青岛",null);
        assertEquals(Collections.singletonList(saved),search.sorted());
        assertEquals(1,EditHistory.undo(a,EditHistory.groups(a).get(0).id,Media.list(a)));
        assertEquals("",Media.list(a).get(0).tags());assertArrayEquals(movie,java.nio.file.Files.readAllBytes(file.toPath()));
    }
    @Test public void videoAndMixedEditsDoNotInheritPhotoOverwriteOrRebuild()throws Exception{
        Media clip=media(true),photo=media(false);a.p.edit().putInt("saveMethod",3).apply();
        for(List<Media> items:Arrays.asList(Collections.singletonList(clip),Arrays.asList(photo,clip))){
            Editor edit=new Editor(a,items);edit.form();assertEquals(2,edit.save);
            edit.saveButton.performClick();ListView options=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getListView();
            options.performItemClick(options.getAdapter().getView(1,null,options),1,1);
            assertEquals(1,edit.save);assertEquals(3,a.p.getInt("saveMethod",-1));edit.s.d.dismiss();
        }
        Editor plain=new Editor(a,Collections.singletonList(photo));plain.form();assertEquals(3,plain.save);plain.s.d.dismiss();
        assertTrue(clip.writable());clip.mime="video/quicktime";assertTrue(clip.writable());
    }
    @Test public void unreadableMovieWithLocalTagsCanStillOpenTagManager()throws Exception{
        Robolectric.setupContentProvider(GalleryTest.GalleryProvider.class,"media");
        Media clip=media(true);new EditHistory(a,"标记视频").local(clip,new JSONObject().put("tags","已有标签"));
        new Tags(a).edit(Collections.singletonList(clip));settle();
        Dialog d=org.robolectric.shadows.ShadowDialog.getLatestDialog();assertNotNull(d);assertTrue(d.isShowing());
        assertNotNull(label(d.getWindow().getDecorView(),"管理标签 · 1 项"));d.dismiss();
    }
    @Test public void globalTagChangesSkipUnreadableClipsUnlessTagsAreExplicitlyLocal()throws Exception{
        Robolectric.setupContentProvider(GalleryTest.GalleryProvider.class,"media");
        Media known=media(true),unknown=media(true);
        unknown.meta.put("tags","旅行"); // 只有旧的文件快照，不能用它推断当前标签。
        new EditHistory(a,"标记视频").local(known,new JSONObject().put("tags","旅行"));
        new EditHistory(a,"标记地点").local(unknown,new JSONObject().put("place","青岛"));
        new Tags(a).editGlobal(2,"旅行");settle();
        Dialog d=org.robolectric.shadows.ShadowDialog.getLatestDialog();View root=d.getWindow().getDecorView();
        editField(root,"新标签").setText("出游");label(root,"预览修改").performClick();
        AlertDialog preview=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(1,preview.getListView().getCount());
        assertTrue(preview.getListView().getItemAtPosition(0).toString().startsWith(known.name));
        preview.dismiss();d.dismiss();
    }
    @Test public void dateBeforeEpochMustNotBeIgnored() throws Exception {
        Media m=media(false);Editor e=new Editor(a,Collections.singletonList(m));
        e.day=LocalDate.of(1965,6,1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        assertEquals("1965-06-01",Media.fmt(e.dateFor(m,0),"yyyy-MM-dd"));
    }
    @Test public void tagAlbumMustDropRetaggedPhoto() throws Exception {
        GalleryTest.ChangingProvider p=Robolectric.setupContentProvider(GalleryTest.ChangingProvider.class,"media");p.count=1;
        a.load();settle();Media m=a.library.get(0);m.meta.put("tags","旅行");a.db.save(m);
        a.navigate(1);a.album("旅行",Collections.singletonList(m),Main.AlbumKind.TAG);
        Editor e=new Editor(a,Collections.singletonList(m));e.save=2;
        Editor.Batch b=e.new Batch(e.items,Collections.singletonMap("tags","家人"),false,false);b.write(0,true);assertTrue(b.errors.isEmpty());
        a.afterEdit(new Timeline.Position(0,0));settle();assertEquals("家人",a.library.get(0).tags());
        assertTrue("category="+a.category+",shown="+a.shown.size()+",tags="+a.library.get(0).tags(),a.shown.isEmpty());
    }
    @Test public void newVideoBelongsInOpenVideosAlbum(){
        media(true);a.navigate(1);((View)label(a.root,"视频  1").getParent()).performClick();assertEquals(1,a.shown.size());
        media(true);a.render();idle();assertEquals(2,a.shown.size());
    }
    @Test public void albumCoversExpandCollapseAndOpenTheCorrectOddLastAlbum(){
        Media m=media(false);
        for(String name:Arrays.asList("A","B","C"))a.p.edit().putStringSet("album:"+name,Collections.singleton(m.key)).apply();
        a.navigate(1);layout(a.dp(360),a.dp(740));assertNull(label(a.root,"C  ·  1"));
        tapRow(a.root,"全部 3");layout(a.dp(360),a.dp(740));assertNotNull(label(a.root,"C  ·  1"));
        tapRow(a.root,"收起");layout(a.dp(360),a.dp(740));assertNull(label(a.root,"C  ·  1"));
        tapRow(a.root,"全部 3");layout(a.dp(360),a.dp(740));tapRow(a.root,"C  ·  1");
        assertEquals(Main.AlbumKind.VIRTUAL,a.albumKind);assertEquals("C",a.category);assertEquals(Collections.singletonList(m),a.shown);
    }
    @Test public void searchKeepsGridOnShortScreensAndOpensIndexSettingsDirectly()throws Exception{
        for(int i=0;i<20;i++)media(false).meta.put("tags","城墙 绿地");
        a.p.edit().putBoolean("historyOn",true).putString("history","[\"旅行\"]").apply();
        a.navigate(2);layout(a.dp(320),a.dp(360));assertEquals(a.library,a.shown);assertTrue(a.grid.getHeight()>=a.dp(65));
        a.toggle(a.shown.get(0));a.input.setText("西安");assertTrue(a.selected.isEmpty());
        a.input.setText("");layout(a.dp(320),a.dp(360));assertEquals(a.library,a.shown);assertNull(a.lastSearch);
        tapRow(a.root,"索引管理");assertEquals(3,a.tab);assertTrue(a.trigger.isShown());
        tapRow(a.root,"本地智能索引");assertFalse(a.trigger.isShown());
        a.navigate(3);assertFalse(a.trigger.isShown());tapRow(a.root,"本地智能索引");assertTrue(a.indexButtons[0].isShown());
        settle();assertTrue(a.indexButtons[0].getText().toString().contains("0 / 20"));
    }
    @Test public void tagShortcutMustNotBecomeMediaTypeFilter() throws Exception {
        Media photo=media(false),clip=media(true);photo.meta.put("tags","视频");a.navigate(2);
        label(a.root,"视频 · 1").performClick();a.ui.removeCallbacks(a.delayed);a.delayed.run();a.searchThread.submit(()->{}).get();idle();
        assertTrue("tagged photo="+a.shown.contains(photo)+",untagged video="+a.shown.contains(clip),a.shown.contains(photo)&&!a.shown.contains(clip));
    }
    @Test public void placeWithNoSceneMustMatch() throws Exception {
        Media photo=media(false);photo.meta.put("place","洛阳");
        List<String> missed=new ArrayList<>();
        for(String term:Arrays.asList("洛阳","在洛阳的照片","在洛阳拍的照片","2025年在洛阳拍的照片")){
            Search search=new Search(a,a.library);search.find(term,null);
            if(!search.matches.containsKey(photo))missed.add(term+" -> "+new Search.Query(term,a.library,LocalDate.now()).terms+" / related="+search.related.size());
        }
        assertTrue(missed.toString(),missed.isEmpty());
    }
    @Test public void toolsCountsFollowAutomaticRefresh() throws Exception {
        GalleryTest.ChangingProvider p=Robolectric.setupContentProvider(GalleryTest.ChangingProvider.class,"media");p.count=1;
        a.onPause();a.onResume();settle();a.navigate(3);settle();assertTrue(a.indexButtons[0].getText().toString().contains("0 / 1"));
        p.count=2;a.getContentResolver().notifyChange(Uri.parse("content://media/external_primary/images/media/4"),null,0);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));settle();settle();assertEquals(2,a.library.size());
        String row=a.indexButtons[0].getText().toString();assertTrue("library="+a.library.size()+", actual="+row,row.contains("0 / 2"));
    }
    @Test public void searchTagsAppearAfterFirstScan() throws Exception {
        GalleryTest.ChangingProvider p=Robolectric.setupContentProvider(GalleryTest.ChangingProvider.class,"media");p.count=1;
        File tmp=File.createTempFile("audit-import-", ".jpg");
        try{
            Metadata.prepare(new File(System.getProperty("sample")),tmp,new Media(),new JSONObject().put("tags","海岛"));p.photo=tmp;
            a.navigate(2);a.load();settle();assertEquals("海岛",a.library.get(0).tags());
            assertNotNull("metadata read ok; search page not refreshed",label(a.root,"海岛 · 1"));
        }finally{tmp.delete();}
    }
    @Test public void rotateAfterManualScrollShouldKeepPosition(){
        for(int i=0;i<120;i++)media(false);a.render();layout(1272,2800);a.grid.setSelectionFromTop(16,-30);layout(1272,2800);
        int pos=a.grid.getFirstVisiblePosition();assertEquals(16,pos);Configuration cfg=new Configuration(a.getResources().getConfiguration());cfg.orientation=Configuration.ORIENTATION_LANDSCAPE;
        a.onConfigurationChanged(cfg);idle();layout(2800,1272);idle();assertEquals(pos,a.grid.getFirstVisiblePosition());
    }
    @Test public void collapsedResultsCannotRemainSelectedForTrashAfterRotation() throws Exception {
        GalleryTest.GalleryProvider p=Robolectric.setupContentProvider(GalleryTest.GalleryProvider.class,"media");
        Media first=media(false),related=media(false);first.meta.put("tags","小猫");related.meta.put("tags","猫");
        a.navigate(2);a.input.setText("小猫");a.ui.removeCallbacks(a.delayed);a.delayed.run();a.searchThread.submit(()->{}).get();idle();
        assertEquals(Collections.singletonList(first),a.shown);label(a.root,"更多相关 · 1").performClick();assertTrue(a.shown.contains(related));
        a.toggle(related);layout(1272,2800);
        Configuration cfg=new Configuration(a.getResources().getConfiguration());cfg.orientation=Configuration.ORIENTATION_LANDSCAPE;
        a.onConfigurationChanged(cfg);idle();a.searchThread.submit(()->{}).get();idle();layout(2800,1272);idle();
        assertNotNull(a.lastSearch);
        if(!a.shown.contains(related)&&a.selected.contains(related)){
            // 仅捕获模拟 MediaStore 的操作目标，不批准系统确认、不删除任何原件。
            ((View)label(a.nav,"回收站").getParent()).performClick();
            assertNotNull(p.trashRequest);assertEquals(related.uri,p.trashRequest.getItemAt(0).getUri());
            fail("shown="+a.shown.get(0).uri+", hidden selection sent for confirmation="+p.trashRequest.getItemAt(0).getUri());
        }
    }
    @Test public void interruptedWriteRestoresVerifiedCopyOnly()throws Exception{
        BatchDateTest.Provider provider=Robolectric.setupContentProvider(BatchDateTest.Provider.class,"media");
        Media m=media(false);File original=new File(System.getProperty("sample"));
        File broken=File.createTempFile("broken-",".jpg"),restored=File.createTempFile("recovered-",".jpg");
        File recovery=WriteRecovery.create(a);
        try{
            provider.photos.put(7L,broken);provider.photos.put(789L,restored);
            try(InputStream in=new FileInputStream(original);FileOutputStream out=new FileOutputStream(recovery)){
                Metadata.copy(in,out);out.getFD().sync();
            }
            String hash=Metadata.hash(new FileInputStream(original));
            WriteRecovery.arm(recovery,m,hash,"not-a-match");
            assertFalse(WriteRecovery.pending(a));WriteRecovery.finish(recovery,true);
            assertTrue(WriteRecovery.pending(a));WriteRecovery entry=WriteRecovery.read(recovery);
            assertFalse(entry.intact(a));assertEquals(provider.copyUri,entry.recover(a));
            assertFalse(WriteRecovery.pending(a));assertFalse(recovery.exists());assertEquals(0,broken.length());
            assertEquals(hash,Metadata.hash(new FileInputStream(restored)));
        }finally{WriteRecovery.finish(recovery,false);broken.delete();restored.delete();}
    }
    @Test public void corruptRecoveryNeverPublishes()throws Exception{
        File recovery=WriteRecovery.create(a);
        try{
            WriteRecovery.arm(recovery,media(false),"different","not-written");WriteRecovery.finish(recovery,true);
            assertThrows(IOException.class,()->WriteRecovery.read(recovery).recover(a));assertTrue(WriteRecovery.pending(a));
        }finally{WriteRecovery.finish(recovery,false);}
    }
    @Test public void recycledTilesClearSelectionAndUnbindEmptyCells(){
        for(int i=0;i<4;i++)media(false);a.render();Main.Tiles t=(Main.Tiles)a.grid.getAdapter();
        a.toggle(a.library.get(1));ViewGroup line=(ViewGroup)t.getView(1,null,a.grid);
        FrameLayout box=(FrameLayout)line.getChildAt(1);assertEquals(.64f,box.getChildAt(0).getAlpha(),.001f);
        a.selected.clear();assertSame(line,t.getView(2,line,a.grid));assertNull(box.getTag());assertNull(box.getChildAt(0).getTag());
        assertEquals(View.INVISIBLE,box.getVisibility());assertEquals(3,line.getChildAt(0).getTag());
        t.getView(1,line,a.grid);assertEquals(1f,box.getChildAt(0).getAlpha(),0f);assertEquals(View.VISIBLE,box.getVisibility());
        View date=t.getView(0,null,a.grid);assertSame(date,t.getView(0,date,a.grid));
    }
    @Test public void otherWindowsCannotStartAnotherFileJobOrMoveDuringSave(){
        assertTrue(Main.beginFileOp(false));
        boolean second=Main.beginFileOp(false);
        try{assertFalse(second);}
        finally{if(second)Main.endFileOp();Main.endFileOp();}
        assertFalse(Main.changingFiles);
    }
    @Test public void manualAnalysisCannotRaceAnActiveFileOperation(){
        assertTrue(Main.beginFileOp(false));
        try{assertFalse(Indexer.claim(false));}
        finally{Indexer.release();Main.endFileOp();}
        assertTrue(Indexer.claim(false));
        try{assertFalse(Main.beginFileOp(false));}finally{Indexer.release();}
    }
    public static class IncompleteRows extends GalleryTest.GalleryProvider {
        boolean nullAdded,multiple,unrelated;
        @Override public Cursor query(Uri uri,String[] fields,Bundle args,CancellationSignal signal){
            MatrixCursor c=new MatrixCursor(fields);
            if(uri.getPathSegments().contains("images")&&nullAdded)c.addRow(new Object[]{7,null});
            if(uri.getPathSegments().contains("file")&&unrelated)c.addRow(new Object[]{99,2000});
            if(uri.getPathSegments().contains("file")&&multiple){
                c.addRow(new Object[]{7,2000});c.addRow(new Object[]{7,1000});
            }
            return c;
        }
    }
    @Test public void deletionRequiresUnambiguousResultsFromBothCollections(){
        IncompleteRows p=Robolectric.setupContentProvider(IncompleteRows.class,"media");
        Set<String> key=Collections.singleton(media(false).key);
        p.nullAdded=true;assertTrue(Media.confirmDeleted(a,key).isEmpty());
        p.nullAdded=false;p.multiple=true;assertTrue(Media.confirmDeleted(a,key).isEmpty());
        p.multiple=false;p.unrelated=true;assertTrue(Media.confirmDeleted(a,key).isEmpty());
        p.unrelated=false;assertEquals(key,Media.confirmDeleted(a,key));
    }
    public static class AmbiguousBatch extends GalleryTest.GalleryProvider {
        boolean files,duplicate;
        @Override public Cursor query(Uri uri,String[] fields,Bundle args,CancellationSignal signal){
            MatrixCursor c=new MatrixCursor(fields);
            if(files==uri.getPathSegments().contains("file")){
                if(duplicate){c.addRow(new Object[]{7,2000});c.addRow(new Object[]{7,3000});}
                else c.addRow(new Object[]{99,2000});
            }
            return c;
        }
    }
    @Test public void batchDeletionCannotUseDuplicateOrUnrequestedRowsAsProof(){
        AmbiguousBatch p=Robolectric.setupContentProvider(AmbiguousBatch.class,"media");
        Set<String> batch=new HashSet<>(Arrays.asList(media(false).key,media(false).key));
        for(boolean files:new boolean[]{false,true})for(boolean duplicate:new boolean[]{false,true}){
            p.files=files;p.duplicate=duplicate;assertTrue(Media.confirmMissing(a,batch).isEmpty());
        }
    }
    @Test public void pausingOneOfTwoWindowsDoesNotStartBackgroundAnalysis(){
        org.robolectric.android.controller.ActivityController<Main> other=Robolectric.buildActivity(Main.class).setup();
        try{
            other.pause();assertTrue(a.foreground);assertFalse(Indexer.claim(true));
        }finally{Indexer.release();other.stop().destroy();}
    }
    @Test public void resumeReadsLocalEditsFromAnotherWindowWithUnchangedInventory()throws Exception{
        GalleryTest.ChangingProvider p=Robolectric.setupContentProvider(GalleryTest.ChangingProvider.class,"media");p.count=1;
        a.load();settle();a.onPause();Media other=Media.list(a).get(0);
        new EditHistory(a,"另一窗口").local(other,new JSONObject().put("tags","新增标签").put("date",1700000000000L));
        a.onResume();settle();assertEquals("新增标签",a.library.get(0).tags());assertEquals(1700000000000L,a.library.get(0).date());
    }
    @Test public void withdrawingPhotosWithVideoAccessLeftDoesNotKeepAStaleViewer()throws Exception{
        GalleryTest.ChangingProvider p=Robolectric.setupContentProvider(GalleryTest.ChangingProvider.class,"media");p.count=1;
        a.load();settle();Media old=a.library.get(0);a.viewer=new Viewer(a);a.viewer.show(old);
        a.onPause();Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        p.count=0;p.videoCount=1;a.onResume();settle();
        assertFalse(a.showing);assertNull(a.viewer);assertEquals(1,a.library.size());assertTrue(a.library.get(0).video);
    }
    @Test public void changingThePartialGrantRechecksASelectionEvenWithoutAChangeInPermissionFlags()throws Exception{
        GalleryTest.ChangingProvider p=Robolectric.setupContentProvider(GalleryTest.ChangingProvider.class,"media");p.count=1;
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO);
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        a.load();settle();a.toggle(a.library.get(0));
        a.onPause();a.onResume();settle();assertEquals(1,a.selected.size());
        a.onPause();p.count=0;a.onResume();settle();
        assertTrue(a.selected.isEmpty());assertTrue(a.shown.isEmpty());assertTrue(a.library.isEmpty());
    }
    @Test public void twoTrashRequestsKeepTheirOwnConfirmationAcrossWindows()throws Exception{
        GalleryTest.ChangingProvider p=Robolectric.setupContentProvider(GalleryTest.ChangingProvider.class,"media");p.count=2;
        org.robolectric.android.controller.ActivityController<Main> second=Robolectric.buildActivity(Main.class).create();
        Main b=second.get();
        try{
            a.library=Media.list(a);b.library=Media.list(b);Media kept=b.library.get(0),removed=b.library.get(1);
            a.trash(Collections.singletonList(a.library.get(0)));settle();
            b.trash(Collections.singletonList(removed));b.io.submit(()->{}).get();idle();
            a.onActivityResult(45,Activity.RESULT_CANCELED,null);
            b.onActivityResult(45,Activity.RESULT_OK,null);
            assertEquals(Collections.singletonList(kept),b.library);
        }finally{b.io.submit(()->{}).get();second.destroy();}
    }
    @Test public void permanentDeletionOnlyCleansTheApprovingWindowsRecords()throws Exception{
        org.robolectric.shadows.ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED);
        Robolectric.setupContentProvider(GalleryTest.GalleryProvider.class,"media");
        org.robolectric.android.controller.ActivityController<Main> second=Robolectric.buildActivity(Main.class).create();
        Main b=second.get();a.inTrash=b.inTrash=true;
        try{
            List<Media> trash=Media.list(a,true);Media first=trash.get(0),other=trash.get(1);
            a.p.edit().putBoolean("fav:"+first.key,true).putBoolean("fav:"+other.key,true).apply();
            a.requestDeletion(Collections.singletonList(first));settle();
            b.requestDeletion(Collections.singletonList(other));b.io.submit(()->{}).get();idle();
            a.onActivityResult(Main.DELETE_FOREVER,Activity.RESULT_OK,null);settle();
            assertFalse(a.fav(first));assertTrue(a.fav(other));
        }finally{b.onActivityResult(Main.DELETE_FOREVER,Activity.RESULT_CANCELED,null);second.destroy();}
    }
    @Test public void manualRetryDoesNotPermanentlySkipAnUnreadablePhoto()throws Exception{
        GalleryTest.ChangingProvider p=Robolectric.setupContentProvider(GalleryTest.ChangingProvider.class,"media");p.count=1;
        Media m=Media.list(a).get(0);String key="visual:"+m.key;
        SharedPreferences failures=a.getSharedPreferences("index_fails",0);
        failures.edit().putString(key,m.stamp()+"|3").apply();
        assertTrue(Indexer.claim(false));
        try{
            Indexer.runIndex(a,Indexer.enabled(a.p),progress->Indexer.counts=progress.rows.clone());
            assertTrue("手动重试必须再次尝试读取该文件",Indexer.counts[0].contains("失败 1"));
            assertEquals(m.stamp()+"|4",failures.getString(key,null));
            assertFalse(a.db.done("visual").containsKey(m.key));
        }finally{Indexer.release();}
    }
    @Test public void automaticIndexStillDefersTheSameFailingFileVersion()throws Exception{
        GalleryTest.ChangingProvider p=Robolectric.setupContentProvider(GalleryTest.ChangingProvider.class,"media");p.count=1;
        Media m=Media.list(a).get(0);String key="visual:"+m.key;
        SharedPreferences failures=a.getSharedPreferences("index_fails",0);
        failures.edit().putString(key,m.stamp()+"|3").apply();
        a.onPause();assertTrue(Indexer.claim(true));
        try{
            Indexer.runIndex(a,Indexer.enabled(a.p),progress->{});
            assertEquals(m.stamp()+"|3",failures.getString(key,null));assertTrue(Indexer.status.contains("重试"));
            assertFalse(a.db.done("visual").containsKey(m.key));
        }finally{Indexer.release();}
    }
    @Test public void clearingIndexAlsoClearsOldFailures()throws Exception{
        SharedPreferences failures=a.getSharedPreferences("index_fails",0);
        failures.edit().putString("visual:"+media(false).key,"123@456|3").apply();
        a.confirmClearIndex();org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            .getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();settle();
        assertTrue(failures.getAll().isEmpty());
    }
    @Test public void autoIndexIsOptInAndSharesOneWriter(){
        android.app.job.JobScheduler jobs=a.getSystemService(android.app.job.JobScheduler.class);
        assertFalse(AutoIndexJob.enabled(a));assertNull(jobs.getPendingJob(AutoIndexJob.ID));
        assertTrue(AutoIndexJob.set(a,true));android.app.job.JobInfo job=jobs.getPendingJob(AutoIndexJob.ID);
        assertTrue(job.isRequireCharging()&&job.isRequireDeviceIdle()&&job.isRequireStorageNotLow()&&job.isPeriodic()&&job.isPersisted());
        assertEquals(android.app.job.JobInfo.NETWORK_TYPE_NONE,job.getNetworkType());
        a.onPause();try{
            assertTrue(Indexer.claim(true));assertFalse(Indexer.claim(false));
            AutoIndexJob.set(a,false);assertTrue(Indexer.stop);assertNull(jobs.getPendingJob(AutoIndexJob.ID));
        }finally{Indexer.release();Indexer.stop=false;}
    }
    @Test public void automaticAnalysisSkipsCompletedItemsAndTracksQueuedKeys()throws Exception{
        GalleryTest.ChangingProvider p=Robolectric.setupContentProvider(GalleryTest.ChangingProvider.class,"media");p.count=1;
        Media m=Media.list(a).get(0);a.db.mark(m,"visual");
        a.onPause();assertTrue(Indexer.claim(true));
        try{
            Indexer.runIndex(a,Indexer.enabled(a.p),progress->fail("不能重新分析未变化的媒体"));
            assertTrue(Indexer.counts[0].contains("1 / 1"));
            m.version++;Indexer.Progress changed=new Indexer.Progress(Collections.singletonList(m),a.db);
            assertEquals(Collections.singletonList(m),changed.pending.get(0));
            Media added=media(false);a.db.queue(Collections.singletonList(added));assertTrue(a.db.tracked().contains(added.key));
            a.db.endSession();assertFalse(a.db.tracked().contains(added.key));
        }finally{Indexer.release();}
    }
    @Test public void combinedRulesAreStrictEvenInRelatedAndFeedback()throws Exception{
        Media photo=media(false),wrong=media(false),movie=media(true),partial=media(false);
        for(Media m:a.library)m.meta.put("tags","旅行 合照").put("people","小林 小陈").put("place","洛阳 · 老城").put("note","汉服");
        wrong.meta.put("people","小林子");partial.meta.put("tags","旅行团 合照");
        String term="2025年 类型：照片 标签：旅行 标签：合照 人物：小林 地点：洛阳 汉服";
        Search s=new Search(a,a.library);s.find(term,null);assertEquals(Collections.singletonList(photo),s.sorted());
        assertTrue(s.explanation(photo).contains("小林"));assertTrue(s.explanation(photo).contains("洛阳"));
        a.db.vote(s.feedbackKey,wrong,1);a.db.vote(s.feedbackKey,movie,1);
        Search rerun=new Search(a,a.library);rerun.find(term,null);assertEquals(Collections.singletonList(photo),rerun.sorted());assertTrue(rerun.related.isEmpty());
        Search none=new Search(a,a.library);none.find("人物：小林 人物：小赵",null);assertTrue(none.matches.isEmpty());
    }
    @Test public void savedScreenshotUsesImportDateAndChannelTextIsLiteral()throws Exception{
        Media shot=media(false),other=media(false),video=media(true);shot.dir="Screenshots";
        long added=LocalDate.now().withDayOfMonth(1).minusMonths(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        shot.added=other.added=video.added=added;video.dir="Screenshots";shot.time=1000000;
        Search saved=new Search(a,a.library);saved.find("我上个月保存的截图",null);assertEquals(Collections.singletonList(shot),saved.sorted());
        a.db.add(shot,"ocr",0,null,"标签：视频");a.db.mark(shot,"ocr");
        Search text=new Search(a,a.library);text.find("类型：截图 文字：标签：视频",null);assertEquals(Collections.singletonList(shot),text.sorted());
        assertEquals("北京工业大学",new Search.Query("北京工业大学",a.library,LocalDate.now()).intent.scene);
    }
    @Test public void namedPeopleAndTimedVoiceCanBeCombined()throws Exception{
        Media clip=media(true),other=media(true);byte[] face={99,1};
        a.p.edit().putString("person:"+android.util.Base64.encodeToString(face,2),"小林").apply();
        a.db.add(clip,"face",0,face,null);a.db.mark(clip,"face");
        for(Media m:a.library){a.db.add(m,"voice",42100,null,"准备出发");a.db.mark(m,"voice");}
        Search s=new Search(a,a.library);s.find("2025年 人物：小林 对白：出发",null);
        assertEquals(Collections.singletonList(clip),s.sorted());assertEquals(42100,s.matches.get(clip).ms);assertTrue(s.explanation(clip).contains("0:42"));
        clip.version++;Search stale=new Search(a,a.library);stale.find("人物：小林",null);assertTrue(stale.matches.isEmpty());
    }
    @Test public void weekBoundariesAcrossYearAndBeforeEpoch()throws Exception{
        LocalDate today=LocalDate.of(2026,1,2);ZoneId zone=ZoneId.systemDefault();
        assertEquals(LocalDate.of(2025,12,22).atStartOfDay(zone).toInstant().toEpochMilli(),new Search.Query("上周",a.library,today).intent.from);
        assertEquals(today.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli(),new Search.Query("最近7天",a.library,today).intent.from);
        Media old=media(false);old.meta.put("date",LocalDate.of(1965,6,1).atStartOfDay(zone).toInstant().toEpochMilli()).put("place","洛阳");
        Search s=new Search(a,a.library);s.find("1965年在洛阳拍的照片",null);assertEquals(Collections.singletonList(old),s.sorted());
    }
    @Test public void combinationSheetBuildsEditableQuery(){
        a.navigate(2);SearchFilters.form(a);
        android.app.Dialog dialog=org.robolectric.shadows.ShadowDialog.getLatestDialog();assertTrue(dialog.isShowing());
        assertNotNull(label(dialog.getWindow().getDecorView(),"画面或文字"));dialog.dismiss();
    }
    @Test public void obsoleteScanCannotEraseNewLocalTag()throws Exception{
        Media m=media(false);JSONObject before=m.meta;
        m.meta=new JSONObject().put("tags","本机新标签");a.db.save(m);
        assertFalse(a.db.saveScan(m,before,new JSONObject().put("tags","旧标签")));
        assertEquals("本机新标签",m.tags());assertEquals(m.tags(),a.db.allMeta().get(m.key).optString("tags"));
    }
    @Test public void completedWriteWithLeftoverJournalNeedsNoDuplicate()throws Exception{
        BatchDateTest.Provider provider=Robolectric.setupContentProvider(BatchDateTest.Provider.class,"media");
        Media m=media(false);File photo=new File(System.getProperty("sample"));provider.photos.put(7L,photo);
        File recovery=WriteRecovery.create(a);
        try{
            WriteRecovery.arm(recovery,m,"old",Metadata.hash(new FileInputStream(photo)));WriteRecovery.finish(recovery,true);
            WriteRecovery.checkOnStart(a);a.io.submit(()->{}).get();idle();assertFalse(WriteRecovery.pending(a));
            assertFalse(recovery.exists());assertTrue(provider.attempts.isEmpty());
        }finally{WriteRecovery.finish(recovery,false);}
    }
    @Test public void unpublishedPhotoCannotBeOverwrittenEvenAtSameLength()throws Exception{
        BatchDateTest.Provider provider=Robolectric.setupContentProvider(BatchDateTest.Provider.class,"media");
        Media m=media(false);File photo=File.createTempFile("pending-",".jpg");
        try{
            try(InputStream in=new FileInputStream(System.getProperty("sample"));OutputStream out=new FileOutputStream(photo)){Metadata.copy(in,out);}
            provider.photos.put(7L,photo);provider.delayed=20;m.size=photo.length();
            IOException failure=assertThrows(IOException.class,()->Metadata.edit(a,m,new JSONObject().put("tags","暂缓"),false));
            assertTrue(failure.getMessage(),failure.getMessage().contains("原件已更换"));
            assertTrue(provider.attempts.isEmpty());assertFalse(WriteRecovery.pending(a));
        }finally{photo.delete();}
    }
    @Test public void oldPhotoRoundTripsExifWithoutEpochSentinel()throws Exception{
        BatchDateTest.Provider provider=Robolectric.setupContentProvider(BatchDateTest.Provider.class,"media");
        Media m=media(false);File photo=File.createTempFile("old-",".jpg");
        try{
            try(InputStream in=new FileInputStream(System.getProperty("sample"));OutputStream out=new FileOutputStream(photo)){Metadata.copy(in,out);}
            provider.photos.put(7L,photo);m.size=photo.length();
            long date=LocalDate.of(1965,6,1).atTime(12,30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            Editor editor=new Editor(a,Collections.singletonList(m));
            JSONObject edited=editor.edited(m,Metadata.readFile(a,m,true),Collections.emptyMap(),date);
            Metadata.edit(a,m,edited,false,Metadata.DateWrite.ONLY);
            assertEquals(date,PhotoDates.fileCapture(a,m));assertFalse(WriteRecovery.pending(a));
        }finally{photo.delete();}
    }
    @Test public void filterTypesAndBadDatesNeverBroadenTheResult()throws Exception{
        Media first=media(false),other=media(false);first.meta.put("tags","旅行").put("motion",140);other.meta.put("tags","旅行");
        a.p.edit().putBoolean("fav:"+first.key,true).apply();
        for(String q:new String[]{"类型：收藏 标签：旅行","动态照片","时间：2025年 类型：动态"}){
            Search s=new Search(a,a.library);s.find(q,null);assertEquals(q,Collections.singletonList(first),s.sorted());
        }
        for(String q:new String[]{"时间：2025年2月30日 标签：旅行","类型：未知 标签：旅行"}){
            Search s=new Search(a,a.library);s.find(q,null);assertTrue(s.sorted().isEmpty());assertTrue(s.sortedRelated().isEmpty());assertFalse(s.hint.isEmpty());
        }
    }
    @Test public void staleToolbarCannotSubmitAHiddenSelection()throws Exception{
        GalleryTest.GalleryProvider provider=Robolectric.setupContentProvider(GalleryTest.GalleryProvider.class,"media");
        Media m=media(false);a.render();a.toggle(m);View action=(View)label(a.nav,"回收站").getParent();
        a.shown.clear();action.performClick();assertTrue(a.selected.isEmpty());assertNull(provider.trashRequest);
    }

    public static class RenameProvider extends BatchDateTest.Provider {
        final List<String> submitted=new ArrayList<>();
        @Override public int update(Uri uri,ContentValues values,String where,String[] args){
            if(!values.containsKey("_display_name"))return super.update(uri,values,where,args);
            assertNotNull(where);assertTrue(where.contains("date_added=?")&&where.contains("is_trashed=0"));
            assertEquals(uri.getLastPathSegment(),args[0]);assertEquals("1000",args[1]);
            submitted.add(values.getAsString("_display_name"));return 1;
        }
    }
    private EditText editField(View view){
        if(view instanceof EditText)return (EditText)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                EditText field=editField(group.getChildAt(i));if(field!=null)return field;
            }
        }
        return null;
    }
    @Test public void renameAfterAuthorizationSkipsReplacedItemWithoutRenumbering()throws Exception{
        RenameProvider p=Robolectric.setupContentProvider(RenameProvider.class,"media");
        File sample=new File(System.getProperty("sample"));
        for(long id=7;id<=8;id++){Media m=media(false);m.size=sample.length();p.photos.put(id,sample);}
        a.rename(a.library);View form=org.robolectric.shadows.ShadowDialog.getLatestDialog().getWindow().getDecorView();
        editField(form).setText("旅行");label(form,"重命名 2 项").performClick();assertNotNull(a.afterWrite);
        p.replaced.add(7L);a.onActivityResult(44,Activity.RESULT_OK,null);settle();settle();
        assertEquals(Collections.singletonList("旅行_002.jpg"),p.submitted);
    }
    @Test public void unreadableMetadataRetriedOnResumeEvenIfInventoryUnchanged()throws Exception{
        GalleryTest.ChangingProvider p=Robolectric.setupContentProvider(GalleryTest.ChangingProvider.class,"media");p.count=1;
        a.load();settle();Media original=a.library.get(0);assertTrue(original.str("stamp").isEmpty());
        File tmp=File.createTempFile("retry-metadata-", ".jpg");
        try{
            Metadata.prepare(new File(System.getProperty("sample")),tmp,new Media(),new JSONObject().put("tags","海岛"));p.photo=tmp;
            a.onPause();a.onResume();settle();assertSame(original,a.library.get(0));assertEquals("海岛",original.tags());
            assertEquals("海岛",a.db.allMeta().get(original.key).getString("tags"));
        }finally{a.onPause();tmp.delete();}
    }
    @Test public void returningFromViewerRechecksPositiveAndNegativeFavoriteFilters()throws Exception{
        Media m=media(false);a.p.edit().putBoolean("fav:"+m.key,true).apply();a.navigate(2);
        for(String query:new String[]{"类型：收藏","照片 不要收藏"}){
            a.input.setText(query);a.runSearch(true);idle();a.searchThread.submit(()->{}).get();idle();
            assertEquals(Collections.singletonList(m),a.shown);
            a.viewer=new Viewer(a);a.viewer.show(m);((View)label(a.viewer.dock,"收藏").getParent()).performClick();
            a.viewer.close();idle();a.searchThread.submit(()->{}).get();idle();
            assertTrue(a.shown.isEmpty());assertEquals(query,a.input.getText().toString());
        }
    }
    @Test public void localEditSeparatesOldBurstWithoutChangingFileVersion()throws Exception{
        Media a1=media(false),b=media(false),c=media(false);a.cleanup=new Cleanup(a);a.fold=true;
        List<String> keys=Arrays.asList(a1.key,b.key,c.key);
        for(Media m:a.library){a.cleanup.versions.put(m.key,m.stamp());a.cleanup.stacks.put(m.key,keys);}
        a.navigate(0);assertEquals(1,a.shown.size());
        Editor e=new Editor(a,Collections.singletonList(b));e.save=2;e.offset=24*60;
        Editor.Batch batch=e.new Batch(e.items,Collections.emptyMap(),true,false);batch.write(0,true);assertTrue(batch.errors.isEmpty());
        a.refreshMetadataView();assertEquals(Arrays.asList(b,a1),a.shown);assertEquals(Arrays.asList(a1,c),a.folded.get(a1));
        // 若原参考图也变化，不能把原来各自与参考图相似的成员当成互相相似。
        a1.version++;a.render();assertEquals(3,a.shown.size());assertTrue(a.folded.isEmpty());
    }
}
