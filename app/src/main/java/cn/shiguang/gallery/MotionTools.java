package cn.shiguang.gallery;

import android.graphics.*;
import android.media.MediaMetadataRetriever;
import android.content.res.AssetFileDescriptor;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.widget.*;
import com.squareup.gifencoder.GifEncoder;
import com.squareup.gifencoder.ImageOptions;
import java.util.*;
import java.io.*;
import java.util.concurrent.TimeUnit;
import static cn.shiguang.gallery.Ui.*;

/** 对可识别的动态 JPEG 只做读取。视频保留原始片段，静态副本不继承动态标记。 */
final class MotionTools {
    final Viewer viewer;
    final Main a;
    final Media photo;
    final int token;
    MotionTools(Viewer v){viewer=v;a=v.a;photo=v.m;token=v.serial;}
    // 直接限定附加 MP4 的字节范围，筛选时不会把每个片段写到缓存目录。
    static final class Track {
        int shortEdge;long ms;String codec;
        boolean accepts(int length,int pixels,int format){
            if(length>0&&(ms<=0||(length==1?ms>=2000:length==2?ms<2000||ms>4000:ms<=4000)))return false;
            if(pixels>0&&(shortEdge<=0||(pixels==1?shortEdge>=720:pixels==2?shortEdge<720||shortEdge>=1080:shortEdge<1080)))return false;
            return format==0||(format==1?"video/avc":"video/hevc").equals(codec);
        }
        static Track read(Main a,Media m)throws Exception{
            if(!a.has("ACCESS_MEDIA_LOCATION"))throw new IOException("需要读取原件位置权限");
            long offset=m.meta.optLong("motion");
            if(offset<=0||offset>=m.size)throw new IOException();
            MediaExtractor ex=new MediaExtractor();
            try(AssetFileDescriptor fd=a.getContentResolver().openAssetFileDescriptor(
                    android.provider.MediaStore.setRequireOriginal(m.uri),"r")){
                if(fd==null)throw new IOException();
                ex.setDataSource(fd.getFileDescriptor(),fd.getStartOffset()+offset,m.size-offset);
                for(int i=0;i<ex.getTrackCount();i++){
                    MediaFormat info=ex.getTrackFormat(i);String type=info.getString(MediaFormat.KEY_MIME);
                    if(type==null||!type.startsWith("video/"))continue;
                    Track track=new Track();track.codec=type;
                    track.shortEdge=Math.min(info.getInteger(MediaFormat.KEY_WIDTH,0),info.getInteger(MediaFormat.KEY_HEIGHT,0));
                    track.ms=info.getLong(MediaFormat.KEY_DURATION,0)/1000;return track;
                }
                throw new IOException();
            }finally{ex.release();}
        }
    }
    static void filter(Main a){
        Ui.Sheet s=a.new Sheet("动态片段筛选");
        Spinner[] options=new Spinner[3];
        String[][] labels={{"不限时长","不到 2 秒","2 至 4 秒","超过 4 秒"},{"不限短边分辨率","低于 720p","720p 至 1079p","1080p 及以上"},{"不限编码","H.264 / AVC","H.265 / HEVC"}};
        for(int i=0;i<3;i++){
            options[i]=new Spinner(a);options[i].setAdapter(a.spinnerAdapter(labels[i]));
            s.box.addView(options[i]);
        }
        s.box.addView(a.body("按附加视频轨道的参数筛选。无法读取片段信息的照片将跳过。"));
        s.confirm("开始筛选",()->{
            s.d.dismiss();int length=options[0].getSelectedItemPosition(),pixels=options[1].getSelectedItemPosition(),format=options[2].getSelectedItemPosition();
            List<Media> pool=new ArrayList<>(a.library),matched=new ArrayList<>();int[] failed={0};
            a.work("读取动态片段信息…",()->{
                for(Media m:pool)if(m.motion()){
                    if(a.isDestroyed())return;
                    try{if(Track.read(a,m).accepts(length,pixels,format))matched.add(m);}
                    catch(Exception unavailable){failed[0]++;}
                }
            },()->{
                a.toast("匹配 "+matched.size()+" 项，跳过 "+failed[0]+" 项");
                if(!matched.isEmpty())a.album("动态筛选",matched,Main.AlbumKind.FIXED);
            });
        });s.open();
    }
    void open(){
        Ui.Sheet s=a.new Sheet("动态照片");
        s.box.addView(a.body("长按照片播放。导出会新建文件，视频可能含声音和位置信息。静音只影响预览。"));
        CheckBox mute=new CheckBox(a),loop=new CheckBox(a);
        mute.setText("播放时静音");loop.setText("循环播放");mute.setTextColor(a.ink);loop.setTextColor(a.ink);
        mute.setChecked(a.p.getBoolean("motionMute",false));loop.setChecked(a.p.getBoolean("motionLoop",false));
        mute.setOnCheckedChangeListener((v,on)->a.p.edit().putBoolean("motionMute",on).apply());
        loop.setOnCheckedChangeListener((v,on)->a.p.edit().putBoolean("motionLoop",on).apply());
        s.box.addView(mute);s.box.addView(loop);
        s.option("play","播放动态","点击视频上方的停止按钮退出",()->viewer.motion(photo,token));
        s.option("photo","逐帧选图","按视频帧浏览并保存选中的一帧",()->prepare(true));
        s.option("edit","另存静态主画面","标准 JPEG · 最长边 6144 像素，最多 1600 万像素",()->save(-1));
        s.option("albums","提取动态视频","保存为独立的 MP4",()->prepare(false));
        s.option("share","分享为视频","仅分享 MP4 片段",()->share(false));
        s.option("share","分享为 GIF","最长 6 秒，最多 48 帧，无声循环",()->share(true));s.open();
    }
    private static File extract(Main a,Media m)throws Exception{
        long offset=m.meta.optLong("motion");
        if(offset<=0||offset>=m.size)throw new IOException("未找到可用的动态片段");
        File f=File.createTempFile("motion-",".mp4",a.getCacheDir());
        boolean ok=false;
        try{
            try(InputStream in=m.open(a,true);FileOutputStream out=new FileOutputStream(f)){
                Metadata.skip(in,offset);Metadata.copy(in,out);
            }
            Metadata.verifyMovie(f);ok=true;return f;
        }finally{if(!ok)f.delete();}
    }
    private void checkPhoto()throws IOException{
        if(viewer.serial!=token)throw new IOException("动态照片已切换，请重新选择");
        Media.requireCurrent(a,Collections.singletonList(photo),false);
    }
    File ensure()throws Exception{
        if(!a.has("ACCESS_MEDIA_LOCATION"))throw new IOException("请先允许「读取照片原件位置」以提取动态片段");
        checkPhoto();
        File active=viewer.useTemp(token);
        if(active!=null)return active;
        File created=extract(a,photo);
        try{checkPhoto();}catch(Exception changed){created.delete();throw changed;}
        viewer.setTemp(token,created);
        active=viewer.useTemp(token);
        if(active==null)throw new IOException("动态片段已关闭");
        return active;
    }
    void prepare(boolean browse){
        int[] count={0};
        a.work("读取动态片段…",()->{
            File file=ensure();
            try{
                if(browse){
                    try(MediaMetadataRetriever r=reader(file)){
                        String n=r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT);
                        if(n!=null)count[0]=Integer.parseInt(n);
                        if(count[0]<1)throw new IOException("系统未提供逐帧信息，可尝试提取视频");
                    }
                }else{
                    Media video=new Media();video.video=true;video.mime="video/mp4";
                    Metadata.duplicate(a,video,file,"拾光","动态_"+System.currentTimeMillis()+".mp4");
                }
            }finally{viewer.releaseTemp(file);}
        },()->{if(viewer.serial==token&&browse)frames(count[0]);else if(!browse)a.toast("已保存视频到 DCIM/拾光");});
    }
    MediaMetadataRetriever reader(File file)throws Exception{
        MediaMetadataRetriever r=new MediaMetadataRetriever();
        try{r.setDataSource(file.getAbsolutePath());return r;}catch(Exception e){r.release();throw e;}
    }
    static Bitmap frame(MediaMetadataRetriever r,int i)throws IOException{
        Bitmap b=r.getFrameAtIndex(i);
        if(b==null)throw new IOException("这一帧无法解码");return b;
    }
    void frames(int count){
        Ui.Sheet s=a.new Sheet("逐帧选图");
        ImageView picture=new ImageView(a);picture.setBackgroundColor(Color.BLACK);
        s.box.addView(picture,MATCH,Math.min(a.width(),a.dp(330)));
        TextView position=a.body("");s.box.addView(position);
        SeekBar slider=new SeekBar(a);slider.setMax(count-1);s.box.addView(slider);
        LinearLayout row=a.row();s.box.addView(row);
        row.addView(a.pill("上一帧",false,()->slider.setProgress(slider.getProgress()-1)),a.weight());
        a.space(row,8);row.addView(a.pill("下一帧",false,()->slider.setProgress(slider.getProgress()+1)),a.weight());
        java.util.concurrent.atomic.AtomicInteger shown=new java.util.concurrent.atomic.AtomicInteger(-1),revision=new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.ExecutorService loader=java.util.concurrent.Executors.newSingleThreadExecutor();
        Runnable[] pending={null};
        Runnable refresh=()->{
            int id=revision.incrementAndGet(),i=slider.getProgress();shown.set(-1);
            position.setText("第 "+(i+1)+" / "+count+" 帧 · 加载中");
            if(pending[0]!=null)a.ui.removeCallbacks(pending[0]);
            pending[0]=()->{
                if(loader.isShutdown()||id!=revision.get())return;
                try{
                    loader.execute(()->{
                        if(id!=revision.get())return;
                        File file=viewer.useTemp(token);
                        if(file==null){a.ui.post(()->{if(id==revision.get())position.setText("动态片段已关闭");});return;}
                        try(MediaMetadataRetriever r=reader(file)){
                            Bitmap bitmap=frame(r,i);
                            a.ui.post(()->{
                                if(!s.d.isShowing()||id!=revision.get()){bitmap.recycle();return;}
                                picture.setImageBitmap(bitmap);shown.set(i);position.setText("第 "+(i+1)+" / "+count+" 帧");
                            });
                        }catch(Throwable failure){a.ui.post(()->{if(id==revision.get())position.setText("此帧无法读取，请选择其他帧");});}
                        finally{viewer.releaseTemp(file);}
                    });
                }catch(java.util.concurrent.RejectedExecutionException ignored){}
            };
            a.ui.postDelayed(pending[0],80);
        };
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar s){}
            public void onStopTrackingTouch(SeekBar s){}
            public void onProgressChanged(SeekBar s,int i,boolean user){refresh.run();}
        });
        s.confirm("保存这一帧",()->{
            if(shown.get()<0||shown.get()!=slider.getProgress()){a.toast("请等待这一帧加载");return;}
            int chosen=shown.get();s.d.dismiss();save(chosen);
        });
        s.d.setOnDismissListener(d->{revision.incrementAndGet();if(pending[0]!=null)a.ui.removeCallbacks(pending[0]);loader.shutdownNow();});
        s.open();refresh.run();
    }
    void save(int index){
        a.work("正在保存静态图…",()->{
            Bitmap bitmap;
            if(index<0){checkPhoto();bitmap=Engine.photo(a,photo,6144,16000000);}
            else{
                File file=ensure();
                try(MediaMetadataRetriever r=reader(file)){bitmap=frame(r,index);}
                finally{viewer.releaseTemp(file);}
            }
            File f=null;
            try{
                f=File.createTempFile("still-",".jpg",a.getCacheDir());
                try(FileOutputStream out=new FileOutputStream(f)){
                    if(android.os.Build.VERSION.SDK_INT>=34&&bitmap.hasGainmap())bitmap.setGainmap(null);
                    if(!bitmap.compress(Bitmap.CompressFormat.JPEG,97,out))throw new IOException("无法编码图片");
                }
                checkPhoto();Metadata.duplicate(a,photo,f,"拾光","选图_"+System.currentTimeMillis()+".jpg");
            }finally{bitmap.recycle();if(f!=null)f.delete();}
        },()->a.toast("已另存到 DCIM/拾光"));
    }
    static void gif(MediaMetadataRetriever r,OutputStream out)throws Exception{
        String duration=r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
        if(duration==null)throw new IOException("无法读取动态时长");
        long ms=Math.min(6000,Long.parseLong(duration));
        if(ms<=0)throw new IOException("无法读取动态时长");
        GifEncoder encoder=null;
        ImageOptions options=new ImageOptions().setDelay(125,TimeUnit.MILLISECONDS);
        for(long t=0;t<ms;t+=125){
            Bitmap b=r.getScaledFrameAtTime(t*1000,MediaMetadataRetriever.OPTION_CLOSEST,360,360);
            if(b==null)throw new IOException("无法读取动态帧");
            try{
                int w=b.getWidth(),h=b.getHeight();
                if(encoder==null)encoder=new GifEncoder(out,w,h,0);
                int[] rgb=new int[w*h];b.getPixels(rgb,0,w,0,0,w,h);
                // 固定 3/3/2 位调色板，限制编码内存和每帧量化成本。
                for(int i=0;i<rgb.length;i++)rgb[i]=(rgb[i]&0xe0e0c0)|0x101020;
                encoder.addImage(rgb,w,options);
            }finally{b.recycle();}
        }
        if(encoder==null)throw new IOException("无法读取动态帧");
        encoder.finishEncoding();
    }
    void share(boolean gif){
        ShareFiles.sweep(a);
        File out=new File(ShareFiles.folder(a),UUID.randomUUID()+(gif?".gif":".mp4"));
        a.work("正在生成分享副本…",()->{
            File file=ensure();boolean ok=false;
            try{
                try(BufferedOutputStream stream=new BufferedOutputStream(new FileOutputStream(out))){
                    if(gif)try(MediaMetadataRetriever r=reader(file)){gif(r,stream);}
                    else try(FileInputStream in=new FileInputStream(file)){Metadata.copy(in,stream);}
                }
                checkPhoto();ok=true;
            }finally{viewer.releaseTemp(file);if(!ok)out.delete();}
        },()->a.send(new ArrayList<>(Collections.singletonList(Uri.parse("content://cn.shiguang.gallery.out/"+out.getName())))));
    }
}
