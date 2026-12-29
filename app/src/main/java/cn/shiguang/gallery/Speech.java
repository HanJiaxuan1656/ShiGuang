package cn.shiguang.gallery;

import android.content.Context;
import android.media.*;
import java.util.zip.*;
import java.io.*;
import java.nio.*;
import org.vosk.*;

final class Speech implements AutoCloseable {
    private Model model;
    private void deleteTree(File target){
        File[] children=target.listFiles();
        if(children!=null)for(File child:children)deleteTree(child);
        target.delete();
    }
    private void load(Context ctx)throws IOException{
        if(model!=null)return;
        File dir=ctx.getNoBackupFilesDir(),folder=new File(dir,"vosk-model-small-cn-0.22");
        File flag=new File(folder,".complete");
        if(!flag.exists()){
            File staging=new File(dir,"vosk-model-staging");
            if(staging.exists())deleteTree(staging);
            try{
                try(ZipInputStream zip=new ZipInputStream(new BufferedInputStream(ctx.getAssets().open("vosk.zip")))){
                    ZipEntry e;
                    while((e=zip.getNextEntry())!=null){
                        if(e.isDirectory())continue;
                        File dst=new File(staging,e.getName());
                        if(!dst.getCanonicalPath().startsWith(staging.getCanonicalPath()+File.separator))throw new IOException();
                        dst.getParentFile().mkdirs();
                        try(OutputStream out=new FileOutputStream(dst)){Metadata.copy(zip,out);}
                    }
                }
                File unpacked=new File(staging,folder.getName());
                if(!unpacked.isDirectory())throw new IOException("语音模型压缩包结构异常");
                new File(unpacked,".complete").createNewFile();
                if(folder.exists())deleteTree(folder);
                if(!unpacked.renameTo(folder))throw new IOException("无法保存语音模型");
            }finally{if(staging.exists())deleteTree(staging);}
        }
        try{model=new Model(folder.getAbsolutePath());}
        catch(IOException|RuntimeException damaged){
            flag.delete();throw damaged;
        }
    }
    void transcript(Context ctx,Media m,Media.Store db)throws Exception{
        MediaExtractor extractor=new MediaExtractor();MediaCodec codec=null;
        try{
            extractor.setDataSource(ctx,m.uri,null);
            int i=0;
            while(i<extractor.getTrackCount()){
                String mime=extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if(mime!=null&&mime.startsWith("audio/"))break;
                i++;
            }
            if(i==extractor.getTrackCount())return;
            load(ctx);extractor.selectTrack(i);
            MediaFormat f=extractor.getTrackFormat(i);
            int channels=f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)?f.getInteger(MediaFormat.KEY_CHANNEL_COUNT):0;
            int rate=f.containsKey(MediaFormat.KEY_SAMPLE_RATE)?f.getInteger(MediaFormat.KEY_SAMPLE_RATE):0;
            codec=MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));codec.configure(f,null,null,0);codec.start();
            try{
                MediaFormat initial=codec.getOutputFormat();
                if(initial.containsKey(MediaFormat.KEY_CHANNEL_COUNT))channels=initial.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                if(initial.containsKey(MediaFormat.KEY_SAMPLE_RATE))rate=initial.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                if(initial.getInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT)!=AudioFormat.ENCODING_PCM_16BIT)
                    throw new IOException("采样格式不兼容");
            }catch(IllegalStateException ignored){}
            try(Recognizer rec=new Recognizer(model,16000f)){
                rec.setWords(true);
                MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
                long ms=0;boolean end=false;int phase=0,stalls=0;
                while(!Indexer.stop&&!db.removed(m)){
                    if(!end){
                        int slot=codec.dequeueInputBuffer(10000);
                        if(slot>=0){
                            ByteBuffer inBuf=codec.getInputBuffer(slot);
                            if(inBuf!=null){
                                int n=extractor.readSampleData(inBuf,0);
                                end=n<0;codec.queueInputBuffer(slot,0,Math.max(n,0),end?0:extractor.getSampleTime(),end?MediaCodec.BUFFER_FLAG_END_OF_STREAM:0);
                                if(!end)extractor.advance();
                            }
                        }
                    }
                    int slot=codec.dequeueOutputBuffer(info,10000);
                    if(slot==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                        MediaFormat of=codec.getOutputFormat();
                        if(of.containsKey(MediaFormat.KEY_CHANNEL_COUNT))channels=of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                        if(of.containsKey(MediaFormat.KEY_SAMPLE_RATE)){
                            int nextRate=of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                            if(nextRate!=rate){rate=nextRate;phase=0;}
                        }
                        if(of.getInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT)!=AudioFormat.ENCODING_PCM_16BIT)throw new IOException("采样格式不兼容");
                        stalls=0;continue;
                    }
                    if(slot<0){if(++stalls>1500)throw new IOException("解码超时");continue;}
                    stalls=0;
                    if(info.size>0){
                        if(channels<=0||rate<=0)throw new IOException("音频参数无效");
                        ByteBuffer raw=codec.getOutputBuffer(slot);
                        if(raw!=null&&info.offset>=0&&info.offset<=raw.capacity()-info.size){
                            ByteBuffer b=raw.order(ByteOrder.nativeOrder());
                            b.position(info.offset);b.limit(info.offset+info.size);
                            long frames=info.size/(2L*channels);
                            int cap=(int)((phase+frames*16000L)/rate)+2;
                            short[] pcm=new short[Math.max(8,cap)];int n=0;
                            while(b.remaining()>=2*channels){
                                int sum=0;for(int ch=0;ch<channels;ch++)sum+=b.getShort();
                                phase+=16000;while(phase>=rate){phase-=rate;pcm[n++]=(short)(sum/channels);}
                            }
                            if(n>0&&rec.acceptWaveForm(pcm,n)){
                                add(db,m,ms,rec.getResult());ms=Math.max(ms+1,info.presentationTimeUs/1000);
                            }
                        }
                    }
                    codec.releaseOutputBuffer(slot,false);
                    if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)break;
                }
                if(!Indexer.stop&&!db.removed(m))add(db,m,ms,rec.getFinalResult());
            }
        }finally{if(codec!=null)codec.release();extractor.release();}
    }
    private void add(Media.Store db,Media m,long ms,String json){
        org.json.JSONObject parsed=Media.json(json);
        String words=parsed.optString("text").trim().replaceAll("(?<=[\\u4e00-\\u9fff])\\s+(?=[\\u4e00-\\u9fff])","");
        if(words.isEmpty())return;
        org.json.JSONArray items=parsed.optJSONArray("result");
        long at=ms;
        if(items!=null&&items.length()>0){
            double start=items.optJSONObject(0)!=null?items.optJSONObject(0).optDouble("start",-1):-1;
            if(start>=0)at=Math.round(start*1000);
        }
        db.add(m,"voice",at,null,words);
    }
    public void close(){if(model!=null)model.close();}
}
