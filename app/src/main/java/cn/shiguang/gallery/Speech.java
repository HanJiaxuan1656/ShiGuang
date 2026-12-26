package cn.shiguang.gallery;

import android.content.Context;
import android.media.*;
import java.util.zip.*;
import java.io.*;
import java.nio.*;
import org.vosk.*;

final class Speech implements AutoCloseable {
    private Model model;
    private void load(Context ctx)throws IOException{
        if(model!=null)return;
        File dir=ctx.getNoBackupFilesDir(),folder=new File(dir,"vosk-model-small-cn-0.22");
        File flag=new File(folder,".complete");
        if(!flag.exists()){
            try(ZipInputStream zip=new ZipInputStream(new BufferedInputStream(ctx.getAssets().open("vosk.zip")))){
                ZipEntry e;
                while((e=zip.getNextEntry())!=null){
                    if(e.isDirectory())continue;
                    File dst=new File(dir,e.getName());
                    if(!dst.getCanonicalPath().startsWith(folder.getCanonicalPath()+File.separator))throw new IOException();
                    dst.getParentFile().mkdirs();
                    try(OutputStream out=new FileOutputStream(dst)){Metadata.copy(zip,out);}
                }
            }
            flag.createNewFile();
        }
        model=new Model(folder.getAbsolutePath());
    }
    void transcript(Context ctx,Media m,Media.Store db)throws Exception{
        MediaExtractor extractor=new MediaExtractor();MediaCodec codec=null;
        try{
            extractor.setDataSource(ctx,m.uri,null);
            int i=0;
            while(i<extractor.getTrackCount()&&!extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).startsWith("audio/"))i++;
            if(i==extractor.getTrackCount())return;
            load(ctx);extractor.selectTrack(i);
            MediaFormat f=extractor.getTrackFormat(i);
            int channels=f.getInteger(MediaFormat.KEY_CHANNEL_COUNT),rate=f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            codec=MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));codec.configure(f,null,null,0);codec.start();
            try(Recognizer rec=new Recognizer(model,16000f)){
                MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
                long ms=0;boolean end=false;int phase=0,stalls=0;
                while(!Indexer.stop&&!db.removed(m)){
                    if(!end){
                        int slot=codec.dequeueInputBuffer(10000);
                        if(slot>=0){
                            int n=extractor.readSampleData(codec.getInputBuffer(slot),0);
                            end=n<0;codec.queueInputBuffer(slot,0,Math.max(n,0),end?0:extractor.getSampleTime(),end?MediaCodec.BUFFER_FLAG_END_OF_STREAM:0);
                            if(!end)extractor.advance();
                        }
                    }
                    int slot=codec.dequeueOutputBuffer(info,10000);
                    if(slot==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                        MediaFormat of=codec.getOutputFormat();
                        channels=of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);rate=of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                        if(of.getInteger(MediaFormat.KEY_PCM_ENCODING,2)!=AudioFormat.ENCODING_PCM_16BIT)throw new IOException("采样格式不兼容");
                    }
                    if(slot<0){if(++stalls>1500)throw new IOException("解码超时");continue;}
                    stalls=0;
                    if(info.size>0){
                        ByteBuffer b=codec.getOutputBuffer(slot).order(ByteOrder.nativeOrder());
                        b.position(info.offset);b.limit(info.offset+info.size);
                        short[] pcm=new short[8+(int)((long)info.size*8000/(channels*rate))];int n=0;
                        while(b.remaining()>=2*channels){
                            int sum=0;for(int ch=0;ch<channels;ch++)sum+=b.getShort();
                            phase+=16000;while(phase>=rate){phase-=rate;pcm[n++]=(short)(sum/channels);}
                        }
                        if(n>0&&rec.acceptWaveForm(pcm,n)){
                            add(db,m,ms,rec.getResult());ms=Math.max(ms+1,info.presentationTimeUs/1000);
                        }
                    }
                    codec.releaseOutputBuffer(slot,false);
                    if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)break;
                }
                add(db,m,ms,rec.getFinalResult());
            }
        }finally{if(codec!=null)codec.release();extractor.release();}
    }
    private void add(Media.Store db,Media m,long ms,String json){
        String words=Media.json(json).optString("text").replace(" ","");
        if(!words.isEmpty())db.add(m,"voice",ms,null,words);
    }
    public void close(){if(model!=null)model.close();}
}
