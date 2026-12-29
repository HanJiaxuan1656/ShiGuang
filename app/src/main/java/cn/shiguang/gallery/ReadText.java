package cn.shiguang.gallery;

import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.util.Patterns;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import java.io.*;
import java.util.*;
import java.util.regex.*;
import static cn.shiguang.gallery.Ui.*;

/** 主动提取时按原图坐标合并文字行。旧索引无需迁移，文本和框仅留在本次预览中。 */
final class ReadText {
    static final int SAVE=62;
    final Main a;
    ReadText(Main a){this.a=a;}
    static final class Line {
        final Rect box;final String text;
        Line(Rect box,String text){this.box=box;this.text=text;}
    }
    static final class Page {
        int w,h;
        Bitmap preview;
        List<Line> lines=new ArrayList<>();
        Set<String> codes=new LinkedHashSet<>();
        void add(Line next){
            String key=Search.norm(next.text);
            if(next.text.trim().isEmpty())return;
            for(Line old:lines){
                Rect overlap=new Rect(old.box);
                if(!overlap.intersect(next.box))continue;
                int small=Math.min(old.box.width()*old.box.height(),next.box.width()*next.box.height());
                if(overlap.width()*overlap.height()>.52*small&&Search.norm(old.text).equals(key))return;
            }
            lines.add(next);
        }
        String text(){
            lines.sort(Comparator.comparingInt((Line l)->l.box.centerY()/10).thenComparingInt(l->l.box.left));
            StringBuilder output=new StringBuilder();
            for(Line line:lines)output.append(line.text).append('\n');
            for(String code:codes)output.append(code).append('\n');
            return output.toString().trim();
        }
    }
    static String decode(Bitmap b){
        int w=b.getWidth(),h=b.getHeight();
        if(Math.min(w,h)<24)return "";
        int[] pixels=new int[w*h];b.getPixels(pixels,0,w,0,0,w,h);
        return decode(pixels,w,h);
    }
    static String decode(int[] pixels,int w,int h){
        LuminanceSource source=new RGBLuminanceSource(w,h,pixels);
        Map<DecodeHintType,Object> options=new EnumMap<>(DecodeHintType.class);
        options.put(DecodeHintType.TRY_HARDER,true);options.put(DecodeHintType.CHARACTER_SET,"UTF-8");
        try{
            Result code=new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(source)),options);
            return code.getBarcodeFormat()+"  "+code.getText();
        }catch(ReaderException e){return "";}
    }
    static Bitmap limit(Bitmap b,int max){
        double ratio=Math.min(1,max/(double)Math.max(b.getWidth(),b.getHeight()));
        return Bitmap.createScaledBitmap(b,Math.max(1,(int)(b.getWidth()*ratio)),Math.max(1,(int)(b.getHeight()*ratio)),true);
    }
    Page read(Media item,Engine engine,boolean preview)throws Exception{
        return read(item,engine,preview,null);
    }
    Page read(Media item,Engine engine,boolean preview,java.util.concurrent.atomic.AtomicBoolean cancelled)throws Exception{
        Bitmap image=Engine.photo(a,item,12288,10000000);Page page=new Page();
        try{
            int w=page.w=image.getWidth(),h=page.h=image.getHeight();
            List<Rect> crops=new ArrayList<>();
            if(Math.max(w,h)>=1.65*Math.min(w,h))crops.addAll(IndexViews.crops(w,h,true));
            else crops.add(new Rect(0,0,w,h));
            for(Rect box:crops){
                if(cancelled!=null&&cancelled.get())break;
                Bitmap part=Bitmap.createBitmap(image,box.left,box.top,box.width(),box.height());
                try{
                    Bitmap code=limit(part,1400);
                    try{String found=decode(code);if(!found.isEmpty())page.codes.add(found);}
                    finally{if(code!=part)code.recycle();}
                    if(cancelled!=null&&cancelled.get())break;
                    List<Line> lines=new ArrayList<>();engine.ocr(part,lines);
                    for(Line line:lines){line.box.offset(box.left,box.top);page.add(line);}
                }finally{if(part!=image)part.recycle();}
            }
            if(preview&&(cancelled==null||!cancelled.get()))page.preview=limit(image,2600);
            return page;
        }finally{if(page.preview!=image)image.recycle();}
    }
    void open(List<Media> items,String query){
        if(items.isEmpty()||items.stream().anyMatch(m->m.video)){a.toast("请选择静态或动态照片");return;}
        StringBuilder all=new StringBuilder();Page[] page={null};int[] failed={0};
        java.util.concurrent.atomic.AtomicBoolean cancelled=new java.util.concurrent.atomic.AtomicBoolean();
        a.work("正在本机提取 "+items.size()+" 张图片的文字…",()->{
            try(Engine engine=new Engine(a)){
                for(Media item:items){
                    if(a.isDestroyed()||cancelled.get())return;
                    if(items.size()>1)all.append("\n\n【").append(item.name).append("】\n");
                    try{
                        Page part=read(item,engine,items.size()==1,cancelled);
                        if(items.size()==1)page[0]=part;
                        String value=part.text();
                        all.append(value.isEmpty()?"（未识别到文字或条码）":value);
                    }catch(Exception e){all.append("（无法读取）");failed[0]++;}
                }
            }
            if(failed[0]==items.size())throw new IOException("识别未完成，请检查图片是否可读及模型是否完整");
        },()->{
            if(!cancelled.get()&&!a.isDestroyed())show(page[0],all.toString().trim(),query);
            else if(page[0]!=null&&page[0].preview!=null&&!page[0].preview.isRecycled())page[0].preview.recycle();
        },()->cancelled.set(true));
    }
    static String takePending(Context c){
        File f=new File(c.getCacheDir(),"pending-ocr.txt");
        if(!f.isFile())return null;
        try(ByteArrayOutputStream buf=new ByteArrayOutputStream();InputStream in=new FileInputStream(f)){
            Metadata.copy(in,buf);return new String(buf.toByteArray(),java.nio.charset.StandardCharsets.UTF_8);
        }catch(IOException ignored){return null;}finally{f.delete();}
    }
    // 仅提供复制。识别到的网址与条形码绝不自动打开，也不会将内容传到网络。
    static List<String> entities(String text){
        Set<String> results=new LinkedHashSet<>();
        for(Pattern re:Arrays.asList(Patterns.EMAIL_ADDRESS,Patterns.WEB_URL,
                Pattern.compile("(?<![0-9])(?:\\+?86[ -]?)?1[3-9]\\d{9}(?![0-9])|(?<![0-9])0\\d{2,3}[- ]?\\d{7,8}(?![0-9])"),
                Pattern.compile("(?:取件码|提货码|快递单号|运单号|验证码)\\s*[:：]?\\s*([A-Za-z0-9-]{3,30})|\\b[A-Z]{0,3}\\d{12,20}\\b"))){
            Matcher m=re.matcher(text);
            while(m.find()&&results.size()<30)results.add(m.groupCount()>0&&re.pattern().contains("取件码")&&m.group(1)!=null?m.group(1):m.group());
        }
        return new ArrayList<>(results);
    }
    void copy(String value){
        a.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("拾光文字",value));a.toast("已复制");
    }
    void show(Page page,String text,String query){
        Ui.Sheet s=a.new Sheet("提取文字与识码");
        EditText search=a.field("查找并高亮",query);s.box.addView(search);
        ImageView preview=new ImageView(a);
        if(page!=null){
            preview.setAdjustViewBounds(true);preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            s.box.addView(preview,MATCH,WRAP);
        }
        TextView content=a.txt(text,16,a.ink,false);content.setTextIsSelectable(true);a.pad(content,0,12);
        Bitmap[] currentMarked={null};
        Runnable mark=()->{
            String word=search.getText().toString().trim();
            SpannableString display=new SpannableString(text);
            if(!word.isEmpty()){
                Matcher m=Pattern.compile(Pattern.quote(word),Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE).matcher(text);
                while(m.find())display.setSpan(new BackgroundColorSpan(0x99e2a020),m.start(),m.end(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            content.setText(display);
            if(page!=null){
                Bitmap marked=page.preview.copy(Bitmap.Config.ARGB_8888,true);
                Canvas c=new Canvas(marked);c.scale(marked.getWidth()/(float)page.w,marked.getHeight()/(float)page.h);
                Paint paint=new Paint();paint.setStyle(Paint.Style.FILL);
                String key=Search.norm(word);
                boolean emptyQuery=word.isEmpty();
                for(Line line:page.lines){
                    if(!emptyQuery&&(key.isEmpty()||!Search.norm(line.text).contains(key)))continue;
                    paint.setColor(emptyQuery?0x4408e7ae:0x99ffc928);c.drawRect(line.box,paint);
                }
                preview.setImageBitmap(marked);
                Bitmap previous=currentMarked[0];currentMarked[0]=marked;
                if(previous!=null&&previous!=page.preview&&!previous.isRecycled())previous.recycle();
            }
        };
        s.d.setOnDismissListener(d->{
            preview.setImageDrawable(null);
            if(currentMarked[0]!=null&&currentMarked[0]!=page.preview&&!currentMarked[0].isRecycled())currentMarked[0].recycle();
            currentMarked[0]=null;
            if(page!=null&&page.preview!=null&&!page.preview.isRecycled())page.preview.recycle();
        });
        s.box.addView(a.pill("在图中和文字中高亮",false,mark));mark.run();
        if(page!=null)for(String code:page.codes){
            String value=code.substring(code.indexOf("  ")+2);
            s.box.addView(a.menu("select",code,"点击复制识别结果",()->copy(value)));
        }
        List<String> links=entities(text.substring(0,Math.min(text.length(),50000)));
        if(!links.isEmpty())s.box.addView(a.menu("select","可能的号码、网址或取件码","选择并复制，使用前请核对",()->{
            new android.app.AlertDialog.Builder(a).setItems(links.toArray(new String[0]),(d,i)->copy(links.get(i))).show();
        }));
        s.box.addView(a.body("长按文字可选择复制。识别结果可能有误，请对照原图核对。"));s.box.addView(content);
        LinearLayout row=a.row();s.footer.addView(row);row.addView(a.pill("复制全部",true,()->copy(text)),a.weight());
        a.space(row,8);row.addView(a.pill("导出 TXT",true,()->{
            a.pendingText=text;
            try(OutputStream out=new FileOutputStream(new File(a.getCacheDir(),"pending-ocr.txt"))){
                out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }catch(IOException ignored){}
            try{a.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain").addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_TITLE,"拾光文字_"+System.currentTimeMillis()+".txt"),SAVE);}
            catch(ActivityNotFoundException e){a.pendingText=null;new File(a.getCacheDir(),"pending-ocr.txt").delete();a.toast("没有可用的文档保存应用");}
        }),a.weight());s.open();
    }
    static void export(Main a,Uri uri,String text){
        if(uri==null||!"content".equals(uri.getScheme())){a.toast("保存位置无效");return;}
        a.work("导出文字…",()->{
            try(OutputStream out=a.getContentResolver().openOutputStream(uri,"wt")){
                if(out==null)throw new IOException("无法创建文档");out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        },()->a.toast("文字已导出"));
    }
}
