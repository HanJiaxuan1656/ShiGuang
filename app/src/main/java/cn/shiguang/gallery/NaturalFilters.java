package cn.shiguang.gallery;

import java.time.*;
import java.util.*;
import java.util.function.*;
import java.util.regex.*;

/** 只消费有明确语法的过滤词。OCR 与对白正文、显式标签等在外层已经隔离。 */
final class NaturalFilters {
    final List<BiPredicate<Main,Media>> tests=new ArrayList<>();
    final List<String> labels=new ArrayList<>();
    final List<String> exclusions=new ArrayList<>();
    boolean pending,invalid;
    static final String NUM="([0-9]+(?:\\.[0-9]+)?|[零一二两三四五六七八九十百]+)";
    static final String WEEKDAY="(周末|工作日|周[一二三四五六日天]|星期[一二三四五六日天])";
    static final String CLOCK="(凌晨|早上|上午|中午|下午|晚上)?"+NUM+"[点时](?:"+NUM+"分|(半))?(以前|之前|以后|之后|前|后)?";
    static final String CMP="(不超过|不少于|小于|少于|低于|超过|大于|高于|至少|最多|>=|<=|>|<|=)?";
    static double number(String text){
        if(Character.isDigit(text.charAt(0)))return Double.parseDouble(text);
        int total=0,digit=0,lastUnit=0;boolean zero=false;
        for(char c:text.replace('两','二').toCharArray()){
            if(c=='十'||c=='百'){
                int unit=c=='十'?10:100;
                total+=Math.max(1,digit)*unit;digit=0;lastUnit=unit;zero=false;
            }else{
                int v="零一二三四五六七八九".indexOf(c);
                if(v==0){zero=true;digit=0;}else digit=v;
            }
        }
        // 口语“二百五”“一百二”末尾省略单位时，按上一级单位的十分之一补足。
        if(digit>0&&lastUnit>=100&&!zero)digit*=lastUnit/10;
        return total+digit;
    }
    static boolean compare(double value,String op,double target){
        switch(op){
            case "至少":case "不少于":case "以上":case ">=":return value>=target;
            case "最多":case "不超过":case "以下":case "以内":case "<=":return value<=target;
            case "大于":case "超过":case "高于":case ">":return value>target;
            case "小于":case "少于":case "低于":case "<":return value<target;
            default:return value==target;
        }
    }
    String consume(String body,String syntax,Consumer<Matcher> add){
        return consumeIf(body,syntax,m->{add.accept(m);return true;});
    }
    String consumeIf(String body,String syntax,Predicate<Matcher> accept){
        Matcher matcher=Pattern.compile(syntax).matcher(body);
        StringBuffer result=new StringBuffer();
        while(matcher.find()){
            if(accept.test(matcher)){
                labels.add(matcher.group().trim());
                matcher.appendReplacement(result," ");
            }else matcher.appendReplacement(result,Matcher.quoteReplacement(matcher.group()));
        }
        matcher.appendTail(result);return result.toString().trim();
    }
    static boolean excluded(Main a,Media m,String word){
        switch(word){
            case "截图":case "截屏":return SearchFilters.screenshot(m);
            case "视频":return m.video;
            case "照片":case "图片":return !m.video;
            case "动态":case "动态照片":return m.motion();
            case "收藏":return a.fav(m);
            default:
                String key=Search.norm(word);
                for(String label:Media.split(m.tags()+" "+m.str("people")))if(Search.norm(label).equals(key))return true;
                return !key.isEmpty()&&Search.norm(m.place()).contains(key);
        }
    }
    static LocalDateTime date(Media m,boolean saved){
        return Instant.ofEpochMilli(saved?m.added:m.date()).atZone(ZoneId.systemDefault()).toLocalDateTime();
    }
    String parse(String body,boolean saved){
        body=consume(body,"(?:^|[\\s,，])(?:不要|排除掉|排除|不含|不包括)[:：]?\\s*(截图|截屏|动态照片|动态|视频|照片|图片|收藏|[^\\s,，]+)",m->{
            String word=m.group(1);
            if(word.length()>1&&word.endsWith("的"))word=word.substring(0,word.length()-1);
            exclusions.add(word);
        });
        body=body.trim().replaceFirst("^的(?=\\S)","");
        body=consume(body,"(?:^|\\s)(?:设备|机型)[:：]([^\\s]+)",m->model(m.group(1)));
        body=consumeIf(body,"^(?:使用|用)(.{1,55}?)拍(?:摄)?的",m->{
            String name=m.group(1).trim();
            if(name.matches("手机|相机|单反|微单|平板|三脚架|自拍杆|无人机|镜头|滤镜|闪光灯|脚架|手"))return false;
            model(name);return true;
        });
        body=consume(body,"(?:^|\\s)(?:在)?([^\\s,，:：]{1,14}?(?:(?:或者|或)[^\\s,，:：]{1,14}?)+)拍(?:摄)?的",m->{
            String[] places=m.group(1).split("或者|或");
            tests.add((a,item)->{
                String place=item.place().toLowerCase(Locale.ROOT);
                for(String p:places)if(!p.isEmpty()&&place.contains(p))return true;
                return false;
            });
        });
        body=consume(body,"(?:^|\\s)(?:还)?(?:没有|未|没|无)(?:添加|打过|打|加)?(?:任何)?标签的?",m->tests.add((a,item)->Media.split(item.tags()).isEmpty()));
        body=consume(body,"(?:^|\\s)(?:还)?(?:没有|没|未)(?:被)?(?:分析|建立索引|建索引)过?的?",m->pending=true);
        body=consume(body,"(?:^|\\s)(横屏|竖屏|横版|竖版|正方形)(?:拍摄|拍|录制)?的?",m->{
            char shape=m.group(1).charAt(0);
            tests.add((a,item)->{int w=item.displayWidth(),h=item.displayHeight();return w>0&&h>0&&(shape=='横'?w>h:shape=='竖'?w<h:w==h);});
        });
        body=consume(body,"(?:^|\\s)"+WEEKDAY+"(?:拍摄|拍|录制)?的?",m->{
            String weekday=m.group(1);int day="一二三四五六日".indexOf(weekday.replace('天','日').charAt(weekday.length()-1))+1;
            tests.add((a,item)->{
                if(saved?item.added<=0:(!item.meta.has("date")&&(item.missingTime()||item.baseTime()==0)))return false;
                int actual=date(item,saved).getDayOfWeek().getValue();
                return weekday.equals("周末")?actual>=6:weekday.equals("工作日")?actual<=5:actual==day;
            });
        });
        body=consume(body,"(?:^|\\s)"+CLOCK+"(?:拍摄|拍|录制)?的?",m->{
            double value=number(m.group(2));String period=m.group(1),minText=m.group(3),half=m.group(4),when=m.group(5);
            if(value<0||value>23||value!=Math.floor(value)){invalid=true;return;}
            int minute=0;
            if(half!=null)minute=30;
            else if(minText!=null){
                double mv=number(minText);
                if(mv<0||mv>59||mv!=Math.floor(mv)){invalid=true;return;}
                minute=(int)mv;
            }
            int h=(int)value;
            // 裸写“12点”和“中午十二点”是正午；“凌晨/晚上十二点”是零点。“中午”仅 1–5 点加 12。
            boolean eveningMidnight=h==12&&"晚上".equals(period);
            if(h==12&&("凌晨".equals(period)||"晚上".equals(period)))h=0;
            else if("下午".equals(period)||"晚上".equals(period)){if(h>0&&h<12)h+=12;}
            else if("中午".equals(period)&&h>=1&&h<=5)h+=12;
            int hour=h;
            int target=eveningMidnight&&when!=null&&when.endsWith("前")&&minute==0?24*60:hour*60+minute;
            tests.add((a,item)->{
                if(saved?item.added<=0:(!item.meta.has("date")&&(item.missingTime()||item.baseTime()==0)))return false;
                LocalDateTime dt=date(item,saved);
                int actual=dt.getHour()*60+dt.getMinute();
                if(when==null)return minText==null&&half==null?dt.getHour()==hour:actual==target;
                return when.endsWith("前")?actual<target:actual>=target;
            });
        });
        body=consumeIf(body,"(?:^|\\s)(?:(?:文件大小|大小|时长|评分)[:：]?)?"+CMP+"\\s*"+NUM+"\\s*(kb|mb|gb|分钟|小时|秒钟|秒|星|分)(以上|以下|以内)?的?",m->{
            String prefixOp=m.group(1),suffixOp=m.group(4);
            // “时长5分”按分钟，“评分5分”按星级，裸写“100分”仍可搜索试卷文字。
            String unit=m.group(3);
            if(unit.equals("分")&&m.group().trim().startsWith("时长"))unit="分钟";
            if(unit.equals("分")&&prefixOp==null&&suffixOp==null&&!m.group().contains("评分"))return false;
            if(prefixOp!=null&&suffixOp!=null){
                boolean prefixHigh=prefixOp.matches("超过|大于|高于|至少|不少于|>=|>");
                boolean suffixHigh=suffixOp.equals("以上");
                if(prefixHigh!=suffixHigh){invalid=true;return true;}
            }
            String op=prefixOp!=null?prefixOp:suffixOp!=null?suffixOp:"=";
            double n=number(m.group(2));
            if(!Double.isFinite(n))invalid=true;
            if(unit.endsWith("b")){
                double bytes=n*(unit.equals("gb")?1073741824:unit.equals("mb")?1048576:1024);
                tests.add((a,item)->compare(item.size,op,bytes));
            }else if(unit.equals("星")||unit.equals("分")){
                if(n<1||n>5)invalid=true;
                tests.add((a,item)->item.meta.optInt("stars")>0&&compare(item.meta.optInt("stars"),op,n));
            }else{
                double ms=n*(unit.equals("小时")?3600000:unit.equals("分钟")?60000:1000);
                tests.add((a,item)->item.video&&item.duration>0&&compare(item.duration,op,ms));
            }
            return true;
        });
        return body.trim().replaceFirst("^(?:拍摄|拍|录制)的\\s*","");
    }
    void model(String name){
        String key=Search.norm(name);if(key.isEmpty())invalid=true;
        tests.add((a,item)->Search.norm(item.str("model")).equals(key));
    }
    void narrow(Main a,Map<String,Media> pool){
        if(pending){
            Map<String,String> done=a.db.done("visual");
            pool.values().removeIf(item->item.stamp().equals(done.get(item.key)));
        }
        for(BiPredicate<Main,Media> test:tests)pool.values().removeIf(m->!test.test(a,m));
        for(String word:exclusions)pool.values().removeIf(m->excluded(a,m,word));
    }
}
