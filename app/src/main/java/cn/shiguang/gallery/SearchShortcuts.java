package cn.shiguang.gallery;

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
    void add(LinearLayout l){
        l.addView(a.menu("search","常用搜索与历史记录",a.p.getBoolean("historyOn",false)?"本机保留最近 24 条":"历史记录已关闭",this::menu));
        List<String> recent=history();
        if(!recent.isEmpty())row(l,recent.subList(0,Math.min(5,recent.size())));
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
