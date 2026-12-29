package cn.shiguang.gallery;

import java.time.*;
import java.util.*;
import java.util.regex.*;

/** 从查询中分离时间、地名和画面。只解析可确认的表达，保留原句供视觉召回补漏。 */
final class SearchIntent {
    static final String DATE_PREFIX=
        "(今天|昨天|前天|(?:本|这|上)(?:周|星期)([末一二三四五六日天])?|最近(?:7|30|七|三十)天|本月|这个月|上个月|上月|(?:19|20)\\d{2}[-/.]\\d{1,2}[-/.]\\d{1,2}(?!\\d)|"+
        "(?:今年|去年|前年|(?:19|20)\\d{2}年)(?:\\s*(?:[春夏秋冬][天季]|\\d{1,2}月(?:\\d{1,2}[日号])?))?)(?:的)?\\s*";
    static final String CHANNEL_PREFIX="(截图|画面文字|文字|ocr|对白|字幕)\\s*(?:[:：]|里(?:的)?|中(?:的)?)";
    private static final Pattern WHEN=Pattern.compile("^"+DATE_PREFIX);
    private static final Pattern CHANNEL=Pattern.compile("^"+CHANNEL_PREFIX+"\\s*(.+)$");
    static String datePrefix(String text){
        Matcher m=WHEN.matcher(text);return m.find()?m.group():"";
    }
    private static final Pattern CITY=Pattern.compile("^在([\\u3400-\\u9fff]{2,8}?)(?=穿着?|拍的|拍摄的|拍摄?$|旅游|旅行|\\s)");
    private static final Map<String,String> ALIASES=new HashMap<>();
    static{
        // 仅整词扩展，不把「熊猫」当作「猫」。扩展词只作为辅助证据，不替代原始查询。
        String[] groups={"猫 猫咪 小猫 喵星人","狗 小狗 狗狗 汪星人","自行车 单车 脚踏车","汽车 小汽车 轿车",
                "摩托车 摩托 机车","日落 夕阳 落日","海边 海滩 沙滩","晚霞 火烧云",
                "合照 合影","聚餐 吃饭 用餐","毕业照 毕业合影","烟花 焰火","花束 鲜花",
                "截图 截屏 屏幕截图","火车票 高铁票","宝宝 婴儿","单反 相机 照相机"};
        for(String group:groups){String[] words=group.split(" ");for(String word:words)ALIASES.put(word,group);}
    }
    static String[] aliases(String word){
        String group=ALIASES.get(word);
        return group==null?new String[0]:group.split(" ");
    }
    final String content,place,scene,channel;
    final long from,until;
    final boolean textFirst,knownPlace;
    SearchIntent(String text,Collection<Media> library,LocalDate today){this(text,"",library,today);}
    SearchIntent(String text,String channelPart,Collection<Media> library,LocalDate today){
        String rest=text;
        Matcher when=WHEN.matcher(rest);
        LocalDate first=null,end=null;
        if(when.find()){
            String date=when.group(1).replaceAll("\\s","");
            try{
                if(date.contains("周")||date.contains("星期")){
                    first=today.minusDays(today.getDayOfWeek().getValue()-1).minusWeeks(date.startsWith("上")?1:0);
                    // 先定位周一，再按自然日取子区间。不能把“上周末”拆成“上周”和检索词“末”。
                    String day=when.group(2);
                    if(day==null)end=first.plusWeeks(1);
                    else if(day.equals("末")){first=first.plusDays(5);end=first.plusDays(2);}
                    else{first=first.plusDays("一二三四五六日".indexOf(day.replace('天','日')));end=first.plusDays(1);}
                }else if(date.startsWith("最近")){
                    end=today.plusDays(1);first=end.minusDays(date.contains("30")||date.contains("三十")?30:7);
                }else if(date.endsWith("天")&&date.length()==2){
                    first=today.minusDays(date.equals("今天")?0:date.equals("昨天")?1:2);end=first.plusDays(1);
                }else if(date.endsWith("月")&&!date.contains("年")){
                    first=today.withDayOfMonth(1).minusMonths(date.startsWith("上")?1:0);end=first.plusMonths(1);
                }else if(!date.contains("年")){
                    String[] ymd=date.split("[-/.]");
                    first=LocalDate.of(Integer.parseInt(ymd[0]),Integer.parseInt(ymd[1]),Integer.parseInt(ymd[2]));end=first.plusDays(1);
                }else{
                    String year=date.substring(0,date.indexOf('年')+1),detail=date.substring(date.indexOf('年')+1);
                    int y=year.equals("去年")?today.getYear()-1:year.equals("前年")?today.getYear()-2:
                          year.equals("今年")?today.getYear():Integer.parseInt(year.substring(0,year.length()-1));
                    if(detail.isEmpty()){first=LocalDate.of(y,1,1);end=first.plusYears(1);}
                    else if(detail.contains("月")){
                        int at=detail.indexOf('月');int month=Integer.parseInt(detail.substring(0,at));
                        if(at+1==detail.length()){first=LocalDate.of(y,month,1);end=first.plusMonths(1);}
                        else{first=LocalDate.of(y,month,Integer.parseInt(detail.substring(at+1,detail.length()-1)));end=first.plusDays(1);}
                    }else{
                        int month=3*(1+"春夏秋冬".indexOf(detail.charAt(0)));
                        first=LocalDate.of(y,month,1);end=first.plusMonths(3);
                    }
                }
                rest=rest.substring(when.end());
            }catch(DateTimeException|NumberFormatException invalid){first=null;end=null;} // 无效日期按普通文字查，不要悄悄改成另一天
        }
        ZoneId zone=ZoneId.systemDefault();
        from=first==null?0:first.atStartOfDay(zone).toInstant().toEpochMilli();
        until=end==null?0:end.atStartOfDay(zone).toInstant().toEpochMilli();
        // 明确指定文字来源时不混入纯画面候选；渠道文本单独解析，避免前缀前有正文词导致失效。
        String channelSource=channelPart==null?"":channelPart.trim();
        if(!channelSource.isEmpty()){
            Matcher requested=CHANNEL.matcher(channelSource);
            if(requested.matches()){
                String label=requested.group(1);
                channel=label.equals("对白")?"voice":label.equals("字幕")?"text":"ocr";
                rest=(rest.trim()+" "+requested.group(2).trim()).trim();
            }else{
                channel="";rest=(rest.trim()+" "+channelSource).trim();
            }
        }else{
            Matcher requested=CHANNEL.matcher(rest);
            if(requested.matches()){
                String label=requested.group(1);
                channel=label.equals("对白")?"voice":label.equals("字幕")?"text":"ocr";
                rest=requested.group(2);
            }else channel="";
        }
        content=rest.trim();
        textFirst=content.matches(".*(截图|截屏|聊天记录|文字|发票|票据|车票|订单|通知书|验证码|二维码|快递单|对白|字幕|说过|[0-9]{3,}).*");
        String area="",body=content;boolean fromLibrary=false;
        Matcher city=CITY.matcher(body);
        if(channel.isEmpty()&&city.find()){
            String candidate=city.group(1);
            // 常见泛指场景词不当作城市名硬性约束，以免把正确画面压进“更多相关”。
            if(!candidate.matches("海边|海滩|沙滩|山顶|山上|家里|家中|室内|户外|野外|路上|车里|街上|公园|校园|学校|公司|办公室|窗边|楼顶|树下|水边|草地|草坪|天空|雨中|雪地|夜晚|夜景|灯下|厨房|客厅|卧室|阳台"))
                area=candidate;
        }
        // 从本机已有地点中取最长前缀，不根据 GPS 猜城市，也不联网反查。无边界时不拆「北京工业大学」。
        String prefix=body.startsWith("在")?body.substring(1):body;
        if(channel.isEmpty()&&prefix.length()>=2&&(body.startsWith("在")||prefix.matches(".*[ 的穿拍].*")))for(Media item:library){
            String p=item.place();if(p.isEmpty())continue;
            for(String word:p.toLowerCase(Locale.ROOT).split("[·,，、/\\s]+")){
                if(word.length()<2||word.length()<=area.length()||!prefix.startsWith(word))continue;
                String after=prefix.substring(word.length());
                if(after.isEmpty()||after.startsWith(" ")||after.startsWith("的")||after.startsWith("穿")||after.startsWith("拍")){area=word;fromLibrary=true;}
            }
        }
        if(!area.isEmpty()&&!fromLibrary){
            String areaLow=area.toLowerCase(Locale.ROOT);
            for(Media item:library)if(item.place().toLowerCase(Locale.ROOT).contains(areaLow)){fromLibrary=true;break;}
        }
        if(!area.isEmpty())body=prefix.substring(area.length()).replaceFirst("^\\s*(?:拍摄的|拍的|拍摄$|拍$|的)?\\s*","");
        place=area;knownPlace=fromLibrary;
        scene=body.replaceFirst("^穿(?:着)?(?=.{2,})","").trim();
    }
    boolean dated(){return from!=until;}
    boolean missingDate(Media m){return !m.meta.has("date")&&(m.missingTime()||m.baseTime()==0);}
    boolean within(Media m){return !dated()||m.date()>=from&&m.date()<until;}
}
