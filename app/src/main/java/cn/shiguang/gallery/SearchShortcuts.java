package cn.shiguang.gallery;

import android.app.AlertDialog;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;

/** 默认不记历史，仅收录明确提交的查询。不记录逐键输入和自动刷新。 */
final class SearchShortcuts {
    final Main a;
    SearchShortcuts(Main a){this.a=a;}
    static final String[] examples={"去年拍的照片，不要截图","北京或者洛阳拍的照片","晚上八点以后拍的照片","周末拍摄的照片","横屏拍摄的视频","超过十分钟的视频","大于100MB的照片","没有添加标签的照片","评分四星以上的照片","还没有分析过的照片","最近7天保存的截图"};
    List<String> history(){
        List<String> values=new ArrayList<>();
        if(!a.p.getBoolean("historyOn",false))return values;
        try{
            JSONArray json=new JSONArray(a.p.getString("history","[]"));
            for(int i=0;i<json.length();i++)values.add(json.getString(i));
        }catch(JSONException ignore){}
        return values;
    }
    void submit(String value){
        value=value.trim();
        if(value.isEmpty()||value.length()>200||!a.p.getBoolean("historyOn",false))return;
        List<String> values=history();values.remove(value);values.add(0,value);
        a.p.edit().putString("history",new JSONArray(values.subList(0,Math.min(24,values.size()))).toString()).apply();
    }
    void use(String value){
        if(a.input==null)return;
        a.input.setText(value);a.input.setSelection(a.input.length());a.hideKeyboard();submit(value);a.runSearch(true);
    }
    private void tag(String k){
        if(a.input==null)return;
        a.input.setText(k);a.input.setSelection(k.length());a.exactTag=k;a.hideKeyboard();a.runSearch(true);
    }
    private View shortcut(String icon,String label,Runnable choose){
        LinearLayout button=a.row();button.setGravity(Gravity.CENTER);button.setMinimumHeight(a.dp(44));
        button.addView(a.glyph(icon,18,a.accent));a.space(button,6);button.addView(a.txt(label,14,a.ink,false));
        a.click(button,choose);return button;
    }
    void add(LinearLayout results){
        // 横屏或键盘弹出后，快捷区可单独滚动，不占满照片列表。
        ScrollView shortcuts=new ScrollView(a){
            @Override protected void onMeasure(int width,int height){
                if(MeasureSpec.getMode(height)==MeasureSpec.AT_MOST){
                    int available=MeasureSpec.getSize(height);
                    height=MeasureSpec.makeMeasureSpec(available-Math.min(a.dp(110),available/2),MeasureSpec.AT_MOST);
                }
                super.onMeasure(width,height);
            }
        };
        LinearLayout l=a.col();shortcuts.addView(l);results.addView(shortcuts,Ui.MATCH,Ui.WRAP);
        Map<String,Integer> counts=new Tags(a).counts();
        List<String> tags=new ArrayList<>(counts.keySet());tags.sort(Comparator.comparingInt(k->-counts.get(k)));
        if(!tags.isEmpty()){
            // 首屏只创建常用标签。完整列表按需加载，搜标签不走自然语言类型推断。
            HorizontalScrollView scroll=new HorizontalScrollView(a);scroll.setHorizontalScrollBarEnabled(false);
            LinearLayout chips=a.row();a.pad(chips,17,3);scroll.addView(chips);l.addView(scroll);
            for(String k:tags.subList(0,Math.min(10,tags.size()))){
                TextView chip=a.pill(k+" · "+counts.get(k),false,()->tag(k));chip.setTextColor(a.ink);chip.setTextSize(13);
                chip.setMaxLines(1);chip.setMaxWidth(a.dp(186));chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
                chips.addView(chip);a.space(chips,7);
            }
        }
        LinearLayout actions=a.row();a.pad(actions,10,0);l.addView(actions);
        actions.addView(shortcut("filter","组合搜索",()->SearchFilters.form(a)),a.weight());
        actions.addView(shortcut("photo","以图搜图",()->ImageQuery.pick(a)),a.weight());
        actions.addView(a.icon("history","常用搜索与历史记录",a.accent,this::menu));
        if(!tags.isEmpty())actions.addView(a.icon("tag","全部标签",a.accent,()->{
            String[] rows=new String[tags.size()];for(int i=0;i<rows.length;i++)rows[i]=tags.get(i)+" · "+counts.get(tags.get(i));
            new AlertDialog.Builder(a).setTitle("按标签查找").setItems(rows,(d,i)->tag(tags.get(i))).setNegativeButton("取消",null).show();
        }));
        List<String> recent=history();
        if(!recent.isEmpty())row(l,recent.subList(0,Math.min(5,recent.size())));
        else if(tags.isEmpty())row(l,Arrays.asList("周末拍摄的照片","最近7天保存的截图","没有添加标签的照片"));
        LinearLayout header=a.row();a.pad(header,17,0);l.addView(header);
        header.addView(a.heading("全部照片和视频"),a.weight());header.addView(a.txt(a.library.size()+" 项",13,a.muted,false));
    }
    void menu(){
        Ui.Sheet s=a.new Sheet("常用搜索");
        boolean keep=a.p.getBoolean("historyOn",false);
        s.option("tools",keep?"关闭并清空搜索历史":"开启本机搜索历史","仅记录主动提交的查询，最多 24 条",()->{
            a.p.edit().putBoolean("historyOn",!keep).remove("history").apply();a.runSearch(true);
        });
        if(keep&&!history().isEmpty()){
            a.section(s.box,"最近使用");
            s.option("trash","清空搜索历史","",()->{a.p.edit().remove("history").apply();a.runSearch(true);});
            for(String term:history())s.option("search",term,"",()->use(term));
        }
        a.section(s.box,"常用筛选");
        for(String term:examples)s.option("filter",term,"",()->use(term));
        s.box.addView(a.body("还可输入“用设备型号拍的照片”，按记录的设备型号查找。“未分析”指没有当前版本的画面语义索引。"));
        s.open();
    }
    void suggest(LinearLayout l,String query){
        if(query.isEmpty()||query.length()>40)return;
        LinkedHashSet<String> options=new LinkedHashSet<>(history());
        options.addAll(Arrays.asList(examples));
        for(Media m:a.library){
            for(String tag:Media.split(m.tags()))if(tag.startsWith(query))options.add(tag);
            if(options.size()>50)break;
        }
        List<String> hits=new ArrayList<>();
        for(String option:options)if(!option.equals(query)&&option.startsWith(query)){
            hits.add(option);if(hits.size()>=4)break;
        }
        if(!hits.isEmpty())row(l,hits);
    }
    void row(LinearLayout l,List<String> values){
        HorizontalScrollView scroll=new HorizontalScrollView(a);LinearLayout row=a.row();a.pad(row,14,2);
        scroll.addView(row);l.addView(scroll);
        for(String value:values){
            row.addView(a.pill(value,false,()->use(value)));a.space(row,7);
        }
    }
}
