package cn.shiguang.gallery;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.media.*;
import android.graphics.*;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.*;
import java.nio.ByteBuffer;

/** Only random, read-only derivatives are served here. No filesystem paths from a caller. */
public class ShareFiles extends ContentProvider {
    static File folder(Context c){File d=new File(c.getCacheDir(),"sharing");d.mkdirs();return d;}
    static void sweep(Context c){File[] files=folder(c).listFiles();if(files!=null)for(File f:files)if(System.currentTimeMillis()-f.lastModified()>3600000L)f.delete();}
    private File resolve(Uri uri){
        List<String> segs=uri.getPathSegments();
        String name=segs.size()==1?segs.get(0):null;
        if(name==null||!name.matches("[a-f0-9-]{36}\\.(jpg|mp4|gif|txt)"))throw new SecurityException();
        return new File(folder(getContext()),name);
    }
    public boolean onCreate(){return true;}
    public String getType(Uri uri){String n=resolve(uri).getName();return n.endsWith(".mp4")?"video/mp4":n.endsWith(".gif")?"image/gif":n.endsWith(".txt")?"text/plain":"image/jpeg";}
    public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        if(!"r".equals(mode))throw new SecurityException();
        return ParcelFileDescriptor.open(resolve(uri),ParcelFileDescriptor.MODE_READ_ONLY);
    }
    public Cursor query(Uri uri,String[] fields,String filter,String[] args,String order){
        File f=resolve(uri);
        if(fields==null)fields=new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE};
        MatrixCursor c=new MatrixCursor(fields);
        if(!f.isFile())return c;
        MatrixCursor.RowBuilder row=c.newRow();
        for(String k:fields)row.add(k.equals(OpenableColumns.SIZE)?Long.valueOf(f.length()):k.equals(OpenableColumns.DISPLAY_NAME)?f.getName():null);
        return c;
    }
    public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
    public int update(Uri u,ContentValues v,String f,String[] a){throw new UnsupportedOperationException();}
    public int delete(Uri u,String f,String[] a){throw new UnsupportedOperationException();}
    static Uri clean(Context c,Media m)throws Exception{
        sweep(c);
        File f=new File(folder(c),UUID.randomUUID()+(m.video?".mp4":".jpg"));
        boolean ok=false;
        try{
            if(m.video)remux(c,m,f);
            else{
                Bitmap b=Engine.photo(c,m,5120,16000000);
                try(FileOutputStream s=new FileOutputStream(f)){
                    if(android.os.Build.VERSION.SDK_INT>=34&&b.hasGainmap())b.setGainmap(null);
                    if(!b.compress(Bitmap.CompressFormat.JPEG,96,s))throw new IOException();
                }finally{b.recycle();}
            }
            ok=true;
            return Uri.parse("content://cn.shiguang.gallery.out/"+f.getName());
        }finally{if(!ok)f.delete();}
    }
    private static boolean mp4Compatible(String mime){
        return "video/avc".equals(mime)||"video/hevc".equals(mime)||"video/mp4v-es".equals(mime)||"video/3gpp".equals(mime)
            ||"audio/mp4a-latm".equals(mime)||"audio/3gpp".equals(mime)||"audio/amr-wb".equals(mime);
    }
    static void remux(Context c,Media m,File f)throws Exception{
        MediaExtractor ex=new MediaExtractor();
        MediaMuxer mux=new MediaMuxer(f.getPath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        try{
            ex.setDataSource(c,m.uri,null);
            Map<Integer,Integer> tracks=new HashMap<>();
            int cap=4*1024*1024;boolean video=false,audio=false;
            for(int i=0;i<ex.getTrackCount();i++){
                MediaFormat a=ex.getTrackFormat(i);String type=a.getString(MediaFormat.KEY_MIME);
                if(type==null||!mp4Compatible(type))continue;
                if(type.startsWith("video/")){
                    if(video)continue;
                    video=true;mux.setOrientationHint(a.getInteger("rotation-degrees",0));
                }else if(type.startsWith("audio/")){
                    if(audio)continue;
                    audio=true;
                }else continue;
                ex.selectTrack(i);tracks.put(i,mux.addTrack(a));cap=Math.min(32<<20,Math.max(cap,a.getInteger("max-input-size",cap)));
            }
            if(!video)throw new IOException("此视频编码暂不支持清除信息，可选择分享原件");
            mux.start();
            ByteBuffer buf=ByteBuffer.allocateDirect(cap);
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            while(ex.getSampleTrackIndex()>=0){
                if(ex.getSampleSize()>cap)throw new IOException("帧过大");
                buf.clear();int n=ex.readSampleData(buf,0);if(n<0)break;
                info.set(0,n,ex.getSampleTime(),ex.getSampleFlags()&1);
                mux.writeSampleData(tracks.get(ex.getSampleTrackIndex()),buf,info);ex.advance();
            }mux.stop();
        }finally{ex.release();mux.release();}
        Metadata.verifyMovie(f);
    }
}
