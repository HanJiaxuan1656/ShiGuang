package cn.shiguang.gallery;

import android.database.Cursor;
import java.util.*;
import static cn.shiguang.gallery.Media.*;

final class Search {
    static class Hit{
        double score;String why;long ms;
        Hit(double s,String w,long t){score=s;why=w;ms=t;}
    }
    String hint="";
    Map<Media,Hit> matches=new LinkedHashMap<>();
    Map<String,Media> media=new LinkedHashMap<>();
    Main a;
    Search(Main context,List<Media> items){a=context;for(Media m:items)media.put(m.key,m);}
    void hit(Media m,double score,String why,long ms){
        if(!matches.containsKey(m)||matches.get(m).score<score)matches.put(m,new Hit(score,why,ms));
    }
    List<Media> sorted(){List<Media> r=new ArrayList<>(matches.keySet());r.sort((x,y)->Double.compare(matches.get(y).score,matches.get(x).score));return r;}
    static String norm(String text){return text.toLowerCase(Locale.ROOT).replaceAll("[\\s，,、]+","");}
    void find(String term,Media example)throws Exception{
        Set<String> tokens=split(term.toLowerCase(Locale.ROOT));
        String simple=norm(term);
        boolean lookingForVideo=simple.contains("视频"),lookingForPhoto=simple.contains("照片");
        Map<Media,Double> boosts=new HashMap<>();
        if(example==null){
            Map<Media,String> autoNames=new HashMap<>();
            Map<String,byte[]> persons=new LinkedHashMap<>();
            for(Map.Entry<String,?> entry:a.p.getAll().entrySet())if(entry.getKey().startsWith("person:")){
                String name=String.valueOf(entry.getValue()).trim();
                if(!name.isEmpty()&&(norm(name).contains(simple)||simple.contains(norm(name))))
                    persons.put(name,android.util.Base64.decode(entry.getKey().substring(7),2));
            }
            if(!persons.isEmpty())try(Cursor c=a.db.rows("face")){
                while(c.moveToNext()){
                    Media item=media.get(c.getString(0));if(item==null)continue;
                    byte[] vector=c.getBlob(2);
                    for(Map.Entry<String,byte[]> person:persons.entrySet())if(Engine.sim(vector,person.getValue())>.47){
                        autoNames.put(item,autoNames.getOrDefault(item,"")+" "+person.getKey());
                        hit(item,2.1,"人物",c.getLong(1));
                    }
                }
            }
            for(Media m:media.values()){
                if(lookingForVideo&&!m.video||lookingForPhoto&&m.video)continue;
                String labels=m.tags()+" "+m.str("people")+autoNames.getOrDefault(m,"");
                String record=(labels+" "+m.place()+" "+fmt(m.date(),"yyyy年M月d日 yyyy-MM-dd")+" "+m.name+" "+m.dir+
                        " "+m.str("note")+" "+m.str("title")+" "+m.str("model")+" "+m.str("author")+" "+(m.video?"视频":"照片")).toLowerCase(Locale.ROOT);
                int n=0;for(String t:tokens)if(record.contains(t))n++;
                double boost=0;
                for(String label:split(labels+" "+m.place()))if(simple.contains(norm(label)))boost+=.11;
                if(n>0){
                    Hit previous=matches.get(m);
                    hit(m,(n==tokens.size()?4:1)+n*.2,previous!=null?"人物":norm(labels).contains(simple)?"标签":m.place().contains(term)?"地点":"信息",previous==null?0:previous.ms);
                }
                boosts.put(m,Math.min(.6,boost));
            }
            for(String kind:new String[]{"ocr","voice"})try(Cursor c=a.db.rows(kind)){
                while(c.moveToNext()){
                    Media m=media.get(c.getString(0));if(m==null||!boosts.containsKey(m))continue;
                    if(simple.length()>0&&norm(c.getString(3)).contains(simple))hit(m,3,kind.equals("ocr")?"画面文字":"对白",c.getLong(1));
                }
            }
        }
        try(Cursor c=a.db.rows("visual")){
            if(!c.moveToFirst()){hint="暂未分析画面 · 可在工具中建立索引";return;}
            byte[] q;
            try(Engine engine=new Engine(a)){
                q=example!=null?a.db.first(example,"visual"):engine.text(term);
            }
            if(q==null){hint="请先分析这张照片";return;}
            Map<Media,Hit> semantic=new HashMap<>();
            do{
                Media m=media.get(c.getString(0));if(m==null||m==example||example==null&&!boosts.containsKey(m))continue;
                double score=Engine.sim(q,c.getBlob(2));
                if(!semantic.containsKey(m)||semantic.get(m).score<score)semantic.put(m,new Hit(score,"画面",c.getLong(1)));
            }while(c.moveToNext());
            List<Media> order=new ArrayList<>(semantic.keySet());
            order.sort((x,y)->Double.compare(semantic.get(y).score+boosts.getOrDefault(y,0d),semantic.get(x).score+boosts.getOrDefault(x,0d)));
            for(int i=0;i<Math.min(36,order.size());i++){
                Media m=order.get(i);Hit h=semantic.get(m);
                double extra=boosts.getOrDefault(m,0d);
                if(h.score<(example!=null?.44:.29)&&extra==0&&i>5)continue;
                hit(m,h.score+extra,extra>0?"相关":"画面",h.ms);
            }
        }
    }
}
