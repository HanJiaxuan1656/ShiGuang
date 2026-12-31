package cn.shiguang.gallery;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import android.Manifest;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import java.io.*;
import java.util.*;
import java.time.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowDialog;
import static org.junit.Assert.*;

/** 只操作测试数据库和自动生成的素材，不访问个人媒体。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w363dp-h800dp-420dpi")
public class FeaturesTest {
    Main a;
    @Before public void init(){
        a=Robolectric.buildActivity(Main.class).setup().get();
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO,Manifest.permission.ACCESS_MEDIA_LOCATION);
        a.loaded=true;
    }
    @After public void close()throws Exception{
        if(a.foreground)a.onPause();
        for(ExecutorService pool:Arrays.asList(a.io,a.scan,a.thumbs,a.searchThread)){pool.shutdown();assertTrue(pool.awaitTermination(15,TimeUnit.SECONDS));}
        if(Media.Store.instance!=null){Media.Store.instance.close();Media.Store.instance=null;}
    }
    Media make(boolean video){
        Media m=new Media();m.video=video;m.dir="Camera";m.name="photo"+a.library.size()+(video?".mp4":".jpg");
        m.uri=Uri.parse("content://media/external_primary/"+(video?"video":"images")+"/media/"+(7+a.library.size()));m.key=m.uri+"#1000";
        m.size=5000;m.w=1200;m.h=1600;m.version=111;m.mime=video?"video/mp4":"image/jpeg";
        m.time=LocalDate.of(2025,5,16).atTime(10,30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        a.library.add(m);return m;
    }
    void only(String text,Media... wanted)throws Exception{
        Search s=new Search(a,a.library);s.find(text,null);
        assertEquals(text,new HashSet<>(Arrays.asList(wanted)),s.matches.keySet());assertTrue(s.related.isEmpty());
    }
    @Test public void shootingWeekdayTimeAndOrientation()throws Exception{
        Media shot=make(false),film=make(true),other=make(false);
        shot.time=LocalDate.of(2025,5,17).atTime(21,30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        film.w=2200;other.inferredDate=true;other.time=shot.time;
        only("周末拍摄的照片",shot);only("晚上八点以后拍的照片",shot);
        only("横屏拍摄的视频",film);only("星期五拍摄的视频",film);
        only("2025年 周末 晚上八点以后 照片",shot);only("29点以后的照片");
    }
    @Test public void qualifiedWeekendsAndWeekdaysUseTheRequestedWeek()throws Exception{
        Media sat=make(false),sun=make(false),fri=make(false),thisSat=make(false);
        ZoneId zone=ZoneId.systemDefault();LocalDate today=LocalDate.now();
        LocalDate monday=today.minusDays(today.getDayOfWeek().getValue()-1).minusWeeks(1);
        sat.time=monday.plusDays(5).atStartOfDay(zone).toInstant().toEpochMilli();
        sun.time=monday.plusDays(6).atTime(23,59).atZone(zone).toInstant().toEpochMilli();
        fri.time=monday.plusDays(4).atStartOfDay(zone).toInstant().toEpochMilli();
        thisSat.time=monday.plusDays(12).atStartOfDay(zone).toInstant().toEpochMilli();
        only("上周末拍的照片",sat,sun);only("本周末的照片",thisSat);only("上星期五的照片",fri);
        only("上周日拍的照片",sun);only("上周的照片",sat,sun,fri);
        fri.added=sun.time;only("上周末保存的照片",fri);
    }
    @Test public void midnightIsNotNoonAndInvalidHoursDoNotBroadenResults()throws Exception{
        Media midnight=make(false),noon=make(false),night=make(false);
        LocalDate day=LocalDate.of(2025,5,16);ZoneId zone=ZoneId.systemDefault();
        midnight.time=day.atTime(0,20).atZone(zone).toInstant().toEpochMilli();
        noon.time=day.atTime(12,20).atZone(zone).toInstant().toEpochMilli();
        night.time=day.atTime(20,0).atZone(zone).toInstant().toEpochMilli();
        only("凌晨十二点拍的照片",midnight);only("晚上12点的照片",midnight);only("零点的照片",midnight);
        only("中午十二点的照片",noon);only("12点的照片",noon);only("晚上八点的照片",night);
        only("中午12点以前拍的照片",midnight);only("24点的照片");only("1.5点的照片");
    }
    @Test public void durationSizeStarsAndEmptyFields()throws Exception{
        Media big=make(false),small=make(false),video=make(true);
        video.duration=600001;big.size=104857601;small.size=104857600;
        small.meta.put("stars","4").put("tags","随手拍");
        only("超过十分钟的视频",video);only("大于100MB的照片",big);only("不超过100MB的照片",small);
        only("评分四星以上的照片",small);only("没有添加标签的照片",big);
        only("评分五星以上的照片");only("大于1GB的视频");
        video.duration=600000;only("超过十分钟的视频");
    }
    @Test public void weekdayAndHourCanReferToSaveTime()throws Exception{
        Media camera=make(false),download=make(false);
        long weekend=LocalDate.of(2025,5,17).atTime(20,15).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        download.added=weekend;camera.added=camera.time;camera.time=weekend;
        only("周末保存的照片",download);only("星期五收到的照片",camera);
        only("晚上八点以后下载的照片",download);only("周末拍摄的照片",camera);
        only("2025年 周末导入的照片",download);
        download.added=0;only("周末保存的照片");
    }
    @Test public void explicitDurationInMinutesDoesNotFilterByStarRating()throws Exception{
        Media shortFilm=make(true),longFilm=make(true);shortFilm.duration=60000;longFilm.duration=11*60000;
        shortFilm.meta.put("stars","5");longFilm.meta.put("stars","1");
        only("时长超过10分的视频",longFilm);only("时长1分的视频",shortFilm);
        only("评分5分的视频",shortFilm);only("评分1分的视频",longFilm);
    }
    @Test public void orNotModelAndIndexState()throws Exception{
        Media bj=make(false),ly=make(false),other=make(false);bj.meta.put("place","北京 · 西城");ly.meta.put("place","洛阳");
        other.meta.put("model","HONOR WIN");ly.dir="Screenshots";
        only("地点：北京|洛阳 类型：照片",bj,ly);
        only("北京或者洛阳拍的照片",bj,ly);only("2025年拍的照片，不要截图",bj,other);
        only("用HONOR WIN拍的照片",other);
        a.db.mark(ly,"visual");only("还没有分析过的照片",bj,other);
        ly.version++;only("还没有分析过的照片",bj,ly,other);
    }
    @Test public void literalTextCannotChangeFilters()throws Exception{
        Media m=make(false);m.dir="Screenshots";m.meta.put("tags","周末");
        a.db.add(m,"ocr",0,null,"评分四星以上的照片，不要截图");a.db.mark(m,"ocr");
        only("文字：评分四星以上的照片，不要截图",m);only("标签：周末",m);
        only("类型：截图 文字：不要截图",m);
    }
    @Test public void dateAndTypeDoNotConsumeLiteralChannelWords()throws Exception{
        Media shot=make(false),shorter=make(false),video=make(true),old=make(false);
        old.time=LocalDate.of(2024,5,16).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        for(Media m:a.library){a.db.add(m,"ocr",0,null,m==shorter?"教学":"教学视频");a.db.mark(m,"ocr");}
        a.db.add(video,"voice",12000,null,"请发照片");a.db.mark(video,"voice");
        for(String text:new String[]{"2025年 照片 文字：教学视频","照片 2025年 文字：教学视频","2025年照片 文字：教学视频","类型：照片 2025年 文字：教学视频"}){
            assertEquals("教学视频",new Search.Query(text).phrase);only(text,shot);
        }
        only("2025年文字：教学视频",shot,video);
        shot.dir="Screenshots";only("2025年 截图 文字：教学视频",shot);
        only("2025年 视频 对白：请发照片",video);
        assertEquals("视频 图片 视频",new Search.Query("2025年 照片 文字：视频 图片 视频").phrase);
    }
    @Test public void joinedDateAndChannelAfterFiltersKeepLiteralWords()throws Exception{
        Media shot=make(false),other=make(false),video=make(true);
        for(Media m:a.library){
            m.meta.put("tags","课程");m.added=m.time;
            a.db.add(m,"ocr",0,null,m==other?"教学":"教学视频");a.db.mark(m,"ocr");
        }
        a.db.add(video,"voice",5000,null,"请发照片");a.db.mark(video,"voice");
        only("类型：照片 2025年文字：教学视频",shot);only("标签：课程 2025年对白：请发照片",video);
        only("2025年保存的文字：教学视频",shot,video);only("2025年拍的文字：教学视频",shot,video);
    }
    @Test public void weekdayAndClockBeforeChannelDoNotEatTheEndOfTheLiteral()throws Exception{
        Media shot=make(false),shorter=make(false),movie=make(true),old=make(false);
        long sat=LocalDate.of(2025,5,17).atTime(21,30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        for(Media m:a.library){
            m.added=m==old?m.time:sat;
            a.db.add(m,"ocr",0,null,m==shorter?"教学":"教学视频");a.db.mark(m,"ocr");
        }
        a.db.add(movie,"voice",2500,null,"请发照片");a.db.mark(movie,"voice");
        only("周末保存的文字：教学视频",shot,movie);
        only("类型：照片 2025年周末晚上八点以后收到的文字：教学视频",shot);
        only("晚上八点后下载的对白：请发照片",movie);
        only("星期五拍的文字：教学视频",shot,movie,old);
        assertEquals("周末保存的教学视频",new Search.Query("文字：周末保存的教学视频").phrase);
    }
    @Test public void disabledHistoryNeverOffersLeftoverQueries(){
        a.p.edit().putBoolean("historyOn",false).putString("history","[\"上次搜索\"]").apply();
        assertTrue(new SearchShortcuts(a).history().isEmpty());
    }
    @Test public void switchingMotionPhotosDetachesBusyClipAndReleasesEachClipSeparately()throws Exception{
        Viewer viewer=new Viewer(a);
        File old=File.createTempFile("motion-old-",".mp4",a.getCacheDir());
        File next=File.createTempFile("motion-new-",".mp4",a.getCacheDir());
        try{
            int first=viewer.serial;
            viewer.setTemp(first,old);assertSame(old,viewer.useTemp(first));assertSame(old,viewer.useTemp(first));
            viewer.stop();assertTrue(old.exists());assertNull("不能把上一张的动态视频给下一张",viewer.useTemp(viewer.serial));
            viewer.setTemp(viewer.serial,next);
            File late=File.createTempFile("motion-late-",".mp4",a.getCacheDir());
            viewer.setTemp(first,late);assertFalse(late.exists());assertNull(viewer.useTemp(first));
            assertSame(next,viewer.useTemp(viewer.serial));
            viewer.releaseTemp(old);assertTrue(old.exists());viewer.releaseTemp(old);
            assertFalse(old.exists());assertTrue(next.exists());
            viewer.stop();assertTrue(next.exists());viewer.releaseTemp(next);assertFalse(next.exists());
        }finally{old.delete();next.delete();}
    }
    @Test public void historyIsExplicitBoundedAndDeduplicated(){
        SearchShortcuts h=new SearchShortcuts(a);h.submit("私密");assertTrue(h.history().isEmpty());
        a.p.edit().putBoolean("historyOn",true).apply();
        for(int i=0;i<30;i++)h.submit("旅行"+i);h.submit("旅行10");
        assertEquals("旅行10",h.history().get(0));assertEquals(24,h.history().size());assertFalse(h.history().contains("旅行0"));
    }
    @Test public void exactTagOperations(){
        assertEquals("家人 洛阳 旅行",Tags.apply("家人 洛阳",0,"","旅行,家人"));
        assertEquals("旅行团",Tags.apply("旅行 旅行团",1,"旅行",""));
        assertEquals("同学 猫",Tags.apply("猫咪 同学 猫猫",2,"猫咪,猫猫","猫"));
        assertEquals("猫咪",Tags.apply("猫咪",2,"猫","猫猫"));
        assertEquals("新",Tags.apply("旧",3,"","新"));
    }
    private void renameOneTag(boolean stale)throws Exception{
        Media x=make(false),y=make(false);
        x.meta.put("tags","旧");y.meta.put("tags","旧");
        a.p.edit().putString("tagGroup:旧","城市").putInt("tagColor:旧",Tags.shades[1])
                .putString("tagRecent","旧").apply();
        Ui.Sheet sheet=a.new Sheet("管理标签");sheet.open();
        new Tags(a).preview(sheet,Collections.singletonMap(x,"新"),2,"新","旧","新");
        if(stale)x.meta.put("tags","后来修改");
        org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        for(int i=0;i<3;i++){a.io.submit(()->{}).get();Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();}
        assertEquals(stale?"后来修改":"新",x.tags());assertEquals("旧",y.tags());
        assertEquals("城市",a.p.getString("tagGroup:旧",null));assertEquals(Tags.shades[1],a.p.getInt("tagColor:旧",0));
    }
    @Test public void partialRenameCopiesStyleAndKeepsOtherTagsIntact()throws Exception{
        renameOneTag(false);
        assertEquals("城市",a.p.getString("tagGroup:新",null));assertEquals(Tags.shades[1],a.p.getInt("tagColor:新",0));
    }
    @Test public void rejectedRenameDoesNotChangeStyleOrRecentTags()throws Exception{
        renameOneTag(true);
        assertFalse(a.p.contains("tagGroup:新"));assertFalse(a.p.contains("tagColor:新"));
        assertEquals("旧",a.p.getString("tagRecent",null));
    }
    @Test public void mergingTagsNeverOverwritesDestinationStyle()throws Exception{
        a.p.edit().putString("tagGroup:新","景点").putInt("tagColor:新",Tags.shades[2]).apply();
        renameOneTag(false);
        assertEquals("景点",a.p.getString("tagGroup:新",null));assertEquals(Tags.shades[2],a.p.getInt("tagColor:新",0));
    }
    @Test public void perFileLocalPlanPreservesOtherFields()throws Exception{
        Media x=make(false),y=make(false);x.meta.put("tags","家人").put("note","保留");y.meta.put("tags","同学");
        Editor e=new Editor(a,a.library);e.save=2;e.plannedTags=new LinkedHashMap<>();
        for(Media m:a.library)e.plannedTags.put(m,Tags.apply(m.tags(),0,"","旅行"));
        Editor.Batch b=e.new Batch(a.library,Collections.emptyMap(),false,false);
        b.write(0,true);b.write(1,true);
        assertTrue(b.errors.toString(),b.errors.isEmpty());assertEquals("家人 旅行",x.tags());assertEquals("同学 旅行",y.tags());
        assertEquals("保留",x.str("note"));assertFalse(Metadata.localChanges(x).has("note"));
    }
    @Test public void imageQueryUsesOnlyAllowedFreshCandidates(){
        Media x=make(false),y=make(false),stale=make(false),trash=make(false);byte[] v={100,0};
        for(Media m:a.library){a.db.add(m,"visual",0,v,null);a.db.mark(m,"visual");}
        stale.version++;trash.trashed=true;
        Search s=new Search(a,a.library);s.byPixels(x,VisualRank.image(v,null));assertEquals(Collections.singleton(y),s.matches.keySet());
        Search ext=new Search(a,a.library);ext.byPixels(null,VisualRank.image(v,null));assertEquals(2,ext.matches.size());
    }
    @Test public void shareAcceptsOnlyContentImages(){
        Uri uri=Uri.parse("content://photos.example/read/image");
        Intent intent=new Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM,uri);
        assertEquals(uri,ImageQuery.shared(intent));
        assertNull(ImageQuery.shared(intent.setType("video/mp4")));
        intent.setType("image/png");intent.putExtra(Intent.EXTRA_STREAM,Uri.parse("file:///data/example"));
        assertNull(ImageQuery.shared(intent));
        assertNull(ImageQuery.shared(intent.setAction(Intent.ACTION_VIEW)));
    }
    @Test public void cropAccountsForLetterboxingAndReverseDrag(){
        ImageQuery.Crop v=new ImageQuery.Crop(a,Bitmap.createBitmap(400,200,Bitmap.Config.ARGB_8888));
        FrameLayout root=new FrameLayout(a);root.addView(v);v.layout(0,0,200,200);
        v.onTouchEvent(MotionEvent.obtain(0,1,MotionEvent.ACTION_DOWN,150,125,0));
        v.onTouchEvent(MotionEvent.obtain(0,2,MotionEvent.ACTION_UP,50,75,0));
        assertEquals(new Rect(100,50,300,150),v.area());v.reset();assertEquals(new Rect(0,0,400,200),v.area());
    }
    @Test public void ocrOverlapKeepsDistinctLines(){
        ReadText.Page page=new ReadText.Page();
        page.add(new ReadText.Line(new Rect(0,100,100,120),"洛阳"));
        page.add(new ReadText.Line(new Rect(1,101,100,120),"洛阳"));
        page.add(new ReadText.Line(new Rect(0,20,100,42),"北京"));
        page.add(new ReadText.Line(new Rect(0,200,100,220),"洛阳"));
        assertEquals("北京\n洛阳\n洛阳",page.text());
        List<String> entities=ReadText.entities("取件码：6-13-93\n13800138000\nabc@example.com\nhttps://example.com");
        assertTrue(entities.toString(),entities.containsAll(Arrays.asList("6-13-93","13800138000","abc@example.com","https://example.com")));
    }
    @Test public void barcodeAndQrRoundTrips()throws Exception{
        for(BarcodeFormat type:new BarcodeFormat[]{BarcodeFormat.QR_CODE,BarcodeFormat.CODE_128}){
            BitMatrix b=new MultiFormatWriter().encode("SG-123456",type,360,240);
            int[] p=new int[360*240];for(int i=0;i<p.length;i++)p[i]=b.get(i%360,i/360)?Color.BLACK:Color.WHITE;
            assertEquals(type+"  SG-123456",ReadText.decode(p,360,240));
        }
    }
    @Test public void reviewCannotDiscardAnEntireGroup(){
        Media x=make(false),y=make(false);Cleanup scan=new Cleanup(a);
        scan.request(Arrays.asList(x,y),a.library,()->fail("不应删除整组"));assertFalse(a.p.contains(a.trashKey()));assertNull(ShadowDialog.getLatestDialog());
    }
    @Test public void foldingDoesNotAffectOtherFiltersAndRejectsChangedFiles(){
        Media x=make(false),y=make(false);a.cleanup=new Cleanup(a);a.fold=true;
        for(Media m:a.library){a.cleanup.versions.put(m.key,m.stamp());}
        List<String> common=Arrays.asList(x.key,y.key);
        for(String key:common)a.cleanup.stacks.put(key,common);
        a.navigate(0);assertEquals(1,a.shown.size());assertEquals(2,a.folded.get(x).size());
        a.filter=1;a.render();assertEquals(2,a.shown.size());
        y.version++;a.navigate(0);assertEquals(2,a.shown.size());
    }
    @Test public void compareSwitchesSidesAndStatus(){
        make(false);make(false);make(false);
        Compare c=new Compare(a,new Cleanup(a),a.library);c.open();
        c.step(0,1);assertEquals(2,c.index[0]);assertEquals(1,c.index[1]);
        c.state[2]=2;c.update();assertTrue(c.done.getText().toString().contains("1"));
        c.zoom=2;c.ty=9;c.sync();assertEquals(.5,c.ty,.001);c.d.dismiss();
    }
    @Test public void identicalStreamsGroupedAndStaleResultsRejected()throws Exception{
        BatchDateTest.Provider provider=Robolectric.setupContentProvider(BatchDateTest.Provider.class,"media");
        File sample=new File(System.getProperty("sample"));
        // 按视频路径读取，去重仅需文件内容，不依赖模拟器中图片解码器的实现。
        Media x=make(true),y=make(true),z=make(true);x.size=y.size=sample.length();z.size=99;
        provider.photos.put(7L,sample);provider.photos.put(8L,sample);
        Cleanup scan=new Cleanup(a);scan.original=true;scan.scan(new ProgressDialog(a));
        assertEquals(1,scan.exact.size());assertEquals(Arrays.asList(x,y),scan.exact.get(0));
        assertTrue(scan.valid(a.library));y.version++;assertFalse(scan.valid(a.library));
        assertTrue(provider.attempts.isEmpty());
    }
    @Test public void differentFramesAreNotFlaggedAsDuplicates(){
        Bitmap red=Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888),blue=Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888);
        red.eraseColor(Color.RED);blue.eraseColor(Color.BLUE);
        Cleanup.Print r=new Cleanup.Print(red),b=new Cleanup.Print(blue);
        assertEquals(2,r.match(r));assertEquals(0,r.match(b));
        Media x=make(false),y=make(false),z=make(false);y.size=200;
        Cleanup scan=new Cleanup(a);scan.prints.put(x,r);scan.prints.put(y,r);scan.prints.put(z,b);
        scan.group(a.library);assertEquals(1,scan.compressed.size());assertFalse(scan.stacks.containsKey(z.key));
    }
    @Test public void motionFiltersUseMovieDimensionsAndTimeBoundaries(){
        MotionTools.Track t=new MotionTools.Track();t.codec="video/hevc";t.ms=2000;t.shortEdge=1080;
        assertTrue(t.accepts(2,3,2));assertFalse(t.accepts(1,3,2));assertFalse(t.accepts(2,2,2));
        assertFalse(t.accepts(2,3,1));t.ms=4100;assertTrue(t.accepts(3,0,0));t.ms=0;assertFalse(t.accepts(1,0,0));
    }
    @Test public void gifFromTwoFramesIsReadable()throws Exception{
        String path="test-motion.mp4";
        org.robolectric.shadows.util.DataSource source=org.robolectric.shadows.util.DataSource.toDataSource(path);
        org.robolectric.shadows.ShadowMediaMetadataRetriever.addMetadata(path,android.media.MediaMetadataRetriever.METADATA_KEY_DURATION,"250");
        for(int i=0;i<2;i++){
            Bitmap b=Bitmap.createBitmap(48,36,Bitmap.Config.ARGB_8888);b.eraseColor(i==0?Color.RED:Color.BLUE);
            org.robolectric.shadows.ShadowMediaMetadataRetriever.addScaledFrame(source,i*125000L,360,360,b);
        }
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(android.media.MediaMetadataRetriever r=new android.media.MediaMetadataRetriever()){
            r.setDataSource(path);MotionTools.gif(r,out);
        }
        byte[] gif=out.toByteArray();assertEquals("GIF89a",new String(gif,0,6,"US-ASCII"));assertEquals(0x3b,gif[gif.length-1]);
        try(javax.imageio.stream.ImageInputStream stream=javax.imageio.ImageIO.createImageInputStream(new ByteArrayInputStream(gif))){
            javax.imageio.ImageReader reader=javax.imageio.ImageIO.getImageReaders(stream).next();
            reader.setInput(stream);assertEquals(2,reader.getNumImages(true));assertEquals(48,reader.getWidth(0));
            assertNotEquals(reader.read(0).getRGB(8,8),reader.read(1).getRGB(8,8));reader.dispose();
        }
    }
    @Test public void gifIsServedAsReadOnlyType(){
        ShareFiles provider=Robolectric.setupContentProvider(ShareFiles.class,"cn.shiguang.gallery.out");
        Uri good=Uri.parse("content://cn.shiguang.gallery.out/"+UUID.randomUUID()+".gif");
        assertEquals("image/gif",provider.getType(good));assertThrows(SecurityException.class,()->provider.openFile(good,"rw"));
        assertThrows(SecurityException.class,()->provider.getType(Uri.parse("content://cn.shiguang.gallery.out/private.gif")));
    }
    @Test public void modifiedTagsAbortOldPlan()throws Exception{
        Media m=make(false);m.meta.put("tags","刚更新的标签");
        Editor e=new Editor(a,a.library);e.save=2;e.previousTags=Collections.singletonMap(m,"旧值");
        e.plannedTags=Collections.singletonMap(m,"旧值 旅行");
        Editor.Batch batch=e.new Batch(a.library,Collections.emptyMap(),false,false);
        batch.write(0,true);
        assertEquals(1,batch.errors.size());assertEquals("刚更新的标签",m.tags());
    }
    @Test public void dynamicFilterAndTagSheetWorksAtPhoneWidth()throws Exception{
        Media m=make(false);m.meta.put("motion",500).put("tags","旅行").put("stamp",Metadata.stamp(m,true));
        a.navigate(1);a.album("动态",a.library,Main.AlbumKind.MOTION);a.options();
        Dialog d=ShadowDialog.getLatestDialog();
        assertNotNull(GalleryAuditTest.label(d.getWindow().getDecorView(),"动态片段筛选"));d.dismiss();
        new Tags(a).edit(a.library);d=ShadowDialog.getLatestDialog();
        TextView button=GalleryAuditTest.label(d.getWindow().getDecorView(),"预览修改");assertNotNull(button);assertTrue(d.isShowing());d.dismiss();
    }
    @Test public void ocrPreviewHighlightsAndRetainsSelectableText(){
        ReadText.Page page=new ReadText.Page();page.w=100;page.h=150;
        page.preview=Bitmap.createBitmap(page.w,page.h,Bitmap.Config.ARGB_8888);
        page.add(new ReadText.Line(new Rect(0,20,100,32),"旅行记录"));
        new ReadText(a).show(page,page.text(),"旅行");
        Dialog d=ShadowDialog.getLatestDialog();TextView t=GalleryAuditTest.label(d.getWindow().getDecorView(),"旅行记录");
        assertNotNull(t);assertTrue(t.isTextSelectable());
        assertEquals(1,((android.text.Spanned)t.getText()).getSpans(0,4,android.text.style.BackgroundColorSpan.class).length);d.dismiss();
    }
    @Test public void groupingByCaptureTimeDoesNotUseAnOldStackAfterRevocation(){
        Media x=make(false),y=make(false);
        Cleanup scan=new Cleanup(a);scan.versions.put(x.key,x.stamp());scan.versions.put(y.key,y.stamp());
        assertTrue(scan.valid(a.library));a.library.remove(y);assertFalse(scan.valid(a.library));
    }
    @Test public void entryPointsCanBeOpened()throws Exception{
        Media m=make(false);m.meta.put("tags","家人");a.navigate(1);
        assertNotNull(GalleryAuditTest.label(a.root,"标签管理"));new Tags(a).center();
        assertTrue(ShadowDialog.getLatestDialog().isShowing());ShadowDialog.getLatestDialog().dismiss();
        a.navigate(2);assertNotNull(GalleryAuditTest.label(a.root,"以图搜图"));a.navigate(3);
        assertNotNull(GalleryAuditTest.label(a.root,"空间清理与选片"));
        Viewer v=new Viewer(a);v.m=m;new MotionTools(v).open();
        assertNotNull(GalleryAuditTest.label(ShadowDialog.getLatestDialog().getWindow().getDecorView(),"逐帧选图"));
        ShadowDialog.getLatestDialog().dismiss();
    }

    @Test public void longExclusionVerbWinsUnlessInsideLiteralChannel()throws Exception{
        Media photo=make(false),shot=make(false);shot.dir="Screenshots";
        only("照片，排除掉截图",photo);only("照片，排除截图",photo);
        a.db.add(shot,"ocr",0,null,"排除掉截图");a.db.mark(shot,"ocr");only("文字：排除掉截图",shot);
    }
    @Test public void resultFilterHidesBothGroupsWithoutRequeryOrHiddenSelection()throws Exception{
        Media photo=make(false),shot=make(false),other=make(false);shot.dir=other.dir="Screenshots";
        a.navigate(2);Search s=new Search(a,a.library);s.hit(photo,2,"画面",0);s.hit(shot,1,"画面文字",0);
        s.related.put(other,new Search.Hit(.15,"可能相关",0));s.expanded=true;s.classifyScreenshots();a.displayResults(s);
        assertEquals(3,a.shown.size());a.toggle(shot);GalleryAuditTest.label(a.results,"排除截图").performClick();
        assertFalse(a.hideScreenshots);assertTrue(a.selected.contains(shot));a.toggle(shot);
        GalleryAuditTest.label(a.results,"排除截图").performClick();assertEquals(Collections.singletonList(photo),a.shown);
        assertEquals(Collections.singleton(photo),a.hits.keySet());assertEquals(2,s.matches.size());assertEquals(1,s.related.size());
        assertNull(GalleryAuditTest.label(a.results,"收起更多结果"));
        GalleryAuditTest.label(a.results,"显示截图").performClick();assertEquals(3,a.shown.size());assertSame(s,a.lastSearch);
        GalleryAuditTest.label(a.results,"排除截图").performClick();a.input.setText("其他查询");assertFalse(a.hideScreenshots);
    }
    @Test public void weakScreenshotIsNotLostOrPromotedAboveDirectHits()throws Exception{
        Media photo=make(false),shot=make(false);shot.dir="Screenshots";
        byte[] q={100,0,0},neutral={0,0,100},weak={17,99,0};VisualRank rank=new VisualRank(q,q,neutral);
        for(Media m:a.library){a.db.add(m,"visual",0,weak,null);a.db.mark(m,"visual");}
        for(String term:Arrays.asList("宠物","类型：截图 宠物")){
            Search s=new Search(a,a.library);Search.Query query=new Search.Query(term);s.keywords(query);
            try(android.database.Cursor rows=a.db.visualRows()){
                assertTrue(rows.moveToFirst());s.visual(query,null,rank,rows);
            }
            if(term.equals("宠物")){
                assertEquals(Collections.singletonList(photo),s.sorted());assertEquals(Collections.singletonList(shot),s.sortedRelated());
            }else assertEquals(Collections.singletonList(shot),s.sorted());
        }
    }
    @Test public void contrastRequiresCohesiveExamplesAndNonUniformBackground(){
        byte[] yes={100,0},no={0,100};List<byte[]> leaders=Collections.nCopies(48,yes);
        List<byte[]> pool=new ArrayList<>(leaders);pool.addAll(Collections.nCopies(512-48,no));
        assertNull(VisualRank.Contrast.create(leaders,Collections.nCopies(512,yes)));
        assertNull(VisualRank.Contrast.create(leaders.subList(0,47),pool));
        VisualRank.Contrast contrast=VisualRank.Contrast.create(leaders,pool);assertNotNull(contrast);
        assertTrue(contrast.adjustment(yes)>0);assertTrue(contrast.adjustment(no)<0);
        assertTrue(contrast.adjustment(yes)<=.016);assertEquals(0,contrast.adjustment(new byte[]{1}),0);
        double[] scores=new double[512];Arrays.fill(scores,.1);Arrays.fill(scores,460,512,.20);
        VisualRank.Refine image=new VisualRank.Refine(new VisualRank.Cutoffs(scores,true),leaders,pool);
        assertEquals(0,image.adjustment(yes),0);
    }
    @Test public void naturalFilterEdgeCasesAndSubfolderScreenshots()throws Exception{
        assertEquals(250,NaturalFilters.number("二百五"),0);
        assertEquals(120,NaturalFilters.number("一百二"),0);
        assertEquals(102,NaturalFilters.number("一百零二"),0);
        Media lateMorning=make(false),night=make(false),subShot=make(false);
        LocalDate day=LocalDate.of(2025,5,16);ZoneId zone=ZoneId.systemDefault();
        lateMorning.time=day.atTime(11,15).atZone(zone).toInstant().toEpochMilli();
        night.time=day.atTime(23,15).atZone(zone).toInstant().toEpochMilli();
        lateMorning.meta.put("tags","猫").put("stars","4");
        subShot.dir="Sub";subShot.relativePath="Pictures/Screenshots/Sub/";
        assertTrue(SearchFilters.screenshot(subShot));
        only("中午11点的照片",lateMorning);
        only("晚上12点以前拍的照片",lateMorning,night,subShot);
        only("2025年照片，不要猫的",night,subShot);
        only("大于四星以下的照片");
        Search.Query conflict=new Search.Query("大于四星以下的照片");
        assertTrue(conflict.filters.natural.invalid);
    }
    @Test public void searchChannelAndScoreEdgeCases()throws Exception{
        Search.Query mixed=new Search.Query("旅游 文字：门票");
        assertEquals("ocr",mixed.intent.channel);
        assertTrue(mixed.terms.contains("旅游")&&mixed.terms.contains("门票"));
        assertFalse(mixed.terms.contains("文字"));
        Search.Query sub=new Search.Query("字幕：出发");
        assertEquals("text",sub.intent.channel);
        Search.Query exam=new Search.Query("100分");
        assertFalse(exam.filters.invalid);
        assertTrue(exam.terms.contains("100分"));
        Search.Query clock=new Search.Query("8点5分");
        assertFalse(clock.filters.invalid);
        Search.Query excl=new Search.Query("不要截图的猫");
        assertEquals(Collections.singletonList("截图"),excl.filters.natural.exclusions);
        assertEquals(Collections.singletonList("猫"),excl.terms);
        Search.Query combo=new Search.Query("收藏的 去年保存的截图");
        assertTrue(combo.filters.types.contains("收藏"));
        assertTrue(combo.filters.saved);
        assertTrue(combo.filters.onlyScreenshots());
        Search.Query both=new Search.Query("今年的照片和视频");
        assertTrue(both.photos&&both.videos&&both.terms.isEmpty());
        Search.Query place=new Search.Query("在海边拍的照片");
        assertFalse(place.intent.knownPlace);
        assertEquals("34.619000,112.454000",String.format(Locale.ROOT,"%.6f,%.6f",Metadata.coords("34.619，112.454")[0],Metadata.coords("34.619，112.454")[1]));
        Media rotated=new Media();rotated.w=4000;rotated.h=3000;rotated.orientation=90;
        assertEquals(3000,rotated.displayWidth());assertEquals(4000,rotated.displayHeight());
        // 回归测试：分钟精确比较、8点半、泛指“手机”不误匹配设备型号、文字渠道后显式字段不被吞掉。
        Media m810=make(false),m830=make(false),m845=make(false);
        LocalDate d=LocalDate.of(2025,6,1);ZoneId z=ZoneId.systemDefault();
        m810.time=d.atTime(8,10).atZone(z).toInstant().toEpochMilli();
        m830.time=d.atTime(8,30).atZone(z).toInstant().toEpochMilli();
        m845.time=d.atTime(8,45).atZone(z).toInstant().toEpochMilli();
        Search.Query after830=new Search.Query("8点30分以后拍的照片");
        Search.Query before830=new Search.Query("8点半以前拍的照片");
        assertFalse(after830.filters.invalid);assertFalse(before830.filters.invalid);
        Map<String,Media> p1=new LinkedHashMap<>();p1.put(m810.key,m810);p1.put(m830.key,m830);p1.put(m845.key,m845);
        after830.filters.narrow(a,p1);
        assertEquals(2,p1.size());assertFalse(p1.containsKey(m810.key));
        Map<String,Media> p2=new LinkedHashMap<>();p2.put(m810.key,m810);p2.put(m830.key,m830);p2.put(m845.key,m845);
        before830.filters.narrow(a,p2);
        assertEquals(1,p2.size());assertTrue(p2.containsKey(m810.key));
        Search.Query phoneQ=new Search.Query("用手机拍的猫");
        assertTrue(phoneQ.filters.natural.tests.isEmpty());
        Search.Query trail=new Search.Query("文字：取件码 标签：快递");
        assertEquals("ocr",trail.intent.channel);
        assertEquals("取件码",trail.intent.content);
        assertTrue(trail.filters.tags.contains("快递"));
        Search.Query beach=new Search.Query("在海边玩");
        assertTrue(beach.intent.place.isEmpty());
    }
}
