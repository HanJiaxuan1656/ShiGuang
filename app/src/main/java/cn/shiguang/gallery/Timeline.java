package cn.shiguang.gallery;

import java.text.Normalizer;
import java.time.*;
import java.util.*;
import java.util.regex.*;

/** 日期按手机本地日历解释，显示顺序与时间线分组共用同一个行索引。 */
final class Timeline {
    private Timeline(){}
    private static final Pattern CHINESE=Pattern.compile("(\\d{4})年(?:(\\d{1,2})月(?:(\\d{1,2})[日号]?)?)?");
    private static final Pattern NUMERIC=Pattern.compile("(\\d{4})(?:[-/.](\\d{1,2})(?:[-/.](\\d{1,2}))?)?");
    static LocalDate parse(String input){
        String value=Normalizer.normalize(input,Normalizer.Form.NFKC).replaceAll("\\s+","");
        if(value.matches("\\d{6}|\\d{8}"))value=value.substring(0,4)+"-"+value.substring(4,6)
                +(value.length()==8?"-"+value.substring(6):"");
        Matcher m=CHINESE.matcher(value);
        if(!m.matches()){m=NUMERIC.matcher(value);if(!m.matches())return null;}
        try{
            int year=Integer.parseInt(m.group(1));
            int month=m.group(2)==null?1:Integer.parseInt(m.group(2));
            int day=m.group(3)==null?1:Integer.parseInt(m.group(3));
            return year==0?null:LocalDate.of(year,month,day);
        }catch(DateTimeException invalid){return null;}
    }
    static LocalDate day(Media item,ZoneId zone){
        return Instant.ofEpochMilli(item.date()).atZone(zone).toLocalDate();
    }

    // 日期改变后，原照片可能移动几百行。用未编辑的邻居和屏幕偏移恢复浏览位置，
    // 而不是追踪这张照片。如果整屏都被编辑，退回原来的行号。
    static final class Position {
        final int row,offset;
        String key;
        int distance;
        boolean header;
        Position(int row,int offset){this.row=row;this.offset=offset;}
        void capture(List<int[]> rows,List<Media> shown,Collection<Media> moving,int visible){
            Set<String> skip=new HashSet<>();
            for(Media m:moving)skip.add(m.key);
            for(int r=row;r<Math.min(rows.size(),row+visible);r++){
                int[] range=rows.get(r);
                for(int i=range[0];i<range[1];i++){
                    Media item=shown.get(i);
                    if(!skip.contains(item.key)){
                        key=item.key;distance=r-row;header=range[2]==1;return;
                    }
                }
            }
        }
        int restore(List<int[]> rows,List<Media> shown){
            if(key!=null)for(int r=0;r<rows.size();r++){
                int[] range=rows.get(r);
                if((range[2]==1)!=header)continue;
                for(int i=range[0];i<range[1];i++)if(key.equals(shown.get(i).key))return Math.max(0,r-distance);
            }
            return Math.max(0,Math.min(row,rows.size()-1));
        }
    }
}
