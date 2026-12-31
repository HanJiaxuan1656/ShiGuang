package cn.shiguang.gallery;

import android.app.*;
import android.content.*;
import android.database.*;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.*;
import androidx.exifinterface.media.ExifInterface;
import org.json.JSONObject;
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
        // 789 仅指本次另存的新行，和原片使用不同文件；发布失败只能清理该行。
        final Uri copyUri=Uri.parse("content://media/external_primary/images/media/789");
        boolean rejectPublication,pending,cleaned,damageCopy,showLibrary,hideCopy,failPublishedQuery;
        boolean latePublishError,duplicateSource;
        Runnable onOriginalWrite;
        String copyMime,copyName;
        @Override public Uri insert(Uri uri,ContentValues values){
            assertTrue(photos.containsKey(789L));assertEquals(1,(int)values.getAsInteger("is_pending"));
            copyMime=values.getAsString("mime_type");copyName=values.getAsString("_display_name");
            pending=true;return copyUri;
        }
        @Override public int update(Uri uri,ContentValues values,String where,String[] args){
            if(!copyUri.equals(uri)||where!=null)return super.update(uri,values,where,args);
            assertTrue(pending);assertEquals(0,(int)values.getAsInteger("is_pending"));
            if(rejectPublication)return 0;
            pending=false;
            if(latePublishError)throw new IllegalStateException("已发布但系统回执丢失");
            return 1;
        }
        @Override public int delete(Uri uri,String where,String[] args){
            assertEquals(copyUri,uri);assertTrue(pending);assertEquals("is_pending=1",where);
            cleaned=true;return 1;
        }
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
                if(id!=789L&&onOriginalWrite!=null){Runnable action=onOriginalWrite;onOriginalWrite=null;action.run();}
            }else if(attempts.containsKey(id)&&failReadback.remove(id)){
                throw new FileNotFoundException("readback unavailable");
            }else if(id==789L&&damageCopy&&pending){
                // 模拟提供者正常关闭写入流，但回读时文件有一个字节出错，长度未变。
                try(RandomAccessFile file=new RandomAccessFile(at(uri),"rw")){
                    int first=file.readUnsignedByte();file.seek(0);file.writeByte(first^1);damageCopy=false;
                }catch(IOException failure){throw new AssertionError(failure);}
            }
            return ParcelFileDescriptor.open(at(uri),ParcelFileDescriptor.parseMode(mode));
        }
        @Override public Cursor query(Uri uri,String[] fields,Bundle args,CancellationSignal signal){
            if(copyUri.equals(uri)&&Arrays.asList(fields).contains("is_pending")&&fields.length<7)
                return query(uri,fields,null,null,null);
            if(fields.length==7)return query(uri,fields,null,null,null);
            if(showLibrary&&fields.length==13&&uri.getPathSegments().contains("images")){
                if(copyUri.equals(uri)&&failPublishedQuery)throw new IllegalStateException("入库查询暂时不可用");
                MatrixCursor rows=new MatrixCursor(fields);
                for(Map.Entry<Long,File> entry:photos.entrySet()){
                    long id=entry.getKey();File f=entry.getValue();
                    if(id==789&&(pending||hideCopy)||uri.getPathSegments().size()==4&&ContentUris.parseId(uri)!=id)continue;
                    rows.addRow(new Object[]{id,id==789?copyName:"IMG_"+(id-7)+".jpg","Camera","image/jpeg",
                            f.length(),date,1000,f.lastModified()/1000,1200,1600,0,"external_primary","DCIM/Camera/"});
                }
                return rows;
            }
            return super.query(uri,fields,args,signal);
        }
        @Override public Cursor query(Uri uri,String[] fields,String filter,String[] args,String order){
            if(copyUri.equals(uri)&&Arrays.asList(fields).contains("is_pending")&&fields.length<7){
                MatrixCursor rows=new MatrixCursor(fields);if(hideCopy&&!pending)return rows;
                MatrixCursor.RowBuilder row=rows.newRow();
                for(String field:fields)switch(field){
                    case "_id":row.add(789);break;
                    case "date_added":row.add(1000);break;
                    case "is_pending":row.add(pending?1:0);break;
                    case "_size":row.add(at(uri).length());break;
                    default:throw new AssertionError(field);
                }
                return rows;
            }
            if(fields.length==7){
                long id=ContentUris.parseId(uri);
                MatrixCursor row=new MatrixCursor(fields);
                row.addRow(new Object[]{id,replaced.contains(id)?2000:1000,"IMG_"+(id-7)+".jpg",
                        "image/jpeg",at(uri).length(),delayed-->0?1:0,0});
                if(duplicateSource)row.addRow(new Object[]{id,2000,"other.jpg","image/jpeg",at(uri).length(),0,0});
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
        if(main.foreground)main.onPause();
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
    private AlertDialog referenceDialog(Editor editor,int position){
        main.library=new ArrayList<>(items);editor.form();editor.reference();
        AlertDialog list=ShadowAlertDialog.getLatestAlertDialog();android.widget.ListView v=list.getListView();
        v.performItemClick(v.getAdapter().getView(position,null,v),position,position);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        AlertDialog copy=ShadowAlertDialog.getLatestAlertDialog();assertNotSame(list,copy);return copy;
    }
    @Test public void undatedReferenceCanCopyTagsButNeverTheImportDate()throws Exception{
        select(2);Media target=items.get(0),ref=items.get(1);long initial=target.date();
        ExifInterface exif=new ExifInterface(files.get(1));
        for(String key:Arrays.asList(ExifInterface.TAG_DATETIME_ORIGINAL,ExifInterface.TAG_DATETIME_DIGITIZED,
                ExifInterface.TAG_DATETIME,ExifInterface.TAG_XMP))exif.setAttribute(key,null);
        exif.saveAttributes();ref.size=files.get(1).length();ref.meta=Metadata.scan(main,ref,true);
        ref.inferredDate=true;ref.time=ref.added=START+7*86400000L;ref.meta.put("tags","洛阳");
        assertNull(ref.captureDate());Editor e=new Editor(main,Collections.singletonList(target));
        AlertDialog pick=referenceDialog(e,1);android.widget.ListView options=pick.getListView();
        assertEquals(2,options.getCount());assertEquals("标签",options.getItemAtPosition(1));
        options.performItemClick(options.getAdapter().getView(1,null,options),1,1);
        pick.getButton(AlertDialog.BUTTON_POSITIVE).performClick();Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertNull(e.day);assertNull(e.hour);assertEquals("洛阳",e.changes().get("tags"));
        e.preview();choose(AlertDialog.BUTTON_POSITIVE);assertNotNull(main.afterWrite);approve();
        assertEquals("洛阳",readDisk(files.get(0)).getString("tags"));assertEquals(initial,PhotoDates.fileCapture(main,target));
    }
    @Test public void knownReferenceOffersDateAndTimeButLocalDateRequiresOptIn()throws Exception{
        select(2);Media target=items.get(0),ref=items.get(1);
        Editor e=new Editor(main,Collections.singletonList(target));AlertDialog pick=referenceDialog(e,1);
        assertEquals(4,pick.getListView().getCount());assertTrue(pick.getListView().isItemChecked(0));
        choose(AlertDialog.BUTTON_POSITIVE);assertEquals(ref.captureDate(),e.day);assertNull(e.hour);e.s.d.dismiss();
        new EditHistory(main,"本机").local(ref,new JSONObject().put("date",START+86400000L));
        Editor local=new Editor(main,Collections.singletonList(target));pick=referenceDialog(local,1);
        assertFalse(pick.getListView().isItemChecked(0));choose(AlertDialog.BUTTON_POSITIVE);
        assertNull(local.day);assertNull(local.hour);local.s.d.dismiss();
    }
    @Test public void batchUsesDatesShownBeforeBackgroundScanCompletes()throws Exception{
        select(3);Editor editor=new Editor(main,items);editor.form();editor.offset=60;editor.step=5;
        long[] preview=new long[items.size()];
        for(int i=0;i<items.size();i++)preview[i]=editor.dateFor(items.get(i),i);
        editor.preview();
        // 预览已经显示。旧扫描回调此时补入了不同的时间，不能让确认操作悄悄换掉基准。
        for(Media m:items)m.meta=new JSONObject(m.meta.toString()).put("date",m.date()+7200000L);
        choose(AlertDialog.BUTTON_POSITIVE);assertNotNull(main.afterWrite);approve();
        for(int i=0;i<items.size();i++)assertEquals(preview[i],PhotoDates.fileCapture(main,items.get(i)));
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
    private void requestCaptureSync()throws Exception{
        new Viewer(main).resync(items.get(0));
        main.io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();
        GalleryTest.clickSheetOption("按拍摄时间同步");
        assertNotNull(main.afterWrite);assertEquals(Collections.singletonList(items.get(0).uri),provider.requested);
    }
    @Test public void staleViewerDoesNotOfferTheReplacementPhotosCaptureTime()throws Exception{
        select(1);provider.replaced.add(7L);new Viewer(main).resync(items.get(0));
        main.io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();
        AlertDialog error=ShadowAlertDialog.getLatestAlertDialog();assertNotNull(error);
        assertTrue(Shadows.shadowOf(error).getMessage().toString().contains("原件已更换"));
        assertNull(main.afterWrite);assertTrue(provider.requested.isEmpty());assertEquals(0,provider.refreshes);
    }
    @Test public void resyncRejectsReusedUriEvenWhenTheExifCaptureTimeIsIdentical()throws Exception{
        select(1);File file=files.get(0);long original=file.lastModified();
        assertNotEquals(START,original);requestCaptureSync();
        // 系统授权界面打开期间，原地址被同尺寸、同拍摄时间的文件复用，只有记录的添加时间改变。
        provider.replaced.add(7L);approve();
        assertEquals(original,file.lastModified());assertEquals(0,provider.refreshes);
        assertTrue(Shadows.shadowOf(ShadowAlertDialog.getLatestAlertDialog()).getMessage().toString().contains("原件已更换"));
    }
    @Test public void resyncStillUpdatesTheConfirmedPhotoWithoutRewritingIt()throws Exception{
        select(1);File file=files.get(0);String digest=Metadata.hash(new FileInputStream(file));
        requestCaptureSync();approve();
        assertEquals(START,file.lastModified());assertEquals(1,provider.refreshes);
        assertEquals(digest,Metadata.hash(new FileInputStream(file)));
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

    private Editor.Batch write(int mode,Map<String,String> edits,boolean date){
        Editor e=new Editor(main,items);e.save=mode;
        if(date)e.day=START-86400000L;
        Editor.Batch batch=e.new Batch(items,edits,date,false);
        batch.write(0,true);return batch;
    }
    private static JSONObject readDisk(File file)throws Exception{
        JSONObject result=new JSONObject();Metadata.readPhoto(result,new ExifInterface(file));return result;
    }
    // 两张 16×16 单色图片，故意沿用 .jpg 文件名和 MediaStore 的 image/jpeg。
    private static final String PNG="iVBORw0KGgoAAAANSUhEUgAAABAAAAAQCAIAAACQkWg2AAAACXBIWXMAAAABAAAAAQBPJcTWAAAAG0lEQVR4nGNk+P+fgRTAQpJqBoZRDaMahpAGAHc/Ajyvc5q/AAAAAElFTkSuQmCC";
    private static final String WEBP="UklGRjwAAABXRUJQVlA4IDAAAADQAQCdASoQABAAAgA0JaACdLoB+AADsAD+8EXf/xu3GG/Bd/8jj+Rx/I4/+QyAAAA=";
    private void replace(int i,byte[] bytes)throws Exception{
        try(OutputStream out=new FileOutputStream(files.get(i))){out.write(bytes);}
        Media m=items.get(i);m.size=bytes.length;m.meta=Metadata.scan(main,m,true);
    }
    private File newCopy()throws Exception{
        File file=File.createTempFile("sg-still-",".tmp");files.add(file);provider.photos.put(789L,file);return file;
    }
    private Editor.Batch rebuild()throws Exception{
        select(1);newCopy();provider.showLibrary=true;
        Editor.Batch result=write(3,Collections.singletonMap("tags","已改"),false);
        assertFalse(provider.pending);assertEquals("已改",readDisk(files.get(1)).getString("tags"));
        assertTrue(result.errors.toString(),result.errors.isEmpty());
        return result;
    }
    private void confirmRebuild(Editor.Batch result)throws Exception{
        result.position=new Timeline.Position(0,0);result.finish();
        assertEquals("移入回收站",ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        choose(AlertDialog.BUTTON_POSITIVE);
    }
    @Test public void rebuildCanTrashOnlyTheOriginal()throws Exception{
        confirmRebuild(rebuild());
        assertNotNull(provider.trashRequest);assertEquals(1,provider.trashRequest.getItemCount());
        assertEquals(items.get(0).uri,provider.trashRequest.getItemAt(0).getUri());
    }
    @Test public void missingCopyCancelsRebuildTrash()throws Exception{
        Editor.Batch result=rebuild();provider.hideCopy=true;
        confirmRebuild(result);assertNull(provider.trashRequest);
    }
    @Test public void sameSizeDamageAfterPublishingCancelsRebuildTrash()throws Exception{
        Editor.Batch result=rebuild();File copy=files.get(1);long modified=copy.lastModified();
        try(RandomAccessFile out=new RandomAccessFile(copy,"rw")){
            long at=copy.length()-1;out.seek(at);int last=out.readUnsignedByte();out.seek(at);out.writeByte(last^1);
        }
        assertTrue(copy.setLastModified(modified));
        confirmRebuild(result);assertNull(provider.trashRequest);
    }
    @Test public void changedOriginalWithSameSizeAndDateCancelsRebuildTrash()throws Exception{
        Editor.Batch result=rebuild();File original=files.get(0);long modified=original.lastModified();
        try(RandomAccessFile out=new RandomAccessFile(original,"rw")){
            int first=out.readUnsignedByte();out.seek(0);out.writeByte(first^1);
        }
        assertTrue(original.setLastModified(modified));
        confirmRebuild(result);assertNull(provider.trashRequest);
    }
    @Test public void laterLocalEditsCancelRebuildTrash()throws Exception{
        Editor.Batch result=rebuild();Media current=Media.list(main).stream().filter(m->m.key.equals(items.get(0).key)).findFirst().get();
        new EditHistory(main,"另一个窗口").local(current,new JSONObject().put("note","新备注"));
        confirmRebuild(result);assertNull(provider.trashRequest);
    }
    @Test public void failedLookupAfterPublishingDoesNotInviteDuplicateSave()throws Exception{
        provider.failPublishedQuery=true;Editor.Batch result=rebuild();
        assertTrue(result.trashCandidates.isEmpty());assertEquals(1,result.unconfirmed);
        assertTrue(result.warnings.toString().contains("保留原件"));
        assertEquals(1,EditHistory.groups(main).size());
    }
    private void disguised(String base64,PhotoFormat format)throws Exception{
        select(1);replace(0,Base64.getDecoder().decode(base64));File original=files.get(0),copy=newCopy();
        Editor.Batch batch=write(0,Collections.singletonMap("tags","收图"),true);
        assertTrue(batch.errors.toString(),batch.errors.isEmpty());assertEquals(format,PhotoFormat.detect(original));
        assertEquals(batch.targets[0],readDisk(original).getLong("date"));assertEquals("收图",readDisk(original).getString("tags"));
        items.get(0).size=original.length();batch=write(1,Collections.singletonMap("tags","另存"),false);
        assertTrue(batch.errors.toString(),batch.errors.isEmpty());assertEquals(format,PhotoFormat.detect(copy));
        assertEquals(format.mime,provider.copyMime);assertEquals("SG_IMG_0"+format.extension,provider.copyName);
        assertEquals("另存",readDisk(copy).getString("tags"));assertEquals("收图",readDisk(original).getString("tags"));
    }
    @Test public void jpgNameButPngContent()throws Exception{disguised(PNG,PhotoFormat.PNG);}
    @Test public void jpgNameButWebpContent()throws Exception{disguised(WEBP,PhotoFormat.WEBP);}
    @Test public void animationsAndBrokenHeadersCannotBeOverwritten()throws Exception{
        select(1);
        // 在普通 PNG 的 IHDR 后加大块数据，把动画标记推到旧的 128 KiB 检测范围之外。
        byte[] png=Base64.getDecoder().decode(PNG);ByteArrayOutputStream buffer=new ByteArrayOutputStream();
        DataOutputStream data=new DataOutputStream(buffer);data.write(png,0,33);
        data.writeInt(140000);data.writeBytes("iCCP");data.write(new byte[140004]);
        data.writeInt(8);data.writeBytes("acTL");data.write(new byte[12]);data.write(png,33,png.length-33);
        byte[] webp=Base64.getDecoder().decode(WEBP);System.arraycopy("ANIM".getBytes("US-ASCII"),0,webp,12,4);
        for(byte[] bytes:new byte[][]{buffer.toByteArray(),webp,new byte[]{-1,-40,-1,-31,1,0,42},new byte[]{1,2}}){
            replace(0,bytes);
            Editor.Batch b=write(0,Collections.emptyMap(),true);
            assertEquals(b.errors.toString(),Editor.Alternative.LOCAL,b.pending.get(0));
            assertTrue(provider.attempts.isEmpty());assertArrayEquals(bytes,java.nio.file.Files.readAllBytes(files.get(0).toPath()));
        }
    }
    private void protect(int i,boolean date)throws Exception{
        if(!date){
            ExifInterface e=new ExifInterface(files.get(i));e.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,null);e.saveAttributes();
        }
        byte[] src=java.nio.file.Files.readAllBytes(files.get(i).toPath());
        ByteArrayOutputStream mpf=new ByteArrayOutputStream();mpf.write(src,0,2);
        mpf.write(new byte[]{-1,-30,0,6,'M','P','F',0});mpf.write(src,2,src.length-2);replace(i,mpf.toByteArray());
    }
    private void choose(int button)throws Exception{
        ShadowAlertDialog.getLatestAlertDialog().getButton(button).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        for(int i=0;i<2;i++){main.io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();}
    }
    @Test public void mixedBatchWaitsForConsentAndOnlyRetriesSpecialImages()throws Exception{
        select(3);protect(1,true);protect(2,false);
        String old=Metadata.hash(new FileInputStream(files.get(2)));
        Editor e=new Editor(main,items);e.form();e.day=START-86400000L;e.step=4;
        Editor.Batch batch=e.new Batch(items,Collections.singletonMap("tags","北京"),true,false);batch.start();
        main.io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(Collections.singletonMap(7L,1),provider.attempts);assertEquals(2,batch.pending.size());
        assertNotEquals("北京",items.get(1).tags());assertNotEquals("北京",items.get(2).tags());
        choose(AlertDialog.BUTTON_POSITIVE);
        assertTrue(batch.errors.toString(),batch.errors.isEmpty());assertEquals(Integer.valueOf(1),provider.attempts.get(7L));
        assertEquals(Integer.valueOf(1),provider.attempts.get(8L));assertFalse(provider.attempts.containsKey(9L));
        assertEquals("北京",readDisk(files.get(0)).getString("tags"));
        assertEquals(batch.targets[1],readDisk(files.get(1)).getLong("date"));assertTrue(JpegTime.inspect(files.get(1)).protectedImage);
        assertNotEquals("北京",readDisk(files.get(1)).optString("tags"));assertFalse(Metadata.localChanges(items.get(1)).has("date"));
        assertEquals(old,Metadata.hash(new FileInputStream(files.get(2))));
        for(int i=1;i<3;i++){
            JSONObject merged=Metadata.scan(main,items.get(i),true);
            assertEquals(batch.targets[i],merged.getLong("date"));assertEquals("北京",merged.getString("tags"));
        }
    }
    @Test public void unknownImageNeverOverwritesAndLocalSaveKeepsInput()throws Exception{
        select(1);replace(0,"GIF89a-not-a-jpeg".getBytes("US-ASCII"));
        Editor e=new Editor(main,items);e.form();e.day=START-86400000L;
        Editor.Batch b=e.new Batch(items,Collections.singletonMap("tags","留在拾光"),true,false);b.start();
        main.io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(Editor.Alternative.LOCAL,b.pending.get(0));assertTrue(provider.attempts.isEmpty());
        choose(AlertDialog.BUTTON_POSITIVE);assertTrue(b.errors.isEmpty());assertTrue(provider.attempts.isEmpty());
        assertEquals("留在拾光",items.get(0).tags());assertEquals(b.targets[0],items.get(0).date());
    }
    @Test public void skippingCompatibilityPromptLeavesOriginalAndLocalDataAlone()throws Exception{
        select(1);protect(0,true);Media m=items.get(0);
        String before=m.meta.toString();Editor e=new Editor(main,items);e.form();e.day=START-86400000L;
        Editor.Batch b=e.new Batch(items,Collections.singletonMap("tags","不保存"),true,false);b.start();
        main.io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();choose(AlertDialog.BUTTON_NEGATIVE);
        assertEquals(1,b.errors.size());assertTrue(b.confirmed.isEmpty());assertTrue(provider.attempts.isEmpty());
        assertEquals(before,m.meta.toString());assertFalse(main.db.allMeta().containsKey(m.key));
    }
    @Test public void compatibleWriteRetriesOnlyDeniedTimeAndKeepsOtherFieldsPrivate()throws Exception{
        select(2);protect(1,true);provider.denyWrites.add(8L);
        Editor e=new Editor(main,items);e.form();e.day=START-86400000L;e.step=7;
        Editor.Batch b=e.new Batch(items,Collections.singletonMap("tags","新标签"),true,false);b.start();
        main.io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();choose(AlertDialog.BUTTON_POSITIVE);
        assertEquals(1,b.errors.size());assertNotEquals("新标签",items.get(1).tags());
        choose(AlertDialog.BUTTON_POSITIVE);assertEquals(Collections.singletonList(items.get(1).uri),provider.requested);
        provider.denyWrites.clear();approve();assertTrue(b.errors.toString(),b.errors.isEmpty());
        assertEquals(Integer.valueOf(1),provider.attempts.get(7L));assertEquals(Integer.valueOf(2),provider.attempts.get(8L));
        assertEquals(b.targets[1],readDisk(files.get(1)).getLong("date"));assertEquals("新标签",items.get(1).tags());
        assertNotEquals("新标签",readDisk(files.get(1)).optString("tags"));
    }
    // Windows Robolectric 不支持从 Android 文件描述符解码。仅替换来源适配，仍由原生图形库解码和压缩。
    @Implements(value=ImageDecoder.class,callNativeMethodsByDefault=true)
    public static class ImageSource extends org.robolectric.shadows.ShadowNativeImageDecoder {
        @Implementation protected static ImageDecoder.Source createSource(ContentResolver resolver,Uri uri)throws IOException{
            try(InputStream in=resolver.openInputStream(uri);ByteArrayOutputStream bytes=new ByteArrayOutputStream()){
                Metadata.copy(in,bytes);return ImageDecoder.createSource(bytes.toByteArray());
            }
        }
    }
    @Config(shadows={ImageSource.class,PhotoDateTest.Scanner.class}) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test public void staticCopyNeverChangesProtectedOriginalOrExportsLocalFields()throws Exception{
        select(1);protect(0,true);File copy=newCopy();String hash=Metadata.hash(new FileInputStream(files.get(0)));
        Editor.Batch local=write(2,Collections.singletonMap("note","不导出"),false);assertTrue(local.errors.isEmpty());
        Editor e=new Editor(main,items);e.form();e.day=START-86400000L;
        Editor.Batch b=e.new Batch(items,Collections.singletonMap("tags","普通副本"),true,false);b.start();
        main.io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();choose(AlertDialog.BUTTON_NEUTRAL);
        assertTrue(b.errors.toString(),b.errors.isEmpty());assertEquals("image/jpeg",provider.copyMime);
        assertFalse(JpegTime.inspect(copy).protectedImage);assertEquals("普通副本",readDisk(copy).getString("tags"));
        assertEquals(b.targets[0],readDisk(copy).getLong("date"));assertNotEquals("不导出",readDisk(copy).optString("note"));
        assertEquals(hash,Metadata.hash(new FileInputStream(files.get(0))));assertFalse(provider.attempts.containsKey(7L));
        assertEquals(1,EditHistory.undo(main,local.history.batch,items));assertTrue(copy.length()>0);
    }
    @Test public void dateOnlyKeepsLocalFieldsOffDiskAndInTheDatabase()throws Exception{
        select(1);Media m=items.get(0);File file=files.get(0);
        ExifInterface source=new ExifInterface(file);source.setAttribute(ExifInterface.TAG_XMP,null);
        source.setLatLong(30.1,111.1);source.saveAttributes();m.size=file.length();m.meta=Metadata.scan(main,m,true);
        Map<String,String> local=new LinkedHashMap<>();local.put("tags","本机标签");local.put("note","私有备注");local.put("gps","33.25,115.75");
        assertTrue(write(2,local,false).errors.isEmpty());assertEquals("30.100000,111.100000",readDisk(file).getString("gps"));
        Editor.Batch date=write(0,Collections.emptyMap(),true);assertTrue(date.errors.toString(),date.errors.isEmpty());
        JSONObject disk=readDisk(file);assertEquals(date.targets[0],disk.getLong("date"));
        assertNotEquals("本机标签",disk.optString("tags"));assertNotEquals("私有备注",disk.optString("note"));
        assertEquals("30.100000,111.100000",disk.getString("gps"));
        m.meta=main.db.allMeta().get(m.key);m.meta=Metadata.scan(main,m,true);
        for(String key:local.keySet())assertEquals(local.get(key),m.str(key));
        // 之后主动改了标签才覆盖该字段。本机备注、坐标继续保留，不能一起导出。
        m.size=file.length();assertTrue(write(0,Collections.singletonMap("tags","公开"),false).errors.isEmpty());
        assertEquals("公开",readDisk(file).getString("tags"));assertEquals("公开",m.tags());
        assertFalse(Metadata.localChanges(m).has("tags"));assertEquals("私有备注",m.str("note"));
    }
    @Test public void legacySnapshotDoesNotLeakWhenCameraSizeChanges()throws Exception{
        select(1);Media m=items.get(0);m.size--;
        m.meta.put("local",true).put("tags","旧版私有").put("place","旧版地点");
        Editor.Batch result=write(0,Collections.emptyMap(),true);assertTrue(result.errors.toString(),result.errors.isEmpty());
        JSONObject disk=readDisk(files.get(0));assertNotEquals("旧版私有",disk.optString("tags"));
        assertNotEquals("旧版地点",disk.optString("place"));assertEquals(result.targets[0],m.date());
        assertEquals("旧版私有",m.tags());assertEquals("旧版地点",m.place());
    }
    @Test public void savingCopyDoesNotBlockUndoOrDeleteTheNewFile()throws Exception{
        select(1);Media original=items.get(0);File copy=newCopy();String old=Metadata.hash(new FileInputStream(files.get(0)));
        Editor.Batch local=write(2,Collections.singletonMap("note","旅行"),false);assertTrue(local.errors.isEmpty());
        Editor.Batch duplicate=write(1,Collections.singletonMap("tags","副本"),false);assertTrue(duplicate.errors.isEmpty());
        assertEquals(0,EditHistory.groups(main).get(0).available);assertEquals(1,EditHistory.groups(main).get(1).available);
        assertEquals(1,EditHistory.undo(main,local.history.batch,items));assertNotEquals("旅行",original.str("note"));
        assertEquals("副本",readDisk(copy).getString("tags"));assertEquals(old,Metadata.hash(new FileInputStream(files.get(0))));
    }
    @Test public void copyKeepsLocalDatePrivateAndFailedPublishDoesNotCountAsSuccess()throws Exception{
        select(1);Media m=items.get(0);File original=files.get(0),copy=File.createTempFile("sg-copy-",".jpg");
        files.add(copy);provider.photos.put(789L,copy);String before=Metadata.hash(new FileInputStream(original));
        long fileDate=m.date();assertTrue(write(2,Collections.singletonMap("note","不可导出"),true).errors.isEmpty());
        long localDate=m.date();assertNotEquals(fileDate,localDate);
        provider.rejectPublication=true;Editor.Batch failed=write(1,Collections.singletonMap("tags","副本"),false);
        assertTrue(failed.errors.get(0).contains("发布"));assertTrue(provider.cleaned);assertEquals(0,failed.unconfirmed);
        provider.rejectPublication=false;provider.cleaned=false;
        Editor.Batch success=write(1,Collections.singletonMap("tags","副本"),false);
        assertTrue(success.errors.toString(),success.errors.isEmpty());assertFalse(provider.pending);assertFalse(provider.cleaned);
        JSONObject disk=readDisk(copy);assertEquals(fileDate,disk.getLong("date"));assertEquals("副本",disk.getString("tags"));
        assertNotEquals("不可导出",disk.optString("note"));assertEquals(localDate,m.date());assertEquals("不可导出",m.str("note"));
        assertEquals(before,Metadata.hash(new FileInputStream(original)));
    }
    @Test public void tagOnlyDoesNotWriteAnInferredOrLocalDateIntoUndatedJpeg()throws Exception{
        select(1);Media m=items.get(0);File file=files.get(0);ExifInterface e=new ExifInterface(file);
        e.setAttribute(ExifInterface.TAG_XMP,null);e.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,null);
        e.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED,null);e.saveAttributes();
        m.size=file.length();m.inferredDate=true;m.meta=Metadata.scan(main,m,true);
        assertTrue(write(2,Collections.emptyMap(),true).errors.isEmpty());long localDate=m.date();
        JSONObject disk=Metadata.readFile(main,m,true);assertFalse(disk.has("date"));
        Editor editor=new Editor(main,items);JSONObject edited=editor.edited(m,disk,Collections.singletonMap("tags","无日期"),null);
        Metadata.edit(main,m,edited,false,Metadata.DateWrite.KEEP,Collections.singleton("tags"));
        assertFalse(readDisk(file).has("date"));assertEquals(localDate,m.date());
    }

    @Test public void databaseFailureAfterVerifiedWriteIsNotARetry()throws Exception{
        select(1);Media m=items.get(0);long before=PhotoDates.fileCapture(main,m);
        Editor e=new Editor(main,items);e.offset=60;
        Editor.Batch batch=e.new Batch(items,Collections.emptyMap(),true,false);
        // 只让本机记录失败。原件和系统回读仍可用，绝不能把已经偏移过的文件交给重试。
        main.db.getWritableDatabase().execSQL("CREATE TRIGGER fail_info BEFORE INSERT ON info BEGIN SELECT RAISE(ABORT, 'test'); END");
        batch.write(0,true);
        assertEquals(before+3600000L,PhotoDates.fileCapture(main,m));assertEquals(Integer.valueOf(1),provider.attempts.get(7L));
        assertTrue(batch.errors.isEmpty());assertTrue(batch.denied.isEmpty());assertEquals(Collections.singleton(0),batch.localFailures);
        assertFalse(WriteRecovery.pending(main));assertTrue(provider.dateQueries>0);
        batch.position=new Timeline.Position(0,0);batch.finish();
        String message=Shadows.shadowOf(ShadowAlertDialog.getLatestAlertDialog()).getMessage().toString();
        assertTrue(message,message.contains("原件已写入")&&message.contains("本机记录未更新")&&!message.contains("未保存 1 项"));
        main.io.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    @Test public void staleOriginalEditStopsBeforeOpeningWriteStream()throws Exception{
        select(1);Media stale=items.get(0);JSONObject initial=stale.meta;
        String original=Metadata.hash(new FileInputStream(files.get(0)));
        new EditHistory(main,"恢复备份").local(stale,new JSONObject().put("tags","保留"));
        stale.meta=initial; // 旧页面仍持有导入前的快照。
        Editor.Batch batch=write(0,Collections.singletonMap("note","旧页面"),false);
        assertTrue(batch.errors.get(0).contains("本机信息已变化"));assertTrue(provider.attempts.isEmpty());
        assertEquals(original,Metadata.hash(new FileInputStream(files.get(0))));assertFalse(WriteRecovery.pending(main));
        assertEquals("保留",main.db.allMeta().get(stale.key).getString("tags"));assertEquals(1,EditHistory.groups(main).size());
    }
    @Test public void localChangeDuringFileWriteIsKeptAndDoesNotCauseASecondWrite()throws Exception{
        select(1);Media m=items.get(0),other=new Media();
        other.key=m.key;other.name=m.name;other.size=m.size;other.version=m.version;other.meta=m.meta;
        JSONObject latest=new JSONObject().put("tags","后来的标签");
        provider.onOriginalWrite=()->new EditHistory(main,"恢复备份").local(other,latest);
        Editor.Batch batch=write(0,Collections.singletonMap("note","原件上的备注"),false);
        assertTrue(batch.errors.isEmpty());assertTrue(batch.denied.isEmpty());assertEquals(Collections.singleton(0),batch.localFailures);
        assertEquals(Integer.valueOf(1),provider.attempts.get(7L));assertEquals("原件上的备注",readDisk(files.get(0)).getString("note"));
        assertEquals("后来的标签",main.db.allMeta().get(m.key).getString("tags"));assertFalse(WriteRecovery.pending(main));
    }
    @Test public void corruptOrUnreadablePendingCopyIsNeverPublished()throws Exception{
        select(1);newCopy();String original=Metadata.hash(new FileInputStream(files.get(0)));
        for(boolean damaged:new boolean[]{true,false}){
            provider.damageCopy=damaged;provider.cleaned=false;
            if(!damaged)provider.failReadback.add(789L);
            Editor.Batch batch=write(1,Collections.singletonMap("tags","副本"),false);
            assertTrue(batch.errors.containsKey(0));assertTrue(provider.cleaned);assertTrue(provider.pending);
            assertTrue(EditHistory.groups(main).isEmpty());assertFalse(provider.attempts.containsKey(7L));
            assertEquals(original,Metadata.hash(new FileInputStream(files.get(0))));
        }
    }
    @Test public void copyRejectsSameSizeReplacementBeforePublication()throws Exception{
        select(1);File copy=newCopy();provider.replaced.add(7L);
        Editor.Batch batch=write(1,Collections.singletonMap("tags","新标签"),false);
        assertTrue(batch.errors.get(0).contains("更换"));assertNull(provider.copyName);
        assertTrue(provider.attempts.isEmpty());assertEquals(0,copy.length());
    }
    @Test public void ambiguousSourceNeverOpensTheWriteStream()throws Exception{
        select(1);provider.duplicateSource=true;
        Editor.Batch result=write(0,Collections.singletonMap("tags","勿改"),false);
        assertTrue(result.errors.containsKey(0));assertTrue(provider.attempts.isEmpty());
    }
    @Test public void lostPublishReceiptNeverDeletesOrDuplicatesTheSuccessfulCopy()throws Exception{
        select(1);File copy=newCopy();provider.latePublishError=true;provider.showLibrary=true;
        Editor.Batch result=write(1,Collections.singletonMap("tags","留住副本"),false);
        assertTrue(result.errors.toString(),result.errors.isEmpty());assertFalse(provider.cleaned);
        assertEquals("留住副本",readDisk(copy).getString("tags"));
        assertEquals(Collections.singletonMap(789L,1),provider.attempts);
    }
    @Test public void unknownPublicationStatusDoesNotDeleteEitherFileOrOfferTrash()throws Exception{
        select(1);File copy=newCopy();provider.latePublishError=true;provider.hideCopy=true;
        Editor.Batch result=write(3,Collections.singletonMap("tags","待核对"),false);
        assertTrue(result.errors.get(0).contains("不要重复另存"));assertFalse(provider.cleaned);
        assertTrue(result.trashCandidates.isEmpty());assertEquals("待核对",readDisk(copy).getString("tags"));
        assertEquals(Collections.singletonMap(789L,1),provider.attempts);
    }
    @Test public void splitSaveReportsUnwrittenLocalFieldsWithoutRepeatingDate()throws Exception{
        select(1);protect(0,true);Editor e=new Editor(main,items);e.day=START-86400000;
        Editor.Batch batch=e.new Batch(items,Collections.singletonMap("tags","本机字段"),true,false);
        batch.confirmed.put(0,Editor.Alternative.SPLIT);
        main.db.getWritableDatabase().execSQL("CREATE TRIGGER no_local BEFORE INSERT ON info WHEN NEW.v LIKE '%overrides%' BEGIN SELECT RAISE(ABORT, 'test'); END");
        batch.write(0,true);
        assertEquals(batch.targets[0],PhotoDates.fileCapture(main,items.get(0)));
        assertEquals(Collections.singleton(0),batch.localFailures);assertTrue(batch.errors.isEmpty());
        assertNotEquals("本机字段",items.get(0).tags());assertEquals(Integer.valueOf(1),provider.attempts.get(7L));
    }
    @Test public void commonTimeUsesOneSubsecondBaseButDayOnlyPreservesFractions()throws Exception{
        select(2);Media first=items.get(0),second=items.get(1);
        first.meta.put("date",START+950);second.meta.put("date",START+50);
        Editor e=new Editor(main,items);e.day=START-86400000;
        assertEquals(950,e.dateFor(first,0)%1000);assertEquals(50,e.dateFor(second,1)%1000);
        e.hour=START+300;e.step=1;assertEquals(1000,e.dateFor(second,1)-e.dateFor(first,0));
        e.step=-1;assertEquals(-1000,e.dateFor(second,1)-e.dateFor(first,0));
    }
}
