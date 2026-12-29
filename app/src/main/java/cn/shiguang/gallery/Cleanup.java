package cn.shiguang.gallery;

import android.app.*;
import android.content.DialogInterface;
import android.graphics.*;
import android.os.Build;
import android.widget.*;
import android.view.*;
import java.util.*;
import java.io.*;
import static cn.shiguang.gallery.Media.*;

/** 只在用户发起检查时读取媒体。扫描结果仅留在内存，绝不因画面相似直接删除。 */
final class Cleanup {
    final Main a;
    final List<Media> items;
    final List<List<Media>> exact=new ArrayList<>(),same=new ArrayList<>(),compressed=new ArrayList<>(),similar=new ArrayList<>();
    final List<Media> blurry=new ArrayList<>(),big=new ArrayList<>();
    final Map<Media,Print> prints=new HashMap<>();
    final Map<String,List<String>> stacks=new HashMap<>();
    final Map<String,String> versions=new HashMap<>();
    volatile boolean cancelled;
    int skipped;
    boolean original;
    Cleanup(Main a){this.a=a;items=new ArrayList<>(a.library);}

    // 以缩略图的亮度梯度生成 64 位指纹。再比较颜色与比例，减少纯色图、文字截图的误报。
    static final class Print {
        final long bits;
        final int[] colors;
        final double shape,sharp;
        Print(Bitmap bitmap){
            shape=bitmap.getWidth()/(double)bitmap.getHeight();
            colors=IndexViews.thumbnail(bitmap);
            Bitmap small=Bitmap.createScaledBitmap(bitmap,9,8,true);
            long hash=0;
            for(int y=0;y<8;y++)for(int x=0;x<8;x++)
                hash=hash<<1|(light(small.getPixel(x,y))>light(small.getPixel(x+1,y))?1:0);
            if(small!=bitmap)small.recycle();
            bits=hash;
            int w=bitmap.getWidth(),h=bitmap.getHeight();
            int[] p=new int[w*h];bitmap.getPixels(p,0,w,0,0,w,h);
            for(int i=0;i<p.length;i++)p[i]=light(p[i]);
            double total=0;
            for(int y=1;y<h-1;y++)for(int x=1;x<w-1;x++){
                int i=y*w+x,d=4*p[i]-p[i-1]-p[i+1]-p[i-w]-p[i+w];
                total+=(double)d*d;
            }
            sharp=Math.sqrt(total/Math.max(1,(w-2)*(h-2)));
        }
        static int light(int rgb){return (Color.red(rgb)*3+Color.green(rgb)*6+Color.blue(rgb))/10;}
        int match(Print b){
            int d=Long.bitCount(bits^b.bits);
            if(d>14||Math.abs(Math.log(shape/b.shape))>.16)return 0;
            int diff=0;
            for(int i=0;i<colors.length;i++)for(int shift=0;shift<=16;shift+=8)
                diff+=Math.abs(((colors[i]>>shift)&255)-((b.colors[i]>>shift)&255));
            double distance=diff/(colors.length*3d);
            if(d<=5&&distance<=5&&Math.abs(Math.log(shape/b.shape))<.035)return 2;
            return distance<=23?1:0;
        }
    }
    boolean valid(List<Media> current){
        if(current.size()!=versions.size())return false;
        for(Media m:current)if(!m.stamp().equals(versions.get(m.key)))return false;
        return true;
    }
    void start(){
        if(items.isEmpty()){a.toast("请先等待图库加载");return;}
        if(a.busy||!a.beginFileOp(false)){a.toast("请等待上次操作或分析完成");return;}
        a.busy=true;
        original=a.has("ACCESS_MEDIA_LOCATION");
        ProgressDialog d=new ProgressDialog(a);
        d.setTitle("检查重复和相似画面");d.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        d.setMax(items.size());d.setMessage("正在本机检查，可随时取消");d.setCanceledOnTouchOutside(false);
        d.setOnCancelListener(x->cancelled=true);d.setButton(DialogInterface.BUTTON_NEGATIVE,"取消",(x,i)->cancelled=true);
        try{d.show();}catch(RuntimeException badToken){a.busy=false;a.endFileOp();return;}
        if(a.io.isShutdown()){a.busy=false;a.endFileOp();try{d.dismiss();}catch(IllegalArgumentException ignored){}return;}
        a.io.execute(()->{
            try{
                scan(d);
                a.endFileOp();
                a.ui.post(()->{
                    a.busy=false;
                    try{if(d.isShowing())d.dismiss();}catch(IllegalArgumentException ignored){}
                    if(a.isFinishing()||a.isDestroyed()||cancelled)return;
                    if(!valid(a.library)){a.toast("图库已有变化，请重新检查");return;}
                    a.cleanup=this;summary();
                });
            }catch(Throwable failure){
                a.endFileOp();
                a.ui.post(()->{
                    a.busy=false;
                    try{if(d.isShowing())d.dismiss();}catch(IllegalArgumentException ignored){}
                    if(!a.isFinishing()&&!a.isDestroyed())a.toast("未能完成检查，请缩小范围后重试");
                });
            }
        });
    }
    boolean stop(){return cancelled||a.isDestroyed()||Thread.currentThread().isInterrupted();}
    void scan(ProgressDialog d){
        Map<Long,Integer> lengths=new HashMap<>();
        for(Media m:items)lengths.put(m.size,lengths.getOrDefault(m.size,0)+1);
        Map<String,List<Media>> byHash=new LinkedHashMap<>();
        List<Media> unique=new ArrayList<>();
        int count=0;
        for(Media m:items){
            if(stop())return;
            if(++count%5==1||count==items.size()){
                int progress=count;a.ui.post(()->{if(!a.isDestroyed()&&d.isShowing())d.setProgress(progress);});
            }
            versions.put(m.key,m.stamp());
            if(m.size>=50L*1024*1024)big.add(m);
            if(m.size>0&&lengths.get(m.size)>1)try{
                // 存储卷断开或提供程序提前返回 EOF 时，不能把相同的文件头当成两份完整的原件。
                String hash=Metadata.hash(new FilterInputStream(m.open(a,original)){
                    @Override public int read(byte[] b,int offset,int len)throws IOException{
                        if(stop())throw new InterruptedIOException();
                        return super.read(b,offset,len);
                    }
                },m.size);
                List<Media> group=byHash.computeIfAbsent(hash,k->new ArrayList<>());
                group.add(m);if(group.size()>1)continue;
            }catch(Exception e){skipped++;}
            if(m.video)continue;
            try{
                Bitmap bitmap=Engine.photo(a,m,256);
                try{Print f=new Print(bitmap);prints.put(m,f);unique.add(m);
                    if(f.sharp<5.5&&Math.min(m.w,m.h)>=256)blurry.add(m);
                }finally{bitmap.recycle();}
            }catch(Exception e){skipped++;}
        }
        Set<Media> blurrySet=new HashSet<>(blurry);
        for(List<Media> group:byHash.values())if(group.size()>1){
            Print f=prints.get(group.get(0));
            if(f!=null)for(Media m:group){
                prints.put(m,f);
                if(!m.video&&f.sharp<5.5&&Math.min(m.w,m.h)>=256&&blurrySet.add(m))blurry.add(m);
            }
            exact.add(group);
        }
        big.sort((x,y)->Long.compare(y.size,x.size));
        group(unique);
    }
    static boolean withinBurst(long first,long other){return Math.abs(first-other)<=120000L;}
    void group(List<Media> unique){
        // 每组只与代表图比较，不把 A≈B、B≈C 推断成 A≈C。
        Set<Media> used=new HashSet<>();
        for(int i=0;i<unique.size()&&!stop();i++){
            Media m=unique.get(i);if(!used.add(m))continue;
            List<Media> copies=new ArrayList<>(),near=new ArrayList<>(),smaller=new ArrayList<>();
            for(int j=i+1;j<unique.size();j++){
                Media n=unique.get(j);if(used.contains(n))continue;
                int score=prints.get(m).match(prints.get(n));if(score==0)continue;
                used.add(n);
                if(score==1)near.add(n);
                else if((long)m.w*m.h!=(long)n.w*n.h||Math.min(m.size,n.size)<.72*Math.max(m.size,n.size))smaller.add(n);
                else copies.add(n);
            }
            for(List<Media> other:Arrays.asList(copies,smaller,near))if(!other.isEmpty()){
                other.add(0,m);
                (other==copies?same:other==smaller?compressed:similar).add(other);
            }
            if(!near.isEmpty()||!copies.isEmpty()||!smaller.isEmpty()){
                List<String> keys=new ArrayList<>();keys.add(m.key);
                for(List<Media> set:Arrays.asList(near,copies,smaller))for(Media n:set)
                    if(n!=m&&withinBurst(n.date(),m.date()))keys.add(n.key);
                if(keys.size()>1)for(String key:keys)stacks.put(key,keys);
            }
        }
    }
    static long total(Collection<Media> files){long result=0;for(Media m:files)result+=m.size;return result;}
    void summary(){
        Ui.Sheet s=a.new Sheet("空间清理");
        s.box.addView(a.body("已检查 "+items.size()+" 项 · "+skipped+" 次读取失败。各分类可能重叠。只建议保留，不自动勾选删除。"));
        if(!original)s.box.addView(a.body("未授权读取原始位置，仅比较系统提供的副本，原文件仍可能不同。"));
        entry(s,original?"完全重复":"可读内容相同",exact);
        entry(s,"画面重复",same);entry(s,"疑似压缩副本",compressed);entry(s,"相似照片",similar);
        list(s,"疑似模糊",blurry);list(s,"大文件 · 至少 50 MB",big);
        if(!stacks.isEmpty())s.option("albums",a.fold?"取消连拍折叠":"折叠相似连拍","当前扫描内相隔两分钟以内的相似画面，仅在全部照片页生效",()->{
            a.fold=!a.fold;a.navigate(0);
        });
        s.confirm("重新检查",()->{s.d.dismiss();new Cleanup(a).start();});s.open();
    }
    void list(Ui.Sheet s,String name,List<Media> files){
        if(files.isEmpty()){s.box.addView(a.body(name+"   ·   暂未发现"));return;}
        s.option("photo",name,files.size()+" 项 · "+size(total(files)),()->groups(name,Collections.singletonList(files),true));
    }
    void entry(Ui.Sheet s,String name,List<List<Media>> groups){
        long bytes=0;int count=0;
        for(List<Media> g:groups){bytes+=total(g);count+=g.size();}
        if(count==0){s.box.addView(a.body(name+"   ·   暂未发现"));return;}
        s.option("albums",name,groups.size()+" 组 · "+count+" 项 · 共 "+size(bytes),()->groups(name,groups,false));
    }
    double priority(Media m){
        return (a.fav(m)?100:0)+(m.motion()?60:0)+(!m.tags().isEmpty()?30:0)+(!m.inferredDate?5:0)+
                (!m.str("gps").isEmpty()?5:0)+(m.dir.equalsIgnoreCase("Camera")?4:0)+
                Math.log1p((double)m.w*m.h)*2+Math.log1p(m.size)+Math.min(10,sharp(m)/4);
    }
    double sharp(Media m){Print p=prints.get(m);return p==null?0:p.sharp;}
    String detail(Media m){
        return (a.fav(m)?"♥ ":"")+(m.motion()?"动态 · ":"")+m.w+" × "+m.h+" · "+size(m.size)+
                (prints.containsKey(m)?" · 清晰度 "+Math.round(sharp(m)):"")+"\n"+fmt(m.date(),"yyyy-MM-dd HH:mm")+" · "+m.dir+
                (m.tags().isEmpty()?"":"\n"+m.tags());
    }
    void groups(String title,List<List<Media>> groups,boolean flat){
        String[] rows=new String[groups.size()];
        for(int i=0;i<rows.length;i++){
            List<Media> g=groups.get(i);
            rows[i]=(i+1)+"　"+g.size()+" 项 · "+size(total(g))+"\n"+g.get(0).name;
        }
        if(flat){review(title,groups.get(0),false);return;}
        // 大图库只请求可见行的缩略图，避免打开检查结果时解码全部候选。
        BaseAdapter adapter=new BaseAdapter(){
            public int getCount(){return rows.length;}
            public Object getItem(int i){return groups.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View recycled,ViewGroup parent){
                LinearLayout row=recycled==null?a.row():(LinearLayout)recycled;
                if(recycled==null){
                    row.setBackgroundColor(a.surface);a.pad(row,14,9);
                    row.addView(new ImageView(a),a.dp(56),a.dp(56));a.space(row,4);
                    row.addView(new ImageView(a),a.dp(56),a.dp(56));a.space(row,10);
                    TextView text=a.txt("",14,a.ink,true);text.setMaxLines(3);row.addView(text,a.weight());
                }
                List<Media> group=groups.get(i);
                a.thumb(group.get(0),(ImageView)row.getChildAt(0));
                a.thumb(group.get(1),(ImageView)row.getChildAt(2));
                ((TextView)row.getChildAt(4)).setText(rows[i]);return row;
            }
        };
        new AlertDialog.Builder(a).setTitle(title).setAdapter(adapter,(d,i)->review(title,groups.get(i),true))
            .setNegativeButton("返回",(d,i)->summary()).show();
    }
    void review(String title,List<Media> input,boolean recommend){
        List<Media> files=new ArrayList<>(input);
        if(recommend)files.sort((x,y)->Double.compare(priority(y),priority(x)));
        if(files.size()>=2&&files.stream().noneMatch(m->m.video)&&recommend){
            new Compare(a,this,files).open();return;
        }
        boolean[] checked=new boolean[files.size()];String[] rows=new String[files.size()];
        for(int i=0;i<rows.length;i++){
            Media m=files.get(i);rows[i]=(i==0&&recommend?"建议保留 · ":"")+m.name+"\n"+detail(m);
        }
        new AlertDialog.Builder(a).setTitle(title+" · 勾选要移除的文件").setMultiChoiceItems(rows,checked,(d,i,on)->checked[i]=on)
            .setNeutralButton("浏览", (d,i)->a.album(title,files,Main.AlbumKind.FIXED))
            .setNegativeButton("取消",null).setPositiveButton("移入回收站",(d,i)->{
                List<Media> remove=new ArrayList<>();
                for(int j=0;j<files.size();j++)if(checked[j])remove.add(files.get(j));
                request(remove,recommend?files:null,()->{});
            }).show();
    }
    void request(List<Media> remove,List<Media> group,Runnable proceed){
        if(remove.isEmpty()){a.toast("未选择淘汰项");return;}
        if(group!=null&&remove.size()>=group.size()){a.toast("一组至少要保留一项");return;}
        if(Build.VERSION.SDK_INT<30){a.toast("回收站需要 Android 11 或更高版本");return;}
        String[] review=new String[remove.size()];
        for(int i=0;i<review.length;i++)review[i]=remove.get(i).name+"\n"+detail(remove.get(i));
        new AlertDialog.Builder(a).setTitle("移入回收站？ "+remove.size()+" 项 · "+size(total(remove))+"\n请核对动态片段与标签")
            .setAdapter(new ArrayAdapter<>(a,android.R.layout.simple_list_item_1,review),null)
            .setNegativeButton("取消",null).setPositiveButton("继续",(d,i)->a.trash(remove,group,proceed)).show();
    }
}
