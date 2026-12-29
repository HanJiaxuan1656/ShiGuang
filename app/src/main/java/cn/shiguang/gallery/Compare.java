package cn.shiguang.gallery;

import android.app.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import static cn.shiguang.gallery.Ui.*;

/** 左右共享相对缩放和位移。只解码正在比较的两张，换图后丢弃迟到的结果。 */
final class Compare {
    final Main a;
    final Cleanup scan;
    final List<Media> list;
    final int[] index={0,1};
    final int[] state;
    final String[] marks={"待定","保留","淘汰"};
    final ImageView[] pics=new ImageView[2];
    final TextView[] info=new TextView[2],button=new TextView[2];
    Dialog d;
    TextView done;
    float zoom=1,tx,ty;
    final java.util.concurrent.atomic.AtomicIntegerArray revisions=new java.util.concurrent.atomic.AtomicIntegerArray(2);
    Compare(Main a,Cleanup scan,List<Media> list){
        this.a=a;this.scan=scan;this.list=list;state=new int[list.size()];
    }
    void open(){
        if(list.size()<2||list.stream().anyMatch(m->m.video)){a.toast("请至少选择两张照片");return;}
        d=new Dialog(a,android.R.style.Theme_Material_NoActionBar);
        LinearLayout l=a.col();l.setBackgroundColor(a.base);a.pad(l,10,12);
        LinearLayout top=a.row();l.addView(top);
        top.addView(a.icon("back","返回",a.ink,d::dismiss));
        top.addView(a.txt("对比选片 · "+list.size()+" 张",18,a.ink,true),a.weight());
        top.addView(a.icon("albums","将保留项加入相册",a.accent,()->{
            List<Media> keep=new ArrayList<>();for(int i=0;i<state.length;i++)if(state[i]==1)keep.add(list.get(i));
            if(keep.isEmpty()){a.toast("请先将照片标为保留");return;}
            new CollectionsPage(a).add(keep,false);
        }));
        top.addView(a.pill("还原",false,()->{zoom=1;tx=ty=0;sync();}));
        LinearLayout pair=a.row();a.fill(l,pair);
        for(int i=0;i<2;i++){
            int side=i;
            LinearLayout col=a.col();pair.addView(col,new LinearLayout.LayoutParams(0,MATCH,1));
            if(i==0)a.space(pair,6);
            ImageView image=pics[i]=new ImageView(a);
            image.setBackgroundColor(Color.BLACK);image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            FrameLayout frame=new FrameLayout(a);frame.setClipChildren(true);frame.addView(image,MATCH,MATCH);a.fill(col,frame);
            gestures(frame);
            info[i]=a.txt("",12,a.ink,false);a.pad(info[i],2,5);info[i].setMaxLines(5);
            col.addView(info[i]);
            LinearLayout r=a.row();col.addView(r);
            if(list.size()>2)r.addView(a.icon("back","上一张",a.ink,()->step(side,-1)));
            button[i]=a.pill("",true,()->choose(side));a.pad(button[i],2,5);r.addView(button[i],a.weight());
            if(list.size()>2)r.addView(a.icon("next","下一张",a.ink,()->step(side,1)));
        }
        l.addView(a.body("双指缩放、拖动同步对比。点击标记选择保留、待定或淘汰。"));
        done=a.primary("",()->{
            List<Media> remove=new ArrayList<>();
            for(int i=0;i<state.length;i++)if(state[i]==2)remove.add(list.get(i));
            if(remove.size()==list.size()){a.toast("至少保留一张");return;}
            if(remove.isEmpty()){d.dismiss();return;}
            scan.request(remove,list,d::dismiss);
        });l.addView(done);
        d.setOnDismissListener(dialog->{for(int i=0;i<2;i++)revisions.incrementAndGet(i);});
        l.setOnApplyWindowInsetsListener((v,in)->{
            if(android.os.Build.VERSION.SDK_INT>=30){
                android.graphics.Insets box=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                v.setPadding(box.left+a.dp(10),box.top+a.dp(12),box.right+a.dp(10),box.bottom+a.dp(12));
            }else{
                v.setPadding(in.getSystemWindowInsetLeft()+a.dp(10),in.getSystemWindowInsetTop()+a.dp(12),in.getSystemWindowInsetRight()+a.dp(10),in.getSystemWindowInsetBottom()+a.dp(12));
            }
            return in;
        });
        d.setContentView(l);d.show();d.getWindow().setLayout(MATCH,MATCH);
        load(0);load(1);
    }
    void step(int side,int delta){
        do{index[side]=Math.floorMod(index[side]+delta,list.size());}while(index[side]==index[1-side]);
        load(side);
    }
    void choose(int side){
        int at=index[side];
        new AlertDialog.Builder(a).setTitle(list.get(at).name).setItems(marks,(dialog,i)->{
            state[at]=i;update();
        }).show();
    }
    void update(){
        int n=0,keep=0;
        for(int value:state){if(value==2)n++;if(value==1)keep++;}
        done.setText(n==0?"完成 · 保留 "+keep+" 张":"复核 "+n+" 张淘汰项");
        for(int i=0;i<2;i++){
            int value=state[index[i]];button[i].setText(marks[value]);button[i].setTextColor(value==2?a.warm:a.accent);
        }
    }
    void load(int side){
        Media m=list.get(index[side]);ImageView image=pics[side];
        image.setTag(m.key);image.setContentDescription(m.name);image.setImageDrawable(null);
        info[side].setText((index[side]+1)+"/"+list.size()+"  "+(index[side]==0&&scan==a.cleanup?"建议保留":"")+"\n"+m.name+"\n"+scan.detail(m));update();
        boolean needsPrint=!scan.prints.containsKey(m);
        boolean suggested=index[side]==0&&scan==a.cleanup;
        int token=revisions.incrementAndGet(side);
        if(a.viewers.isShutdown())return;
        a.viewers.execute(()->{
            if(token!=revisions.get(side))return;
            Bitmap b=null;
            boolean handed=false;
            try{
                b=Engine.photo(a,m,2560,4300000);
                if(needsPrint){
                    float ratio=Math.min(1,256f/Math.max(b.getWidth(),b.getHeight()));
                    Bitmap small=Bitmap.createScaledBitmap(b,Math.max(1,Math.round(b.getWidth()*ratio)),Math.max(1,Math.round(b.getHeight()*ratio)),true);
                    Cleanup.Print f;
                    try{f=new Cleanup.Print(small);}finally{if(small!=b)small.recycle();}
                    a.ui.post(()->{
                        scan.prints.put(m,f);
                        if(d.isShowing()&&m.key.equals(image.getTag()))info[side].setText((index[side]+1)+"/"+list.size()+(suggested?"  建议保留":"")+"\n"+m.name+"\n"+scan.detail(m));
                    });
                }
                final Bitmap result=b;handed=true;
                a.ui.post(()->{if(d.isShowing()&&m.key.equals(image.getTag()))image.setImageBitmap(result);else result.recycle();});
            }catch(Throwable failure){
                if(!handed&&b!=null&&!b.isRecycled())b.recycle();
                a.ui.post(()->{if(d.isShowing()&&token==revisions.get(side))a.toast("无法载入 "+m.name);});
            }
        });
    }
    void sync(){
        float bound=(zoom-1)/2;
        tx=Math.max(-bound,Math.min(bound,tx));ty=Math.max(-bound,Math.min(bound,ty));
        for(ImageView image:pics){
            image.setScaleX(zoom);image.setScaleY(zoom);
            image.setTranslationX(tx*image.getWidth());image.setTranslationY(ty*image.getHeight());
        }
    }
    void gestures(View frame){
        ScaleGestureDetector pinch=new ScaleGestureDetector(a,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            public boolean onScale(ScaleGestureDetector d){
                zoom=Math.max(1,Math.min(8,zoom*d.getScaleFactor()));sync();return true;
            }
        });
        GestureDetector drag=new GestureDetector(a,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent e){return true;}
            public boolean onDoubleTap(MotionEvent e){zoom=zoom>1?1:3;sync();return true;}
            public boolean onScroll(MotionEvent e,MotionEvent n,float x,float y){
                if(!pinch.isInProgress()&&zoom>1.01f&&frame.getWidth()>0&&frame.getHeight()>0){tx-=x/frame.getWidth();ty-=y/frame.getHeight();sync();}return true;
            }
        });
        frame.setOnTouchListener((v,e)->{pinch.onTouchEvent(e);drag.onTouchEvent(e);return true;});
    }
}
