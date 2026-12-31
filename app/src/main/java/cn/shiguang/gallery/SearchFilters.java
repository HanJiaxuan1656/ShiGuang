package cn.shiguang.gallery;

import android.database.Cursor;
import android.util.Base64;
import android.widget.*;
import java.util.*;
import java.util.regex.*;
import static cn.shiguang.gallery.Media.*;

/** 显式条件先缩小候选范围，再做模糊检索；即使展开更多或有历史反馈，也不放宽这些条件。 */
final class SearchFilters {
    private static final Pattern FIELD=Pattern.compile("(?:^|\\s)(标签|人物|地点|类型|时间|日期)[:：]([^\\s]+)");
    private static final String SAVED="(?:保存|下载|收到|导入)的?",SHOT="(?:拍摄|拍|录制|录)的";
    private static final String TIME_OF_WEEK="(?:"+NaturalFilters.WEEKDAY+"|"+NaturalFilters.CLOCK+")";
    private static final Pattern SAVED_AT=Pattern.compile("^((?:"+TIME_OF_WEEK+"\\s*){1,2})"+SAVED);
    // 先隔离“周末保存的文字：教学视频”中的正文，再识别类型，避免把末尾的“视频”当作筛选条件。
    private static final Pattern CHANNEL=Pattern.compile("(?:^|\\s)(?:"+SearchIntent.DATE_PREFIX+"|"+TIME_OF_WEEK+"的?\\s*|"+SAVED+"\\s*|收藏的\\s*|"+SHOT+"\\s*)*(?="+SearchIntent.CHANNEL_PREFIX+")");
    private static final Pattern REQUEST=Pattern.compile("^(?:请)?(?:(?:帮我|给我)(?:找|查找|搜索)(?:一下)?|找一下|找一找|找找|查找一下|搜索一下)\\s*(?=.+)");
    final Set<String> tags=new LinkedHashSet<>(),people=new LinkedHashSet<>(),places=new LinkedHashSet<>();
    final List<String> types=new ArrayList<>();
    final NaturalFilters natural=new NaturalFilters();
    final String remaining,channelText;
    boolean saved,invalid;
    SearchFilters(String text){
        text=REQUEST.matcher(text).replaceFirst("").replaceFirst("^我(?=今天|昨天|前天|这|上个|上月|本月|去年|今年|前年|最近|在|拍的|保存的|收藏的)","");
        // 先隔离冒号后面的文案，例如“文字：标签：电影 视频”中的标记属于 OCR 正文。
        // 日期不一定在整句开头（如“类型：照片 去年保存的文字：教学视频”）。只从词边界
        // 匹配可识别的前缀，停在渠道标记之前，既保留日期和动词，又不拆开“标签：文字”。
        Matcher channel=CHANNEL.matcher(text);
        int split=channel.find()?channel.end():text.length();
        String rawChannel=text.substring(split).trim().replaceAll("\\s+"," ");
        String head=text.substring(0,split),when="";
        // 若“文字：取件码”后面还跟着显式字段（如“标签：快递”），将后缀字段剥回 head，避免被吞入 OCR 正文。
        if(!rawChannel.isEmpty()){
            Matcher trailing=FIELD.matcher(rawChannel);
            StringBuilder cleaned=new StringBuilder();int cursor=0;
            while(trailing.find()){
                cleaned.append(rawChannel,cursor,trailing.start()).append(' ');
                head=(head+" "+trailing.group().trim()).trim();
                cursor=trailing.end();
            }
            cleaned.append(rawChannel.substring(cursor));
            rawChannel=cleaned.toString().trim().replaceAll("\\s+"," ");
        }
        channelText=rawChannel;
        Matcher fields=FIELD.matcher(head);StringBuffer rest=new StringBuffer();
        while(fields.find()){
            String value=fields.group(2);
            switch(fields.group(1)){
                case "标签": tags.add(value);break;
                case "人物": people.add(value);break;
                case "地点": places.add(value);break;
                case "类型":
                    if(!Arrays.asList("照片","图片","视频","截图","截屏","动态","动态照片","收藏").contains(value))invalid=true;
                    types.add(value);break;
                default: if(!when.isEmpty())invalid=true;when=value+" ";break;
            }
            fields.appendReplacement(rest," ");
        }
        fields.appendTail(rest);head=(when+rest.toString().trim()).trim();
        // 依次剥离可重复出现的修饰语（日期、保存/拍摄、收藏），避免固定语序导致漏识别。
        String prefix="",body=head;
        for(int step=0;step<4;step++){
            String next=body.trim();
            if(prefix.isEmpty()){
                String dp=SearchIntent.datePrefix(next);
                if(!dp.isEmpty()){prefix=dp;body=next.substring(dp.length());continue;}
            }
            if(!prefix.isEmpty()&&next.matches("^"+SAVED+".*")){
                saved=true;body=next.replaceFirst("^"+SAVED+"\\s*","");continue;
            }
            if(next.startsWith("收藏的")||next.equals("收藏")){
                types.add("收藏");body=next.replaceFirst("^收藏的?\\s*","");continue;
            }
            String shotRemoved=next.replaceFirst("^"+SHOT+"\\s*","");
            if(!shotRemoved.equals(next)){body=shotRemoved;continue;}
            break;
        }
        body=body.trim();
        // “周末保存”“晚上八点以后收到”没有具体年月，也要用系统添加时间。
        Matcher savedAt=SAVED_AT.matcher(body);
        if(savedAt.find()){
            saved=true;
            body=savedAt.group(1).trim()+" "+body.substring(savedAt.end());
        }
        body=natural.parse(body,saved);
        invalid|=natural.invalid;
        if(body.matches("(?:屏幕)?截[图屏](?:照片|图片)?")){types.add("截图");body="";}
        else if(body.equals("动态照片")||body.equals("实况照片")){types.add("动态");body="";}
        remaining=(prefix+" "+body).trim().replaceAll("\\s+"," ");
        if(!when.isEmpty()){
            SearchIntent date=new SearchIntent(when.trim(),Collections.emptyList(),java.time.LocalDate.now());
            if(!date.dated()||!date.content.isEmpty())invalid=true;
        }
    }
    boolean any(){return !natural.labels.isEmpty()||!tags.isEmpty()||!people.isEmpty()||!places.isEmpty()||!types.isEmpty()||invalid;}
    private static boolean includes(String text,String word){
        for(String entry:split(text))if(entry.equalsIgnoreCase(word))return true;
        return false;
    }
    static boolean screenshot(Media m){
        if(m.video)return false;
        String path=m.movedPath==null?(m.relativePath==null||m.relativePath.isEmpty()?m.dir:m.relativePath):m.movedPath;
        String source=Search.norm(path)+" "+Search.norm(m.name);
        return source.contains("screenshot")||source.contains("屏幕快照")||source.contains("屏幕截图")||
               source.contains("截屏")||source.contains("截图")||includes(m.tags(),"截图")||includes(m.tags(),"截屏");
    }
    boolean onlyScreenshots(){return types.contains("截图")||types.contains("截屏");}
    private boolean basic(Main a,Media m){
        if(invalid)return false;
        for(String type:types)switch(type){
            case "图片":case "照片":if(m.video)return false;break;
            case "视频":if(!m.video)return false;break;
            case "截图":case "截屏":if(!screenshot(m))return false;break;
            case "动态":case "动态照片":if(!m.motion())return false;break;
            case "收藏":if(!a.fav(m))return false;break;
            default:return false;
        }
        for(String tag:tags)if(!includes(m.tags(),tag))return false;
        for(String place:places){
            boolean ok=false;
            for(String option:place.split("或者|或|\\|"))
                if(!option.isEmpty()&&m.place().toLowerCase(Locale.ROOT).contains(option)){ok=true;break;}
            if(!ok)return false;
        }
        return true;
    }
    void narrow(Main a,Map<String,Media> pool){
        if(!any())return;
        natural.narrow(a,pool);
        pool.values().removeIf(m->!basic(a,m));
        if(people.isEmpty()||pool.isEmpty())return;
        // 手填姓名按完整名字匹配；旧版已有姓名的用户可用本地人脸向量补充证据。
        Map<String,List<byte[]>> names=new HashMap<>();
        for(Map.Entry<String,?> e:a.p.getAll().entrySet())if(e.getKey().startsWith("person:")){
            String name=Search.norm(String.valueOf(e.getValue()));
            boolean hit=false;for(String p:people)if(Search.norm(p).equals(name)){hit=true;break;}
            if(!name.isEmpty()&&hit)try{
                names.computeIfAbsent(name,k->new ArrayList<>()).add(Base64.decode(e.getKey().substring(7),Base64.NO_WRAP));
            }catch(IllegalArgumentException malformed){/* 旧数据损坏时仍可凭手动人物检索。 */}
        }
        Map<Media,Set<String>> matched=new HashMap<>();
        if(!names.isEmpty())try(Cursor c=a.db.faceRows(pool.keySet())){
            while(c.moveToNext()){
                Media m=pool.get(c.getString(0));if(m==null||!m.stamp().equals(c.getString(4)))continue;
                byte[] face=c.getBlob(2);
                for(String name:names.keySet())for(byte[] vector:names.get(name))if(Engine.sim(face,vector)>.47){
                    matched.computeIfAbsent(m,k->new HashSet<>()).add(name);break;
                }
            }
        }
        pool.values().removeIf(m->{
            for(String name:people)if(!includes(m.str("people"),name)&&!matched.getOrDefault(m,Collections.emptySet()).contains(Search.norm(name)))return true;
            return false;
        });
    }
    String summary(){
        List<String> parts=new ArrayList<>(types);parts.addAll(natural.labels);
        if(!tags.isEmpty())parts.add("标签："+join(tags));
        if(!places.isEmpty())parts.add("地点："+join(places));
        if(!people.isEmpty())parts.add("人物："+join(people));
        if(saved)parts.add("按系统添加日期");
        return String.join(" · ",parts);
    }
    static void form(Main a){
        Ui.Sheet sheet=a.new Sheet("组合搜索");
        sheet.box.addView(a.body("只填需要的条件。多个标签或人物用空格分隔，结果需全部符合。"));
        String[] labels={"时间","地点","标签","人物","画面或文字"};
        String[] examples={"去年、上个月、2025年7月","洛阳","旅行","小林","汉服、文字：取件码、对白：出发"};
        EditText[] fields=new EditText[labels.length];
        Spinner type=new Spinner(a);String[] kinds={"全部类型","照片","视频","截图","动态","收藏"};
        type.setAdapter(new ArrayAdapter<String>(a,android.R.layout.simple_spinner_item,kinds){
            @Override public android.view.View getView(int i,android.view.View recycled,android.view.ViewGroup parent){
                TextView label=a.txt(kinds[i]+"  ▾",15,a.accent,true);a.pad(label,14,10);return label;
            }
            @Override public android.view.View getDropDownView(int i,android.view.View recycled,android.view.ViewGroup parent){
                TextView label=a.txt(kinds[i],15,a.ink,false);a.pad(label,16,12);label.setBackgroundColor(a.surface);return label;
            }
        });
        type.setBackground(a.bg(a.tint,16));type.setContentDescription("媒体类型");sheet.box.addView(type);
        for(int i=0;i<labels.length;i++){
            sheet.box.addView(a.body(labels[i]));fields[i]=a.field(examples[i],"");sheet.box.addView(fields[i]);
        }
        sheet.confirm("搜索",()->{
            List<String> terms=new ArrayList<>();int choice=type.getSelectedItemPosition();
            if(choice>0)terms.add("类型："+kinds[choice]);
            String date=java.text.Normalizer.normalize(fields[0].getText().toString().trim(),java.text.Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("\\s+","");
            if(!date.isEmpty()){
                SearchIntent intent=new SearchIntent(date,Collections.emptyList(),java.time.LocalDate.now());
                if(!intent.dated()||!intent.content.isEmpty()){fields[0].setError("请填写有效的日期或时间范围");return;}
                terms.add(date);
            }
            for(int i=1;i<=3;i++)for(String word:split(fields[i].getText().toString()))terms.add(labels[i]+"："+word);
            String body=fields[4].getText().toString().trim();if(!body.isEmpty())terms.add(body);
            if(terms.isEmpty()){a.toast("请至少选择一个条件");return;}
            sheet.d.dismiss();new SearchShortcuts(a).submit(join(terms));
            if(a.input==null){a.query=join(terms);a.navigate(2);return;}
            a.input.setText(join(terms));a.input.setSelection(a.input.length());a.hideKeyboard();a.runSearch(true);
        });
        sheet.open();
    }
}
