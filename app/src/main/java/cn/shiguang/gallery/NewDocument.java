package cn.shiguang.gallery;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.*;

/** 文件选择器返回的目标也要复核。用同一个非截断描述符确认空文件并写入。 */
final class NewDocument {
    private NewDocument(){}
    static FileOutputStream open(Context c,Uri uri)throws IOException{
        if(uri==null||!"content".equals(uri.getScheme()))throw new IOException("保存位置无效");
        ParcelFileDescriptor fd;
        try{fd=c.getContentResolver().openFileDescriptor(uri,"rw");}
        catch(UnsupportedOperationException|IllegalArgumentException unsupported){
            throw new IOException("所选位置不支持安全写入，请选择手机本地存储中的新文件",unsupported);
        }
        if(fd==null)throw new IOException("无法打开保存位置");
        try{
            long size=fd.getStatSize();
            if(size!=0)throw new IOException(size<0?"无法确认目标文件为空，请选择手机本地存储中的新文件":"不能覆盖已有文件，请选择新文件");
            return new ParcelFileDescriptor.AutoCloseOutputStream(fd);
        }catch(IOException|RuntimeException failure){
            try{fd.close();}catch(IOException close){failure.addSuppressed(close);}
            throw failure;
        }
    }
    static void write(Context c,Uri uri,byte[] bytes)throws Exception{
        try(FileOutputStream out=open(c,uri)){
            out.write(bytes);out.getFD().sync();
        }
        String expected=MoveTransfer.digest(bytes);
        InputStream saved=c.getContentResolver().openInputStream(uri);
        if(saved==null||!expected.equals(Metadata.hash(saved,bytes.length)))
            throw new IOException("导出文件回读校验失败，请换个位置重新导出");
    }
}
