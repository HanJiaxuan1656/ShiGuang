package cn.shiguang.gallery;

import android.graphics.Bitmap;
import android.graphics.Rect;
import java.util.*;

/** 仅用于增量补充。普通画面仍可先独立完成，暂停不会让旧索引消失。 */
final class IndexViews {
    private IndexViews(){}
    static boolean eligible(Media m,String kind){
        if(kind.equals("voice"))return m.video;
        int small=Math.min(m.w,m.h),large=Math.max(m.w,m.h);
        if(kind.equals(Indexer.DETAIL))return m.video?m.duration>=2000:small>=448;
        if(kind.equals(Indexer.STRIPS))return !m.video&&small>=256&&large>=1280&&large>=1.8*small;
        return true;
    }

    // 长图沿长轴均匀覆盖，首尾贴边，中间有重叠。超长截图限制块数，避免解码内存失控。
    static List<Rect> crops(int w,int h,boolean text){
        List<Rect> boxes=new ArrayList<>();
        int small=Math.min(w,h),large=Math.max(w,h);
        if(text||large>=small*1.55){
            int target=text?Math.min(900,(int)(1.35*small)):small;
            int count=Math.max(2,Math.min(text?12:4,(int)Math.ceil((double)large/Math.max(1,target)*1.18)));
            int side=Math.min(large,Math.max(target,(int)Math.ceil(large/(1+.82*(count-1)))));
            for(int i=0;i<count;i++){
                int start=(large-side)*i/(count-1);
                if(!text&&count>2&&side==small&&start==(large-side)/2)continue; // 主索引已有中心向量
                boxes.add(w>h?new Rect(start,0,start+side,h):new Rect(0,start,w,start+side));
            }
        }else{
            // 普通照片用重叠四角，覆盖边缘小物体，避免在象限边界截断目标。
            int side=(int)Math.round(small*.78);
            for(int x:new int[]{0,w-side})for(int y:new int[]{0,h-side})boxes.add(new Rect(x,y,x+side,y+side));
        }
        return boxes;
    }

    static void photo(Engine engine,Media.Store db,Media m,Bitmap src,String kind)throws Exception{
        boolean text=kind.equals(Indexer.STRIPS);
        int index=0;
        for(Rect r:crops(src.getWidth(),src.getHeight(),text)){
            if(Indexer.stop||db.removed(m))return;
            Bitmap part=Bitmap.createBitmap(src,r.left,r.top,r.width(),r.height());
            try{
                // 照片的 ms 仅作为分块序号。查询端不能把它当成视频播放位置。
                if(text)db.add(m,kind,index,null,engine.ocr(part));
                else db.add(m,kind,index,engine.fullFrame(part),null);
                index++;
            }finally{if(part!=src)part.recycle();}
        }
    }

    static long step(long duration,boolean supplement){
        // 补帧优先取两次主采样之间的时刻，长视频最多额外取约 30 帧。
        long base=Math.max(5000L,(duration+59)/60);
        return supplement&&duration>base*30?base*2:base;
    }
    static long start(long duration,boolean supplement){
        return supplement?Math.min(duration/2,step(duration,false)/2):0L;
    }
    static int[] thumbnail(Bitmap b){
        Bitmap scaled=Bitmap.createScaledBitmap(b,16,16,true);
        int[] rgb=new int[256];scaled.getPixels(rgb,0,16,0,0,16,16);
        if(scaled!=b)scaled.recycle();
        return rgb;
    }
    static boolean duplicate(int[] prev,int[] cur){
        if(prev==null)return false;
        int diff=0;
        for(int i=0;i<cur.length;i++)for(int shift=0;shift<=16;shift+=8)
            diff+=Math.abs(((cur[i]>>shift)&255)-((prev[i]>>shift)&255));
        return diff<cur.length*3*2;
    }
}
