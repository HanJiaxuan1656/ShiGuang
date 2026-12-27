package cn.shiguang.gallery;

import android.content.Context;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.provider.MediaStore;
import androidx.exifinterface.media.ExifInterface;
import java.io.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static android.provider.MediaStore.MediaColumns.*;

/** Keep the file's capture time distinct from Android's three gallery timestamps. */
final class PhotoDates {
    final Long taken,modified,added;
    private final String path;
    private static final PhotoDates UNKNOWN=new PhotoDates(null,null,null,null);
    private PhotoDates(Long taken,Long modified,Long added,String path){
        this.taken=taken;this.modified=modified;this.added=added;this.path=path;
    }
    static PhotoDates read(Context ctx,Uri uri){
        // A provider can expose timestamps even if the filesystem path is unavailable.
        for(String[] columns:new String[][]{{DATE_TAKEN,DATE_MODIFIED,DATE_ADDED,DATA},{DATE_TAKEN,DATE_MODIFIED,DATE_ADDED}}){
            try(Cursor c=ctx.getContentResolver().query(uri,columns,null,null,null)){
                if(c!=null&&c.moveToFirst()){
                    return new PhotoDates(c.isNull(0)?null:c.getLong(0),
                            c.isNull(1)?null:c.getLong(1)*1000L,c.isNull(2)?null:c.getLong(2)*1000L,
                            columns.length==4?c.getString(3):null);
                }
            }catch(RuntimeException ignored){}
        }
        return UNKNOWN;
    }
    static long fileCapture(Context ctx,Media m)throws IOException{
        try(InputStream in=m.open(ctx,false)){
            ExifInterface exif=new ExifInterface(in);
            Long time=Metadata.captureTime(exif);
            if(time==null||exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)==null)
                throw new IOException("原图没有可读取的拍摄时间，请通过编辑信息设置日期并覆盖原件。");
            return time;
        }
    }
    static String format(Long time){
        return time==null?"未读取到":Media.fmt(time,"yyyy-MM-dd HH:mm:ss");
    }
    String details(){
        return "系统拍摄时间    "+format(taken)+"\n文件修改时间    "+format(modified)+"\n系统添加时间    "+format(added);
    }
    static boolean sameSecond(Long value,long expected){
        return value!=null&&Math.floorDiv(value,1000L)==Math.floorDiv(expected,1000L);
    }
    String warning(long expected,Long targetModified){
        if(!sameSecond(taken,expected))return "文件拍摄时间为 "+format(expected)+"，系统拍摄时间"+(taken==null?"尚未读取到":"仍为 "+format(taken))+"。可在详情中重新同步日期。";
        if(targetModified!=null&&!sameSecond(modified,targetModified))
            return "系统拍摄时间已同步，文件修改时间"+(modified==null?"未读取到":"为 "+format(modified))+"。按修改时间排序时位置可能不同。";
        return "";
    }
    private static void notifyItem(Context ctx,Uri uri){
        int flags=android.os.Build.VERSION.SDK_INT>=30?ContentResolver.NOTIFY_UPDATE:0;
        try{ctx.getContentResolver().notifyChange(uri,null,flags);}catch(RuntimeException ignored){}
    }
    private static void scan(Context ctx,Uri uri,String path,String mime)throws InterruptedException{
        CountDownLatch scanned=new CountDownLatch(1);
        Uri[] result={null};
        if(path!=null&&!path.isEmpty())try{
            MediaScannerConnection.scanFile(ctx,new String[]{path},new String[]{mime},(file,item)->{
                result[0]=item;scanned.countDown();
            });
            scanned.await(1200,TimeUnit.MILLISECONDS);
        }catch(RuntimeException ignored){/* A provider can still rescan on close. */}
        notifyItem(ctx,uri);
        // Galleries may observe the combined external collection instead of this volume.
        try{
            long id=ContentUris.parseId(uri);
            Uri external=ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,id);
            if(!external.equals(uri))notifyItem(ctx,external);
            notifyItem(ctx,MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
            Uri item=result[0];
            if(item!=null&&MediaStore.AUTHORITY.equals(item.getAuthority())&&ContentUris.parseId(item)==id
                    &&!uri.equals(item)&&!external.equals(item))notifyItem(ctx,item);
        }catch(IllegalArgumentException ignored){}
    }
    // Both DATE_TAKEN and DATE_MODIFIED are derived, read-only MediaStore columns.
    // Work on the actual file after authorization, then verify the index by URI.
    static PhotoDates sync(Context ctx,Uri uri,String mime,long expected,Long targetModified){
        return afterWrite(ctx,uri,mime,expected,targetModified,false);
    }
    static PhotoDates afterWrite(Context ctx,Uri uri,String mime,long expected,Long targetModified,boolean dateEdited){
        if(!MediaStore.AUTHORITY.equals(uri.getAuthority()))return UNKNOWN;
        PhotoDates current=read(ctx,uri);
        String path=current.path;
        boolean checkModified=targetModified!=null&&targetModified>=0&&path!=null;
        try{
            if(checkModified){
                // First expose the freshly written file with its actual save time. Backdating
                // it before the scan can hide this change from incremental gallery observers.
                if(dateEdited||sameSecond(current.modified,targetModified)&&!sameSecond(current.taken,expected)){
                    scan(ctx,uri,path,mime);
                    current=read(ctx,uri);
                    if(!path.equals(current.path))return current;
                }
                try{
                    File file=new File(path);
                    checkModified=file.isAbsolute()&&file.isFile()&&file.setLastModified(targetModified);
                }catch(SecurityException ignored){checkModified=false;}
            }
            scan(ctx,uri,path,mime);
            // A scanner callback can arrive before the new row is visible to a reader.
            for(int delay:new int[]{0,100,250,450}){
                if(delay>0)Thread.sleep(delay);
                current=read(ctx,uri);
                if(sameSecond(current.taken,expected)&&(!checkModified||sameSecond(current.modified,targetModified)))break;
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();}
        return current;
    }
}
