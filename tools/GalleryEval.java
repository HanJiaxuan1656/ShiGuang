package cn.shiguang.gallery;

import android.database.Cursor;
import android.util.Base64;
import java.nio.file.*;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** 用真实照片和截图回放 Android SQLite、画面排序和文字检索。向量只留在 out 目录。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class GalleryEval {
    byte[] vector(String value){return Base64.decode(value,Base64.NO_WRAP);}
    List<String> ids(List<Media> rows){List<String> r=new ArrayList<>();for(Media m:rows)r.add(m.key);return r;}
    @Test public void publicGallery()throws Exception{
        JSONObject f=new JSONObject(Files.readString(Paths.get("out/gallery-eval.json")));
        Main a=Robolectric.buildActivity(Main.class).create().get();List<Media> items=new ArrayList<>();
        try{
            JSONArray records=f.getJSONArray("items");assertEquals(25,records.length());
            for(int i=0;i<records.length();i++){
                JSONObject row=records.getJSONObject(i);Media m=new Media();m.key=row.getString("id");m.name="";m.dir="";items.add(m);
                if(!row.optString("date").isEmpty())m.time=new java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss",Locale.ROOT).parse(row.getString("date")).getTime();
                a.db.add(m,"visual",0,vector(row.getString("center")),null);a.db.mark(m,"visual");
                if(row.has("full")){a.db.add(m,"visualFull",0,vector(row.getString("full")),null);a.db.mark(m,"visualFull");}
                JSONArray words=row.optJSONArray("words");if(words==null)continue;
                m.dir="Screenshots";
                for(int n=0;n<words.length();n++){
                    String kind=n==0?"ocr":Indexer.STRIPS;a.db.add(m,kind,n,null,words.getString(n));a.db.mark(m,kind);
                }
            }
            Search date=new Search(a,items);date.find("2008年10月22日的照片",null);
            assertEquals(9,date.matches.size());for(Media m:date.sorted())assertTrue(m.key.startsWith("DSCN"));
            int hit=0,more=0,total=0,n=0,good=0,returned=0,goodMore=0,returnedMore=0,negative=0;
            JSONObject targets=f.getJSONObject("targets");
            for(Iterator<String> it=targets.keys();it.hasNext();){
                String q=it.next();JSONArray expected=targets.getJSONArray(q),v=f.getJSONObject("queries").getJSONArray(q);
                Set<String> truth=new HashSet<>();for(int j=0;j<expected.length();j++)truth.add(expected.getString(j));
                Search search=new Search(a,items);
                try(Cursor c=a.db.visualRows()){
                    assertTrue(c.moveToFirst());search.visual(new Search.Query(q),null,new VisualRank(vector(v.getString(0)),vector(v.getString(1)),
                        vector(v.getString(2)),vector(v.getString(3)),null,new byte[0][]),c);
                }
                List<String> strong=ids(search.sorted()),all=new ArrayList<>(strong);all.addAll(ids(search.sortedRelated()));
                System.out.println("PHOTO "+q+" default="+strong+" expanded="+all);
                if(truth.isEmpty()){negative+=strong.size();continue;}
                n++;total+=truth.size();returned+=strong.size();returnedMore+=all.size();
                if(!Collections.disjoint(truth,strong.subList(0,Math.min(10,strong.size()))))hit++;
                if(!Collections.disjoint(truth,all.subList(0,Math.min(10,all.size()))))more++;
                strong.retainAll(truth);all.retainAll(truth);good+=strong.size();goodMore+=all.size();
            }
            System.out.println("PUBLIC PHOTO queries="+n+" top10="+hit+" expandedTop10="+more+" targets="+total+" default="+good+"/"+returned+" expanded="+goodMore+"/"+returnedMore+" negativeReturns="+negative);
            JSONObject ocr=f.getJSONObject("ocr");int found=0;
            for(Iterator<String> it=ocr.keys();it.hasNext();){
                String term=it.next();Search s=new Search(a,items);s.find("类型：截图 文字："+term,null);
                List<String> result=ids(s.sorted());int pos=result.indexOf(ocr.getString(term));if(pos>=0&&pos<10)found++;
                System.out.println("OCR "+term+" -> "+result);
            }
            System.out.println("PUBLIC SCREENSHOTS top10="+found+"/"+ocr.length());
        }finally{
            a.io.shutdown();a.io.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS);a.scan.shutdown();a.thumbs.shutdown();a.searchThread.shutdown();
            a.db.close();Media.Store.instance=null;
        }
    }
}
