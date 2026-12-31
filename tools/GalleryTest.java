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
import java.time.LocalDate;
import java.time.ZoneId;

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
    @Test public void updateTimeoutIsRetryableButCancellationAndMissingReleasesAreNot(){
        assertTrue(Updates.isTransient(new java.net.SocketTimeoutException()));
        assertFalse(Updates.isTransient(new InterruptedIOException()));
        assertFalse(Updates.isTransient(new Updates.HttpError(404,"未发布")));
        assertTrue(Updates.isTransient(new Updates.HttpError(503,"暂时不可用")));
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
        assertEquals("0.9.0",Updates.current(screen));
        JobScheduler js=screen.getSystemService(JobScheduler.class);
        assertEquals(Updates.REMIND,Updates.mode(screen));
        assertTrue(js.getPendingJob(UpdateJob.ID).isPeriodic());
        screen.choose(Updates.AUTO);
        JobInfo job=js.getPendingJob(UpdateJob.ID);
        assertTrue(job.isRequireDeviceIdle());assertTrue(job.isPersisted());
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED,job.getNetworkType());
        screen.choose(Updates.OFF);assertNull(js.getPendingJob(UpdateJob.ID));
        for(String v:new String[]{"0.8.4",Updates.current(screen),"0.9.1"}){
            screen.settings.edit().putString("release",release(v).toString()).commit();
            screen.refresh();assertEquals(v.equals("0.9.1"),screen.apply.getVisibility()==View.VISIBLE);
        }
    }
    @Test public void incompleteOrAlteredPackageRejected()throws Exception{
        Application app=RuntimeEnvironment.getApplication();
        File test=File.createTempFile("update",".apk");
        try(FileOutputStream s=new FileOutputStream(test)){s.write(new byte[]{1,2,3});}
        Updates.Release r=new Updates.Release("0.3.5","",String.join("",Collections.nCopies(64,"b")),3,"");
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
        main.db.add(m,"face",8000,face,"");main.db.mark(m,"face");
        main.p.edit().putString("person:"+android.util.Base64.encodeToString(face,2),"朋友").commit();
        Search s=new Search(main,Collections.singletonList(m));s.find("朋友",null);
        assertEquals(8000,s.matches.get(m).ms);assertEquals("人物",s.matches.get(m).why);
    }
    @Test public void searchTranscriptWithOffset()throws Exception{
        Main main=Robolectric.buildActivity(Main.class).create().get();
        Media m=new Media();m.name="sample.mp4";m.key="clip";m.dir="test";m.video=true;m.time=1700000000000L;
        main.db.add(m,"voice",9000,null,"今天去海边散步");main.db.mark(m,"voice");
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
        if(main.foreground)main.onPause();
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
    @Test public void typeFilterDoesNotMatchEveryVideoOrHideNamedContent()throws Exception{
        Main a=gallery(3);
        Media picture=a.library.get(0),clip=a.library.get(1),unrelated=a.library.get(2);
        picture.meta.put("tags","猫");clip.video=true;unrelated.video=true;
        a.db.add(clip,"voice",9000,null,"我家有一只猫");a.db.mark(clip,"voice");
        for(String term:new String[]{"猫 视频","猫的视频","视频 猫"}){
            Search s=new Search(a,a.library);s.find(term,null);
            assertEquals(Collections.singletonList(clip),s.sorted());assertTrue(s.related.isEmpty());
            assertEquals(9000,s.matches.get(clip).ms);
        }
        Search only=new Search(a,a.library);only.find("视频",null);
        assertEquals(Arrays.asList(clip,unrelated),only.sorted());
        Search pictures=new Search(a,a.library);pictures.find("猫的照片",null);
        assertEquals(Collections.singletonList(picture),pictures.sorted());
        assertTrue(new Search.Query("视频会议").accepts(picture));
        finish(a);
    }
    @Test public void multiTermMatchesAcrossTagsLocationOcrAndVoice()throws Exception{
        Main a=gallery(5);
        List<Media> list=a.library;
        list.get(0).meta.put("tags","洛阳");
        list.get(1).meta.put("tags","装造").put("place","洛阳");
        list.get(2).meta.put("tags","洛阳 装造");
        list.get(3).video=true;
        list.get(3).meta.put("place","洛阳");
        a.db.add(list.get(3),"voice",19000,null,"今天去做装造");
        a.db.add(list.get(4),"ocr",0,null,"装 造 工作室，洛 阳");
        a.db.mark(list.get(3),"voice");a.db.mark(list.get(4),"ocr");
        Search s=new Search(a,list);s.find("洛阳 装造",null);
        assertEquals(4,s.matches.size());assertEquals(list.get(2),s.sorted().get(0));
        assertEquals("画面文字",s.matches.get(list.get(4)).why);
        assertEquals("对白",s.matches.get(list.get(3)).why);
        assertEquals(19000,s.matches.get(list.get(3)).ms);
        assertEquals(Collections.singletonList(list.get(0)),s.sortedRelated());
        Search phrase=new Search(a,list);phrase.find("洛阳的装造照片",null);
        assertTrue(phrase.matches.containsKey(list.get(1)));assertFalse(phrase.matches.containsKey(list.get(3)));
        assertEquals("abc123",Search.norm("Ａbｃ，1 2-3"));
        finish(a);
    }
    private static void runVisual(Main a,Search answer,VisualRank rank){
        try(Cursor c=a.db.visualRows()){
            assertTrue(c.moveToFirst());
            answer.visual(new Search.Query("猫"),null,rank,c);
        }
    }
    @Test public void visualSearchDropsNoiseAndKeepsMoreThan36GoodResults()throws Exception{
        Main a=gallery(92);
        byte[] wanted={100,0},noise={0,100};
        VisualRank rank=new VisualRank(wanted,wanted,noise);
        for(Media m:a.library){a.db.add(m,"visual",0,noise,null);a.db.mark(m,"visual");}
        Search empty=new Search(a,a.library);runVisual(a,empty,rank);
        assertTrue(empty.matches.isEmpty());assertTrue(empty.related.isEmpty());
        for(int i=0;i<42;i++)a.db.add(a.library.get(i),"visual",0,wanted,null);
        Media m=a.library.get(42);m.video=true;
        a.db.add(m,"visualFull",4000,noise,null);
        a.db.add(m,"visualFull",8000,wanted,null);a.db.mark(m,"visualFull");
        a.db.add(a.library.get(43),"visualFull",0,wanted,null); // Interrupted before marking.
        a.db.add(a.library.get(44),"visual",0,wanted,null);a.library.get(44).version++;
        Search many=new Search(a,a.library);runVisual(a,many,rank);
        assertEquals(43,many.matches.size());
        assertEquals(8000,many.matches.get(m).ms);assertTrue(many.related.isEmpty());
        finish(a);
    }
    @Test public void lowScoringCandidatesCanBeExpandedAndCollapsed()throws Exception{
        Main a=gallery(2);Media m=a.library.get(0);
        a.db.add(m,"visual",0,new byte[]{14,99,0},null);a.db.mark(m,"visual");
        byte[] wanted={100,0,0},neutral={0,0,100};
        Search answer=new Search(a,a.library);
        runVisual(a,answer,new VisualRank(wanted,wanted,neutral));
        assertTrue(answer.matches.isEmpty());assertEquals(Collections.singletonList(m),answer.sortedRelated());
        a.navigate(2);a.displayResults(answer);
        assertNull(a.grid);
        ((ViewGroup)a.results.getChildAt(0)).getChildAt(1).performClick();
        assertTrue(answer.expanded);assertEquals(Collections.singletonList(m),a.shown);
        ((ViewGroup)a.results.getChildAt(0)).getChildAt(1).performClick();
        assertTrue(a.shown.isEmpty());assertFalse(answer.expanded);finish(a);
    }
    @Test public void similarImagesKeepSimilarityOrder()throws Exception{
        Main a=gallery(3);Search answer=new Search(a,a.library);
        answer.hit(a.library.get(2),.92,"画面",0);
        answer.hit(a.library.get(0),.82,"画面",0);
        a.showSimilar(answer);layoutPhone(a);
        assertEquals(answer.sorted(),a.shown);
        assertEquals(1,a.grid.getCount());a.onBackPressed();assertNull(a.similar);
        finish(a);
    }
    @Test public void similarUsesFullFrameButNotStaleOrPartialVectors()throws Exception{
        Main a=gallery(3);Media source=a.library.get(0),target=a.library.get(1),unfinished=a.library.get(2);
        a.db.add(source,"visual",0,new byte[]{1,0},null);a.db.mark(source,"visual");
        a.db.add(source,"visualFull",0,new byte[]{0,1},null);a.db.mark(source,"visualFull");
        a.db.add(target,"visual",0,new byte[]{0,1},null);a.db.mark(target,"visual");
        a.db.add(unfinished,"visual",0,new byte[]{1,0},null);
        Search s=new Search(a,a.library);s.find("",source);
        assertEquals(Collections.singletonList(target),s.sorted());
        source.version++;Search stale=new Search(a,a.library);stale.find("",source);
        assertTrue(stale.matches.isEmpty());assertFalse(stale.hint.isEmpty());finish(a);
    }
    @Test public void legacyIndexBackfillsOnlyNonSquareItemsAndKeepsPriorResults()throws Exception{
        Media.Store db=Media.Store.get(RuntimeEnvironment.getApplication());
        Media square=example(0),portrait=example(1),landscape=example(2);
        square.w=square.h=1000;portrait.w=1080;portrait.h=2400;landscape.w=1920;landscape.h=1080;
        List<Media> library=Arrays.asList(square,portrait,landscape);
        for(Media m:library){db.add(m,"visual",0,new byte[]{1,2},null);db.mark(m,"visual");}
        db.mark(landscape,"visualFull");
        Indexer.Progress p=new Indexer.Progress(library,db);
        assertEquals(Collections.singletonList(portrait),p.pending.get(0));
        assertTrue(p.rows[0].contains("3 / 3"));assertTrue(p.rows[0].contains("完整画面 1"));
        db.begin(portrait,"visualFull");assertNotNull(db.first(portrait,"visual"));
        db.mark(portrait,"visualFull");p.finishExtra(portrait,true);
        assertFalse(p.rows[0].contains("完整画面"));assertTrue(p.rows[0].contains("3 / 3"));
        assertTrue(new Indexer.Progress(library,db).pending.get(0).isEmpty());
    }
    @Test public void clearIndexKeepsManualTagsAlbumsAndFavorites()throws Exception{
        Main a=gallery(1);Media m=a.library.get(0);m.meta.put("tags","人工标签");a.db.save(m);
        a.db.add(m,"visualFull",0,new byte[]{1,2},null);a.db.mark(m,"visualFull");
        a.p.edit().putString("person:old","旧版姓名").putBoolean("fav:"+m.key,true)
            .putStringSet("album:A",Collections.singleton(m.key)).apply();
        a.confirmClearIndex();
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(Shadows.shadowOf(confirm).getMessage().toString().contains("姓名"));
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        a.io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals("人工标签",a.db.allMeta().get(m.key).getString("tags"));
        assertTrue(a.fav(m));assertTrue(a.p.getStringSet("album:A",null).contains(m.key));
        assertFalse(a.p.contains("person:old"));assertNull(a.db.first(m,"visualFull"));assertTrue(a.db.done("visualFull").isEmpty());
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
    @Test public void relativeDatesAreCalendarRangesAndRetainUncertainImports()throws Exception{
        java.time.LocalDate today=java.time.LocalDate.of(2026,1,1);
        java.time.ZoneId zone=java.time.ZoneId.systemDefault();
        Media item=example(0);item.meta.put("place","洛阳 · 古城");
        Search.Query q=new Search.Query("去年夏天在洛阳穿汉服的照片",Collections.singletonList(item),today);
        assertEquals(Arrays.asList("洛阳","汉服"),q.terms);
        assertEquals("汉服",q.intent.scene);assertEquals("洛阳",q.intent.place);
        assertEquals(java.time.LocalDate.of(2025,6,1).atStartOfDay(zone).toInstant().toEpochMilli(),q.intent.from);
        item.time=q.intent.until-1;assertTrue(q.accepts(item));item.time++;assertFalse(q.accepts(item));
        item.inferredDate=true;assertTrue(q.accepts(item));item.video=true;assertFalse(q.accepts(item));
        assertEquals(java.time.LocalDate.of(2025,12,1).atStartOfDay(zone).toInstant().toEpochMilli(),
                new Search.Query("上个月的照片",Collections.emptyList(),today).intent.from);
        assertFalse(new Search.Query("2025-02-29").intent.dated());
        assertTrue(new Search.Query("2024年2月29日").intent.dated());
        assertEquals("北京工业大学",new Search.Query("北京工业大学").intent.scene);
    }
    @Test public void datedSearchFiltersKnownMismatchesAndKeepsUnknownAsRelated()throws Exception{
        Main a=gallery(4);Media first=a.library.get(0),unknown=a.library.get(1),wrong=a.library.get(2),other=a.library.get(3);
        for(Media m:a.library){m.meta.put("tags","汉服").put("place","洛阳");m.time=new Search.Query("2025年7月").intent.from;}
        unknown.inferredDate=true;wrong.time=new Search.Query("2024年7月").intent.from;other.meta.put("place","北京");
        Search s=new Search(a,a.library);s.find("2025年夏天在洛阳穿汉服的照片",null);
        assertEquals(Collections.singletonList(first),s.sorted());assertTrue(s.related.containsKey(unknown));
        assertFalse(s.related.containsKey(wrong));assertFalse(s.matches.containsKey(other));
        Search date=new Search(a,a.library);date.find("2024年7月的照片",null);assertEquals(Collections.singletonList(wrong),date.sorted());
        finish(a);
    }
    @Test public void aliasesAreSecondaryAndDoNotOverrideDirectLabels()throws Exception{
        Main a=gallery(3);a.library.get(0).meta.put("tags","猫");a.library.get(1).meta.put("tags","小猫");a.library.get(2).meta.put("tags","熊猫");
        Search s=new Search(a,a.library);s.find("小猫",null);
        assertEquals(Collections.singletonList(a.library.get(1)),s.sorted());assertEquals(Collections.singletonList(a.library.get(0)),s.sortedRelated());
        finish(a);
    }
    @Test public void ocrTilesAndVoiceRespectChannelStampAndCompletion()throws Exception{
        Main a=gallery(5);Media shot=a.library.get(0),clip=a.library.get(1),stale=a.library.get(2),partial=a.library.get(3);
        a.library.get(4).meta.put("tags","取件码");clip.video=true;
        a.db.add(shot,Indexer.STRIPS,2,null,"取 件 码");a.db.mark(shot,Indexer.STRIPS);
        a.db.add(clip,"voice",18000,null,"取件码");a.db.mark(clip,"voice");
        a.db.add(stale,"ocr",0,null,"取件码");a.db.mark(stale,"ocr");stale.version++;
        a.db.add(partial,Indexer.STRIPS,1,null,"取件码");
        Search o=new Search(a,a.library);o.find("截图：取件码",null);assertEquals(Collections.singletonList(shot),o.sorted());
        assertEquals(0,o.matches.get(shot).ms);
        Search v=new Search(a,a.library);v.find("对白里的取件码",null);assertEquals(Collections.singletonList(clip),v.sorted());
        assertEquals(18000,v.matches.get(clip).ms);clip.size++;
        Search all=new Search(a,a.library);all.find("取件码",null);assertEquals(Arrays.asList(a.library.get(4),shot),all.sorted());finish(a);
    }
    @Test public void supplementsHaveIndependentProgressAndBoundedOverlappingRegions(){
        Media.Store db=Media.Store.get(RuntimeEnvironment.getApplication());
        Media large=example(1),small=example(2),video=example(3);large.w=1080;large.h=5760;small.w=small.h=160;video.video=true;video.duration=2400;
        List<Media> list=Arrays.asList(large,small,video);db.mark(large,"visual");db.mark(large,"visualFull");
        Indexer.Progress p=new Indexer.Progress(list,db);assertEquals(Arrays.asList(large,video),p.pending.get(4));
        assertEquals(Collections.singletonList(large),p.pending.get(5));assertFalse(p.pending.get(0).contains(large));
        db.mark(large,Indexer.DETAIL);assertEquals(Collections.singletonList(video),new Indexer.Progress(list,db).pending.get(4));
        assertEquals(4,IndexViews.crops(1000,1000,false).size());
        for(int[] dims:new int[][]{{1200,5500},{5800,900},{300,6144},{1200,2000}}){
            for(boolean text:new boolean[]{true,false}){
                List<android.graphics.Rect> slices=IndexViews.crops(dims[0],dims[1],text);
                assertTrue(slices.size()<=(text?12:4));int end=0;
                for(android.graphics.Rect r:slices){
                    assertTrue(new android.graphics.Rect(0,0,dims[0],dims[1]).contains(r));
                    if(text)assertTrue((dims[0]>dims[1]?r.left:r.top)<=end);
                    end=dims[0]>dims[1]?r.right:r.bottom;
                }
                assertEquals(Math.max(dims[0],dims[1]),end);
            }
        }
    }
    @Test public void videoSupplementAndNearDuplicatePolicy(){
        assertEquals(1200,IndexViews.start(2400,true));assertEquals(0,IndexViews.start(2400,false));
        for(long duration:new long[]{2500,5000,35000,150001,299999,7200000}){
            int frames=0;for(long ms=IndexViews.start(duration,true);ms<duration;ms+=IndexViews.step(duration,true))frames++;
            assertTrue(frames>0&&frames<=30);
        }
        int[] black=new int[256],other=new int[256];Arrays.fill(other,0xffffff);
        assertFalse(IndexViews.duplicate(null,black));assertTrue(IndexViews.duplicate(black,black));assertFalse(IndexViews.duplicate(black,other));
    }
    @Test public void localEvidenceAndVideoTimeAreFoldedOnce()throws Exception{
        Main a=gallery(3);Media image=a.library.get(0),clip=a.library.get(1),incomplete=a.library.get(2);clip.video=true;
        byte[] wanted={100,0},noise={0,100};VisualRank rank=new VisualRank(wanted,wanted,noise);
        for(Media m:a.library){a.db.add(m,"visual",0,noise,null);a.db.mark(m,"visual");a.db.add(m,Indexer.DETAIL,1,wanted,null);}
        a.db.mark(image,Indexer.DETAIL);a.db.add(clip,Indexer.DETAIL,1,noise,null);a.db.add(clip,Indexer.DETAIL,2500,wanted,null);a.db.mark(clip,Indexer.DETAIL);
        Search s=new Search(a,a.library);runVisual(a,s,rank);assertEquals(2,s.matches.size());assertFalse(s.matches.containsKey(incomplete));
        assertEquals("局部画面",s.matches.get(image).why);assertEquals(0,s.matches.get(image).ms);assertEquals(2500,s.matches.get(clip).ms);
        finish(a);
    }
    @Test public void oneOutlierCannotForceTheCutoffAndWeakLibrariesCanReturnNothing(){
        double[] scores=new double[100];Arrays.fill(scores,.10);scores[99]=.34;scores[98]=.25;scores[97]=.24;scores[96]=.22;
        VisualRank.Cutoffs c=new VisualRank.Cutoffs(scores,false);assertTrue(c.strong<=.22);assertTrue(c.related<c.strong);
        Arrays.fill(scores,.11);c=new VisualRank.Cutoffs(scores,false);assertFalse(c.clustered);assertTrue(c.related>.11);
        List<byte[]> group=Collections.nCopies(8,new byte[]{10,0});assertEquals(0,new VisualRank.Refine(c,group).adjustment(group.get(0)),0);
        Arrays.fill(scores,92,100,.22);c=new VisualRank.Cutoffs(scores,false);assertTrue(c.clustered);
        VisualRank.Refine r=new VisualRank.Refine(c,group);assertTrue(r.adjustment(group.get(0))>0);assertTrue(r.adjustment(new byte[]{0,10})<0);
    }
    @Test public void feedbackIsReversibleQueryScopedAndClearedWithAnalysis()throws Exception{
        Main a=gallery(2);Media m=a.library.get(0),other=a.library.get(1);m.meta.put("tags","汉服");other.meta.put("tags","汉服");
        Search s=new Search(a,a.library);s.find("汉服",null);a.db.vote(s.feedbackKey,m,-1);a.db.vote(s.feedbackKey,other,1);
        Search hidden=new Search(a,a.library);hidden.find("汉服",null);assertEquals(Collections.singletonList(other),hidden.sorted());
        assertFalse(hidden.related.containsKey(m));assertEquals("已标相关",hidden.matches.get(other).why);
        Search another=new Search(a,a.library);another.find("汉服 照片",null);assertEquals(2,another.matches.size());
        a.navigate(2);a.displayResults(hidden);assertTrue(((TextView)a.results.getChildAt(1)).getText().toString().contains("重置"));
        a.db.resetVotes(s.feedbackKey);Search reset=new Search(a,a.library);reset.find("汉服",null);assertEquals(2,reset.matches.size());
        a.db.vote(s.feedbackKey,m,-1);m.version++;Search fresh=new Search(a,a.library);fresh.find("汉服",null);assertEquals(2,fresh.matches.size());
        a.db.vote(s.feedbackKey,m,-1);a.db.clearAnalysis();Search clean=new Search(a,a.library);clean.find("汉服",null);assertTrue(clean.votes.isEmpty());
        finish(a);
    }
    @Test public void feedbackReranksSimilarCandidatesInBothDirections(){
        Media m=example(1);Search.Candidate c=new Search.Candidate(m);c.offer(.15,0,false,new byte[]{100,0});
        Search.Feedback f=new Search.Feedback(Collections.singletonMap(m,1),Collections.singletonList(c));
        assertTrue(f.adjustment(new byte[]{99,1})>0);assertEquals(0,f.adjustment(new byte[]{0,99}),0);
        f=new Search.Feedback(Collections.singletonMap(m,-1),Collections.singletonList(c));assertTrue(f.adjustment(new byte[]{99,1})<0);
    }
    @Test public void databaseUpgradeKeepsOldVectorsAndMetadata()throws Exception{
        Application app=RuntimeEnvironment.getApplication();Media.Store store=Media.Store.get(app);
        Media m=example(15);m.meta.put("tags","保留");store.save(m);
        store.add(m,"visual",0,new byte[]{1,2},null);store.mark(m,"visual");
        // 在隔离的 Robolectric 数据库里模拟 v1，重开时应仅加反馈表。
        android.database.sqlite.SQLiteDatabase d=store.getWritableDatabase();
        d.execSQL("DROP TABLE feedback");d.setVersion(1);store.close();Media.Store.instance=null;
        store=Media.Store.get(app);assertArrayEquals(new byte[]{1,2},store.first(m,"visual"));
        assertEquals("保留",store.allMeta().get(m.key).optString("tags"));
        store.vote("猫",m,-1);assertEquals(1,store.votes("猫",Collections.singletonMap(m.key,m)).size());
        store.removeAnalysis(Collections.singleton(m.key));assertTrue(store.votes("猫",Collections.singletonMap(m.key,m)).isEmpty());
    }
    @Test public void imageOutranksIncidentalOcrButPreservesSearchableScreenshot()throws Exception{
        Main a=gallery(3);Media photo=a.library.get(0),shot=a.library.get(1),label=a.library.get(2);
        label.meta.put("tags","猫");a.db.add(shot,"ocr",0,null,"明天买猫粮");a.db.mark(shot,"ocr");
        Search s=new Search(a,a.library);s.keywords(new Search.Query("猫"));
        byte[] yes={20,98,0},query={100,0,0},neutral={0,0,100};
        a.db.add(photo,"visual",0,yes,null);a.db.mark(photo,"visual");
        runVisual(a,s,new VisualRank(query,query,neutral));
        assertEquals(Arrays.asList(label,photo,shot),s.sorted());
        finish(a);
    }
    @Test public void staleSearchNeverStartsInferenceOrPublishes()throws Exception{
        Main a=gallery(1);Media m=a.library.get(0);m.name="取件码";
        Search answer=new Search(a,a.library);
        try{answer.typed("取件码",a.queryId+1,null);}catch(Exception e){throw new AssertionError(e);}
        assertTrue(answer.matches.isEmpty());assertTrue(answer.hint.isEmpty());finish(a);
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
    @Test public void trashRetainsIndexAndBlocksLateFramesUntilNextRun()throws Exception{
        Media.Store db=Media.Store.get(RuntimeEnvironment.getApplication());
        Media m=example(0),other=example(1);m.meta.put("tags","保留");db.save(m);
        for(String kind:Indexer.KINDS)for(Media item:Arrays.asList(m,other)){
            db.add(item,kind,0,new byte[]{1},"example");db.mark(item,kind);
        }
        db.suspendAnalysis(Collections.singleton(m.key));
        db.begin(m,"visual");db.add(m,"visual",0,new byte[]{2},"stale");db.mark(m,"visual");
        for(String kind:Indexer.KINDS){
            assertNull(db.first(m,kind));assertTrue(db.done(kind).containsKey(m.key));
            assertNotNull(db.first(other,kind));assertTrue(db.done(kind).containsKey(other.key));
        }
        assertEquals("保留",db.allMeta().get(m.key).getString("tags"));
        db.resumeAnalysis(Collections.singletonList(m));
        db.begin(m,"visual");db.add(m,"visual",0,new byte[]{3},"late");
        for(String kind:Indexer.KINDS)assertArrayEquals(new byte[]{1},db.first(m,kind));
        db.newSession();db.add(m,"visual",0,new byte[]{4},null);assertArrayEquals(new byte[]{4},db.first(m,"visual"));
    }
    @Test public void cancelledTrashKeepsIndexAndConfirmedTrashHidesIt()throws Exception{
        Main a=gallery(1);Media m=a.library.get(0);
        Robolectric.setupContentProvider(GalleryProvider.class,"media");
        m.key=Media.list(a,true).get(0).key;
        a.db.add(m,"visual",0,new byte[]{1},null);a.db.mark(m,"visual");
        a.p.edit().putStringSet(a.trashKey(),Collections.singleton(m.key)).apply();
        a.onActivityResult(45,Activity.RESULT_CANCELED,null);
        assertTrue(a.db.done("visual").containsKey(m.key));assertEquals(1,a.library.size());
        a.p.edit().putStringSet(a.trashKey(),Collections.singleton(m.key)).apply();
        a.onActivityResult(45,Activity.RESULT_OK,null);settle(a);finish(a);
        assertTrue(a.db.done("visual").containsKey(m.key));assertNull(a.db.first(m,"visual"));
        assertTrue(a.library.isEmpty());assertFalse(a.p.contains(a.trashKey()));
    }
    private static void settle(Main a)throws Exception{
        a.io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    @Test public void approvedButUnconfirmedTrashKeepsAnalysis()throws Exception{
        Main a=gallery(1);Media m=a.library.get(0);
        Robolectric.setupContentProvider(GalleryProvider.class,"media");
        a.db.mark(m,"visual");
        a.p.edit().putStringSet(a.trashKey(),Collections.singleton(m.key)).apply();
        a.onActivityResult(45,Activity.RESULT_OK,null);settle(a);
        assertTrue(a.db.done("visual").containsKey(m.key));finish(a);
    }
    public static class GalleryProvider extends ContentProvider {
        int trashQueries,dateQueries,staleReads,refreshes;
        boolean denyRefresh;
        Long scannedDate;
        long date=1690000000000L;
        String trashedName="example.jpg";
        File photo;
        ClipData deleteRequest,trashRequest;
        final Set<Uri> remaining=new HashSet<>();
        public Bundle call(String method,String arg,Bundle extras){
            if("create_trash_request".equals(method))trashRequest=extras.getParcelable("clip_data");
            else if("create_delete_request".equals(method))deleteRequest=extras.getParcelable("clip_data");
            else return super.call(method,arg,extras);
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
        public int update(Uri uri,ContentValues values,String selection,String[] args){
            assertEquals(1,values.size());
            assertEquals(Integer.valueOf(0),values.getAsInteger(MediaStore.MediaColumns.IS_PENDING));
            assertEquals("_id=? AND date_added=? AND is_pending=0 AND is_trashed=0",selection);
            assertArrayEquals(new String[]{uri.getLastPathSegment(),"1000"},args);
            refreshes++;
            if(denyRefresh)throw new SecurityException("unsupported");
            if(scannedDate!=null)date=scannedDate;
            return 1;
        }
        public int delete(Uri uri,String selection,String[] args){throw new AssertionError();}
        public String getType(Uri uri){return "image/jpeg";}
        public Cursor query(Uri uri,String[] fields,String filter,String[] args,String order){
            MatrixCursor c=new MatrixCursor(fields);
            if(fields.length==7&&photo!=null){
                c.addRow(new Object[]{ContentUris.parseId(uri),1000,"0.jpg","image/jpeg",photo.length(),0,0});
            }else if(fields.length==4&&fields[0].equals(MediaStore.MediaColumns.DATE_TAKEN)){
                dateQueries++;
                c.addRow(new Object[]{dateQueries<=staleReads?date-86400000:date,
                    photo==null?null:photo.lastModified()/1000,1000,photo==null?null:photo.getPath()});
            }
            return c;
        }
        public Cursor query(Uri uri,String[] fields,Bundle args,CancellationSignal signal){
            if(fields.length==4||fields.length==7)return query(uri,fields,null,null,null);
            MatrixCursor c=new MatrixCursor(fields);
            if(fields.length==2&&MediaStore.MediaColumns.DATE_ADDED.equals(fields[1])){
                assertEquals(MediaStore.MATCH_INCLUDE,args.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED));
                if(remaining.contains(uri))c.addRow(new Object[]{ContentUris.parseId(uri),1000});
                return c;
            }
            if(args.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED)==MediaStore.MATCH_ONLY){
                trashQueries++;
                c.addRow(new Object[]{3,trashedName,"folder","image/jpeg",1000,date,1000,123,100,100,0,"external_primary",1,date/1000+30*86400});
                c.addRow(new Object[]{4,"active.jpg","folder","image/jpeg",1000,date,1000,123,100,100,0,"external_primary",0,null});
            }
            return c;
        }
    }
    public static class ChangingProvider extends GalleryProvider {
        volatile int count,reads,videoCount;
        volatile long added=1000;
        volatile boolean deleted,denyConfirmation,denyType;
        @Override public String getType(Uri uri){
            if(denyType)throw new SecurityException("不再可见");
            return super.getType(uri);
        }
        public Cursor query(Uri uri,String[] fields,Bundle args,CancellationSignal signal){
            MatrixCursor c=new MatrixCursor(fields);
            if(fields.length==2&&MediaStore.MediaColumns.DATE_ADDED.equals(fields[1])){
                if(denyConfirmation){c.close();throw new SecurityException("volume unavailable");}
                assertEquals(MediaStore.MATCH_INCLUDE,args.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED));
                assertEquals(MediaStore.MATCH_INCLUDE,args.getInt(MediaStore.QUERY_ARG_MATCH_PENDING));
                if(count>0||deleted)c.addRow(new Object[]{3,1000});return c;
            }
            if(uri.equals(MediaStore.Files.getContentUri("external"))){
                assertEquals(MediaStore.MATCH_INCLUDE,args.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED));
                if(deleted){
                    for(int i=0;i<2;i++)c.addRow(new Object[]{3,"example.jpg","folder","image/jpeg",1000,date,1000,123,100,100,0,"external_primary",1,date/1000+86400,1});
                    c.addRow(new Object[]{4,"active.jpg","folder","image/jpeg",1000,date,1000,123,100,100,0,"external_primary",0,null,1});
                    c.addRow(new Object[]{5,"song.mp3","audio","audio/mpeg",1000,date,1000,123,0,0,20,"external_primary",1,null,2});
                }
            }else if(!args.containsKey(MediaStore.QUERY_ARG_MATCH_TRASHED)&&uri.equals(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)){
                reads++;
                for(int i=0;i<count;i++)c.addRow(new Object[]{3+i,"example.jpg","folder","image/jpeg",1000,date+i,added,123,100,100,0,"external_primary","Pictures/folder/"});
            }else if(!args.containsKey(MediaStore.QUERY_ARG_MATCH_TRASHED)&&uri.equals(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)){
                for(int i=0;i<videoCount;i++)c.addRow(new Object[]{8+i,"clip.mp4","folder","video/mp4",2000,date-1,added,123,100,100,15000,"external_primary","Movies/folder/"});
            }
            return c;
        }
    }
    private void changed(Main a)throws Exception{
        for(int i=0;i<3;i++)a.getContentResolver().notifyChange(Uri.parse("content://media/external_primary/images/media/3"),null,0);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));settle(a);
    }
    @Test public void restoreReusesVisualTextAndFeedbackWithoutReindexing()throws Exception{
        Main a=gallery(0);
        try{
            ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            p.count=1;a.load();settle(a);Media item=a.library.get(0);
            a.db.add(item,"visual",0,new byte[]{9},null);a.db.mark(item,"visual");
            a.db.add(item,"ocr",0,null,"登机口");a.db.mark(item,"ocr");
            Search initial=new Search(a,a.library);initial.find("文字：登机口",null);assertTrue(initial.matches.containsKey(item));
            a.db.vote(initial.feedbackKey,item,1);
            a.trash(Collections.singletonList(item));settle(a);assertNotNull(p.trashRequest);p.trashRequest=null;p.count=0;p.deleted=true;
            a.onActivityResult(45,Activity.RESULT_OK,null);settle(a);assertTrue(a.library.isEmpty());
            a.recentlyDeleted();settle(a);assertEquals(1,a.shown.size());Media trash=a.shown.get(0);
            for(String text:new String[]{"文字：登机口","example"}){
                Search hidden=new Search(a,Arrays.asList(item,trash));hidden.find(text,null);
                assertTrue(hidden.matches.isEmpty());assertTrue(hidden.votes.isEmpty());
            }
            assertTrue(a.db.done("ocr").containsKey(item.key));assertNull(a.db.first(item,"visual"));
            a.trash(Collections.singletonList(trash));settle(a);assertNotNull(p.trashRequest);p.count=1;p.deleted=false;
            a.onActivityResult(47,Activity.RESULT_OK,null);settle(a);Media restored=a.library.get(0);
            assertArrayEquals(new byte[]{9},a.db.first(restored,"visual"));
            Indexer.Progress progress=new Indexer.Progress(a.library,a.db);
            assertTrue(progress.pending.get(0).isEmpty());assertTrue(progress.pending.get(1).isEmpty());
            Search result=new Search(a,a.library);result.find("文字：登机口",null);
            assertTrue(result.matches.containsKey(restored));assertEquals(Integer.valueOf(1),result.votes.get(restored));
            restored.version++;assertNull(a.db.first(restored,"visual"));
            Search changed=new Search(a,a.library);changed.find("文字：登机口",null);
            assertTrue(changed.matches.isEmpty());assertTrue(changed.votes.isEmpty());
            assertEquals(1,new Indexer.Progress(a.library,a.db).pending.get(0).size());
        }finally{finish(a);}
    }
    @Test public void expiredTrashIsCleanedOnlyAfterSystemRemovalEvenWithSameLibrary()throws Exception{
        Main a=gallery(0);
        try{
            org.robolectric.shadows.ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED);
            ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            p.count=1;a.onPause();a.onResume();settle(a);Media m=a.library.get(0);
            a.db.add(m,"visual",0,new byte[]{4},null);a.db.mark(m,"visual");a.db.vote("地点",m,1);
            p.count=0;p.deleted=true;changed(a);assertTrue(a.library.isEmpty());
            assertTrue(a.db.hiddenKeys().contains(m.key));assertTrue(a.db.analysisKeys().contains(m.key));
            // 系统过期时间已到但尚未移除原件时不能删。查询失败同样不能视为已删除。
            p.deleted=false;p.denyConfirmation=true;changed(a);assertTrue(a.db.analysisKeys().contains(m.key));
            p.denyConfirmation=false;changed(a);assertFalse(a.db.analysisKeys().contains(m.key));
            assertTrue(a.db.hiddenKeys().isEmpty());a.onPause();
        }finally{finish(a);}
    }
    @Test public void restartAndExternalRestoreReusePersistedIndexAndCleanupAfterOfflineExpiry()throws Exception{
        Main a=gallery(0);
        try{
            org.robolectric.shadows.ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED);
            ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            p.count=1;Media m=Media.list(a).get(0);a.db.add(m,"visual",0,new byte[]{7},null);a.db.mark(m,"visual");
            a.db.add(m,"ocr",0,null,"停车场");a.db.mark(m,"ocr");
            p.count=0;p.deleted=true;new TrashIndex(a).libraryChanged(Media.list(a));
            assertTrue(a.db.hiddenKeys().contains(m.key));
            assertTrue(new Indexer.Progress(Collections.singletonList(m),a.db).rows[0].contains("0 / 0"));
            // 模拟关闭应用时从其他图库还原，重新打开数据库，不能依赖旧进程的隐藏集合。
            a.db.close();Media.Store.instance=null;a.db=Media.Store.get(a);
            p.count=1;p.deleted=false;List<Media> active=Media.list(a);new TrashIndex(a).libraryChanged(active);
            assertArrayEquals(new byte[]{7},a.db.first(active.get(0),"visual"));
            Search result=new Search(a,active);result.find("文字：停车场",null);assertEquals(1,result.matches.size());
            // 应用关闭期间被移入回收站并彻底清除，冷启动也要清掉已经没有原件的记录。
            a.db.close();Media.Store.instance=null;a.db=Media.Store.get(a);
            p.count=0;new TrashIndex(a).libraryChanged(Media.list(a));assertTrue(a.db.analysisKeys().isEmpty());
        }finally{finish(a);}
    }
    @Test public void watchingTrashDoesNotPurgeAnExternallyRestoredItem()throws Exception{
        Main a=gallery(0);
        try{
            org.robolectric.shadows.ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED);
            ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            p.count=1;Media m=Media.list(a).get(0);a.db.add(m,"visual",0,new byte[]{8},null);a.db.mark(m,"visual");
            p.count=0;p.deleted=true;a.recentlyDeleted();settle(a);assertNull(a.db.first(m,"visual"));
            p.deleted=false;p.count=1;a.recentlyDeleted();settle(a);assertTrue(a.db.analysisKeys().contains(m.key));
            a.navigate(0);a.load();settle(a);assertArrayEquals(new byte[]{8},a.db.first(a.library.get(0),"visual"));
        }finally{finish(a);}
    }
    @Test public void coldStartKeepsIndexOnPartialAccessAndUnmountThenCleansConfirmedOrphans()throws Exception{
        Main a=gallery(0);
        try{
            ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            p.count=1;Media m=Media.list(a).get(0);p.count=0;
            a.db.add(m,"ocr",0,null,"半成品");a.db.vote("风景",m,1);
            org.robolectric.shadows.ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED);
            Application app=RuntimeEnvironment.getApplication();
            Shadows.shadowOf(app).denyPermissions(android.Manifest.permission.READ_MEDIA_IMAGES);
            Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
            new TrashIndex(a).libraryChanged(Collections.emptyList());assertTrue(a.db.analysisKeys().contains(m.key));
            Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.READ_MEDIA_IMAGES);
            org.robolectric.shadows.ShadowEnvironment.setExternalStorageState(Environment.MEDIA_UNMOUNTED);
            new TrashIndex(a).libraryChanged(Collections.emptyList());assertTrue(a.db.analysisKeys().contains(m.key));
            org.robolectric.shadows.ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED);
            new TrashIndex(a).libraryChanged(Collections.emptyList());assertFalse(a.db.analysisKeys().contains(m.key));
        }finally{finish(a);}
    }
    @Test public void liveCameraChangesAreMergedAndDoNotBreakSelection()throws Exception{
        Main a=gallery(0);ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
        a.onPause();a.onResume();settle(a);
        int reads=p.reads;p.count=1;changed(a);
        assertEquals(reads+1,p.reads);assertEquals(1,a.shown.size());
        a.toggle(a.shown.get(0));p.count=2;changed(a);
        assertEquals(1,a.selected.size());assertEquals(1,a.shown.size());
        a.onBackPressed();Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(950));
        settle(a);assertEquals(2,a.shown.size());
        a.onPause();p.count=3;changed(a);assertEquals(2,a.shown.size());
        a.onResume();settle(a);assertEquals(3,a.shown.size());a.onPause();finish(a);
    }
    @Test public void trashFollowsFilesCollectionAndExternalRestore()throws Exception{
        Main a=gallery(0);ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
        a.onPause();a.onResume();settle(a);a.recentlyDeleted();settle(a);
        assertTrue(a.shown.isEmpty());p.deleted=true;changed(a);
        assertEquals(1,a.shown.size());assertTrue(a.shown.get(0).trashed);
        assertEquals("content://media/external_primary/images/media/3",a.shown.get(0).uri.toString());
        p.deleted=false;p.count=1;changed(a);assertTrue(a.shown.isEmpty());
        a.navigate(0);settle(a);assertEquals(1,a.shown.size());assertFalse(a.shown.get(0).trashed);
        a.onPause();finish(a);
    }
    @Test public void returnFromCameraRechecksLateSaveWithoutNotification()throws Exception{
        Main a=gallery(0);ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
        a.onPause();a.onResume();settle(a);assertTrue(a.library.isEmpty());p.count=1;
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(2100));settle(a);
        assertEquals(1,a.library.size());a.onPause();finish(a);
    }
    @Test public void singleAndBatchTrashGoDirectlyToAndroidConfirmation()throws Exception{
        Main a=gallery(0);
        ChangingProvider provider=Robolectric.setupContentProvider(ChangingProvider.class,"media");
        provider.count=2;a.library=Media.list(a);
        for(int count:new int[]{1,2}){
            List<Media> items=a.library.subList(0,count);
            provider.trashRequest=null;a.trash(items);settle(a);
            assertNotNull(provider.trashRequest);assertNull(provider.deleteRequest);
            assertEquals(count,provider.trashRequest.getItemCount());
            for(int i=0;i<count;i++)assertEquals(items.get(i).uri,provider.trashRequest.getItemAt(i).getUri());
            a.onActivityResult(45,Activity.RESULT_CANCELED,null);
            assertEquals(2,a.library.size());assertFalse(a.p.contains(a.trashKey()));
        }
        finish(a);
    }
    @Test public void trashCancelsWholeBatchIfOnePhotoDisappears()throws Exception{
        Main a=gallery(0);
        try{
            ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            p.count=2;List<Media> chosen=Media.list(a);assertEquals(2,chosen.size());p.count=1;
            a.trash(chosen);settle(a);assertNull(p.trashRequest);assertFalse(a.p.contains(a.trashKey()));
        }finally{finish(a);}
    }
    @Test public void cleanupStopsIfTheOnlyKeptPhotoDisappearsBeforeConfirmation()throws Exception{
        Main a=gallery(0);
        try{
            ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            p.count=2;List<Media> group=Media.list(a);boolean[] continued={false};
            // 保留较新的 4 号，淘汰 3 号。确认时只有待淘汰的那张仍在图库里。
            Media remove=group.get(1);assertEquals(3,ContentUris.parseId(remove.uri));
            new Cleanup(a).request(Collections.singletonList(remove),group,()->continued[0]=true);
            p.count=1;ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();settle(a);
            assertNull(p.trashRequest);assertFalse(continued[0]);assertFalse(a.p.contains(a.trashKey()));
        }finally{finish(a);}
    }
    @Test public void cleanupChecksTheWholeGroupButOnlyTrashesTheChosenItem()throws Exception{
        Main a=gallery(0);
        try{
            ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            p.count=2;List<Media> group=Media.list(a);Media remove=group.get(1);boolean[] continued={false};
            new Cleanup(a).request(Collections.singletonList(remove),group,()->continued[0]=true);
            assertNull(p.trashRequest);assertFalse(continued[0]);
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();settle(a);
            assertTrue(continued[0]);assertEquals(1,p.trashRequest.getItemCount());
            assertEquals(remove.uri,p.trashRequest.getItemAt(0).getUri());
            assertEquals(Collections.singleton(remove.key),a.p.getStringSet(a.trashKey(),null));
        }finally{finish(a);}
    }
    @Test public void restoreRejectsItemThatLeftTheTrashWhileViewing()throws Exception{
        Main a=gallery(0);
        try{
            ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            p.deleted=true;a.inTrash=true;List<Media> chosen=Media.list(a,true);assertEquals(1,chosen.size());
            p.deleted=false;p.count=1;a.trash(chosen);settle(a);
            assertNull(p.trashRequest);assertFalse(a.p.contains(a.trashKey()));
        }finally{finish(a);}
    }
    @Test public void permanentDeletionRejectsRenamedTrashWithUnchangedStamp()throws Exception{
        Main a=gallery(0);
        try{
            GalleryProvider p=Robolectric.setupContentProvider(GalleryProvider.class,"media");
            a.inTrash=true;List<Media> chosen=Media.list(a,true);p.trashedName="different.jpg";
            a.requestDeletion(chosen);settle(a);assertNull(p.deleteRequest);assertFalse(a.p.contains(a.deleteKey()));
        }finally{finish(a);}
    }
    @Test public void emptyErrorMessageCannotRunSuccessCallback()throws Exception{
        Main a=gallery(0);
        try{
            boolean[] continued={false};a.work("核对…",()->{throw new IOException("");},()->continued[0]=true);
            settle(a);assertFalse(continued[0]);assertFalse(a.busy);
        }finally{finish(a);}
    }
    static void clickSheetOption(String label){
        Dialog sheet=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        View text=byLabel(sheet.getWindow().getDecorView(),label);assertNotNull(label,text);
        assertTrue(((View)text.getParent().getParent()).performClick());
    }
    @Test public void shareOriginalOpensChooserWithExactlyTheSelectedUris()throws Exception{
        Main a=gallery(0);
        try{
            ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            p.count=3;List<Media> all=Media.list(a);
            for(int count:new int[]{1,2}){
                List<Media> selected=all.subList(0,count);
                a.share(selected);clickSheetOption("分享原件");settle(a);
                Intent chooser=Shadows.shadowOf(a).getNextStartedActivity();assertNotNull(chooser);
                assertEquals(Intent.ACTION_CHOOSER,chooser.getAction());
                Intent send=chooser.getParcelableExtra(Intent.EXTRA_INTENT);
                assertEquals(count==1?Intent.ACTION_SEND:Intent.ACTION_SEND_MULTIPLE,send.getAction());
                assertEquals("image/jpeg",send.getType());assertEquals(count,send.getClipData().getItemCount());
                assertTrue((send.getFlags()&Intent.FLAG_GRANT_READ_URI_PERMISSION)!=0);
                for(int i=0;i<count;i++)assertEquals(selected.get(i).uri,send.getClipData().getItemAt(i).getUri());
                if(count==1)assertEquals(selected.get(0).uri,send.getParcelableExtra(Intent.EXTRA_STREAM));
                else assertEquals(Arrays.asList(selected.get(0).uri,selected.get(1).uri),send.getParcelableArrayListExtra(Intent.EXTRA_STREAM));
            }
        }finally{finish(a);}
    }
    @Test public void shareOriginalDoesNotSendReusedUri()throws Exception{
        Main a=gallery(0);
        try{
            ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            p.count=1;a.share(Media.list(a));p.added++;
            clickSheetOption("分享原件");
            settle(a);assertNull(Shadows.shadowOf(a).getNextStartedActivity());
        }finally{finish(a);}
    }
    @Test public void shareHandlesPermissionLossWhileResolvingMime()throws Exception{
        Main a=gallery(0);
        try{
            ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            p.count=1;Media m=Media.list(a).get(0);p.denyType=true;
            a.send(new ArrayList<>(Collections.singletonList(m.uri)));
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
        }finally{finish(a);}
    }
    @Test public void honorDefaultsToMatchingModifiedTimeOnlyForDateEdits()throws Exception{
        String old=Build.MANUFACTURER;
        try{
            org.robolectric.shadows.ShadowBuild.setManufacturer("HONOR");
            Main a=gallery(1);Editor e=new Editor(a,a.library);
            e.form();e.day=a.library.get(0).date()-86400000L;e.preview();
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            CheckBox option=(CheckBox)Shadows.shadowOf(dialog).getView();
            assertEquals("将照片的文件修改时间同步为拍摄时间",option.getText().toString());
            assertTrue(option.isChecked());option.performClick();assertFalse(option.isChecked());
            dialog.dismiss();e.day=null;e.fields.get("tags").setText("测试");e.preview();
            AlertDialog tagDialog=ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(dialog,tagDialog);assertNull(Shadows.shadowOf(tagDialog).getView());
            tagDialog.dismiss();e.s.d.dismiss();finish(a);
        }finally{org.robolectric.shadows.ShadowBuild.setManufacturer(old);}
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
        Media m=example(0);m.key=m.uri+"#1000";m.size=photo.length();long expected=provider.date=1524567890123L;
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
        assertFalse(a.p.contains(a.deleteKey()));assertTrue(a.selected.contains(m));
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
        assertFalse(a.p.contains(a.deleteKey()));assertFalse(a.busy);finish(a);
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
        org.robolectric.shadows.ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED);
        GalleryProvider provider=Robolectric.setupContentProvider(GalleryProvider.class,"media");
        List<Media> trash=Media.list(a,true);
        Media deleted=trash.get(0),remaining=trash.get(1);
        provider.remaining.add(remaining.uri);
        Set<String> keys=new HashSet<>(Arrays.asList(deleted.key,remaining.key));
        for(Media m:trash){
            m.meta.put("tags","保留");a.db.save(m);
            m.trashed=false;a.db.mark(m,"visual");m.trashed=true;
            a.p.edit().putBoolean("fav:"+m.key,true).apply();
        }
        a.p.edit().putStringSet("album:A",keys).putStringSet(a.deleteKey(),keys).apply();
        a.onActivityResult(Main.DELETE_FOREVER,Activity.RESULT_CANCELED,null);
        assertTrue(a.fav(deleted));assertTrue(a.db.allMeta().containsKey(deleted.key));
        assertEquals(keys,a.p.getStringSet("album:A",null));assertFalse(a.p.contains(a.deleteKey()));
        a.p.edit().putStringSet(a.deleteKey(),keys).apply();
        a.onActivityResult(Main.DELETE_FOREVER,Activity.RESULT_OK,null);
        a.io.submit(()->{}).get();
        assertFalse(a.fav(deleted));assertTrue(a.fav(remaining));
        assertEquals(Collections.singleton(remaining.key),a.p.getStringSet("album:A",null));
        assertFalse(a.db.allMeta().containsKey(deleted.key));assertTrue(a.db.allMeta().containsKey(remaining.key));
        assertFalse(a.db.done("visual").containsKey(deleted.key));
        assertTrue(a.db.done("visual").containsKey(remaining.key));
        Shadows.shadowOf(Looper.getMainLooper()).idle();finish(a);assertTrue(a.inTrash);
    }
    @Test public void unmountedVolumeKeepsLocalMetadataAndHistoryAfterDeleteResult()throws Exception{
        Main a=gallery(0);
        try{
            org.robolectric.shadows.ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED);
            ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            p.count=1;Media item=Media.list(a).get(0);
            new EditHistory(a,"添加标签").local(item,new JSONObject().put("tags","重要"));
            p.count=0;p.deleted=true;a.inTrash=true;a.requestDeletion(Media.list(a,true));settle(a);
            assertNotNull(p.deleteRequest);assertEquals(Collections.singleton(item.key),a.p.getStringSet(a.deleteKey(),null));
            a.p.edit().putBoolean("fav:"+item.key,true).putStringSet("album:保留",Collections.singleton(item.key)).apply();
            p.deleted=false;org.robolectric.shadows.ShadowEnvironment.setExternalStorageState(Environment.MEDIA_UNMOUNTED);
            a.onActivityResult(Main.DELETE_FOREVER,Activity.RESULT_OK,null);settle(a);settle(a);
            assertTrue(a.fav(item));assertEquals(Collections.singleton(item.key),a.p.getStringSet("album:保留",null));
            assertTrue(a.db.allMeta().containsKey(item.key));assertEquals(1,EditHistory.groups(a).size());
        }finally{finish(a);}
    }
    @Test public void emptyCursorAfterPermissionLossIsNotProofOfPermanentDeletion()throws Exception{
        Main a=gallery(0);
        try{
            org.robolectric.shadows.ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED);
            Robolectric.setupContentProvider(GalleryProvider.class,"media");
            List<Media> trash=Media.list(a,true);Media photo=trash.get(0),video=trash.get(1);
            assertFalse(photo.video);assertTrue(video.video);
            Set<String> keys=new HashSet<>(Arrays.asList(photo.key,video.key));
            for(Media m:trash){m.meta.put("tags","重要");a.db.save(m);a.p.edit().putBoolean("fav:"+m.key,true).apply();}
            a.p.edit().putStringSet("album:保留",keys).putStringSet(a.deleteKey(),keys).apply();
            Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(android.Manifest.permission.READ_MEDIA_IMAGES);
            Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
            a.onActivityResult(Main.DELETE_FOREVER,Activity.RESULT_OK,null);settle(a);settle(a);
            assertTrue(a.fav(photo));assertFalse(a.fav(video));assertTrue(a.db.allMeta().containsKey(photo.key));
            assertEquals(Collections.singleton(photo.key),a.p.getStringSet("album:保留",null));
        }finally{finish(a);}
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
        JSONObject q=e.edited(m,m.meta,e.changes(),null);
        assertEquals("冬天 旅行",q.getString("tags"));assertEquals(m.date(),q.getLong("date"));assertEquals(m.place(),q.getString("place"));
        e.fields.get("tags").setText("");assertEquals("",e.changes().get("tags"));e.s.d.dismiss();
        Editor batch=new Editor(a,a.library);batch.form();
        assertTrue(batch.changes().isEmpty());batch.fields.get("place").setText("北京");
        assertEquals("猫 夏天",batch.edited(m,m.meta,batch.changes(),null).getString("tags"));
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
    private static View byDescription(Main a,String label){
        ArrayList<View> hits=new ArrayList<>();a.root.findViewsWithText(hits,label,View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        hits.removeIf(v->!label.contentEquals(v.getContentDescription()));
        assertEquals(label,1,hits.size());return hits.get(0);
    }
    private static View filterTab(Main a,String label,int count){
        TextView tab=(TextView)byDescription(a,label+" "+count);
        assertEquals(label,tab.getText().toString());assertTrue(tab.isClickable());return tab;
    }
    @Test @Config(qualifiers="w363dp-h800dp-560dpi") public void denserGridKeepsFirstVisiblePhotoEvenNearBottomOfRow()throws Exception{
        Main a=gallery(180);
        try{
            a.grid.setSelectionFromTop(21,-a.dp(95));layoutPhone(a);
            int before=a.grid.getFirstVisiblePosition();int[] row=(int[])a.grid.getItemAtPosition(before);
            Media first=a.shown.get(row[0]);int offset=a.grid.getChildAt(0).getTop();
            a.options();Dialog options=org.robolectric.shadows.ShadowDialog.getLatestDialog();
            byLabel(options.getWindow().getDecorView(),"5 列").performClick();layoutPhone(a);
            assertEquals(5,a.span);int[] next=(int[])a.grid.getItemAtPosition(a.grid.getFirstVisiblePosition());
            assertTrue(a.shown.subList(next[0],next[1]).contains(first));assertEquals(Math.round(offset*3f/5),a.grid.getChildAt(0).getTop());
        }finally{finish(a);}
    }
    @Test @Config(qualifiers="w363dp-h800dp-560dpi") public void arrowsJumpAcrossDayHeadersAndRespectFilters()throws Exception{
        Main a=gallery(127);
        try{
            for(int i=0;i<a.library.size();i++){
                Media m=a.library.get(i);m.time-=(i/7)*86400000L;m.video=i%2==0;
            }
            a.render();layoutPhone(a);filterTab(a,"照片",63).performClick();layoutPhone(a);
            View up=byDescription(a,"回到顶部"),down=byDescription(a,"滑到底部");
            assertFalse(up.isEnabled());assertTrue(down.isEnabled());
            assertTrue(down.getWidth()>=a.dp(44));assertTrue(down.getRight()<=a.root.getWidth());
            assertTrue(a.grid.getHeight()>a.root.getHeight()/2);
            down.performClick();layoutPhone(a);assertEquals(a.grid.getCount()-1,a.grid.getLastVisiblePosition());
            assertFalse(a.grid.canScrollList(1));assertFalse(down.isEnabled());assertTrue(up.isEnabled());
            assertFalse(a.shown.get(a.shown.size()-1).video);assertEquals(1,a.filter);
            up.performClick();layoutPhone(a);assertEquals(0,a.grid.getFirstVisiblePosition());assertFalse(a.grid.canScrollList(-1));
            assertFalse(up.isEnabled());assertTrue(down.isEnabled());
            a.grid.setSelectionFromTop(10,-50);layoutPhone(a);assertTrue(up.isEnabled());assertTrue(down.isEnabled());
            a.toggle(a.shown.get(15));down.performClick();layoutPhone(a);
            assertEquals(Collections.singleton(a.shown.get(15)),a.selected);assertFalse(a.grid.canScrollList(1));
            a.navigate(2);layoutPhone(a);assertTrue(android.text.TextUtils.isEmpty(a.input.getHint()));
        }finally{finish(a);}
    }
    @Test @Config(qualifiers="w363dp-h800dp-560dpi") public void shortTimelineDisablesBothArrows()throws Exception{
        Main a=gallery(1);
        try{
            layoutPhone(a);
            ArrayList<View> up=new ArrayList<>(),down=new ArrayList<>();
            a.root.findViewsWithText(up,"回到顶部",View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            a.root.findViewsWithText(down,"滑到底部",View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            assertTrue(up.isEmpty()||!up.get(0).isEnabled());
            assertTrue(down.isEmpty()||!down.get(0).isEnabled());
        }finally{finish(a);}
    }
    @Test public void calendarInputDefaultsToFirstDayAndRejectsImpossibleDates(){
        for(String value:new String[]{"2024年","2024","２０２４ 年"})assertEquals(LocalDate.of(2024,1,1),Timeline.parse(value));
        for(String value:new String[]{"2026年6月","2026-06","202606","2026/6"})assertEquals(LocalDate.of(2026,6,1),Timeline.parse(value));
        for(String value:new String[]{"2024年2月29日","20240229","2024.2.29"})assertEquals(LocalDate.of(2024,2,29),Timeline.parse(value));
        for(String value:new String[]{"","明天","0000年","2023年2月29日","20260431","2026-00","2026-13","2026年6月0日"})
            assertNull(value,Timeline.parse(value));
    }
    @Test @Config(qualifiers="w363dp-h800dp-560dpi") public void dateJumpUsesVisibleDaysAndCalendarOrder()throws Exception{
        Main a=gallery(55);
        try{
            LocalDate target=Timeline.parse("2026年6月");
            for(int i=0;i<a.library.size();i++){
                Media m=a.library.get(i);
                m.time=target.plusDays(i<=20?22-i:20-i).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
                m.video=i==20;
            }
            a.render();layoutPhone(a);
            a.toolbar.getChildAt(a.toolbar.getChildCount()-4).performClick();
            Dialog dialog=org.robolectric.shadows.ShadowDialog.getLatestDialog();
            EditText field=(EditText)dialog.getCurrentFocus();assertNotNull(field);
            View go=byLabel(dialog.getWindow().getDecorView(),"跳转");
            field.setText("2026年2月29日");go.performClick();assertTrue(dialog.isShowing());assertNotNull(field.getError());
            field.setText("2026年6月");go.performClick();assertFalse(dialog.isShowing());layoutPhone(a);
            assertEquals(40,a.grid.getFirstVisiblePosition());assertEquals(0,a.grid.getChildAt(0).getTop());
            assertEquals(40,(int)((Main.Tiles)a.grid.getAdapter()).days.get(target.plusDays(2)));
            assertFalse(a.jumpTo(target.plusYears(1)));assertEquals(40,a.scrollRow);
            filterTab(a,"照片",54).performClick();layoutPhone(a);
            assertTrue(a.jumpTo(target));layoutPhone(a);assertEquals(38,a.grid.getFirstVisiblePosition());
            assertTrue(a.jumpTo(Timeline.parse("2024年")));layoutPhone(a);
            assertTrue(a.grid.getLastVisiblePosition()>=a.grid.getCount()-2);
            byLabel(a.root,"收藏").performClick();assertFalse(a.jumpTo(target));
        }finally{finish(a);}
    }
    public static class DeleteScrollProvider extends ChangingProvider {
        final Set<Long> missing=new HashSet<>();
        boolean trashOnly;
        @Override public Cursor query(Uri uri,String[] fields,Bundle args,CancellationSignal signal){
            if((fields.length==13||fields.length==14)&&uri.equals(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)){
                MatrixCursor rows=new MatrixCursor(fields);
                if(trashOnly!=(fields.length==14))return rows;
                for(long id=1;id<=150;id++)if(!missing.contains(id)){
                    Object[] values={id,"photo-"+id+".jpg","旅行","image/jpeg",1000,date+id,1000,123,100,100,0,
                            "external_primary",trashOnly?1:"Pictures/旅行/",date/1000+id};
                    rows.addRow(Arrays.copyOf(values,fields.length));
                }
                return rows;
            }
            return super.query(uri,fields,args,signal);
        }
    }
    private static void removeSelected(Main a,DeleteScrollProvider provider,List<Media> targets)throws Exception{
        a.trash(targets);settle(a);assertNotNull(provider.trashRequest);
        a.onPause();for(Media m:targets)provider.missing.add(ContentUris.parseId(m.uri));
        a.onActivityResult(45,Activity.RESULT_OK,null);a.onResume();settle(a);settle(a);layoutPhone(a);
    }
    @Test @Config(qualifiers="w363dp-h800dp-560dpi") public void unfilteredSearchGridKeepsPositionAfterViewingAndDeleting()throws Exception{
        Main a=gallery(0);
        try{
            DeleteScrollProvider provider=Robolectric.setupContentProvider(DeleteScrollProvider.class,"media");
            a.load();settle(a);a.navigate(2);layoutPhone(a);a.grid.setSelectionFromTop(20,-36);layoutPhone(a);
            Media first=a.shown.get(60);String neighbor=a.shown.get(61).key;
            ((ViewGroup)a.grid.getChildAt(0)).getChildAt(0).performClick();assertTrue(a.showing);
            a.viewer.close();layoutPhone(a);assertEquals(20,a.grid.getFirstVisiblePosition());assertEquals(-36,a.grid.getChildAt(0).getTop());
            ((ViewGroup)a.grid.getChildAt(0)).getChildAt(0).performClick();removeSelected(a,provider,Collections.singletonList(first));
            assertEquals(2,a.tab);assertEquals("",a.query);assertEquals(149,a.shown.size());assertEquals(neighbor,a.shown.get(60).key);
            assertEquals(20,a.grid.getFirstVisiblePosition());assertEquals(-36,a.grid.getChildAt(0).getTop());
        }finally{finish(a);}
    }
    @Test @Config(qualifiers="w363dp-h800dp-560dpi") public void trashFromViewerKeepsPhotoFilterRowAndPixelOffset()throws Exception{
        Main a=gallery(0);
        try{
            DeleteScrollProvider p=Robolectric.setupContentProvider(DeleteScrollProvider.class,"media");
            a.load();settle(a);layoutPhone(a);filterTab(a,"照片",150).performClick();layoutPhone(a);
            a.grid.setSelectionFromTop(21,-39);layoutPhone(a);
            Media removed=a.shown.get(60);String neighbor=a.shown.get(61).key;
            ((ViewGroup)a.grid.getChildAt(0)).getChildAt(0).performClick();assertTrue(a.showing);
            removeSelected(a,p,Collections.singletonList(removed));
            assertFalse(a.showing);assertEquals(1,a.filter);assertEquals(149,a.shown.size());
            assertEquals(21,a.grid.getFirstVisiblePosition());assertEquals(-39,a.grid.getChildAt(0).getTop());
            assertEquals(neighbor,a.shown.get(60).key);
            changed(a);layoutPhone(a);assertEquals(21,a.grid.getFirstVisiblePosition());
        }finally{finish(a);}
    }
    @Test @Config(qualifiers="w363dp-h800dp-560dpi") public void batchTrashKeepsTheSameAlbumAndVisibleNeighbor()throws Exception{
        Main a=gallery(0);
        try{
            DeleteScrollProvider p=Robolectric.setupContentProvider(DeleteScrollProvider.class,"media");
            a.load();settle(a);a.navigate(1);a.album("旅行",a.library,Main.AlbumKind.FIXED);layoutPhone(a);
            a.grid.setSelectionFromTop(18,-31);layoutPhone(a);String anchor=a.shown.get(51).key;
            List<Media> removed=new ArrayList<>(a.shown.subList(6,12));for(Media m:removed)a.toggle(m);layoutPhone(a);
            removeSelected(a,p,removed);
            assertEquals(1,a.tab);assertEquals("旅行",a.category);assertTrue(a.selected.isEmpty());
            assertEquals(16,a.grid.getFirstVisiblePosition());assertEquals(-31,a.grid.getChildAt(0).getTop());
            assertEquals(anchor,a.shown.get(((int[])a.grid.getAdapter().getItem(16))[0]).key);
        }finally{finish(a);}
    }
    @Test @Config(qualifiers="w363dp-h800dp-560dpi") public void trashFromSearchKeepsQueryAndAnchorAfterAsyncRerun()throws Exception{
        Main a=gallery(0);
        try{
            DeleteScrollProvider p=Robolectric.setupContentProvider(DeleteScrollProvider.class,"media");
            a.load();settle(a);a.navigate(2);a.input.setText("类型：照片");a.runSearch(true);
            settle(a);a.searchThread.submit(()->{}).get();settle(a);layoutPhone(a);
            a.grid.setSelectionFromTop(15,-24);layoutPhone(a);String anchor=a.shown.get(45).key;
            List<Media> picks=new ArrayList<>(a.shown.subList(3,6));for(Media m:picks)a.toggle(m);layoutPhone(a);
            removeSelected(a,p,picks);a.searchThread.submit(()->{}).get();settle(a);layoutPhone(a);
            assertEquals(2,a.tab);assertEquals("类型：照片",a.input.getText().toString());
            assertEquals(14,a.grid.getFirstVisiblePosition());assertEquals(-24,a.grid.getChildAt(0).getTop());
            assertEquals(anchor,a.shown.get(42).key);assertEquals(147,a.shown.size());
        }finally{finish(a);}
    }
    @Test @Config(qualifiers="w363dp-h800dp-560dpi") public void permanentDeleteKeepsPositionInsideTrash()throws Exception{
        Main a=gallery(0);
        try{
            DeleteScrollProvider p=Robolectric.setupContentProvider(DeleteScrollProvider.class,"media");p.trashOnly=true;
            a.recentlyDeleted();settle(a);layoutPhone(a);a.grid.setSelectionFromTop(16,-32);layoutPhone(a);
            Media victim=a.shown.get(48);a.toggle(victim);a.requestDeletion(Collections.singletonList(victim));settle(a);
            assertNotNull(p.deleteRequest);p.missing.add(ContentUris.parseId(victim.uri));
            a.onActivityResult(Main.DELETE_FOREVER,Activity.RESULT_OK,null);settle(a);settle(a);layoutPhone(a);
            assertTrue(a.inTrash);assertEquals(149,a.shown.size());assertEquals(16,a.grid.getFirstVisiblePosition());
            assertEquals(-32,a.grid.getChildAt(0).getTop());
        }finally{finish(a);}
    }
    @Test @Config(qualifiers="w363dp-h800dp-560dpi") public void restoreFromTrashRetainsNeighborAfterResume()throws Exception{
        Main a=gallery(0);
        try{
            DeleteScrollProvider p=Robolectric.setupContentProvider(DeleteScrollProvider.class,"media");p.trashOnly=true;
            a.recentlyDeleted();settle(a);layoutPhone(a);a.grid.setSelectionFromTop(16,-32);layoutPhone(a);
            String anchor=a.shown.get(48).key;
            List<Media> picks=new ArrayList<>(a.shown.subList(3,6));for(Media m:picks)a.toggle(m);
            a.trash(picks);settle(a);assertNotNull(p.trashRequest);
            a.onPause();for(Media m:picks)p.missing.add(ContentUris.parseId(m.uri));
            a.onActivityResult(47,Activity.RESULT_OK,null);a.onResume();settle(a);settle(a);layoutPhone(a);
            assertTrue(a.inTrash);assertTrue(a.selected.isEmpty());assertEquals(147,a.shown.size());
            assertEquals(15,a.grid.getFirstVisiblePosition());assertEquals(-32,a.grid.getChildAt(0).getTop());
            assertEquals(anchor,a.shown.get(45).key);
        }finally{finish(a);}
    }
    @Test @Config(qualifiers="w363dp-h800dp-560dpi") public void viewerDateEditRestoresNeighborsAfterReload()throws Exception{
        Main a=gallery(0);
        try{
            ChangingProvider provider=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            provider.count=150;a.load();settle(a);layoutPhone(a);
            filterTab(a,"照片",150).performClick();layoutPhone(a);
            a.grid.setSelectionFromTop(21,-39);layoutPhone(a);
            assertEquals(21,a.grid.getFirstVisiblePosition());
            Media edited=a.shown.get(60),neighbor=a.shown.get(61);
            ((ViewGroup)a.grid.getChildAt(0)).getChildAt(0).performClick();assertTrue(a.showing);
            Editor editor=new Editor(a,Collections.singletonList(edited));editor.form();editor.save=2;editor.day=edited.date()+86400000L;
            editor.new Batch(editor.items,Collections.emptyMap(),true,false).start();
            settle(a);settle(a);a.scan.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();layoutPhone(a);
            assertFalse(a.showing);assertEquals(1,a.filter);assertEquals(edited.key,a.shown.get(0).key);
            assertEquals(23,a.grid.getFirstVisiblePosition());assertEquals(-39,a.grid.getChildAt(0).getTop());
            int[] first=(int[])a.grid.getAdapter().getItem(23);assertEquals(neighbor.key,a.shown.get(first[0]).key);
            provider.count+=3;a.load();settle(a);layoutPhone(a);
            first=(int[])a.grid.getAdapter().getItem(a.grid.getFirstVisiblePosition());
            assertEquals(neighbor.key,a.shown.get(first[0]).key);assertEquals(-39,a.grid.getChildAt(0).getTop());
        }finally{finish(a);}
    }
    @Test @Config(qualifiers="w363dp-h800dp-560dpi") public void albumBatchKeepsLocationEvenWhenWholeFirstRowMoves()throws Exception{
        Main a=gallery(0);
        try{
            ChangingProvider provider=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            provider.count=120;a.load();settle(a);a.navigate(1);a.album("旅行",a.library,Main.AlbumKind.FIXED);layoutPhone(a);
            a.grid.setSelectionFromTop(15,-42);layoutPhone(a);
            List<Media> picks=new ArrayList<>(a.shown.subList(42,45));String next=a.shown.get(45).key;
            for(Media m:picks)a.toggle(m);layoutPhone(a);
            Editor editor=new Editor(a,picks);editor.form();editor.save=2;editor.day=picks.get(0).date()-86400000L;
            editor.new Batch(picks,Collections.emptyMap(),true,false).start();settle(a);settle(a);layoutPhone(a);
            assertEquals(1,a.tab);assertEquals("旅行",a.category);assertTrue(a.selected.isEmpty());
            assertEquals(14,a.grid.getFirstVisiblePosition());assertEquals(-42,a.grid.getChildAt(0).getTop());
            assertEquals(next,a.shown.get(((int[])a.grid.getAdapter().getItem(15))[0]).key);
        }finally{finish(a);}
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
        View calendar=main.toolbar.getChildAt(main.toolbar.getChildCount()-4);
        assertEquals("跳转到日期",calendar.getContentDescription());
        assertTrue(calendar.getWidth()>=main.dp(44));assertTrue(byLabel(main.toolbar,"拾光").getWidth()>=main.dp(55));
        assertTrue(main.toolbar.getChildAt(main.toolbar.getChildCount()-1).getRight()<=main.toolbar.getWidth());
        assertTrue("Timeline must have space for photos",main.grid.getHeight()>main.root.getHeight()/2);
        assertTrue("Date and first photo row must be visible",main.grid.getChildCount()>=2);
        assertTrue("Bottom navigation must be on screen",main.nav.getBottom()<=main.root.getHeight()-main.root.getPaddingBottom());
        for(int i=0;i<main.grid.getCount();i++)assertNotNull(main.grid.getAdapter().getView(i,null,main.grid));
        main.toggle(m);assertEquals(1,main.selected.size());
        main.toggle(m);main.navigate(1);main.navigate(2);layoutPhone(main);
        assertTrue("Search icons must leave room to type",main.input.getWidth()>main.root.getWidth()/2);
        assertTrue(android.text.TextUtils.isEmpty(main.input.getHint()));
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

    private static View byLabel(View view,String label){
        if(view instanceof TextView&&label.contentEquals(((TextView)view).getText()))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View match=byLabel(group.getChildAt(i),label);
                if(match!=null)return match;
            }
        }
        return null;
    }
    @Test public void switchingFilterClearsHiddenSelectionsBeforeBuildingActions()throws Exception{
        Main a=gallery(0);
        try{
            ChangingProvider provider=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            provider.count=provider.videoCount=1;a.library=Media.list(a);
            Media photo=a.library.get(0),clip=a.library.get(1);assertTrue(clip.video);
            a.render();a.toggle(photo);
            filterTab(a,"视频",1).performClick();
            assertEquals(Collections.singletonList(clip),a.shown);assertTrue(a.selected.isEmpty());
            for(String action:new String[]{"回收站","分享","编辑信息","加入相册"})assertNull(byLabel(a.nav,action));
            // 切换后重新选择视频，只检查交给模拟系统的请求，不批准删除。
            a.toggle(clip);((View)byLabel(a.nav,"回收站").getParent()).performClick();settle(a);
            assertEquals(1,provider.trashRequest.getItemCount());assertEquals(clip.uri,provider.trashRequest.getItemAt(0).getUri());
        }finally{finish(a);}
    }
    @Test public void favoritesTrackChangesButSameNamedVirtualAlbumKeepsMembers()throws Exception{
        Main a=gallery(1);
        try{
            Media m=a.library.get(0);
            a.p.edit().putBoolean("fav:"+m.key,true).putStringSet("album:收藏",Collections.singleton(m.key)).apply();
            a.navigate(1);layoutPhone(a);((View)byLabel(a.root,"收藏  1").getParent()).performClick();
            a.viewer=new Viewer(a);a.viewer.show(m);
            ((View)byLabel(a.viewer.dock,"收藏").getParent()).performClick();
            a.viewer.close();assertFalse(a.fav(m));assertTrue(a.shown.isEmpty());
            a.onBackPressed();layoutPhone(a);((View)byLabel(a.root,"收藏  ·  1").getParent()).performClick();
            assertEquals(Collections.singletonList(m),a.shown);
        }finally{finish(a);}
    }
    @Test public void similarRefreshRebindsLiveItemsAndDropsMissingOrChangedResults()throws Exception{
        Main a=gallery(0);
        try{
            ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            p.count=3;a.onPause();a.onResume();settle(a);
            List<Media> old=a.library;Search answer=new Search(a,old);
            answer.hit(old.get(2),.97,"画面",0);answer.hit(old.get(1),.94,"画面",0);
            answer.related.put(old.get(0),new Search.Hit(.75,"可能相关",0));answer.expanded=true;
            a.showSimilar(answer);p.count=2;changed(a);
            assertSame(answer,a.similar);assertTrue(answer.expanded);assertTrue(answer.related.isEmpty());
            assertEquals(Arrays.asList(a.library.get(1),a.library.get(0)),a.shown);
            assertEquals(2,a.subset.size());assertFalse(a.hits.containsKey(old.get(2)));
            p.count=0;a.onPause();a.onResume();settle(a);
            assertTrue(a.library.isEmpty());assertTrue(a.shown.isEmpty());assertTrue(a.hits.isEmpty());
            assertTrue(a.subset.isEmpty());assertNull(a.grid);
        }finally{a.onPause();finish(a);}
    }
    @Test public void similarDropsReplacedMatchAndInvalidatesChangedExample()throws Exception{
        Main a=gallery(3);
        try{
            for(Media m:a.library){a.db.add(m,"visual",0,new byte[]{1,0},null);a.db.mark(m,"visual");}
            Search result=new Search(a,a.library);result.find("",a.library.get(0));assertEquals(2,result.matches.size());
            Media replacement=example(1);replacement.version++;
            result.refreshSimilar(Arrays.asList(a.library.get(0),replacement,a.library.get(2)));
            assertEquals(Collections.singletonList(a.library.get(2)),result.sorted());
            a.library.get(0).version++;result.refreshSimilar(a.library);
            assertTrue(result.matches.isEmpty());assertFalse(result.hint.isEmpty());
        }finally{finish(a);}
    }
    @Test public void restoreAllowsFeedbackButStillBlocksFramesFromEarlierIndexRun()throws Exception{
        Main a=gallery(0);
        try{
            ChangingProvider p=Robolectric.setupContentProvider(ChangingProvider.class,"media");
            p.deleted=true;a.recentlyDeleted();settle(a);Media trashed=a.shown.get(0);
            p.deleted=false;p.count=1;a.onActivityResult(47,Activity.RESULT_OK,null);settle(a);
            Media restored=a.library.get(0);assertEquals(trashed.key,restored.key);
            Search before=new Search(a,a.library);before.find("example",null);assertTrue(before.matches.containsKey(restored));
            a.db.vote(before.feedbackKey,restored,-1);
            Search after=new Search(a,a.library);after.find("example",null);
            assertEquals(Integer.valueOf(-1),after.votes.get(restored));assertTrue(after.matches.isEmpty());
            a.db.add(restored,"visual",0,new byte[]{1},null);a.db.mark(restored,"visual");
            assertNull(a.db.first(restored,"visual"));
        }finally{finish(a);}
    }
    @Test public void channelTextPreservesMediaWordsIncludingSuffixAndDatePrefix()throws Exception{
        Main a=gallery(2);
        try{
            Media shot=a.library.get(0),clip=a.library.get(1);clip.video=true;
            shot.time=new Search.Query("2025年7月").intent.from;
            a.db.add(shot,"ocr",0,null,"教学视频 证件照片 参考图片");a.db.mark(shot,"ocr");
            a.db.add(clip,"ocr",0,null,"教学资料 证件 参考");a.db.mark(clip,"ocr");
            a.db.add(clip,"voice",12000,null,"请发照片");a.db.mark(clip,"voice");
            for(String q:new String[]{"文字：教学视频","2025年 文字：教学视频","照片 文字：教学视频","截图：证件照片","ocr:参考图片","文字：视频"}){
                Search s=new Search(a,a.library);s.find(q,null);assertEquals(q,Collections.singletonList(shot),s.sorted());
            }
            Search voice=new Search(a,a.library);voice.find("对白：请发照片",null);
            assertEquals(Collections.singletonList(clip),voice.sorted());assertEquals(12000,voice.matches.get(clip).ms);
        }finally{finish(a);}
    }
    @Test public void localTagDoesNotConfirmAnImportDateButExplicitDateDoes()throws Exception{
        Main a=gallery(1);
        try{
            Media m=a.library.get(0);m.time=new Search.Query("2025年7月").intent.from;m.inferredDate=true;
            Editor e=new Editor(a,a.library);e.save=2;
            Editor.Batch tags=e.new Batch(a.library,Collections.singletonMap("tags","猫"),false,false);
            tags.write(0,true);assertTrue(tags.errors.isEmpty());assertFalse(m.meta.has("date"));
            Search uncertain=new Search(a,a.library);uncertain.find("2023年 猫",null);
            assertEquals(Collections.singletonList(m),uncertain.sortedRelated());
            e.day=m.time;Editor.Batch explicit=e.new Batch(a.library,Collections.emptyMap(),true,false);
            explicit.write(0,true);assertTrue(explicit.errors.isEmpty());assertEquals(m.time,m.meta.getLong("date"));
            Search wrongYear=new Search(a,a.library);wrongYear.find("2023年 猫",null);
            assertTrue(wrongYear.related.isEmpty());assertTrue(wrongYear.matches.isEmpty());
        }finally{finish(a);}
    }
}
