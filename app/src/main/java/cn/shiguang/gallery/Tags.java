package cn.shiguang.gallery;

import android.app.*;
import android.os.Build;
import android.widget.*;
import java.util.*;
import static cn.shiguang.gallery.Media.*;

/** 标签运算按文件分别执行。同一批照片中每张既有的其他标签和顺序保持不变。 */
final class Tags {
    final Main a;
    static final String[] modes={"追加标签","删除指定标签","替换、重命名或合并","统一设置全部标签"};
    static final String[] colors={"默认","蓝","紫","橙","红","绿"};
    static final int[] shades={0,0xff286ba8,0xff8047a8,0xffb05b0c,0xffb33e58,0xff20784d};
    Tags(Main a){this.a=a;}
    static String apply(String before,int op,String from,String to){
        Set<String> tags=split(before),source=split(from),target=split(to);
        if(op==3)return join(target);
        if(op==0)tags.addAll(target);
        else if(tags.removeAll(source)&&op==2)tags.addAll(target);
        return join(tags);
    }
    static void remember(Main a,String values){
        LinkedHashSet<String> recent=split(values);
        recent.addAll(split(a.p.getString("tagRecent","")));
        a.p.edit().putString("tagRecent",join(new ArrayList<>(recent).subList(0,Math.min(15,recent.size())))).apply();
    }
    Map<String,Integer> counts(){
        Map<String,Integer> counts=new LinkedHashMap<>();
        for(Media m:a.library)for(String tag:split(m.tags()))counts.put(tag,counts.getOrDefault(tag,0)+1);
        return counts;
    }
    void quick(LinearLayout layout,EditText field){
        Map<String,Integer> counts=counts();
        List<String> popular=new ArrayList<>(counts.keySet());popular.sort((x,y)->counts.get(y)-counts.get(x));
        Set<String> recent=split(a.p.getString("tagRecent",""));recent.retainAll(counts.keySet());
        chips(layout,"最近",recent,field);chips(layout,"常用",popular,field);
    }
    void chips(LinearLayout layout,String title,Collection<String> tags,EditText field){
        if(tags.isEmpty())return;
        LinearLayout row=a.row();HorizontalScrollView scroll=new HorizontalScrollView(a);scroll.addView(row);layout.addView(scroll);
        row.addView(a.body(title));int n=0;
        for(String tag:tags){
            if(++n>12)break;
            a.space(row,5);
            TextView chip=a.pill(tag,false,()->{
                Set<String> values=split(field.getText().toString());values.add(tag);
                field.setText(join(values));field.setSelection(field.length());
            });
            int color=a.p.getInt("tagColor:"+tag,0);if(color!=0)chip.setTextColor(color);
            row.addView(chip);
        }
    }
    void center(){
        Map<String,Integer> count=counts();
        Ui.Sheet s=a.new Sheet("标签管理 · "+count.size()+" 个");
        s.option("edit","批量重命名、合并或删除","按标签筛选，保存前逐项预览",()->editGlobal(2,""));
        Map<String,List<String>> groups=new TreeMap<>();
        for(String t:count.keySet())groups.computeIfAbsent(a.p.getString("tagGroup:"+t,"未分组"),k->new ArrayList<>()).add(t);
        if(count.isEmpty())s.box.addView(a.body("打开照片或多选文件后，选择「管理标签」即可追加。"));
        for(String group:groups.keySet()){
            a.section(s.box,group);
            List<String> tags=groups.get(group);tags.sort((x,y)->count.get(y)-count.get(x));
            for(String tag:tags){
                int color=a.p.getInt("tagColor:"+tag,0);
                TextView t=a.txt("●   "+tag+"    ·    "+count.get(tag)+" 项",16,color==0?a.ink:color,true);
                a.pad(t,5,12);s.box.addView(t);
                a.click(t,()->{s.d.dismiss();config(tag);});
            }
        }
        s.open();
    }
    void config(String tag){
        Ui.Sheet s=a.new Sheet(tag);
        s.option("photo","浏览该标签","",()->a.album(tag,a.library,Main.AlbumKind.TAG));
        s.option("edit","重命名或合并","可继续输入更多旧标签",()->editGlobal(2,tag));
        s.option("close","移除此标签","保留其他标签",()->editGlobal(1,tag));
        a.section(s.box,"分组和颜色 · 仅在拾光内");
        EditText name=a.field("分组，如 旅行、家人",a.p.getString("tagGroup:"+tag,""));s.box.addView(name);
        Spinner spinner=new Spinner(a);spinner.setAdapter(a.spinnerAdapter(colors));
        for(int i=0;i<shades.length;i++)if(shades[i]==a.p.getInt("tagColor:"+tag,0))spinner.setSelection(i);
        s.box.addView(spinner);
        s.confirm("保存显示设置",()->{
            String group=name.getText().toString().trim();
            if(tag.length()>256){a.toast("标签过长，无法保存显示设置");return;}
            if(group.length()>60){name.setError("分组名称最多 60 字符");return;}
            a.p.edit().putString("tagGroup:"+tag,group.isEmpty()?"未分组":group)
             .putInt("tagColor:"+tag,shades[spinner.getSelectedItemPosition()]).apply();s.d.dismiss();center();
        });s.open();
    }
    void editGlobal(int start,String preset){
        List<Media> items=new ArrayList<>(a.library);
        new Editor(a,items).prepare(()->{
            boolean originals=a.has("ACCESS_MEDIA_LOCATION");
            items.removeIf(m->!m.str("stamp").equals(Metadata.stamp(m,originals)));
            if(items.isEmpty()){a.toast("无法读取原标签，请刷新后重试");return;}
            if(items.size()!=a.library.size())a.toast("已跳过 "+(a.library.size()-items.size())+" 项未读到原标签的文件");
            edit(items,start,preset,true);
        });
    }
    void edit(List<Media> list){
        List<Media> items=new ArrayList<>(list);
        new Editor(a,items).prepare(()->{
            // 追加或删除必须基于完整的旧值，否则误把读取失败当作“无标签”会覆盖已有标签。
            boolean originals=a.has("ACCESS_MEDIA_LOCATION");
            items.removeIf(m->!m.str("stamp").equals(Metadata.stamp(m,originals)));
            if(items.isEmpty()){a.toast("无法读取原标签，请刷新后重试");return;}
            if(items.size()!=list.size())a.toast("已跳过 "+(list.size()-items.size())+" 项未读到原标签的文件");
            edit(items,0,"",false);
        });
    }
    void edit(List<Media> items,int start,String preset,boolean global){
        Ui.Sheet s=a.new Sheet(global?"管理已有标签":"管理标签 · "+items.size()+" 项");
        Spinner type=new Spinner(a);
        String[] options=global?new String[]{modes[1],modes[2]}:modes;
        type.setAdapter(a.spinnerAdapter(options));s.box.addView(type);
        EditText old=a.field("旧标签，多个表示任意一个",preset),value=a.field("新标签，空格或逗号分隔","");
        s.box.addView(old);a.space(s.box,6);s.box.addView(value);
        type.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onNothingSelected(AdapterView<?> v){}
            public void onItemSelected(AdapterView<?> v,android.view.View view,int pos,long id){
                int mode=pos+(global?1:0);
                old.setVisibility(mode==0||mode==3?8:0);value.setVisibility(mode==1?8:0);
            }
        });type.setSelection(start-(global?1:0));
        s.box.addView(a.body("替换或合并时，只修改含任一旧标签的项目。统一设置会替换每张照片的全部标签。"));
        Spinner method=new Spinner(a);method.setAdapter(a.spinnerAdapter(Editor.METHODS));
        method.setSelection(2);s.box.addView(method);
        s.confirm("预览修改",()->{
            int op=type.getSelectedItemPosition()+(global?1:0),save=method.getSelectedItemPosition();
            String from=old.getText().toString(),to=value.getText().toString();
            if((op==1||op==2)&&split(from).isEmpty()){old.setError("请填写旧标签");return;}
            if(op!=1){
                Set<String> target=split(to);
                if(target.isEmpty()){value.setError("请填写新标签");return;}
                for(String t:target)if(t.length()>256){value.setError("单个标签最多 256 字符");return;}
            }
            if((save==0||save==3)&&Build.VERSION.SDK_INT<30){a.toast("Android 10 请使用另存新文件或仅本机");return;}
            Map<Media,String> plan=new LinkedHashMap<>();
            for(Media m:items){
                String next=apply(m.tags(),op,from,to);
                if(!next.equals(join(split(m.tags()))))plan.put(m,next);
            }
            if(plan.isEmpty()){a.toast("没有符合条件的改动");return;}
            String renameFrom=null,renameTo=null;
            if(op==2){
                Set<String> oldTags=split(from),newTags=split(to);
                if(oldTags.size()==1&&newTags.size()==1){
                    String src=oldTags.iterator().next(),dst=newTags.iterator().next();
                    if(!src.equals(dst)){renameFrom=src;renameTo=dst;}
                }
            }
            preview(s,plan,save,op==1?"":to,renameFrom,renameTo);
        });s.open();

    }
    private void migrateStyle(String src,String dst){
        if(src==null||dst==null||src.equals(dst))return;
        android.content.SharedPreferences.Editor pe=a.p.edit();
        boolean changed=false;
        if(a.p.contains("tagGroup:"+src)){
            if(!a.p.contains("tagGroup:"+dst))pe.putString("tagGroup:"+dst,a.p.getString("tagGroup:"+src,"未分组"));
            pe.remove("tagGroup:"+src);changed=true;
        }
        if(a.p.contains("tagColor:"+src)){
            if(!a.p.contains("tagColor:"+dst))pe.putInt("tagColor:"+dst,a.p.getInt("tagColor:"+src,0));
            pe.remove("tagColor:"+src);changed=true;
        }
        String recent=a.p.getString("tagRecent","");
        if(!recent.isEmpty()){
            List<String> list=new ArrayList<>(split(recent));
            boolean replaced=false;
            for(int i=0;i<list.size();i++)if(list.get(i).equals(src)){list.set(i,dst);replaced=true;}
            if(replaced){pe.putString("tagRecent",join(new LinkedHashSet<>(list)));changed=true;}
        }
        if(changed)pe.apply();
    }
    void preview(Ui.Sheet sheet,Map<Media,String> plan,int save,String remember){
        preview(sheet,plan,save,remember,null,null);
    }
    void preview(Ui.Sheet sheet,Map<Media,String> plan,int save,String remember,String renameFrom,String renameTo){
        List<Media> eligible=new ArrayList<>();List<String> rows=new ArrayList<>();
        Map<Media,String> before=new LinkedHashMap<>();
        for(Media m:plan.keySet()){
            before.put(m,m.tags());
            boolean ok=save==2||m.writable();if(ok)eligible.add(m);
            rows.add((ok?"":"[跳过] ")+m.name+"\n"+(m.tags().isEmpty()?"无标签":m.tags())+"  →  "+(plan.get(m).isEmpty()?"无标签":plan.get(m)));
        }
        if(eligible.isEmpty()){a.toast("该格式请使用仅本机");return;}
        new AlertDialog.Builder(a).setTitle(Editor.METHODS[save]+" · "+eligible.size()+" 项，跳过 "+(rows.size()-eligible.size())+" 项"+
            (save==2?"":"\n将保存预览中的完整标签，包含已有本机标签。")+(save==0?"覆盖后不能撤销。":""))
            .setAdapter(new ArrayAdapter<>(a,android.R.layout.simple_list_item_1,rows),null)
            .setNegativeButton("返回",null).setPositiveButton("确认保存",(d,i)->{
                if(save!=2&&!a.original()){a.toast("授权后请重新点击确认保存");return;}
                Editor editor=new Editor(a,eligible);editor.s=sheet;editor.save=save;editor.plannedTags=plan;editor.previousTags=before;editor.rememberTags=remember;
                Runnable run=()->{
                    if(renameFrom!=null)migrateStyle(renameFrom,renameTo);
                    editor.new Batch(eligible,Collections.emptyMap(),false,false).start();
                };
                if(save==0)a.authorize(eligible,run);else run.run();
            }).show();
    }
}
