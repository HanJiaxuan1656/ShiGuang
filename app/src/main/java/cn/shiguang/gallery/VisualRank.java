package cn.shiguang.gallery;

import java.util.*;

/** 分值只针对随包的量化 Chinese-CLIP 校准，不表示概率。 */
final class VisualRank {
    private final byte[] query,caption,neutral,context,alternative;
    private final byte[][] parts;
    VisualRank(byte[] query,byte[] caption,byte[] neutral){this(query,caption,neutral,null,null,new byte[0][]);}
    VisualRank(byte[] query,byte[] caption,byte[] neutral,byte[] context,byte[] alternative,byte[][] parts){
        this.query=query;this.caption=caption;this.neutral=neutral;this.context=context;
        this.alternative=alternative;this.parts=parts;
    }
    static VisualRank text(Engine engine,Search.Query q)throws Exception{
        String term=q.intent.scene.isEmpty()?q.phrase:q.intent.scene;
        String fallback=term.equals(q.phrase)?null:q.phrase;
        String[] aliases=SearchIntent.aliases(term);
        if(fallback==null&&aliases.length>0&&!aliases[0].equals(term))fallback=aliases[0];
        // 最多再编码两个独立概念。对条件很长的查询只用整句，避免只命中第一个词。
        List<byte[]> parts=new ArrayList<>();
        if(q.terms.size()==2&&q.intent.place.isEmpty())for(String part:q.terms)parts.add(engine.text(part));
        return new VisualRank(engine.text(term),engine.text("一张"+term+"的照片"),engine.text("一张照片"),
                engine.text("照片中的"+term),fallback==null?null:engine.text(fallback),parts.toArray(new byte[0][]));
    }
    static VisualRank image(byte[] center,byte[] full){return new VisualRank(center,full,null);}
    boolean byImage(){return neutral==null;}
    double score(byte[] frame){
        if(frame==null||frame.length!=query.length)return -1;
        double raw=Engine.sim(query,frame);
        if(byImage())return caption==null?raw:Math.max(raw,Engine.sim(caption,frame));
        double main=.5*(raw+Engine.sim(caption,frame));
        if(context!=null)main=.8*main+.2*Engine.sim(context,frame);
        // 原句/别名可以补漏，不能用单个扩展词替换整句。两个概念都要有证据才大幅加分。
        double extra=alternative==null?0:clamp(.45*(Engine.sim(alternative,frame)-raw),0,.018);
        if(parts.length==2){
            double x=Engine.sim(parts[0],frame),y=Engine.sim(parts[1],frame);
            extra+=clamp(.25*(Math.min(x,y)-raw)+.10*((x+y)*.5-raw),-.012,.015);
        }
        return main+extra-.65*Engine.sim(neutral,frame);
    }

    /** 每个文件贡献一个分数；保留绝对下限，不强制把最好的几张当作正确结果。 */
    static final class Cutoffs {
        final double strong,related;
        final boolean clustered;
        Cutoffs(double[] scores,boolean byImage){
            Arrays.sort(scores);
            int n=scores.length;
            double median=(scores[(n-1)/2]+scores[n/2])*.5;
            double best=scores[n-1];
            // 大图库看前约 1% 而不是仅前八张；上限 40，防止图库越大越难找到少量目标。
            int tail=Math.max(8,Math.min(40,1+n/100));
            clustered=!byImage&&n>=80&&scores[n-tail]-median>=.045;
            if(byImage){
                strong=Math.max(best-.14,n<8?.84:clamp(median+.08,.62,.87));
                related=n<8?.74:clamp(median+.04,.55,.81);
            }else if(n<8){
                strong=.16;related=.13;
            }else{
                double gap=n<40?.044:clamp((scores[(int)((n-1)*.9)]-median)*1.39,.040,.052);
                // 单张特写分数过高时，用第 4 名限制最高分的影响，不挤掉其他正确照片。
                double peak=Math.min(best-.063,scores[n-4]-.047);
                double base=clamp(median+gap,.14,.19);
                if(n>=80&&!clustered)base=Math.max(base,clamp(median+.051,.16,.19));
                strong=Math.max(peak,base);
                // 高分尾部密集时给更多候选机会；没有明显匹配群时避免大量弱相关噪声。
                related=clustered?clamp(median+.0245,.114,.16):
                        n<80?clamp(median+.027,.115,.164):clamp(median+.032,.128,.168);
            }
        }
    }

    /** 粗召回后用高分样本的一致性精排。种子分散、样本不足或只有单张高分时不启用。 */
    static final class Refine {
        private final byte[][] seeds;
        private final double agreement;
        Refine(Cutoffs limits,List<byte[]> leaders){
            double sum=0;int pairs=0;
            if(limits.clustered&&leaders.size()==8){
                for(int i=0;i<8;i++)for(int j=0;j<i;j++){
                    sum+=Engine.sim(leaders.get(i),leaders.get(j));pairs++;
                }
            }
            agreement=sum/Math.max(1,pairs);
            seeds=agreement>.82?leaders.toArray(new byte[0][]):null;
        }
        double adjustment(byte[] vector){
            if(seeds==null||vector==null)return 0;
            double sim=0;
            for(byte[] seed:seeds)sim+=Engine.sim(vector,seed);
            return clamp(.14*(sim/seeds.length-agreement+.033),-.012,.010);
        }
    }
    static double clamp(double value,double low,double high){return Math.max(low,Math.min(value,high));}
}
