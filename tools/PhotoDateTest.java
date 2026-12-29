package cn.shiguang.gallery;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import androidx.exifinterface.media.ExifInterface;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class PhotoDateTest {
    private static final long TARGET=1798249962773L;
    private static final String[] TIMES={ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED,ExifInterface.TAG_DATETIME};
    private final TimeZone original=TimeZone.getDefault();
    @Before public void localTime(){TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));}
    @After public void restore(){
        TimeZone.setDefault(original);
        if(Media.Store.instance!=null){Media.Store.instance.close();Media.Store.instance=null;}
    }
    private Media image(){
        Media m=new Media();m.key="image";m.mime="image/jpeg";
        m.uri=Uri.parse("content://media/external_primary/images/media/7");return m;
    }
    private static File temp()throws IOException{return File.createTempFile("photo-time-", ".jpg");}
    private static JSONObject date()throws Exception{return new JSONObject().put("tags","").put("date",TARGET);}
    private static File source()throws Exception{
        File copy=temp();
        try(FileInputStream in=new FileInputStream(System.getProperty("sample"));FileOutputStream out=new FileOutputStream(copy)){
            Metadata.copy(in,out);
        }
        return copy;
    }
    private static File markMpf(File photo)throws IOException{
        File f=temp();
        try(FileInputStream in=new FileInputStream(photo);FileOutputStream out=new FileOutputStream(f)){
            out.write(in.read());out.write(in.read());
            out.write(new byte[]{-1,-30,0,6,'M','P','F',0});
            Metadata.copy(in,out);
        }
        return f;
    }
    private static void verifyPatch(File original)throws Exception{
        byte[] before=Files.readAllBytes(original.toPath());
        ExifInterface exif=new ExifInterface(original);
        assertTrue(JpegTime.inspect(original).protectedImage);
        BitSet allowed=new BitSet();
        for(String tag:new String[]{"DateTimeOriginal","DateTimeDigitized","DateTime","OffsetTimeOriginal",
                "OffsetTimeDigitized","OffsetTime","SubSecTimeOriginal","SubSecTimeDigitized","SubSecTime"}){
            long[] range=exif.getAttributeRange(tag);
            if(range!=null&&range[0]>=0)allowed.set((int)range[0],(int)(range[0]+range[1]));
        }
        File staged=temp();
        Media item=new Media();item.mime="image/jpeg";
        assertTrue(Metadata.prepare(original,staged,item,date(),Metadata.DateWrite.ONLY));
        byte[] after=Files.readAllBytes(staged.toPath());
        assertEquals(before.length,after.length);
        int changed=0;
        for(int i=0;i<before.length;i++)if(before[i]!=after[i]){
            assertTrue("Unexpected change at "+i,allowed.get(i));changed++;
        }
        assertTrue(changed>0);
        assertArrayEquals(before,Files.readAllBytes(original.toPath()));
        ExifInterface result=new ExifInterface(staged);
        for(String tag:TIMES)if(result.getAttribute(tag)!=null)
            assertEquals("2026:12:26 09:52:42",result.getAttribute(tag));
        assertTrue(PhotoDates.sameSecond(Metadata.captureTime(result),TARGET));
        assertTrue(JpegTime.inspect(staged).protectedImage);
    }
    @Test public void actualGainMapFixtures()throws Exception{
        // Optional libultrahdr fixtures in tests/data. Never ship the photos with the APK.
        String dir=System.getProperty("date.samples");
        Assume.assumeTrue(dir!=null);
        for(String name:new String[]{"apple_gainmap_old.jpg","apple_gainmap_new.jpg"})
            verifyPatch(new File(dir,name));
    }
    @Test public void offsetsAndAuxiliaryPayloadStayIntact()throws Exception{
        File file=source();
        ExifInterface e=new ExifInterface(file);
        for(String tag:TIMES)e.setAttribute(tag,"2020:03:04 01:02:03");
        e.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL,"-03:00");
        e.setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,"85741");
        e.saveAttributes();
        File mpf=markMpf(file);
        try(FileOutputStream out=new FileOutputStream(mpf,true)){out.write(new byte[]{-1,-40,1,2,3,-1,-39});}
        verifyPatch(mpf);
    }
    @Test public void noOriginalTimeOrMixedEditsCannotOverwriteSpecialImage()throws Exception{
        File file=source();ExifInterface e=new ExifInterface(file);
        e.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,null);e.saveAttributes();
        File mpf=markMpf(file);byte[] before=Files.readAllBytes(mpf.toPath());
        for(Metadata.DateWrite mode:Metadata.DateWrite.values()){
            assertThrows(IOException.class,()->Metadata.prepare(mpf,temp(),image(),date(),mode));
        }
        assertArrayEquals(before,Files.readAllBytes(mpf.toPath()));
    }
    @Test public void unrelatedBytesOutsideJpegHeaderAreNotMpf()throws Exception{
        File f=source();
        try(FileOutputStream out=new FileOutputStream(f,true)){out.write(new byte[]{'M','P','F',0});}
        assertFalse(JpegTime.inspect(f).protectedImage);
        File bad=temp();
        Files.write(bad.toPath(),new byte[]{-1,-40,-1,-31,1,0,42});
        assertThrows(IOException.class,()->JpegTime.inspect(bad));
    }
    @Test public void explicitDateRepairsConflictingSecondaryTimestamps()throws Exception{
        File f=source(),staged=temp();
        ExifInterface e=new ExifInterface(f);
        e.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,"2026:12:26 09:52:42");
        e.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL,"+08:00");
        e.setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,"773");
        e.setAttribute(ExifInterface.TAG_DATETIME,"2010:01:01 00:00:00");
        e.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED,"2012:01:01 00:00:00");e.saveAttributes();
        assertEquals(Long.valueOf(TARGET),Metadata.captureTime(new ExifInterface(f)));
        assertFalse(Metadata.prepare(f,staged,image(),date(),Metadata.DateWrite.ONLY));
        ExifInterface output=new ExifInterface(staged);
        for(String tag:TIMES)assertEquals("2026:12:26 09:52:42",output.getAttribute(tag));
    }

    @Implements(MediaScannerConnection.class)
    public static class Scanner {
        static final List<Long> observed=new ArrayList<>();
        @Implementation public static void scanFile(Context ctx,String[] paths,String[] mime,
                MediaScannerConnection.OnScanCompletedListener callback){
            observed.add(new File(paths[0]).lastModified());
            callback.onScanCompleted(paths[0],Uri.parse("content://media/external_primary/file/7"));
        }
    }
    @Test @Config(shadows=Scanner.class) public void forceReadOfAlreadyPublishedPhotoWithoutChangingFile()throws Exception{
        Context ctx=RuntimeEnvironment.getApplication();
        GalleryTest.GalleryProvider provider=Robolectric.setupContentProvider(GalleryTest.GalleryProvider.class,"media");
        Media item=image();
        File original=source(),saved=provider.photo=temp();
        Metadata.prepare(original,saved,item,date(),Metadata.DateWrite.ONLY);
        assertTrue(saved.setLastModified(TARGET));
        long modified=saved.lastModified();
        byte[] before=Files.readAllBytes(saved.toPath());
        provider.date=TARGET-86400000L;
        PhotoDates stale=PhotoDates.read(ctx,item.uri);
        String details=stale.detailsWithFile(ctx,item);
        assertTrue(details.contains("原图拍摄时间    "+PhotoDates.format(TARGET)));
        assertTrue(details.contains("系统拍摄时间    "+PhotoDates.format(provider.date)));
        // 模拟按路径扫描没有变化，直到系统收到对已发布单项的更新才重新读取拍摄日期。
        provider.scannedDate=TARGET;
        PhotoDates result=PhotoDates.sync(ctx,item.uri,item.mime,TARGET,null);
        assertEquals(1,provider.refreshes);assertEquals("",result.warning(TARGET,TARGET));
        assertEquals(stale.added,result.added);assertEquals(modified,saved.lastModified());
        assertArrayEquals(before,Files.readAllBytes(saved.toPath()));
        PhotoDates.afterWrite(ctx,item.uri,item.mime,TARGET,null,false);
        assertEquals("普通标签修改不重新发布",1,provider.refreshes);
    }
    @Test @Config(shadows=Scanner.class) public void deniedRowRefreshStillScansAndReportsStaleTime()throws Exception{
        Context ctx=RuntimeEnvironment.getApplication();
        GalleryTest.GalleryProvider provider=Robolectric.setupContentProvider(GalleryTest.GalleryProvider.class,"media");
        provider.photo=source();provider.denyRefresh=true;provider.scannedDate=TARGET;
        Media item=image();Scanner.observed.clear();
        PhotoDates result=PhotoDates.afterWrite(ctx,item.uri,item.mime,TARGET,TARGET,true);
        assertEquals(1,provider.refreshes);assertEquals(2,Scanner.observed.size());
        assertTrue(result.warning(TARGET,TARGET).contains("系统拍摄时间仍为"));
        assertTrue(PhotoDates.sameSecond(result.modified,TARGET));
    }
    @Test @Config(shadows=Scanner.class) public void scannerSeesSaveThenCaptureTimeAndCanRefreshWithoutRewriting()throws Exception{
        Context ctx=RuntimeEnvironment.getApplication();
        GalleryTest.GalleryProvider provider=Robolectric.setupContentProvider(GalleryTest.GalleryProvider.class,"media");
        File f=provider.photo=source();Media m=image();m.key=m.uri+"#1000";m.name="0.jpg";m.size=f.length();
        provider.date=TARGET;
        Metadata.edit(ctx,m,date(),false,Metadata.DateWrite.ONLY);
        long written=f.lastModified();
        byte[] saved=Files.readAllBytes(f.toPath());Scanner.observed.clear();
        PhotoDates compatible=PhotoDates.afterWrite(ctx,m.uri,m.mime,TARGET,null,true);
        assertEquals(Collections.singletonList(written),Scanner.observed);
        assertEquals("",compatible.warning(TARGET,null));
        assertEquals(written,f.lastModified());
        assertEquals(TARGET,PhotoDates.fileCapture(ctx,m));Scanner.observed.clear();
        PhotoDates result=PhotoDates.afterWrite(ctx,m.uri,m.mime,TARGET,TARGET,true);
        assertEquals(Arrays.asList(written,TARGET),Scanner.observed);
        assertEquals(2,provider.refreshes);
        assertEquals("",result.warning(TARGET,TARGET));
        long later=TARGET+86400000L;
        PhotoDates refreshed=PhotoDates.sync(ctx,m.uri,m.mime,TARGET,later);
        assertTrue(PhotoDates.sameSecond(refreshed.modified,later));
        assertEquals(result.taken,refreshed.taken);assertEquals(result.added,refreshed.added);
        assertArrayEquals(saved,Files.readAllBytes(f.toPath()));
    }
    @Test public void xmpDatesStayInSyncAndSafeRelativePathFiltersUnsafeFolders()throws Exception{
        String xmp="<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"+
                "<rdf:Description xmp:CreateDate=\"2020-01-02T03:04:05\" photoshop:DateCreated=\"2020-01-02T03:04:05+08:00\">"+
                "<exif:DateTimeOriginal>2020-01-02T03:04:05Z</exif:DateTimeOriginal></rdf:Description></rdf:RDF></x:xmpmeta>";
        String updated=new String(Metadata.syncXmpDates(xmp.getBytes(java.nio.charset.StandardCharsets.UTF_8),TARGET),java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(updated.contains("xmp:CreateDate=\"2026-12-26T09:52:42.773+08:00\""));
        assertTrue(updated.contains("photoshop:DateCreated=\"2026-12-26T09:52:42.773+08:00\""));
        assertTrue(updated.contains("<exif:DateTimeOriginal>2026-12-26T09:52:42.773+08:00</exif:DateTimeOriginal>"));
        Media m=image();m.relativePath="DCIM/Camera/";assertEquals("DCIM/Camera/",Metadata.safeRelativePath(m));
        m.relativePath="Pictures/Screenshots/";assertEquals("Pictures/Screenshots/",Metadata.safeRelativePath(m));
        m.relativePath="DCIM/.hidden/";assertEquals("DCIM/拾光/",Metadata.safeRelativePath(m));
        m.relativePath="Download/Photos/";assertEquals("DCIM/拾光/",Metadata.safeRelativePath(m));
        m.video=true;m.relativePath="Movies/Camera/";assertEquals("Movies/Camera/",Metadata.safeRelativePath(m));
    }
}
