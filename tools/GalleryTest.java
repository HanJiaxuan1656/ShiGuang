package cn.shiguang.gallery;

import android.app.*;
import android.content.*;
import android.view.*;
import android.widget.*;
import android.net.Uri;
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
        assertEquals("0.2.1",Updates.current(screen));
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
