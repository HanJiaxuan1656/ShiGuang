package cn.shiguang.gallery;

import androidx.exifinterface.media.ExifInterface;
import java.io.*;
import static java.nio.charset.StandardCharsets.US_ASCII;

/** MPF and gain maps contain file offsets. Never move a segment or re-encode a frame. */
final class JpegTime {
    private static final String UNSAFE="无法安全定位原图的拍摄时间，请选择仅保存在拾光内";
    private long start=-1,end;
    private boolean multipleExif;
    boolean protectedImage;

    static JpegTime inspect(File file)throws IOException{
        JpegTime result=new JpegTime();
        try(RandomAccessFile r=new RandomAccessFile(file,"r")){
            if(r.readUnsignedShort()!=0xffd8)throw new IOException("JPEG 文件头无效");
            // Only inspect real header segments, never search JPEG pixel data for marker text.
            while(true){
                if(r.readUnsignedByte()!=0xff)throw new IOException("JPEG 段无效");
                int marker;
                do{marker=r.readUnsignedByte();}while(marker==0xff);
                if(marker==0xda||marker==0xd9)break;
                if(marker==1||marker>=0xd0&&marker<=0xd7)continue;
                int length=r.readUnsignedShort()-2;
                long pos=r.getFilePointer();
                if(length<0||pos+length>r.length())throw new IOException("JPEG 段长度无效");
                if(marker==0xe2&&length>=4&&r.readInt()==0x4d504600)result.protectedImage=true;
                if(marker==0xeb)result.protectedImage=true; // APP11 (JUMBF / C2PA / ISO 21496-1 增益图等含偏移段)
                if(marker==0xe1){
                    byte[] segment=new byte[length];r.readFully(segment);
                    String text=new String(segment,java.nio.charset.StandardCharsets.ISO_8859_1);
                    if(text.startsWith("Exif\0\0")){
                        if(result.start>=0)result.multipleExif=true;
                        result.start=pos+6;result.end=pos+length;
                    }else if(text.contains("hdrgm:")||text.contains("GainMap")||text.contains("hdr-gain-map/")||text.contains("iso:gainmap")||text.contains("HasExtendedXMP")){
                        result.protectedImage=true;
                    }
                }
                r.seek(pos+length);
            }
        }
        return result;
    }

    private void replace(ExifInterface exif,byte[] before,byte[] after,String tag,String value,
                         String pattern,boolean required)throws IOException{
        long[] range=exif.getAttributeRange(tag);
        // AndroidX may synthesize DateTime from DateTimeOriginal when the field is absent.
        if(range==null||range[0]<0){
            if(required)throw new IOException(UNSAFE);
            return;
        }
        if(range[0]<start+8||range[1]<1||range[1]>32||range[0]>end-range[1])
            throw new IOException(UNSAFE);
        int at=(int)(range[0]-start),size=(int)range[1];
        while(size>0&&before[at+size-1]==0)size--;
        String old=new String(before,at,size,US_ASCII);
        if(!old.matches(pattern))throw new IOException(UNSAFE);
        if(pattern.equals("[0-9]+")){
            StringBuilder digits=new StringBuilder(value);
            while(digits.length()<size)digits.append('0');
            value=digits.substring(0,size);
        }
        byte[] replacement=value.getBytes(US_ASCII);
        if(replacement.length!=size)throw new IOException(UNSAFE);
        for(int i=0;i<size;i++){
            int index=at+i;
            if(after[index]!=before[index]&&after[index]!=replacement[i])throw new IOException(UNSAFE);
            after[index]=replacement[i];
        }
    }

    long patch(File source,File staged,long date)throws Exception{
        if(!protectedImage||multipleExif||start<0||end-start<8)throw new IOException(UNSAFE);
        ExifInterface exif=new ExifInterface(source);
        byte[] before=new byte[(int)(end-start)];
        try(RandomAccessFile r=new RandomAccessFile(source,"r")){
            r.seek(start);r.readFully(before);
        }
        byte[] after=before.clone();
        String time=Media.fmt(date,"yyyy:MM:dd HH:mm:ss");
        String offset=Media.fmt(date,"XXX");
        if(offset.equals("Z"))offset="+00:00";
        for(String tag:new String[]{ExifInterface.TAG_DATETIME_ORIGINAL,ExifInterface.TAG_DATETIME_DIGITIZED,ExifInterface.TAG_DATETIME})
            replace(exif,before,after,tag,time,"[0-9]{4}[:-][0-9]{2}[:-][0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}",
                    tag.equals(ExifInterface.TAG_DATETIME_ORIGINAL));
        for(String tag:new String[]{ExifInterface.TAG_OFFSET_TIME_ORIGINAL,ExifInterface.TAG_OFFSET_TIME_DIGITIZED,ExifInterface.TAG_OFFSET_TIME})
            replace(exif,before,after,tag,offset,"[+-][0-9]{2}:[0-9]{2}",false);
        for(String tag:new String[]{ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,ExifInterface.TAG_SUBSEC_TIME})
            replace(exif,before,after,tag,Media.fmt(date,"SSS"),"[0-9]+",false);

        // Only overwrite changed bytes in a private staging copy. Verify the untouched suffix,
        // which includes the main JPEG scan, any auxiliary images, and optional motion data.
        try(RandomAccessFile r=new RandomAccessFile(staged,"rw")){
            for(int i=0;i<after.length;i++)if(after[i]!=before[i]){
                r.seek(start+i);r.write(after[i]);
            }
        }
        if(source.length()!=staged.length()||!Metadata.tail(source,end).equals(Metadata.tail(staged,end)))
            throw new IOException("附加画面校验失败，已保留原图");
        ExifInterface result=new ExifInterface(staged);
        Long actual=Metadata.captureTime(result);
        if(!PhotoDates.sameSecond(actual,date))throw new IOException("多帧照片拍摄时间校验失败");
        for(String tag:new String[]{ExifInterface.TAG_DATETIME_ORIGINAL,ExifInterface.TAG_DATETIME_DIGITIZED,ExifInterface.TAG_DATETIME}){
            String saved=result.getAttribute(tag);
            if(saved!=null&&!time.equals(saved))throw new IOException("多帧照片日期不一致，已保留原图");
        }
        return actual;
    }
}
