package cn.shiguang.gallery;

import ai.onnxruntime.*;
import android.content.Context;
import android.graphics.*;
import android.media.FaceDetector;
import java.io.*;
import java.util.*;
import java.nio.*;
import static cn.shiguang.gallery.Media.*;

final class Engine implements AutoCloseable {
    private final Map<String,OrtSession> sessions=new HashMap<>();
    private final Context c;
    private List<String> keys;
    private Map<String,Integer> vocab;
    // 只在进程内缓存有限的文本向量；不把查询历史写入磁盘。缓存命中时无需打开模型。
    private static final Map<String,byte[]> textCache=Collections.synchronizedMap(
            new LinkedHashMap<String,byte[]>(128,.75f,true){
                protected boolean removeEldestEntry(Map.Entry<String,byte[]> e){return size()>128;}
            });
    static void clearTextCache(){textCache.clear();}
    Engine(Context c){this.c=c;}
    private static synchronized File asset(Context c,String name)throws Exception{
        File dst=new File(c.getNoBackupFilesDir(),"v1-"+name);
        if(!dst.exists()){
            File tmp=new File(dst+".tmp");
            try(InputStream in=c.getAssets().open(name); FileOutputStream out=new FileOutputStream(tmp)){
                Metadata.copy(in,out);
            }
            if(!tmp.renameTo(dst)){tmp.delete();throw new IOException("无法加载模型");}
        }
        return dst;
    }
    private OrtSession session(String name)throws Exception{
        if(!sessions.containsKey(name)){
            try(OrtSession.SessionOptions op=new OrtSession.SessionOptions()){
                op.setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR);
                op.setIntraOpNumThreads(2);op.setInterOpNumThreads(1);
                op.setMemoryPatternOptimization(false);op.setCPUArenaAllocator(false);
                sessions.put(name,OrtEnvironment.getEnvironment().createSession(asset(c,name+".onnx").getAbsolutePath(),op));
            }
        }
        return sessions.get(name);
    }
    public void close(){
        for(OrtSession s:sessions.values())try{s.close();}catch(Exception ignore){}
        sessions.clear();
    }
    static Bitmap photo(Context c,Media m,int max)throws IOException{
        return photo(c,m,max,Double.POSITIVE_INFINITY);
    }
    static Bitmap photo(Context c,Media m,int max,double pixels)throws IOException{
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.getContentResolver(),m.uri),(dec,info,src)->{
            int w=info.getSize().getWidth(),h=info.getSize().getHeight();
            if(w<=0||h<=0)return;
            double factor=Math.min(1,(double)max/Math.max(w,h));
            dec.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            dec.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
            // 超长截图保留文字细节，同时限制解码像素数，避免 6144² 的峰值内存。
            factor=Math.min(factor,Math.sqrt(pixels/w/h));
            dec.setTargetSize(Math.max(1,(int)(w*factor)),Math.max(1,(int)(h*factor)));
        });
    }
    static byte[] encode(float[] v){
        double norm=0;for(float x:v){double d=x;norm+=d*d;}
        norm=Math.sqrt(Math.max(norm,1e-14));
        byte[] bytes=new byte[v.length];
        for(int i=0;i<v.length;i++)bytes[i]=(byte)Math.round(v[i]*127/norm);
        return bytes;
    }
    static double sim(byte[] a,byte[] b){
        if(a==null||b==null||a.length!=b.length)return -1;
        int dot=0,na=0,nb=0;
        for(int i=0;i<a.length;i++){dot+=a[i]*b[i];na+=a[i]*a[i];nb+=b[i]*b[i];}
        return dot/Math.sqrt(Math.max(1,(double)na*nb));
    }
    List<String> lines(String file)throws Exception{
        List<String> items=new ArrayList<>();
        try(BufferedReader br=new BufferedReader(new InputStreamReader(c.getAssets().open(file),"UTF-8"))){
            String l;while((l=br.readLine())!=null)items.add(l);
        }return items;
    }
    private static final java.util.regex.Pattern WORD_TOKENS=java.util.regex.Pattern.compile("[a-z0-9]+|[^\\s]");
    byte[] text(String phrase)throws Exception{
        String keyNorm=java.text.Normalizer.normalize(phrase,java.text.Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).trim();
        byte[] cached=textCache.get(keyNorm);
        if(cached!=null)return cached;
        if(vocab==null){
            Map<String,Integer> ids=new HashMap<>();int index=0;
            for(String token:lines("vocab.txt"))ids.putIfAbsent(token,index++);
            vocab=ids;
        }
        OrtSession s=session("text");
        long[][] ids=new long[1][52],mask=new long[1][52],types=new long[1][52];
        int i=0;ids[0][i++]=101;
        java.util.regex.Matcher m=WORD_TOKENS.matcher(keyNorm);
        while(i<51&&m.find()){
            String word=m.group();
            for(int start=0;start<word.length()&&i<51;){
                int end=Math.min(word.length(),start+100),id=-1;
                while(end>start){
                    id=vocab.getOrDefault((start==0?"":"##")+word.substring(start,end),-1);
                    if(id>=0)break;end--;
                }
                ids[0][i++]=id<0?100:id;start=id<0?word.length():end;
            }
        }
        ids[0][i++]=102;Arrays.fill(mask[0],0,i,1L);
        Map<String,OnnxTensor> in=new HashMap<>();
        try{
            for(String key:s.getInputNames()){
                long[][] x=key.contains("mask")?mask:key.contains("type")?types:ids;
                in.put(key,OnnxTensor.createTensor(OrtEnvironment.getEnvironment(),x));
            }
            try(OrtSession.Result out=s.run(in)){
                byte[] vector=encode(((float[][])out.get(0).getValue())[0]);
                if(keyNorm.length()<=200)textCache.put(keyNorm,vector);
                return vector;
            }
        }finally{for(OnnxTensor t:in.values())t.close();}
    }
    static final float[] MEAN={.48145466f,.4578275f,.40821073f},STD={.26862954f,.26130258f,.27577711f},
        OCR_M={.485f,.456f,.406f},OCR_S={.229f,.224f,.225f},HALF={.5f,.5f,.5f};
    Object image(String model,Bitmap src,int w,int h,float[] mean,float[] sd,boolean bgr)throws Exception{
        OrtSession s=session(model);
        int n=w*h; int[] p=new int[n];
        Bitmap scaled=Bitmap.createScaledBitmap(src,w,h,true);
        try{scaled.getPixels(p,0,w,0,0,w,h);}finally{if(scaled!=src)scaled.recycle();}
        float[] input=new float[3*n];
        for(int ch=0;ch<3;ch++){
            int shift=(bgr?ch:2-ch)*8;
            for(int i=0;i<n;i++){
                float value=(p[i]>>shift)&255;
                input[ch*n+i]=mean==null?value:(value/255f-mean[ch])/sd[ch];
            }
        }
        try(OnnxTensor t=OnnxTensor.createTensor(OrtEnvironment.getEnvironment(),FloatBuffer.wrap(input),new long[]{1,3,h,w});
            OrtSession.Result result=s.run(Collections.singletonMap(s.getInputNames().iterator().next(),t))){
            return result.get(0).getValue();
        }
    }
    byte[] visual(Bitmap photo)throws Exception{
        int side=Math.min(photo.getWidth(),photo.getHeight());
        Bitmap crop=Bitmap.createBitmap(photo,(photo.getWidth()-side)/2,(photo.getHeight()-side)/2,side,side);
        try{return fullFrame(crop);}finally{if(crop!=photo)crop.recycle();}
    }
    byte[] fullFrame(Bitmap photo)throws Exception{
        return encode(((float[][])image("visual",photo,224,224,MEAN,STD,false))[0]);
    }
    String ocr(Bitmap b)throws Exception{return ocr(b,null);}
    String ocr(Bitmap b,List<ReadText.Line> regions)throws Exception{
        if(keys==null){keys=lines("ppocr_keys_v1.txt");keys.add(" ");}
        float ratio=Math.min(1,768f/Math.max(b.getWidth(),b.getHeight()));
        int w=32*Math.max(1,Math.round(b.getWidth()*ratio/32)),h=32*Math.max(1,Math.round(b.getHeight()*ratio/32));
        float[][] prob=((float[][][][])image("det",b,w,h,OCR_M,OCR_S,true))[0][0];
        StringBuilder text=new StringBuilder();int[] queue=new int[w*h];int count=0;
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            if(prob[y][x]<.38f)continue;
            int left=x,right=x,top=y,bottom=y,tail=1;queue[0]=y*w+x;prob[y][x]=0;
            for(int head=0;head<tail;head++){
                int pos=queue[head],cx=pos%w,cy=pos/w;
                left=Math.min(cx,left);right=Math.max(cx,right);top=Math.min(cy,top);bottom=Math.max(cy,bottom);
                for(int yy=Math.max(cy-1,0);yy<=Math.min(cy+1,h-1);yy++)
                    for(int xx=Math.max(cx-1,0);xx<=Math.min(cx+1,w-1);xx++)if(prob[yy][xx]>=.38f){
                        prob[yy][xx]=0;queue[tail++]=yy*w+xx;
                    }
            }
            if(tail<12||right-left<4||bottom-top<2||bottom-top>2*(right-left))continue;
            int pad=Math.max(2,(bottom-top)*3/4);
            Rect r=new Rect(Math.max(0,left-pad)*b.getWidth()/w,Math.max(0,top-pad)*b.getHeight()/h,
                Math.min(w,right+pad+1)*b.getWidth()/w,Math.min(h,bottom+pad+1)*b.getHeight()/h);
            if(r.width()<=0||r.height()<=0)continue;
            Bitmap part=Bitmap.createBitmap(b,r.left,r.top,r.width(),r.height());
            float[][] scores;
            try{scores=((float[][][])image("rec",part,Math.max(32,Math.min(960,48*r.width()/r.height())),48,HALF,HALF,true))[0];}
            finally{if(part!=b)part.recycle();}
            int last=-1;StringBuilder word=new StringBuilder();
            for(float[] row:scores){
                int best=0;for(int j=1;j<row.length;j++)if(row[j]>row[best])best=j;
                if(best==0||row[best]<=.35f)last=0;
                else if(best<=keys.size()){
                    if(best!=last)word.append(keys.get(best-1));
                    last=best;
                }
            }
            if(word.length()>0){
                text.append(word).append(' ');
                if(regions!=null)regions.add(new ReadText.Line(new Rect(left*b.getWidth()/w,top*b.getHeight()/h,
                        (right+1)*b.getWidth()/w,(bottom+1)*b.getHeight()/h),word.toString()));
            }
            if(++count>=(regions==null?48:160)||regions==null&&Indexer.stop)return text.toString();
        }
        return text.toString();
    }
    void faces(Bitmap b,Media m,long ms,Media.Store db)throws Exception{
        int w=b.getWidth()&~1,h=b.getHeight();if(w<32||h<32)return;
        Bitmap rgb=Bitmap.createBitmap(w,h,Bitmap.Config.RGB_565);
        FaceDetector.Face[] list=new FaceDetector.Face[10];
        int found;
        try{new Canvas(rgb).drawBitmap(b,0,0,null);found=new FaceDetector(w,h,list.length).findFaces(rgb,list);}
        finally{rgb.recycle();}
        for(int i=0;i<found;i++){
            FaceDetector.Face f=list[i];if(f.confidence()<.45||f.eyesDistance()<10)continue;
            PointF eye=new PointF();f.getMidPoint(eye);float scale=35.2f/f.eyesDistance();
            Bitmap aligned=Bitmap.createBitmap(112,112,Bitmap.Config.ARGB_8888);
            byte[] face;ByteArrayOutputStream o=new ByteArrayOutputStream();
            try{
                Canvas cv=new Canvas(aligned);cv.translate(56,51.7f);cv.scale(scale,scale);cv.rotate(-f.pose(FaceDetector.Face.EULER_Z));cv.translate(-eye.x,-eye.y);
                cv.drawBitmap(b,0,0,new Paint(Paint.FILTER_BITMAP_FLAG));
                face=encode(((float[][])image("sface",aligned,112,112,null,null,false))[0]);
                aligned.compress(Bitmap.CompressFormat.JPEG,80,o);
            }finally{aligned.recycle();}
            db.add(m,"face",ms+i,face,android.util.Base64.encodeToString(o.toByteArray(),android.util.Base64.NO_WRAP));
        }
    }
}
