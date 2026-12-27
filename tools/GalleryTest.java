package cn.shiguang.gallery;

import android.app.*;
import android.content.*;
import android.view.*;
import android.widget.*;
import android.net.Uri;
import android.os.*;
import android.database.*;
import android.provider.MediaStore;
import android.media.MediaScannerConnection;
import org.robolectric.shadows.ShadowAlertDialog;
import android.app.job.*;
import java.net.URL;
import androidx.exifinterface.media.ExifInterface;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
import java.util.*;
import java.io.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class GalleryTest {
    static JSONObject release(String version)throws Exception{
        String file="ShiGuang-"+version+".apk";
        JSONObject asset=new JSONObject().put("name",file).put("state","uploaded")
            .put("browser_download_url",Updates.WEB+"/download/v"+version+"/"+file)
            .put("size",1234567).put("digest","sha256:"+String.join("",Collections.nCopies(64,"a")));
        return new JSONObject().put("draft",false).put("prerelease",false).put("tag_name","v"+version)
            .put("assets",new org.json.JSONArray().put(asset));
    }
    @Test public void stableReleasesOnly()throws Exception{
        assertTrue(Updates.compare("0.10.0","0.9.9")>0);
        assertTrue(Updates.compare("1.0.0","0.10.9")>0);
        assertEquals(0,Updates.compare("0.2.0","0.2.0"));
        assertEquals("0.10.0",Updates.Release.parse(release("0.10.0").toString()).version);
        for(String bad:new String[]{"draft","prerelease"})
            assertThrows(IOException.class,()->Updates.Release.parse(release("0.2.0").put(bad,true).toString()));
        assertThrows(IOException.class,()->Updates.Release.parse(release("1.0.0-rc.1").toString()));
    }
    @Test public void releaseAssetPolicy()throws Exception{
        for(String bad:new String[]{"digest","browser_download_url","size","state","name"}){
            JSONObject data=release("0.10.0");
            data.getJSONArray("assets").getJSONObject(0).put(bad,"invalid");
            assertThrows(IOException.class,()->Updates.Release.parse(data.toString()));
        }
        assertFalse(Updates.allowedHost(new URL("http://github.com/x")));
        assertFalse(Updates.allowedHost(new URL("https://github.com.invalid/x")));
        assertFalse(Updates.allowedHost(new URL("https://example.net@github.com/x")));
        assertTrue(Updates.allowedHost(new URL("https://release-assets.githubusercontent.com/file")));
    }
    @Test public void updateSettingsAndDowngradeProtection()throws Exception{
        UpdateActivity screen=Robolectric.buildActivity(UpdateActivity.class).create().get();
        assertEquals("0.2.3",Updates.current(screen));
        JobScheduler js=screen.getSystemService(JobScheduler.class);
        assertEquals(Updates.REMIND,Updates.mode(screen));
        assertTrue(js.getPendingJob(UpdateJob.ID).isPeriodic());
        screen.choose(Updates.AUTO);
        JobInfo job=js.getPendingJob(UpdateJob.ID);
        assertTrue(job.isRequireDeviceIdle());assertTrue(job.isPersisted());
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED,job.getNetworkType());
        screen.choose(Updates.OFF);assertNull(js.getPendingJob(UpdateJob.ID));
        for(String v:new String[]{"0.2.0",Updates.current(screen),"0.3.0"}){
            screen.settings.edit().putString("release",release(v).toString()).commit();
            screen.refresh();assertEquals(v.equals("0.3.0"),screen.apply.getVisibility()==View.VISIBLE);
        }
    }
    @Test public void incompleteOrAlteredPackageRejected()throws Exception{
        Application app=RuntimeEnvironment.getApplication();
        File test=File.createTempFile("update",".apk");
        try(FileOutputStream s=new FileOutputStream(test)){s.write(new byte[]{1,2,3});}
        Updates.Release r=new Updates.Release("0.3.0","",String.join("",Collections.nCopies(64,"b")),3,"");
        assertThrows(SecurityException.class,()->Updates.verify(app,test,r));
        assertFalse(Updates.sameApp(new android.content.pm.PackageInfo(),null,r));
    }
    @After public void closeDatabase(){
        // The JVM survives across test sandboxes, the shadow database connection does not.
        if(Media.Store.instance!=null){Media.Store.instance.close();Media.Store.instance=null;}
        Indexer.stop=Indexer.active=false;Indexer.status="";Indexer.counts=null;
    }
    @Test public void bundledResources()throws Exception{
        Application app=RuntimeEnvironment.getApplication();
        assertNotNull(app.getDrawable(R.drawable.logo));
        try(Engine engine=new Engine(app)){
            List<String> vocab=engine.lines("vocab.txt");
            assertEquals(21128,vocab.size());
            assertEquals(4128,vocab.indexOf("灯"));
            assertEquals(5021,vocab.indexOf("笼"));
            assertEquals(6623,engine.lines("ppocr_keys_v1.txt").size());
        }
        for(String filename:new String[]{"visual.onnx","text.onnx","det.onnx","rec.onnx","sface.onnx","vosk.zip"}){
            try(android.content.res.AssetFileDescriptor fd=app.getAssets().openFd(filename)){assertTrue(fd.getLength()>1000000);}
        }
    }
    @Test public void batchPreservesTime()throws Exception{
        Main main=Robolectric.buildActivity(Main.class).create().get();
        Media m=new Media();m.time=1700000000000L;
        Editor e=new Editor(main,Collections.singletonList(m));
        e.day=1724554200000L;
        assertEquals(Media.fmt(m.time,"HH:mm:ss"),Media.fmt(e.dateFor(m,0),"HH:mm:ss"));
        assertEquals(Media.fmt(e.day,"yyyy-MM-dd"),Media.fmt(e.dateFor(m,0),"yyyy-MM-dd"));
        e.step=30;assertEquals(60000,e.dateFor(m,2)-e.dateFor(m,0));
    }
    @Test public void standardXmpKeywordsReadAndReplaced()throws Exception{
        String packet="<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
            +"<rdf:Description xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:subject><rdf:Bag>"
            +"<rdf:li>original</rdf:li><rdf:li>旅行</rdf:li></rdf:Bag></dc:subject><dc:title>keep</dc:title>"
            +"</rdf:Description></rdf:RDF>";
        JSONObject q=new JSONObject();Metadata.readTags(q,packet.getBytes("UTF-8"));
        assertEquals("original 旅行",q.getString("tags"));
        String revised=Metadata.xml(q.put("tags","北京"),packet.getBytes("UTF-8"));
        assertFalse(revised.contains("original"));assertTrue(revised.contains("<dc:title>keep</dc:title>"));
        JSONObject out=new JSONObject();Metadata.readTags(out,revised.getBytes("UTF-8"));
        assertEquals("北京",out.getString("tags"));
    }
    @Test public void metadataRoundTrip()throws Exception{
        File org=new File(System.getProperty("sample"));
        File tmp=File.createTempFile("photo",".jpg");
        Media m=new Media();m.mime="image/jpeg";
        JSONObject meta=new JSONObject().put("tags","洛阳 装造 此处🌙").put("place","洛阳 · 古城").put("gps","34.62347,112.45578").put("date",1700000000000L);
        Metadata.prepare(org,tmp,m,meta);
        JSONObject out=new JSONObject();
        Metadata.readPhoto(out,new ExifInterface(tmp));
        assertEquals(meta.getString("tags"),out.getString("tags"));
        assertEquals(meta.getString("place"),out.getString("place"));
        assertEquals("34.623470,112.455780",out.getString("gps"));
        File second=File.createTempFile("second",".jpg");
        meta.put("tags","复测");
        Metadata.prepare(tmp,second,m,meta);
        Metadata.readPhoto(out,new ExifInterface(second));
        assertEquals("复测",out.getString("tags"));
        assertTrue(second.length()<tmp.length()+2000);
    }
    @Test public void preserveExistingMetadataAndRejectOversize()throws Exception{
        String old="<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\"><rdf:Description xmlns:test=\"urn:test\" test:key=\"preserve-me\"/></rdf:RDF></x:xmpmeta>";
        JSONObject data=new JSONObject().put("tags","洛阳 旅行").put("stamp","local-only");
        String xml=Metadata.xml(data,old.getBytes("UTF-8"));
        assertTrue(xml.contains("preserve-me"));assertTrue(xml.contains("dc:subject"));
        JSONObject parsed=new JSONObject();Metadata.decode(parsed,xml.getBytes("UTF-8"));
        assertFalse(parsed.has("stamp"));assertEquals("洛阳 旅行",parsed.getString("tags"));
        data.put("tags",String.join("",Collections.nCopies(30000,"图")));
        assertThrows(IOException.class,()->Metadata.xml(data,null));
    }
    @Test public void namedFaceSearch()throws Exception{
        Main main=Robolectric.buildActivity(Main.class).create().get();
        Media m=new Media();m.name="sample.jpg";m.key="named";m.dir="test";m.mime="image/jpeg";m.time=1700000000000L;
        byte[] face=new byte[]{6,3,7};
        main.db.add(m,"face",8000,face,"");
        main.p.edit().putString("person:"+android.util.Base64.encodeToString(face,2),"朋友").commit();
        Search s=new Search(main,Collections.singletonList(m));s.find("朋友",null);
        assertEquals(8000,s.matches.get(m).ms);assertEquals("人物",s.matches.get(m).why);
    }
    @Test public void searchTranscriptWithOffset()throws Exception{
        Main main=Robolectric.buildActivity(Main.class).create().get();
        Media m=new Media();m.name="sample.mp4";m.key="clip";m.dir="test";m.video=true;m.time=1700000000000L;
        main.db.add(m,"voice",9000,null,"今天去海边散步");
        Search s=new Search(main,Collections.singletonList(m));s.find("海边",null);
        assertEquals(9000,s.matches.get(m).ms);assertEquals("对白",s.matches.get(m).why);
    }
    @Test public void motionPayload()throws Exception{
        File org=File.createTempFile("motion",".jpg"),tmp=File.createTempFile("copy",".jpg");
        try(FileOutputStream s=new FileOutputStream(org);FileInputStream in=new FileInputStream(System.getProperty("sample"))){
            Metadata.copy(in,s);s.write(new byte[]{0,0,0,24});s.write("ftypisom".getBytes());s.write(new byte[5000]);
        }
        Media m=new Media();m.mime="image/jpeg";JSONObject q=new JSONObject().put("tags","动态");
        Metadata.prepare(org,tmp,m,q);
        assertEquals(5012,tmp.length()-q.getLong("motion"));
    }
    @Test public void tagsAndCoordinates(){
        assertEquals("洛阳 装造 旅行",Media.join(Media.split("洛阳，装造 旅行,洛阳")));
        assertNull(Metadata.coords("91,112"));assertNull(Metadata.coords("NaN,10"));assertNotNull(Metadata.coords("-45.2,112"));
        assertTrue(Engine.sim(new byte[]{0,5},new byte[]{0,8})>.99);
    }
    private static Media example(int index){
        Media m=new Media();m.key="id"+index;m.name=index+".jpg";m.dir="test";m.mime="image/jpeg";
        m.uri=Uri.parse("content://media/external/images/media/"+(index+1));m.time=1700000000000L;
        return m;
    }
    private static Main gallery(int count){
        Main main=Robolectric.buildActivity(Main.class).setup().get();
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
            android.Manifest.permission.READ_MEDIA_IMAGES,android.Manifest.permission.READ_MEDIA_VIDEO);
        main.loaded=true;
        for(int i=0;i<count;i++)main.library.add(example(i));
        main.render();layoutPhone(main);return main;
    }
    private static void finish(Main main)throws Exception{
        main.io.shutdown();main.thumbs.shutdown();main.searchThread.shutdown();main.scan.shutdown();
        for(java.util.concurrent.ExecutorService pool:Arrays.asList(main.io,main.thumbs,main.searchThread,main.scan))
            assertTrue(pool.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS));
    }
    private static void touch(PhotoGrid grid,int action,int row,int column){
        ViewGroup line=(ViewGroup)grid.getChildAt(row);
        View tile=line.getChildAt(column);
        float x=line.getLeft()+tile.getLeft()+tile.getWidth()/2f,y=line.getTop()+tile.getTop()+tile.getHeight()/2f;
        MotionEvent e=MotionEvent.obtain(0,SystemClock.uptimeMillis(),action,x,y,0);
        grid.dispatchTouchEvent(e);e.recycle();
    }
    @Test @Config(qualifiers="w363dp-h800dp-560dpi") public void slideSelectAcrossRowsAndRetract()throws Exception{
        Main a=gallery(90);PhotoGrid grid=a.grid;
        assertFalse(grid.isFastScrollEnabled());assertFalse(grid.isVerticalScrollBarEnabled());
        touch(grid,MotionEvent.ACTION_DOWN,1,1);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ViewConfiguration.getLongPressTimeout()+80));
        assertEquals(1,a.selected.size());layoutPhone(a);
        touch(grid,MotionEvent.ACTION_MOVE,2,2);
        assertEquals(new LinkedHashSet<>(a.shown.subList(1,6)),a.selected);
        layoutPhone(a);touch(grid,MotionEvent.ACTION_MOVE,1,2);
        assertEquals(new LinkedHashSet<>(a.shown.subList(1,3)),a.selected);
        touch(grid,MotionEvent.ACTION_UP,1,2);assertEquals(2,a.selected.size());
        assertFalse(a.showing);finish(a);
    }
    @Test @Config(qualifiers="w363dp-h800dp-560dpi") public void dayButtonSelectsAndDeselectsOnlyThatDay()throws Exception{
        Main a=gallery(90);a.library.get(89).time-=86400000L;a.render();layoutPhone(a);
        for(int expected:new int[]{89,0}){
            ViewGroup header=(ViewGroup)a.grid.getChildAt(0);
            int button=header.getChildCount()-1;
            touch(a.grid,MotionEvent.ACTION_DOWN,0,button);touch(a.grid,MotionEvent.ACTION_UP,0,button);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(120));
            layoutPhone(a);assertEquals(header.getChildAt(button).toString(),expected,a.selected.size());assertEquals(0,a.grid.getFirstVisiblePosition());
        }
        finish(a);
    }
    @Test public void searchViewerBackKeepsResultsAndQuery()throws Exception{
        Main a=gallery(65);a.navigate(2);a.input.setText("test");a.ui.removeCallbacks(a.delayed);
        Search answer=new Search(a,a.library);
        for(Media m:a.library)answer.hit(m,3,"标签",4000);
        a.scrollRow=4;a.displayResults(answer);layoutPhone(a);
        PhotoGrid grid=a.grid;int top=grid.getFirstVisiblePosition(),id=a.queryId;
        assertTrue(top>0);Media m=a.shown.get(12);
        a.viewer=new Viewer(a);a.viewer.show(m);layoutPhone(a);a.viewer.next(1);a.onBackPressed();layoutPhone(a);
        assertSame(grid,a.grid);assertEquals(id,a.queryId);assertEquals(top,a.grid.getFirstVisiblePosition());
        assertEquals("test",a.input.getText().toString());assertEquals(4000,a.hits.get(m).ms);
        assertEquals(View.VISIBLE,a.results.getVisibility());finish(a);
    }
    @Test public void progressCountsEligibleAndUpToDateOnly(){
        Media.Store db=Media.Store.get(RuntimeEnvironment.getApplication());
        List<Media> list=new ArrayList<>();
        for(int i=0;i<2007;i++){Media m=example(i);m.video=i<75;list.add(m);}
        for(int i=0;i<9;i++)db.mark(list.get(i),"voice");
        list.get(8).version++;db.mark(list.get(90),"voice");
        Indexer.Progress progress=new Indexer.Progress(list,db);
        assertTrue(progress.rows[3].contains("8 / 75 个视频"));assertEquals(67,progress.pending.get(3).size());
        assertTrue(progress.rows[0].contains("0 / 2007"));
        progress.finish(3,false);assertTrue(progress.rows[3].contains("8 / 75 个视频 · 失败 1"));
        progress.finish(3,true);assertTrue(progress.rows[3].contains("9 / 75 个视频"));
    }
    @Test public void trashRemovesIndexAndBlocksLateFramesUntilNextRun()throws Exception{
        Media.Store db=Media.Store.get(RuntimeEnvironment.getApplication());
        Media m=example(0),other=example(1);m.meta.put("tags","保留");db.save(m);
        for(String kind:Indexer.KINDS)for(Media item:Arrays.asList(m,other)){
            db.add(item,kind,0,new byte[]{1},"example");db.mark(item,kind);
        }
        db.removeAnalysis(Collections.singleton(m.key));
        db.add(m,"visual",1000,new byte[]{2},"stale");db.mark(m,"visual");
        for(String kind:Indexer.KINDS){
            assertNull(db.first(m,kind));assertFalse(db.done(kind).containsKey(m.key));
            assertNotNull(db.first(other,kind));assertTrue(db.done(kind).containsKey(other.key));
        }
        assertEquals("保留",db.allMeta().get(m.key).getString("tags"));
        db.newSession();db.mark(m,"visual");assertTrue(db.done("visual").containsKey(m.key));
    }
    @Test public void cancelledTrashKeepsIndexAndConfirmedTrashClearsIt()throws Exception{
        Main a=gallery(1);Media m=a.library.get(0);
        a.db.add(m,"visual",0,new byte[]{1},null);a.db.mark(m,"visual");
        a.p.edit().putStringSet("trashRequest",Collections.singleton(m.key)).apply();
        a.onActivityResult(45,Activity.RESULT_CANCELED,null);
        assertTrue(a.db.done("visual").containsKey(m.key));assertEquals(1,a.library.size());
        a.p.edit().putStringSet("trashRequest",Collections.singleton(m.key)).apply();
        a.onActivityResult(45,Activity.RESULT_OK,null);finish(a);
        assertFalse(a.db.done("visual").containsKey(m.key));assertNull(a.db.first(m,"visual"));
        assertTrue(a.library.isEmpty());assertFalse(a.p.contains("trashRequest"));
    }
    public static class GalleryProvider extends ContentProvider {
        int trashQueries,dateQueries,staleReads;
        long date=1690000000000L;
        File photo;
        ClipData deleteRequest;
        final Set<Uri> remaining=new HashSet<>();
        public Bundle call(String method,String arg,Bundle extras){
            if(!"create_delete_request".equals(method))return super.call(method,arg,extras);
            deleteRequest=extras.getParcelable("clip_data");
            Bundle result=new Bundle();
            result.putParcelable("result",PendingIntent.getActivity(getContext(),0,
                    new Intent(getContext(),Main.class),PendingIntent.FLAG_IMMUTABLE));
            return result;
        }
        public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
            if(photo==null)throw new FileNotFoundException();
            return ParcelFileDescriptor.open(photo,ParcelFileDescriptor.parseMode(mode));
        }
        public boolean onCreate(){return true;}
        public Uri insert(Uri uri,ContentValues values){throw new AssertionError();}
        public int update(Uri uri,ContentValues values,String selection,String[] args){throw new AssertionError();}
        public int delete(Uri uri,String selection,String[] args){throw new AssertionError();}
        public String getType(Uri uri){return "image/jpeg";}
        public Cursor query(Uri uri,String[] fields,String filter,String[] args,String order){
            MatrixCursor c=new MatrixCursor(fields);
            if(fields.length==4&&fields[0].equals(MediaStore.MediaColumns.DATE_TAKEN)){
                dateQueries++;
                c.addRow(new Object[]{dateQueries<=staleReads?date-86400000:date,
                    photo==null?null:photo.lastModified()/1000,1000,photo==null?null:photo.getPath()});
            }
            return c;
        }
        public Cursor query(Uri uri,String[] fields,Bundle args,CancellationSignal signal){
            if(fields.length==4)return query(uri,fields,null,null,null);
            MatrixCursor c=new MatrixCursor(fields);
            if(fields.length==1&&MediaStore.MediaColumns.DATE_ADDED.equals(fields[0])){
                assertEquals(MediaStore.MATCH_INCLUDE,args.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED));
                if(remaining.contains(uri))c.addRow(new Object[]{1000});
                return c;
            }
            if(args.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED)==MediaStore.MATCH_ONLY){
                trashQueries++;
                c.addRow(new Object[]{3,"example.jpg","folder","image/jpeg",1000,date,1000,123,100,100,0,"external_primary",1,date/1000+30*86400});
                c.addRow(new Object[]{4,"active.jpg","folder","image/jpeg",1000,date,1000,123,100,100,0,"external_primary",0,null});
            }
            return c;
        }
    }
    @Test public void trashQueryAndExpiryRespectSystemValues(){
        GalleryProvider provider=Robolectric.setupContentProvider(GalleryProvider.class,"media");
        Context context=RuntimeEnvironment.getApplication();
        assertTrue(Media.list(context).isEmpty());assertEquals(0,provider.trashQueries);
        List<Media> list=Media.list(context,true);
        assertEquals(2,provider.trashQueries);assertEquals(2,list.size());
        assertFalse(list.get(0).video);assertTrue(list.get(1).video);
        assertEquals("剩余 30 天",list.get(0).remaining(provider.date));
        assertEquals("剩余 1 天",list.get(0).remaining(provider.date+30L*86400000-1));
        assertEquals("等待系统清理",list.get(0).remaining(provider.date+30L*86400000));
    }
    @Test public void verifyMediaStoreCaptureDateDoesNotReportStaleValues(){
        GalleryProvider provider=Robolectric.setupContentProvider(GalleryProvider.class,"media");
        Context context=RuntimeEnvironment.getApplication();
        PhotoDates result=PhotoDates.sync(context,example(0).uri,"image/jpeg",provider.date+86400000,null);
        assertTrue(result.warning(provider.date+86400000,null).contains("系统拍摄时间仍为"));
        assertTrue(result.warning(provider.date,provider.date).contains("文件修改时间未读取到"));
        assertEquals("",result.warning(provider.date,null));
        assertFalse(PhotoDates.sameSecond(provider.date,provider.date-1));
    }
    @Test public void delayedProviderEventuallyShowsTheNewCaptureTime(){
        GalleryProvider provider=Robolectric.setupContentProvider(GalleryProvider.class,"media");
        provider.staleReads=3;
        PhotoDates result=PhotoDates.sync(RuntimeEnvironment.getApplication(),example(0).uri,"image/jpeg",provider.date,null);
        assertEquals(4,provider.dateQueries);
        assertEquals(Long.valueOf(1000000),result.added);assertEquals("",result.warning(provider.date,null));
    }
    @Implements(MediaScannerConnection.class)
    public static class TestScanner {
        static int scans;
        @Implementation public static void scanFile(Context ctx,String[] paths,String[] mime,
                MediaScannerConnection.OnScanCompletedListener callback){
            assertEquals(1,paths.length);assertEquals("image/jpeg",mime[0]);
            scans++;callback.onScanCompleted(paths[0],example(0).uri);
        }
    }
    @Test @Config(shadows=TestScanner.class) public void overwriteAndResyncChangeFileTimeWithoutRewritingImageAgain()throws Exception{
        Context c=RuntimeEnvironment.getApplication();
        GalleryProvider provider=Robolectric.setupContentProvider(GalleryProvider.class,"media");
        File photo=provider.photo=File.createTempFile("capture",".jpg");
        try(FileInputStream in=new FileInputStream(System.getProperty("sample"));FileOutputStream out=new FileOutputStream(photo)){
            Metadata.copy(in,out);
        }
        Media m=example(0);m.size=photo.length();long expected=provider.date=1524567890123L;
        JSONObject q=new JSONObject().put("tags","原图").put("date",expected);
        Uri written=Metadata.edit(c,m,q,false);
        assertEquals(m.uri,written);assertEquals(expected,PhotoDates.fileCapture(c,m));
        String hash=Metadata.hash(new FileInputStream(photo));
        PhotoDates result=PhotoDates.sync(c,written,m.mime,expected,expected);
        assertEquals("",result.warning(expected,expected));assertTrue(PhotoDates.sameSecond(photo.lastModified(),expected));
        assertEquals(hash,Metadata.hash(new FileInputStream(photo)));assertTrue(TestScanner.scans>0);
    }
    @Test public void permanentDeleteOfferedOnlyInTrashAndRequiresConfirmation()throws Exception{
        Main a=gallery(1);Media m=a.library.get(0);
        a.confirmDeletion(Collections.singletonList(m));assertNull(ShadowAlertDialog.getLatestAlertDialog());
        a.tab=1;a.inTrash=true;m.trashed=true;a.trashItems=Collections.singletonList(m);a.render();a.toggle(m);
        TextView delete=(TextView)a.nav.getChildAt(2);
        assertEquals("永久删除",delete.getText().toString());delete.performClick();
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();assertTrue(confirm.isShowing());
        confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertFalse(a.p.contains(Main.DELETE_KEYS));assertTrue(a.selected.contains(m));
        a.selected.clear();a.viewer=new Viewer(a);a.viewer.show(m);
        ViewGroup controls=(ViewGroup)a.viewer.dock.getChildAt(1);
        assertEquals("永久删除",((TextView)controls.getChildAt(2)).getText().toString());
        assertEquals("恢复到原位置",((TextView)controls.getChildAt(0)).getText().toString());finish(a);
    }
    @Test public void restoredItemCannotEnterPermanentDeleteRequest()throws Exception{
        Main a=gallery(1);Media m=a.library.get(0);m.trashed=true;
        GalleryProvider provider=Robolectric.setupContentProvider(GalleryProvider.class,"media");
        a.inTrash=true;a.requestDeletion(Collections.singletonList(m));
        a.io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertNull(provider.deleteRequest);
        assertFalse(a.p.contains(Main.DELETE_KEYS));assertFalse(a.busy);finish(a);
    }
    @Test public void permanentDeleteAsksSystemForExactlyTheConfirmedTrashUris()throws Exception{
        Main a=gallery(0);
        GalleryProvider provider=Robolectric.setupContentProvider(GalleryProvider.class,"media");
        List<Media> trash=Media.list(a,true);a.inTrash=true;
        a.confirmDeletion(trash);assertNull(provider.deleteRequest);
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        a.io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertNotNull(provider.deleteRequest);
        assertEquals(2,provider.deleteRequest.getItemCount());
        for(int i=0;i<2;i++)assertEquals(trash.get(i).uri,provider.deleteRequest.getItemAt(i).getUri());
        finish(a);
    }
    @Test public void onlyConfirmedPermanentDeletesLoseMetadataFavoritesAndAlbumLinks()throws Exception{
        Main a=gallery(0);
        GalleryProvider provider=Robolectric.setupContentProvider(GalleryProvider.class,"media");
        List<Media> trash=Media.list(a,true);
        Media deleted=trash.get(0),remaining=trash.get(1);
        provider.remaining.add(remaining.uri);
        Set<String> keys=new HashSet<>(Arrays.asList(deleted.key,remaining.key));
        for(Media m:trash){
            m.meta.put("tags","保留");a.db.save(m);a.db.mark(m,"visual");
            a.p.edit().putBoolean("fav:"+m.key,true).apply();
        }
        a.p.edit().putStringSet("album:A",keys).putStringSet(Main.DELETE_KEYS,keys).apply();
        a.onActivityResult(Main.DELETE_FOREVER,Activity.RESULT_CANCELED,null);
        assertTrue(a.fav(deleted));assertTrue(a.db.allMeta().containsKey(deleted.key));
        assertEquals(keys,a.p.getStringSet("album:A",null));assertFalse(a.p.contains(Main.DELETE_KEYS));
        a.p.edit().putStringSet(Main.DELETE_KEYS,keys).apply();
        a.onActivityResult(Main.DELETE_FOREVER,Activity.RESULT_OK,null);
        a.io.submit(()->{}).get();
        assertFalse(a.fav(deleted));assertTrue(a.fav(remaining));
        assertEquals(Collections.singleton(remaining.key),a.p.getStringSet("album:A",null));
        assertFalse(a.db.allMeta().containsKey(deleted.key));assertTrue(a.db.allMeta().containsKey(remaining.key));
        assertFalse(a.db.done("visual").containsKey(deleted.key));
        Shadows.shadowOf(Looper.getMainLooper()).idle();finish(a);assertTrue(a.inTrash);
    }
    @Test public void foregroundIndexCanRestartButNotAfterPause()throws Exception{
        Indexer service=Robolectric.setupService(Indexer.class);
        SharedPreferences prefs=service.getSharedPreferences("sg",0);
        prefs.edit().putBoolean("indexRunning",true).commit();
        assertEquals(Service.START_STICKY,service.onStartCommand(null,0,1));
        assertEquals(23,Shadows.shadowOf(service).getLastForegroundNotificationId());
        assertTrue(Indexer.active);
        assertEquals(Service.START_NOT_STICKY,service.onStartCommand(new Intent("pause"),0,2));
        assertTrue(Indexer.stop);assertFalse(prefs.getBoolean("indexRunning",true));
        for(int i=0;i<200&&Indexer.active;i++){
            Thread.sleep(10);Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
        assertFalse(Indexer.active);assertTrue(Shadows.shadowOf(service).isForegroundStopped());
        assertEquals(Service.START_NOT_STICKY,service.onStartCommand(null,0,3));
    }
    @Test public void editorPrefillsAndReplacesOnlyChangedFields()throws Exception{
        Main a=gallery(2);Media m=a.library.get(0);
        m.meta.put("tags","猫 夏天").put("place","洛阳").put("gps","34.62,112.45").put("title","游记")
            .put("date",1680000000123L).put("stamp",Metadata.stamp(m,a.has("ACCESS_MEDIA_LOCATION")));
        Editor e=new Editor(a,Collections.singletonList(m));e.open();
        assertEquals("请添加标签，用空格分隔",e.fields.get("tags").getHint().toString());
        for(String key:new String[]{"tags","place","gps","title"})assertEquals(m.str(key),e.fields.get(key).getText().toString());
        assertEquals(Media.fmt(m.date(),"yyyy-MM-dd"),e.dateButton.getText().toString());
        assertEquals(Media.fmt(m.date(),"HH:mm:ss"),e.timeButton.getText().toString());
        assertTrue(e.changes().isEmpty());
        e.fields.get("tags").setText("冬天 旅行 冬天");
        assertEquals(Collections.singletonMap("tags","冬天 旅行"),e.changes());
        JSONObject q=e.edited(m,0,m.meta,e.changes(),false);
        assertEquals("冬天 旅行",q.getString("tags"));assertEquals(m.date(),q.getLong("date"));assertEquals(m.place(),q.getString("place"));
        e.fields.get("tags").setText("");assertEquals("",e.changes().get("tags"));e.s.d.dismiss();
        Editor batch=new Editor(a,a.library);batch.form();
        assertTrue(batch.changes().isEmpty());batch.fields.get("place").setText("北京");
        assertEquals("猫 夏天",batch.edited(m,0,m.meta,batch.changes(),false).getString("tags"));
        batch.s.d.dismiss();finish(a);
    }
    @Test public void tagOnlyPreservesCaptureAndOffsetAndDateEditRewritesExif()throws Exception{
        File original=new File(System.getProperty("sample")),source=File.createTempFile("source",".jpg");
        try(FileInputStream in=new FileInputStream(original);FileOutputStream out=new FileOutputStream(source)){Metadata.copy(in,out);}
        ExifInterface exif=new ExifInterface(source);
        exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,"2018:01:02 03:04:05");
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL,"-04:00");
        exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,"123");exif.setLatLong(32.345,114.123);exif.saveAttributes();
        Media m=example(0);File tmp=File.createTempFile("staged",".jpg");
        JSONObject q=new JSONObject().put("tags","旅行");
        Metadata.prepare(source,tmp,m,q);
        ExifInterface saved=new ExifInterface(tmp);
        assertEquals("2018:01:02 03:04:05",saved.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL));
        assertEquals("-04:00",saved.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL));
        assertEquals(Long.valueOf(java.time.Instant.parse("2018-01-02T07:04:05.123Z").toEpochMilli()),Metadata.captureTime(saved));
        assertEquals(32.345,saved.getLatLong()[0],0.00001);
        q.put("date",1600000000456L);
        Metadata.prepare(tmp,source,m,q);saved=new ExifInterface(source);
        assertEquals(Long.valueOf(1600000000456L),Metadata.captureTime(saved));
        assertNotNull(saved.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL));
        assertEquals(Media.fmt(q.getLong("date"),"yyyy:MM:dd HH:mm:ss"),saved.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL));
    }
    @Test public void missingExifTimeUsesPriorTimelineOnTagEdit()throws Exception{
        File original=new File(System.getProperty("sample")),source=File.createTempFile("source",".jpg");
        try(FileInputStream in=new FileInputStream(original);FileOutputStream out=new FileOutputStream(source)){Metadata.copy(in,out);}
        ExifInterface e=new ExifInterface(source);e.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,null);
        e.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED,null);e.saveAttributes();
        Media m=example(0);File tmp=File.createTempFile("staged",".jpg");
        Metadata.prepare(source,tmp,m,new JSONObject().put("tags","新标签"));
        assertEquals(Long.valueOf(m.date()),Metadata.captureTime(new ExifInterface(tmp)));
    }
    private static void layoutPhone(Main main){
        int width=1272,height=2800;
        main.root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        main.root.layout(0,0,width,height);
    }
    @Test @Config(qualifiers="w363dp-h800dp-560dpi") public void screens()throws Exception{
        Application app=RuntimeEnvironment.getApplication();
        Main main=Robolectric.buildActivity(Main.class).create().get();
        assertTrue(main.root.getChildCount()>0);
        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.READ_MEDIA_IMAGES,android.Manifest.permission.READ_MEDIA_VIDEO);
        assertTrue(main.access());main.loaded=true;
        Media m=new Media();m.name="test.jpg";m.key="id";m.dir="test";m.mime="image/jpeg";m.uri=Uri.parse("content://media/external/images/media/7");
        m.meta.put("tags","洛阳 旅行");m.time=1700000000000L;main.library.add(m);
        main.root.setPadding(0,main.dp(46),0,main.dp(30));
        main.render();assertNotNull(main.grid);layoutPhone(main);
        assertTrue("Timeline must have space for photos",main.grid.getHeight()>main.root.getHeight()/2);
        assertTrue("Date and first photo row must be visible",main.grid.getChildCount()>=2);
        assertTrue("Bottom navigation must be on screen",main.nav.getBottom()<=main.root.getHeight()-main.root.getPaddingBottom());
        for(int i=0;i<main.grid.getCount();i++)assertNotNull(main.grid.getAdapter().getView(i,null,main.grid));
        main.toggle(m);assertEquals(1,main.selected.size());
        main.toggle(m);main.navigate(1);main.navigate(2);layoutPhone(main);
        assertTrue("Search icons must leave room to type",main.input.getWidth()>main.root.getWidth()/2);
        assertTrue("Search results must have room below the field",main.results.getHeight()>main.root.getHeight()/2);
        main.navigate(3);main.navigate(0);
        Search test=new Search(main,main.library);test.find("洛阳",null);assertEquals(1,test.matches.size());
        m.meta.put("stamp",Metadata.stamp(m,main.has("ACCESS_MEDIA_LOCATION")));
        Editor e=new Editor(main,main.library);e.open();e.s.d.dismiss();
        Viewer v=new Viewer(main);v.show(m);layoutPhone(main);
        assertTrue("Viewer must have room for the image",v.stage.getHeight()>main.root.getHeight()/2);
        v.close();
        assertEquals("洛阳 旅行",m.tags());
        main.io.shutdown();main.thumbs.shutdown();
        assertTrue(main.io.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(main.thumbs.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS));
    }
}
