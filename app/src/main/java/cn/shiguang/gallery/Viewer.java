package cn.shiguang.gallery;

import android.app.AlertDialog;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.io.*;
import static cn.shiguang.gallery.Media.*;
import static cn.shiguang.gallery.Ui.*;

final class Viewer {
    final Main a;
    Media m;
    VideoView video;
    MediaController controls;
    volatile File temp;
    private final Object tempLock=new Object();
    private int tempUsers;
    private boolean tempDeletePending;
    File useTemp(){
        synchronized(tempLock){
            if(temp==null||!temp.isFile())return null;
            tempUsers++;return temp;
        }
    }
    void setTemp(File file){
        File stale=null;
        synchronized(tempLock){
            if(temp!=null&&temp!=file){
                if(tempUsers>0)tempDeletePending=true;
                else stale=temp;
            }
            temp=file;tempDeletePending=false;
        }
        if(stale!=null)stale.delete();
    }
    void releaseTemp(File file){
        File stale=null;
        synchronized(tempLock){
            if(tempUsers>0)tempUsers--;
            if(tempUsers==0&&tempDeletePending&&temp!=null){stale=temp;temp=null;tempDeletePending=false;}
            else if(tempUsers==0&&file!=null&&file!=temp)stale=file;
        }
        if(stale!=null)stale.delete();
    }
    FrameLayout stage;
    LinearLayout dock,top;
    boolean visible=true;
    int serial;
    Viewer(Main a){this.a=a;}
    void stop(){
        serial++;
        stopVideo();
        File stale=null;
        synchronized(tempLock){
            if(temp!=null){
                if(tempUsers>0)tempDeletePending=true;
                else{stale=temp;temp=null;tempDeletePending=false;}
            }
        }
        if(stale!=null)stale.delete();
    }
    // Keep the search field, adapter, hit offsets and scroll position while viewing a result.
    int retained;
    boolean favoritesChanged,openedDark;
    void searchPendingClear(){a.searchPending=false;favoritesChanged=false;}
    void removeViewer(){
        a.root.removeViews(retained,a.root.getChildCount()-retained);
    }
    void close(){
        stop();a.showing=false;a.viewer=null;
        if(retained==0||a.dark!=openedDark){a.render();return;}
        removeViewer();a.window(false);
        for(int i=0;i<retained;i++)a.root.getChildAt(i).setVisibility(View.VISIBLE);
        if(favoritesChanged&&a.lastSearch!=null&&a.lastSearch.filtersFavorites()||a.searchPending)a.runSearch(true);
        else a.refreshSelection();
    }
    void next(int by){
        int i=a.shown.indexOf(m)+by;if(i>=0&&i<a.shown.size())show(a.shown.get(i));else a.toast(by>0?"已经是最后一项":"已经是第一项");
    }
    void show(Media item){
        stop();int token=serial;
        if(!a.showing&&a.tab==2&&a.subset==null&&a.grid!=null){
            retained=a.root.getChildCount();openedDark=a.dark;
            a.input.clearFocus();
            for(int i=0;i<retained;i++)a.root.getChildAt(i).setVisibility(View.GONE);
        }
        m=item;a.showing=true;visible=true;
        removeViewer();a.window(true);top=a.row();a.pad(top,5,6);
        top.addView(a.icon("back","返回",Color.WHITE,this::close));
        LinearLayout l=a.col();l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.addView(a.txt(fmt(m.date(),"yyyy年M月d日"),16,Color.WHITE,true),WRAP,WRAP);
        TextView caption=a.txt(fmt(m.date(),"HH:mm")+(m.place().isEmpty()?"":"   ·   "+m.place()),12,0xffbbcac6,false);caption.setSingleLine();caption.setEllipsize(android.text.TextUtils.TruncateAt.END);l.addView(caption,WRAP,WRAP);
        top.addView(l,a.weight());if(!a.inTrash)top.addView(a.icon("more","更多",Color.WHITE,this::more));a.root.addView(top);
        stage=new FrameLayout(a);a.fill(a.root,stage);
        ImageView img=new ImageView(a);img.setScaleType(ImageView.ScaleType.FIT_CENTER);stage.addView(img,MATCH,MATCH);
        img.setImageBitmap(a.images.get(m.key+m.stamp()));
        if(!m.video){
            gestures(stage,img);
            if(!a.viewers.isShutdown())a.viewers.execute(()->{
                if(token!=serial)return;
                try{
                    Bitmap b=Engine.photo(a,item,3500,16000000);
                    a.ui.post(()->{if(token==serial)img.setImageBitmap(b);else b.recycle();});
                }catch(Exception|OutOfMemoryError e){
                    if(token==serial)a.toast(item.trashed?"系统未提供预览，仍可尝试恢复":"原图暂不可用");
                }
            });
        }
        Search.Hit result=a.hits.get(item);
        if(!m.video&&!a.inTrash&&result!=null&&result.why.contains("画面文字")&&a.lastSearch!=null){
            String words=a.lastSearch.highlight();
            TextView read=a.pill("定位文字",true,()->new ReadText(a).open(Collections.singletonList(item),words));
            FrameLayout.LayoutParams params=new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.BOTTOM|Gravity.END);
            params.setMargins(0,0,a.dp(16),a.dp(18));stage.addView(read,params);
        }
        if(m.motion()&&!a.inTrash){
            TextView live=a.pill("◉  播放动态",true,()->motion(item,token));
            FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.TOP|Gravity.START);
            lp.setMargins(a.dp(16),a.dp(18),0,0);stage.addView(live,lp);
        }
        if(m.video){
            Search.Hit hit=a.hits.get(m);play(m.uri,hit==null?0:(int)hit.ms);
        }
        dock=a.col();a.root.addView(dock);actions();
    }
    void play(Uri u,int offset){
        video=new VideoView(a);stage.addView(video,new FrameLayout.LayoutParams(MATCH,MATCH,Gravity.CENTER));
        controls=new MediaController(a);video.setMediaController(controls);controls.setAnchorView(video);
        VideoView playing=video;
        if(m.motion()){
            stopPlayback=a.pill("停止动态",true,this::stopVideo);
            stage.addView(stopPlayback,new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.TOP|Gravity.END));
        }
        video.setOnPreparedListener(mp->{
            if(video!=playing)return;
            if(m.motion()){
                mp.setLooping(a.p.getBoolean("motionLoop",false));
                if(a.p.getBoolean("motionMute",false))mp.setVolume(0,0);
            }
            if(offset>0)mp.seekTo(offset);mp.start();
        });
        video.setOnCompletionListener(mp->{if(video==playing&&m.motion())stopVideo();});
        video.setOnErrorListener((mp,x,y)->{a.toast("此片段暂不支持播放");if(video==playing)stopVideo();return true;});
        video.setVideoURI(u);
    }
    TextView stopPlayback;
    void stopVideo(){
        MediaController oldControls=controls;controls=null;
        if(oldControls!=null)oldControls.hide();
        VideoView old=video;video=null;
        if(old!=null){old.setMediaController(null);old.stopPlayback();stage.removeView(old);}
        if(stopPlayback!=null){stage.removeView(stopPlayback);stopPlayback=null;}
    }
    void motion(Media source,int token){
        if(video!=null)return;
        a.work("读取动态片段…",()->{
            File current=useTemp();
            if(current!=null){releaseTemp(current);return;}
            setTemp(MotionTools.extract(a,source));
        },()->{
            File current=temp;
            if(token==serial&&current!=null&&current.isFile())play(Uri.fromFile(current),0);
        });
    }
    void gestures(FrameLayout host,ImageView img){
        ScaleGestureDetector[] sgRef=new ScaleGestureDetector[1];
        GestureDetector g=new GestureDetector(a,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent e){return true;}
            public void onLongPress(MotionEvent e){if(m.motion()&&!a.inTrash)motion(m,serial);}
            public boolean onSingleTapConfirmed(MotionEvent e){visible=!visible;top.setVisibility(visible?0:4);dock.setVisibility(visible?0:4);return true;}
            public boolean onDoubleTap(MotionEvent e){
                if(img.getScaleX()>1.01f)zoom(img,1);
                else{img.setPivotX(e.getX());img.setPivotY(e.getY());zoom(img,2.4f);}
                return true;
            }
            public boolean onScroll(MotionEvent down,MotionEvent now,float dx,float dy){
                if(!sgRef[0].isInProgress()&&img.getScaleX()>1.01f){
                    img.setTranslationX(img.getTranslationX()-dx);img.setTranslationY(img.getTranslationY()-dy);
                    clamp(img);
                }
                return true;
            }
            public boolean onFling(MotionEvent start,MotionEvent end,float x,float y){
                if(sgRef[0].isInProgress()||img.getScaleX()>1.01f||start==null)return false;
                if(Math.abs(x)>Math.abs(y)&&Math.abs(x)>300)next(x<0?1:-1);
                else if(y>500)close();else if(y< -500&&!a.inTrash)info();
                return true;
            }
        });
        ScaleGestureDetector sg=sgRef[0]=new ScaleGestureDetector(a,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            public boolean onScale(ScaleGestureDetector d){zoom(img,img.getScaleX()*d.getScaleFactor());return true;}
        });
        host.setOnTouchListener((v,e)->{sg.onTouchEvent(e);g.onTouchEvent(e);return true;});
    }
    void clamp(ImageView v){
        float s=v.getScaleX(),maxX=Math.max(0,v.getWidth()*(s-1)/2f),maxY=Math.max(0,v.getHeight()*(s-1)/2f);
        v.setTranslationX(Math.max(-maxX,Math.min(maxX,v.getTranslationX())));
        v.setTranslationY(Math.max(-maxY,Math.min(maxY,v.getTranslationY())));
    }
    void zoom(ImageView v,float scale){
        float s=Math.max(1,Math.min(6,scale));v.setScaleX(s);v.setScaleY(s);
        if(s==1){v.setTranslationX(0);v.setTranslationY(0);v.setPivotX(v.getWidth()/2f);v.setPivotY(v.getHeight()/2f);}
        else clamp(v);
    }
    void actions(){
        dock.removeAllViews();a.pad(dock,6,8);
        if(a.inTrash){
            dock.addView(a.txt(m.name+" · "+m.remaining(System.currentTimeMillis()),14,Color.WHITE,false));
            LinearLayout buttons=a.row();dock.addView(buttons);
            a.trashActions(buttons,Collections.singletonList(m));
            return;
        }
        if(!m.tags().isEmpty()){
            TextView text=a.txt("# "+m.tags().replace(" ","    # "),13,0xff9fdfd0,false);text.setSingleLine();a.pad(text,12,8);dock.addView(text);
        }
        LinearLayout r=a.row();dock.addView(r);int white=Color.WHITE;
        List<Media> one=Collections.singletonList(m);
        r.addView(a.action("share","分享",white,()->a.share(one)),a.weight());
        r.addView(a.action("edit","编辑信息",white,()->new Editor(a,one).open()),a.weight());
        r.addView(a.action(a.fav(m)?"heart":"favorite","收藏",a.fav(m)?0xffff866a:white,()->{
            a.p.edit().putBoolean("fav:"+m.key,!a.fav(m)).apply();favoritesChanged=true;actions();
        }),a.weight());
        r.addView(a.action("info","详情",white,this::info),a.weight());
        r.addView(a.action("trash","回收站",white,()->a.trash(one)),a.weight());
    }
    void more(){
        Ui.Sheet s=a.new Sheet("更多");
        if(retained>0&&a.lastSearch!=null){
            String why=a.lastSearch.explanation(m);
            if(!why.isEmpty())s.option("info","为什么找到这项",why,()->a.showText("命中原因",why));
        }
        if(retained>0&&a.lastSearch!=null&&!a.lastSearch.feedbackKey.isEmpty())
            s.option("search","调整搜索结果","标记相关或隐藏误匹配",()->a.searchFeedback(m));
        if(!m.video){
            s.option("search","框选搜图","选择局部画面，匹配本机照片与视频",()->new ImageQuery(a,m,false).open());
            s.option("select","提取文字与识码","识别文字、二维码或条形码",()->new ReadText(a).open(Collections.singletonList(m),a.lastSearch==null?"":a.lastSearch.highlight()));
        }
        if(m.motion())s.option("play","动态照片","逐帧选图、提取视频、循环与分享",()->{stopVideo();new MotionTools(this).open();});
        s.option("select","管理标签","追加、删除或合并",()->new Tags(a).edit(Collections.singletonList(m)));
        s.option("albums","加入相册","选择或新建虚拟相册",()->new CollectionsPage(a).add(Collections.singletonList(m)));
        s.option("edit","重命名","仅修改文件名",()->a.rename(Collections.singletonList(m)));
        s.option("search","查找相似画面","使用本机画面索引",()->{
            Search answer=new Search(a,a.library);
            a.work("匹配相似画面…",()->answer.find("",m),()->{
                if(answer.matches.isEmpty()&&answer.related.isEmpty()){
                    a.toast(answer.hint.isEmpty()?"没有找到相似画面":answer.hint);return;
                }
                stop();a.showing=false;a.viewer=null;a.showSimilar(answer);
            });
        });
        s.option("back","上一项","",()->next(-1));s.option("next","下一项","",()->next(1));s.open();
    }
    void info(){
        Ui.Sheet s=a.new Sheet("文件详情");
        String timeSource=Metadata.localChanges(m).has("date")?"（仅本机）":m.captureDate()==null?"（暂无拍摄时间，显示系统添加时间）":"";
        s.box.addView(a.body(m.name+"\n"+m.w+" × "+m.h+"   ·   "+size(m.size)+"   ·   "+m.mime+"\n"+SmartAlbums.path(m)+"\n拾光时间    "+PhotoDates.format(m.date())+timeSource));
        if(!m.video){
            Media item=m;
            TextView dates=a.body("正在读取系统时间…\n\n");
            s.box.addView(dates);
            a.io.execute(()->{
                String details=PhotoDates.read(a,item.uri).detailsWithFile(a,item);
                a.ui.post(()->{if(!a.isDestroyed()&&s.d.isShowing())dates.setText(details);});
            });
            if(android.os.Build.VERSION.SDK_INT>=30&&!Metadata.localChanges(item).has("date")&&item.writable())
                s.option("photo","重新同步日期","让系统重新读取原图拍摄时间",()->resync(item));
        }
        String[] keys={"title","tags","people","place","gps","note","model","author","stars"};
        String[] labels={"标题","标签","人物","地点","坐标","描述","设备","摄影者","评分"};
        for(int i=0;i<keys.length;i++)if(!m.str(keys[i]).isEmpty())s.box.addView(a.body(labels[i]+"    "+m.str(keys[i])));
        if(m.meta.optBoolean("local"))s.box.addView(a.body("部分信息仅保存在拾光内，未写入原件"));
        if(!m.str("gps").isEmpty()||!m.place().isEmpty())s.option("pin","外部地图查看","主动打开时向地图应用传递地点",()->new CollectionsPage(a).map(m));
        s.confirm("编辑信息",()->{s.d.dismiss();new Editor(a,Collections.singletonList(m)).open();});s.open();
    }
    void resync(Media item){
        long[] time={0};
        a.work("读取原图拍摄时间…",()->{
            Metadata.requireSource(a,item,item.size);
            time[0]=PhotoDates.fileCapture(a,item);
        },()->{
            long expected=time[0];
            Ui.Sheet s=a.new Sheet("重新同步日期");
            s.box.addView(a.body("原图拍摄时间为 "+PhotoDates.format(expected)+"。以下操作均保留图片内容和拍摄时间。"));
            s.option("albums","仅刷新媒体库","请系统重新读取这张照片，不修改文件时间",()->refreshDate(item,expected,RefreshMode.SCAN));
            s.option("photo","按拍摄时间同步","将文件修改时间设为拍摄时间",()->refreshDate(item,expected,RefreshMode.CAPTURE));
            s.option("albums","用当前时间刷新图库","将文件修改时间设为现在。按修改时间排序时可能显示在今天。",()->refreshDate(item,expected,RefreshMode.NOW));
            s.open();
        });
    }
    private enum RefreshMode { SCAN, CAPTURE, NOW }
    private void refreshDate(Media item,long expected,RefreshMode mode){
        a.authorize(Collections.singletonList(item),()->{
            PhotoDates[] result=new PhotoDates[1];Long[] modified={null};
            a.work("正在刷新系统媒体库…",()->{
                if(PhotoDates.fileCapture(a,item)!=expected)throw new IOException("原图拍摄时间已变化，请重新打开照片。");
                // 授权期间 URI 可能被复用。相同的 EXIF 时间不能证明是同一张照片，
                // 读取完原图后再次核对记录身份和发布状态，再交给系统扫描或修改文件时间。
                Metadata.requireSource(a,item,item.size);
                if(mode==RefreshMode.NOW)modified[0]=System.currentTimeMillis();
                if(mode==RefreshMode.CAPTURE)modified[0]=expected;
                result[0]=PhotoDates.sync(a,item.uri,item.meta.optString("imageMime",item.mime),expected,modified[0]);
            },()->{
                String warning=result[0].warning(expected,modified[0]);
                a.load();
                a.showText(warning.isEmpty()?"已核对系统媒体库":"日期同步结果",
                        "原图拍摄时间    "+PhotoDates.format(expected)+"\n"+result[0].details()+"\n\n"+
                        (warning.isEmpty()?"系统拍摄时间与原图一致。图库时间线的位置由图库决定。":warning));
            });
        });
    }
}
