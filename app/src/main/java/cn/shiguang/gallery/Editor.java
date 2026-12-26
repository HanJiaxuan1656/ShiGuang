package cn.shiguang.gallery;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.widget.*;
import android.provider.MediaStore;
import android.os.Build;
import org.json.*;
import java.util.*;
import static cn.shiguang.gallery.Media.*;
import static cn.shiguang.gallery.Ui.*;

final class Editor {
    final Main a;final List<Media> items;
    final Map<String,EditText> fields=new LinkedHashMap<>();
    final Map<String,String> titles=new LinkedHashMap<>();
    final String[] modes={"追加","替换","移除","清空"};
    int mode,save,offset,step;
    long day=-1,hour=-1;
    Ui.Sheet s;
    TextView dateButton,timeButton,shiftButton,saveButton,tagMode;
    Editor(Main activity,List<Media> input){a=activity;items=new ArrayList<>(input);}
    void add(String key,String label){
        EditText e=a.field(label,"");fields.put(key,e);titles.put(key,label);s.box.addView(e);a.space(s.box,7);
    }
    void open(){
        s=a.new Sheet(items.size()==1?"编辑信息":"批量编辑  ·  "+items.size()+" 项");
        LinearLayout row=a.row();s.box.addView(row);
        for(int i=0;i<Math.min(5,items.size());i++){
            ImageView image=new ImageView(a);a.thumb(items.get(i),image);row.addView(image,a.dp(47),a.dp(47));a.space(row,5);
        }
        if(items.size()>5)row.addView(a.txt("+"+(items.size()-5),13,a.muted,false));
        s.box.addView(a.body("空白字段保持不变。标签和备注将随兼容的文件迁移。"));
        LinearLayout label=a.row();label.addView(a.txt("标签",16,a.ink,true),a.weight());
        tagMode=a.pill(modes[0]+"  ▾",true,()->choose("处理标签",modes,i->{mode=i;tagMode.setText(modes[i]+"  ▾");}));
        label.addView(tagMode);s.box.addView(label);a.space(s.box,6);
        if(items.size()==1&&!items.get(0).tags().isEmpty())s.box.addView(a.body("已有    "+items.get(0).tags()));
        add("tags","洛阳，装造 旅行");
        a.section(s.box,"拍摄时间与地点");
        s.box.addView(a.menu("photo","从其他照片复制","选择日期、时间、地点或标签",this::reference));
        LinearLayout r=a.row();s.box.addView(r);
        dateButton=a.pill("选择日期",false,this::date);timeButton=a.pill("选择时间",false,this::time);
        r.addView(dateButton,a.weight());a.space(r,7);r.addView(timeButton,a.weight());a.space(s.box,7);
        shiftButton=a.pill("整体偏移 / 按顺序分配时间",false,this::shift);s.box.addView(shiftButton);a.space(s.box,9);
        add("place","地点名称，例如 洛阳 · 应天门");add("gps","纬度,经度（WGS84）");
        s.box.addView(a.body("地点名称用于检索。要在地图显示准确位置，请填写坐标或复制参考照片的位置。"));
        a.section(s.box,"更多信息");
        add("people","人物，多个名字用空格分隔");add("title","标题");add("note","文字描述");add("model","拍摄设备型号");add("author","摄影者");add("stars","评分 1–5");
        s.box.addView(a.body("英文型号与摄影者同时写入 EXIF，中文及扩展信息写入 XMP。视频修改通过拾光读取。"));
        for(String k:new String[]{"tags","people","place","gps","title","note","model","author","stars"}){
            String old=items.get(0).str(k);
            if(items.size()==1&&!old.isEmpty()&&!k.equals("tags"))fields.get(k).setHint(titles.get(k)+" · "+old);
        }
        if(Build.VERSION.SDK_INT<30)save=1;
        saveButton=a.pill("",true,()->choose("保存方式",new String[]{"覆盖原件并备份","另存新文件","仅保存在拾光内"},i->{if(i==0&&Build.VERSION.SDK_INT<30){a.toast("Android 10 请使用另存");return;}save=i;labelSave();}));
        labelSave();s.footer.addView(saveButton);a.space(s.footer,8);s.confirm("预览修改",this::preview);s.open();
    }
    void labelSave(){saveButton.setText(new String[]{"覆盖原件并备份   ▾","另存新文件   ▾","仅保存在拾光内   ▾"}[save]);}
    interface Choice{void pick(int i);}
    void choose(String title,String[] names,Choice action){
        new AlertDialog.Builder(a).setTitle(title).setItems(names,(d,i)->action.pick(i)).show();
    }
    void date(){
        Calendar c=Calendar.getInstance();c.setTimeInMillis(day<0?items.get(0).date():day);
        new DatePickerDialog(a,(v,y,m,d)->{c.set(y,m,d);day=c.getTimeInMillis();update();},c.get(1),c.get(2),c.get(5)).show();
    }
    void time(){
        Calendar c=Calendar.getInstance();c.setTimeInMillis(hour<0?items.get(0).date():hour);
        new TimePickerDialog(a,(v,h,min)->{c.set(11,h);c.set(12,min);c.set(13,0);hour=c.getTimeInMillis();update();},c.get(11),c.get(12),true).show();
    }
    void update(){
        dateButton.setText(day<0?"选择日期":fmt(day,"yyyy-MM-dd"));timeButton.setText(hour<0?"选择时间":fmt(hour,"HH:mm:ss"));
        shiftButton.setText(offset!=0||step!=0?"偏移 "+offset+" 分钟，每项间隔 "+step+" 秒":"整体偏移 / 按顺序分配时间");
    }
    void shift(){
        Ui.Sheet b=a.new Sheet("调整时间");
        b.box.addView(a.body("正数向后，负数向前。间隔按选择顺序累计。若要均匀排列，请先指定统一日期和时间。"));
        EditText min=a.field("整体偏移（分钟）",String.valueOf(offset)),sec=a.field("每项间隔（秒）",String.valueOf(step));
        a.section(b.box,"整体偏移 · 分钟");b.box.addView(min);a.section(b.box,"逐项间隔 · 秒");b.box.addView(sec);
        b.box.addView(a.menu("close","取消全部时间修改","",()->{day=hour=-1;offset=step=0;b.d.dismiss();update();}));
        b.confirm("应用",()->{try{
            int x=Integer.parseInt(min.getText().toString()),y=Integer.parseInt(sec.getText().toString());
            if(Math.abs((long)x)>52560000||Math.abs((long)y)>86400)throw new NumberFormatException();
            offset=x;step=y;b.d.dismiss();update();
        }catch(Exception e){a.toast("请输入有效整数");}});b.open();
    }
    void reference(){
        AlertDialog.Builder b=new AlertDialog.Builder(a).setTitle("选择本机参考照片");
        List<Media> refs=new ArrayList<>();for(Media m:a.library)if(!m.video)refs.add(m);
        b.setAdapter(new BaseAdapter(){
            public int getCount(){return refs.size();}public Object getItem(int i){return refs.get(i);}public long getItemId(int i){return i;}
            public android.view.View getView(int i,android.view.View v,android.view.ViewGroup g){
                Media m=refs.get(i);LinearLayout r=a.row();r.setBackgroundColor(a.surface);a.pad(r,14,5);
                ImageView img=new ImageView(a);a.thumb(m,img);r.addView(img,a.dp(62),a.dp(62));a.space(r,9);
                r.addView(a.txt(fmt(m.date(),"yyyy-MM-dd HH:mm:ss")+"\n"+(m.place().isEmpty()?m.str("gps"):m.place()),14,a.ink,false),a.weight());return r;
            }
        },(dialog,i)->{
            Media m=refs.get(i);
            boolean[] chosen={true,false,true,false};
            new AlertDialog.Builder(a).setTitle("复制参考信息").setMultiChoiceItems(new String[]{"拍摄日期","拍摄时间","地点名称与坐标","标签"},chosen,(d,k,on)->chosen[k]=on)
                .setPositiveButton("复制",(d,k)->{
                    if(chosen[0])day=m.date();if(chosen[1])hour=m.date();
                    if(chosen[2]){
                        if(!m.place().isEmpty())fields.get("place").setText(m.place());
                        if(!m.str("gps").isEmpty())fields.get("gps").setText(m.str("gps"));
                        else a.toast("这张照片没有可读取的 GPS");
                    }
                    if(chosen[3])fields.get("tags").setText(m.tags());update();
                }).show();
        }).show();
    }
    long dateFor(Media m,int index){
        Calendar src=Calendar.getInstance(),dst=Calendar.getInstance();dst.setTimeInMillis(m.date());
        if(day>=0){src.setTimeInMillis(day);dst.set(src.get(1),src.get(2),src.get(5));}
        if(hour>=0){src.setTimeInMillis(hour);for(int k:new int[]{11,12,13})dst.set(k,src.get(k));}
        return dst.getTimeInMillis()+offset*60000L+step*1000L*index;
    }
    void preview(){
        Map<String,String> edits=new LinkedHashMap<>();
        for(Map.Entry<String,EditText> entry:fields.entrySet()){
            String value=entry.getValue().getText().toString().trim();if(!value.isEmpty())edits.put(entry.getKey(),value);
        }
        if(mode==3)edits.put("tags","");
        boolean dateChange=hour>=0||day>=0||offset!=0||step!=0;
        if(!dateChange&&edits.isEmpty()){a.toast("请先填写要修改的信息");return;}
        if(edits.containsKey("gps")&&Metadata.coords(edits.get("gps"))==null){a.toast("坐标格式应为 纬度,经度");return;}
        if(edits.containsKey("stars")&&!edits.get("stars").matches("[1-5]")){a.toast("评分范围 1–5");return;}
        List<Media> eligible=new ArrayList<>();long bytes=0;
        for(Media m:items)if(save==2||m.writable()){eligible.add(m);bytes+=m.size;}
        if(eligible.isEmpty()){a.toast("所选格式暂不支持写入，请选仅保存在拾光内");return;}
        StringBuilder text=new StringBuilder(saveButton.getText().toString().replace("▾","")+"\n共 "+eligible.size()+" 项，跳过 "+(items.size()-eligible.size())+" 项\n");
        if(save==0)text.append("备份约占 "+size(bytes)+"，可在工具页恢复。\n");
        if(dateChange){
            text.append("首项  "+fmt(dateFor(eligible.get(0),0),"yyyy-MM-dd HH:mm:ss")+"\n");
            if(eligible.size()>1)text.append("末项  "+fmt(dateFor(eligible.get(eligible.size()-1),eligible.size()-1),"yyyy-MM-dd HH:mm:ss")+"\n");
        }
        for(String k:edits.keySet())text.append(k.equals("tags")?modes[mode]+"标签":titles.get(k).split("[， （]")[0]).append("    ").append(edits.get(k)).append("\n");
        if(edits.containsKey("place")&&!edits.containsKey("gps"))text.append("保留原始 GPS 坐标。\n");
        new AlertDialog.Builder(a).setTitle("确认修改").setMessage(text).setNegativeButton("返回",null).setPositiveButton("确认保存",(d,i)->{
            if(save!=2&&!a.original())return;
            Runnable go=()->apply(eligible,edits,dateChange);
            if(save==0)a.authorize(eligible,go);else go.run();
        }).show();
    }
    void apply(List<Media> list,Map<String,String> changes,boolean dates){
        s.d.dismiss();a.epoch++;
        StringBuilder warnings=new StringBuilder();int[] ok={0};
        a.work("正在逐项处理，请保持应用在前台…",()->{
            for(int i=0;i<list.size();i++){
                Media m=list.get(i);
                try{
                    JSONObject q=save==2?json(m.meta.toString()):json(Metadata.scan(a,m,true).toString());
                    for(String k:changes.keySet())if(!k.equals("tags"))put(q,k,changes.get(k));
                    Set<String> tags=split(q.optString("tags"));Set<String> added=split(changes.getOrDefault("tags",""));
                    if(mode==1||mode==3)tags.clear();if(mode==2)tags.removeAll(added);else if(mode!=3)tags.addAll(added);
                    put(q,"tags",join(tags));if(dates)put(q,"date",dateFor(m,i));
                    if(save==2){put(q,"local",true);m.meta=q;a.db.save(m);}
                    else Metadata.edit(a,m,q,save==1);
                    ok[0]++;
                }catch(Exception e){if(warnings.length()<1000)warnings.append("\n").append(m.name).append(" · ").append(e.getMessage()==null?"请检查读写权限":e.getMessage());}
            }
        },()->{
            a.reset();String title="已保存 "+ok[0]+" 项，跳过 "+(items.size()-ok[0])+" 项";
            if(warnings.length()>0)a.showText(title,warnings.toString());else a.toast(title);
        });
    }
}
