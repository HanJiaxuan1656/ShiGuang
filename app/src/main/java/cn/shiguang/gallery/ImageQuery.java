package cn.shiguang.gallery;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.util.*;
import static cn.shiguang.gallery.Ui.*;

/** 外部素材只作为本次请求输入，不入媒体库、不写文件，也不加入索引。 */
final class ImageQuery {
    static final int PICK=61;
    final Main a;
    final Media source;
    final boolean external;
    ImageQuery(Main a,Media m,boolean external){this.a=a;this.source=m;this.external=external;}
    static void pick(Main a){
        try{
            a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                    .addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),PICK);
        }catch(ActivityNotFoundException e){a.toast("未找到图片选择器");}
    }
    static Uri shared(Intent intent){
        if(intent==null||!Intent.ACTION_SEND.equals(intent.getAction())||intent.getType()==null||!intent.getType().startsWith("image/"))return null;
        try{
            Object extra=intent.getParcelableExtra(Intent.EXTRA_STREAM);
            Uri uri=extra instanceof Uri?(Uri)extra:null;
            if(uri==null&&intent.getClipData()!=null&&intent.getClipData().getItemCount()>0)uri=intent.getClipData().getItemAt(0).getUri();
            return uri!=null&&"content".equals(uri.getScheme())?uri:null;
        }catch(RuntimeException malformed){return null;}
    }
    static void receive(Main a,Uri uri){
        if(uri==null||!"content".equals(uri.getScheme())||uri.getAuthority()==null||
                a.checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),Intent.FLAG_GRANT_READ_URI_PERMISSION)!=PackageManager.PERMISSION_GRANTED){
            a.toast("未获分享图片的读取授权，请通过「以图搜图」选择");return;
        }
        Media source=new Media();source.uri=uri;source.name="分享的图片";source.key=UUID.randomUUID().toString();
        new ImageQuery(a,source,true).open();
    }
    void open(){
        Bitmap[] result={null};
        a.workStart("读取参考图…",()->result[0]=Engine.photo(a,source,2400,4200000),()->{
            if(a.isFinishing()||a.isDestroyed()){
                if(result[0]!=null&&!result[0].isRecycled())result[0].recycle();
            }else show(result[0]);
        },null,()->{
            if(result[0]!=null&&!result[0].isRecycled())result[0].recycle();
        });
    }
    void show(Bitmap sample){
        Ui.Sheet sheet=a.new Sheet(external?"以图搜图":"框选搜图");
        Crop view=new Crop(a,sample);
        sheet.box.addView(view,MATCH,Math.max(a.dp(200),Math.min(a.dp(400),a.getResources().getDisplayMetrics().heightPixels/2)));
        sheet.box.addView(a.body("拖动框选要找的物体，可重新划框。相似结果按相关度排列，不能证明拍摄日期。"));
        LinearLayout row=a.row();sheet.box.addView(row);
        row.addView(a.pill("恢复整图",false,view::reset),a.weight());
        a.space(row,8);
        row.addView(a.pill("提取文字",false,()->{sheet.d.dismiss();new ReadText(a).open(Collections.singletonList(source),"");}),a.weight());
        boolean[] handed={false};
        if(external)sheet.option("calendar","查找原图与拍摄日期","比较整张画面，列出相似照片和参考日期",()->{
            if(find(sample,new Rect(0,0,sample.getWidth(),sample.getHeight()),true))handed[0]=true;
        });
        sheet.confirm("在本机查找相似画面",()->{
            Rect area=view.area();
            if(area.width()<12||area.height()<12){a.toast("选区太小，请重新框选");return;}
            if(find(sample,area,false)){handed[0]=true;sheet.d.dismiss();}
        });
        sheet.d.setOnDismissListener(d->{if(!handed[0]&&!sample.isRecycled())sample.recycle();});
        sheet.open();
    }
    boolean find(Bitmap bitmap,Rect area,boolean originals){
        List<Media> pool=new ArrayList<>(a.library);
        if(originals)pool.removeIf(m->m.video);
        Search answer=new Search(a,pool);
        return a.workStart("在本机匹配画面…",()->{
            Bitmap part=Bitmap.createBitmap(bitmap,area.left,area.top,area.width(),area.height());
            try(Engine engine=new Engine(a)){
                answer.byPixels(external?null:source,VisualRank.image(engine.visual(part),engine.fullFrame(part)));
            }finally{
                if(part!=bitmap&&!part.isRecycled())part.recycle();
                if(!bitmap.isRecycled())bitmap.recycle();
            }
        },()->{
            answer.refreshSimilar(a.library);
            if(answer.matches.isEmpty()&&answer.related.isEmpty()){
                a.showText("没有找到相似画面","请先在工具页分析画面语义，局部查找还可补建局部画面索引。");return;
            }
            if(a.showing){a.viewer.stop();a.showing=false;a.viewer=null;}
            a.selected.clear();a.tab=2;
            if(originals){
                List<Media> ordered=answer.sorted();ordered.addAll(answer.sortedRelated());
                Ui.Sheet s=a.new Sheet("可能的原图");
                s.box.addView(a.body("仅供参考。拍摄日期来自本机信息，可能包含用户编辑。相似画面未必属于同一次拍摄。"));
                for(Media item:ordered.subList(0,Math.min(6,ordered.size()))){
                    LinearLayout row=a.row();a.pad(row,2,6);s.box.addView(row);
                    ImageView pic=new ImageView(a);a.thumb(item,pic);row.addView(pic,a.dp(64),a.dp(64));a.space(row,10);
                    String date=item.captureDate()==null?"拍摄日期未知":Media.fmt(item.date(),"yyyy-MM-dd HH:mm");
                    row.addView(a.txt(date+"  "+item.place()+"\n"+item.w+" × "+item.h+" · "+item.name,14,a.ink,true),a.weight());
                    a.click(row,()->{
                        s.d.dismiss();a.navigate(2);answer.expanded=true;a.showSimilar(answer);
                        a.viewer=new Viewer(a);a.viewer.show(item);
                    });
                }
                s.confirm("查看全部匹配",()->{s.d.dismiss();a.navigate(2);a.showSimilar(answer);});s.open();
            }else a.showSimilar(answer);
        },null,()->{});
    }
    static final class Crop extends View {
        final Bitmap source;
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        final RectF picture=new RectF(),selection=new RectF(0,0,1,1);
        float startX,startY;
        Crop(Main a,Bitmap b){
            super(a);source=b;setBackgroundColor(Color.BLACK);setContentDescription("在图片上拖动选择搜索区域");
            paint.setStrokeWidth(a.dp(2));
        }
        void reset(){selection.set(0,0,1,1);invalidate();}
        Rect area(){
            int w=source.getWidth(),h=source.getHeight();
            return new Rect(Math.round(selection.left*w),Math.round(selection.top*h),Math.round(selection.right*w),Math.round(selection.bottom*h));
        }
        protected void onSizeChanged(int w,int h,int oldW,int oldH){
            float scale=Math.min(w/(float)source.getWidth(),h/(float)source.getHeight());
            float x=(w-source.getWidth()*scale)/2,y=(h-source.getHeight()*scale)/2;
            picture.set(x,y,w-x,h-y);
        }
        protected void onDraw(Canvas c){
            if(source==null||source.isRecycled())return;
            paint.setStyle(Paint.Style.FILL);paint.setColor(Color.WHITE);c.drawBitmap(source,null,picture,paint);
            RectF box=new RectF(picture.left+picture.width()*selection.left,picture.top+picture.height()*selection.top,
                    picture.left+picture.width()*selection.right,picture.top+picture.height()*selection.bottom);
            c.save();c.clipOutRect(box);c.drawColor(0x86000000);c.restore();
            paint.setColor(0xff83ffe0);paint.setStyle(Paint.Style.STROKE);c.drawRect(box,paint);
        }
        public boolean onTouchEvent(MotionEvent e){
            if(picture.isEmpty())return false;
            float x=Math.max(0,Math.min(1,(e.getX()-picture.left)/picture.width()));
            float y=Math.max(0,Math.min(1,(e.getY()-picture.top)/picture.height()));
            int action=e.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){
                getParent().requestDisallowInterceptTouchEvent(true);startX=x;startY=y;
            }
            if(action==MotionEvent.ACTION_MOVE||action==MotionEvent.ACTION_UP){
                selection.set(Math.min(x,startX),Math.min(y,startY),Math.max(x,startX),Math.max(y,startY));invalidate();
            }
            if(action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_UP)getParent().requestDisallowInterceptTouchEvent(false);
            return true;
        }
    }
}
