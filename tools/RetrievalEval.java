package cn.shiguang.gallery;

import android.database.Cursor;
import java.io.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

/** 可选桌面回放。用 prepare_retrieval_eval.py 生成向量，Android 测试进程不加载 ARM 推理库。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class RetrievalEval {
    private static final String[] WORDS="飞机 汽车 鸟 猫 鹿 狗 青蛙 马 船 卡车 生日蛋糕 灯笼 摩托车 咖啡 眼镜 苹果 海边日落 花生 手机 西瓜".split(" ");
    private static byte[] vector(DataInputStream in)throws IOException{
        byte[] v=new byte[512];in.readFully(v);return v;
    }
    // 冻结本次优化前的本地双提示词和阈值，区别于 v0.2.3 的 36 项限制。
    private static void baseline(Search search,List<Media> items,byte[][] images,byte[] raw,byte[] caption,byte[] neutral){
        int n=items.size();double[] scores=new double[n];
        for(int j=0;j<n;j++)scores[j]=.5*(Engine.sim(raw,images[j])+Engine.sim(caption,images[j]))-.65*Engine.sim(neutral,images[j]);
        double[] sorted=scores.clone();Arrays.sort(sorted);
        double median=(sorted[(n-1)/2]+sorted[n/2])*.5;
        double gap=VisualRank.clamp((sorted[(int)((n-1)*.9)]-median)*1.35,.043,.052);
        double strong=Math.max(sorted[n-1]-.052,VisualRank.clamp(median+gap,.13,.19));
        double related=VisualRank.clamp(median+.029,.115,.16);
        for(int j=0;j<n;j++){
            if(scores[j]>=strong)search.hit(items.get(j),scores[j],"画面",0);
            else if(scores[j]>=related)search.related.put(items.get(j),new Search.Hit(scores[j],"可能相关",0));
        }
    }
    @Test public void compareRankers()throws Exception{
        File file=new File(System.getProperty("retrieval.fixture","out/retrieval.eval"));
        Assume.assumeTrue("需要先生成评测向量",file.isFile());
        long body=file.length()-512L*(1+WORDS.length*3);
        Assert.assertTrue(body%513==0&&body>=80*513&&body<=10000*513);
        int n=(int)(body/513);
        Main a=Robolectric.buildActivity(Main.class).create().get();
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(file)))){
            byte[] neutral=vector(in);
            byte[][] raw=new byte[WORDS.length][],caption=new byte[WORDS.length][],context=new byte[WORDS.length][];
            for(int i=0;i<WORDS.length;i++){raw[i]=vector(in);caption[i]=vector(in);context[i]=vector(in);}
            List<Media> items=new ArrayList<>();Map<Media,Integer> labels=new HashMap<>();byte[][] images=new byte[n][];
            a.db.getWritableDatabase().beginTransaction();
            try{
                for(int j=0;j<n;j++){
                    Media m=new Media();m.key=Integer.toString(j);m.name="";m.dir="";items.add(m);
                    int label=in.readUnsignedByte();Assert.assertTrue(label<10);labels.put(m,label);images[j]=vector(in);
                    a.db.add(m,"visual",0,images[j],null);a.db.mark(m,"visual");
                }
                a.db.getWritableDatabase().setTransactionSuccessful();
            }finally{a.db.getWritableDatabase().endTransaction();}
            Assert.assertEquals(-1,in.read());
            for(boolean old:new boolean[]{true,false}){
                int good=0,total=0,expandedGood=0,expanded=0,top10=0,top50=0,other=0;
                for(int i=0;i<WORDS.length;i++){
                    Search s=new Search(a,items);
                    if(old)baseline(s,items,images,raw[i],caption[i],neutral);
                    else try(Cursor c=a.db.visualRows()){
                        Assert.assertTrue(c.moveToFirst());
                        VisualRank rank=new VisualRank(raw[i],caption[i],neutral,context[i],null,new byte[0][]);
                        s.visual(new Search.Query(WORDS[i]),null,rank,c);
                    }
                    if(i>=10){other+=s.matches.size();continue;}
                    List<Media> merged=s.sorted();merged.addAll(s.sortedRelated());
                    Assert.assertEquals(merged.size(),new HashSet<>(merged).size());
                    for(int pos=0;pos<merged.size();pos++)if(labels.get(merged.get(pos))==i){
                        if(pos<10)top10++;if(pos<50)top50++;
                        if(pos<s.matches.size())good++;expandedGood++;
                    }
                    total+=s.matches.size();expanded+=merged.size();
                }
                System.out.printf(Locale.ROOT,"%s n=%d default=%d/%d expanded=%d/%d correct@10=%d correct@50=%d other=%d%n",
                        old?"before":"current",n,good,total,expandedGood,expanded,top10,top50,other);
            }
        }finally{a.db.close();Media.Store.instance=null;}
    }
}
