package cn.shiguang.gallery;

import android.app.*;
import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.*;
import androidx.exifinterface.media.ExifInterface;
import java.io.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,shadows=PhotoDateTest.Scanner.class)
public class BatchDateTest {
    private Main main;
    private Provider provider;
    private final List<Media> items=new ArrayList<>();
    private final List<File> files=new ArrayList<>();
    private static final long START=1737849903000L;

    public static class Provider extends GalleryTest.GalleryProvider {
        final Map<Long,File> photos=new HashMap<>();
        final List<Uri> requested=new ArrayList<>();
        final Set<Long> denyWrites=new HashSet<>(),replaced=new HashSet<>(),failReadback=new HashSet<>();
        final Map<Long,Integer> attempts=new HashMap<>();
        int delayed;
        private File at(Uri uri){return photos.get(ContentUris.parseId(uri));}
        @Override public Bundle call(String method,String arg,Bundle extras){
            if(!"create_write_request".equals(method))return super.call(method,arg,extras);
            ClipData batch=extras.getParcelable("clip_data");
            for(int i=0;i<batch.getItemCount();i++)requested.add(batch.getItemAt(i).getUri());
            Bundle b=new Bundle();
            b.putParcelable("result",PendingIntent.getActivity(getContext(),0,
                    new Intent(getContext(),Main.class),PendingIntent.FLAG_IMMUTABLE));
            return b;
        }
        @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
            Long id=ContentUris.parseId(uri);
            if(mode.contains("w")){
                attempts.put(id,attempts.getOrDefault(id,0)+1);
                if(denyWrites.contains(id))throw new SecurityException("write denied");
            }else if(attempts.containsKey(id)&&failReadback.remove(id)){
                throw new FileNotFoundException("readback unavailable");
            }
            return ParcelFileDescriptor.open(at(uri),ParcelFileDescriptor.parseMode(mode));
        }
        @Override public Cursor query(Uri uri,String[] fields,Bundle args,CancellationSignal signal){
            if(fields.length==7)return query(uri,fields,null,null,null);
            return super.query(uri,fields,args,signal);
        }
        @Override public Cursor query(Uri uri,String[] fields,String filter,String[] args,String order){
            if(fields.length==7){
                long id=ContentUris.parseId(uri);
                MatrixCursor row=new MatrixCursor(fields);
                row.addRow(new Object[]{id,replaced.contains(id)?2000:1000,"IMG_"+(id-7)+".jpg",
                        "image/jpeg",at(uri).length(),delayed-->0?1:0,0});
                return row;
            }
            if(fields.length==4){
                photo=at(uri);
                try{date=Metadata.captureTime(new ExifInterface(photo));}
                catch(IOException e){throw new AssertionError(e);}
            }
            return super.query(uri,fields,filter,args,order);
        }
    }

    @Before public void setup(){
        main=Robolectric.buildActivity(Main.class).setup().get();
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
                android.Manifest.permission.READ_MEDIA_IMAGES,android.Manifest.permission.ACCESS_MEDIA_LOCATION);
        main.loaded=true;
        provider=Robolectric.setupContentProvider(Provider.class,"media");
    }
    @After public void close()throws Exception{
        for(java.util.concurrent.ExecutorService pool:Arrays.asList(main.scan,main.io,main.thumbs,main.searchThread)){
            pool.shutdown();assertTrue(pool.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS));
        }
        if(Media.Store.instance!=null){Media.Store.instance.close();Media.Store.instance=null;}
        for(File f:files)f.delete();
    }
    private void select(int count)throws Exception{
        for(int i=0;i<count;i++){
            File f=File.createTempFile("sg-batch-", ".jpg");files.add(f);
            try(InputStream in=new FileInputStream(System.getProperty("sample"));OutputStream out=new FileOutputStream(f)){
                Metadata.copy(in,out);
            }
            ExifInterface e=new ExifInterface(f);
            e.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,Media.fmt(START+i*2000,"yyyy:MM:dd HH:mm:ss"));
            e.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL,null);
            e.setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,null);e.saveAttributes();
            Media m=new Media();m.name="IMG_"+i+".jpg";m.mime="image/jpeg";m.dir="Camera";m.size=f.length();
            m.time=Metadata.captureTime(new ExifInterface(f));m.uri=Uri.parse("content://media/external_primary/images/media/"+(7+i));m.key=m.uri+"#1000";
            provider.photos.put(7L+i,f);
            m.version=f.lastModified()/1000;m.meta=Metadata.scan(main,m,true);
            items.add(m);
        }
    }
    private long[] save()throws Exception{return save(false);}
    private long[] save(boolean uniform)throws Exception{
        Editor editor=new Editor(main,items);
        editor.form();editor.day=START-86400000L;
        if(uniform)editor.hour=editor.day;else editor.step=3;
        long[] expected=new long[items.size()];
        for(int i=0;i<items.size();i++)expected[i]=editor.dateFor(items.get(i),i);
        editor.preview();
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();assertNotNull(main.afterWrite);
        assertEquals(items.size(),provider.requested.size());
        for(int i=0;i<items.size();i++)assertEquals(items.get(i).uri,provider.requested.get(i));
        approve();
        return expected;
    }
    private void approve()throws Exception{
        main.onActivityResult(44,Activity.RESULT_OK,null);
        for(int i=0;i<2;i++){main.io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();}
    }
    private void verify(long[] expected)throws Exception{
        for(int i=0;i<items.size();i++){
            Media m=items.get(i);
            assertEquals(m.name,expected[i],PhotoDates.fileCapture(main,m));
            assertEquals(m.name,expected[i],files.get(i).lastModified());
            assertEquals(m.name,expected[i],main.db.allMeta().get(m.key).getLong("date"));
        }
    }
    @Test public void twoPhotos()throws Exception{select(2);verify(save(true));}
    @Test public void threePhotos()throws Exception{select(3);verify(save());}
    @Test public void threeCameraPhotosWithGainMapsAtSameTime()throws Exception{
        String dir=System.getProperty("date.samples");
        Assume.assumeTrue(dir!=null);select(3);
        for(int i=1;i<=2;i++){
            File source=new File(dir,i==1?"apple_gainmap_old.jpg":"apple_gainmap_new.jpg");
            try(InputStream in=new FileInputStream(source);OutputStream out=new FileOutputStream(files.get(i))){
                Metadata.copy(in,out);
            }
        }
        long[] result=save(true);verify(result);
        assertEquals(result[0],result[1]);assertEquals(result[0],result[2]);
        for(int i=1;i<=2;i++)assertTrue(JpegTime.inspect(files.get(i)).protectedImage);
    }
    @Test public void cameraFinishesAfterSelection()throws Exception{
        select(3);
        provider.delayed=1;
        for(int i=1;i<items.size();i++)items.get(i).size-=100;
        verify(save());
    }
    @Test public void changedIdentityIsNotOverwrittenAndNextPhotoStillSaves()throws Exception{
        select(3);
        items.get(1).size-=1;provider.replaced.add(8L);
        long[] expected=save();
        assertFalse(provider.attempts.containsKey(8L));
        assertEquals(items.get(1).time,PhotoDates.fileCapture(main,items.get(1)));
        assertEquals(expected[2],PhotoDates.fileCapture(main,items.get(2)));
        AlertDialog report=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(Shadows.shadowOf(report).getMessage().toString().contains("IMG_1.jpg"));
    }
    @Test public void failureAfterOpenRestoresOnlyThatOriginalAndContinues()throws Exception{
        select(3);
        String old=Metadata.hash(new FileInputStream(files.get(1)));
        provider.failReadback.add(8L);
        long[] expected=save();
        assertEquals(old,Metadata.hash(new FileInputStream(files.get(1))));
        assertEquals(Integer.valueOf(2),provider.attempts.get(8L));
        for(int i:new int[]{0,2}){
            assertEquals(expected[i],PhotoDates.fileCapture(main,items.get(i)));
            assertEquals(Integer.valueOf(1),provider.attempts.get(7L+i));
        }
        assertEquals(3,provider.requested.size());
    }
    @Test public void onlyDeniedPhotosAreRetriedWithTheirOriginalTimeSlots()throws Exception{
        select(3);provider.denyWrites.addAll(Arrays.asList(8L,9L));
        long[] expected=save();
        for(long id:new long[]{7,8,9})assertEquals(Integer.valueOf(1),provider.attempts.get(id));
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        for(int i=1;i<3;i++){
            assertNotNull(main.afterWrite);assertEquals(3+i,provider.requested.size());
            assertEquals(items.get(i).uri,provider.requested.get(2+i));
            provider.denyWrites.remove(7L+i);approve();
        }
        verify(expected);assertEquals(Integer.valueOf(1),provider.attempts.get(7L));
        assertEquals(Integer.valueOf(2),provider.attempts.get(8L));
        assertEquals(Integer.valueOf(2),provider.attempts.get(9L));
    }
    @Test public void cancelRetryDoesNotTouchDeniedOriginal()throws Exception{
        select(2);provider.denyWrites.add(8L);long[] expected=save();
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        main.onActivityResult(44,Activity.RESULT_CANCELED,null);
        main.io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(expected[0],PhotoDates.fileCapture(main,items.get(0)));
        assertEquals(items.get(1).time,PhotoDates.fileCapture(main,items.get(1)));
        assertEquals(Integer.valueOf(1),provider.attempts.get(8L));
    }
}
