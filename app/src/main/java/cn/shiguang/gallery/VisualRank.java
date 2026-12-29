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
        if(caption!=null&&caption.length!=query.length||neutral!=null&&neutral.length!=query.length
            ||context!=null&&context.length!=query.length||alternative!=null&&alternative.length!=query.length)return -1;
        for(byte[] part:parts)if(part==null||part.length!=query.length)return -1;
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
                // 少量候选很容易让偶然的最高分显得突出。保留绝对下限，只有明显
                // 领先次名的单个候选才能略微放宽相对门槛，弱候选仍放在“更多相关”。
                if(n<80){
                    double isolated=Math.max(median+.036,scores[n-2]+.008);
                    base=Math.max(.152,Math.min(base,isolated));
                }else if(!clustered)base=Math.max(base,clamp(median+.051,.16,.19));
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
        private final Contrast contrast;
        Refine(Cutoffs limits,List<byte[]> leaders){this(limits,leaders,Collections.emptyList());}
        Refine(Cutoffs limits,List<byte[]> leaders,List<byte[]> pool){
            double sum=0;int pairs=0;
            if(limits.clustered&&leaders.size()>=8){
                for(int i=0;i<8;i++)for(int j=0;j<i;j++){
                    sum+=Engine.sim(leaders.get(i),leaders.get(j));pairs++;
                }
            }
            agreement=sum/Math.max(1,pairs);
            seeds=agreement>.82?leaders.subList(0,8).toArray(new byte[0][]):null;
            contrast=seeds==null?null:Contrast.create(leaders,pool);
        }
        // 候选区比默认区保守地使用精排分，避免相似的一批照片挤掉较少见的角度。
        double relatedWeight(){return contrast==null?.5:.25;}
        double adjustment(byte[] vector){
            if(seeds==null||vector==null)return 0;
            if(contrast!=null)return contrast.adjustment(vector);
            double sim=0;
            for(byte[] seed:seeds)sim+=Engine.sim(vector,seed);
            return clamp(.14*(sim/seeds.length-agreement+.033),-.012,.010);
        }
    }
    /**
     * 用本次检索的候选做对照，减弱“跟很多照片都像”的通用特征。
     * 不学习用户图库、不改旧索引。只保留两个均值向量和一组标量，不构造两两相似度矩阵。
     */
    static final class Contrast {
        static final int LEADERS=48,MIN_POOL=512;
        private final double[] background,direction;
        private double median,spread;
        private Contrast(int dimensions){background=new double[dimensions];direction=new double[dimensions];}
        static Contrast create(List<byte[]> leaders,List<byte[]> pool){
            if(leaders.size()<LEADERS||pool.size()<MIN_POOL)return null;
            int d=leaders.get(0).length;
            Contrast profile=new Contrast(d);
            for(byte[] v:pool){
                if(v.length!=d)return null;
                double scale=1/(length(v)*pool.size());
                for(int i=0;i<d;i++)profile.background[i]+=v[i]*scale;
            }
            // 先对每张图去掉共同背景、归一化，再把靠前候选的共同方向作为本次查询的参考。
            double[] centered=new double[d];
            for(byte[] v:leaders){
                if(v.length!=d)return null;
                double norm=profile.center(v,centered);
                if(norm<1e-6)return null;
                for(int i=0;i<d;i++)profile.direction[i]+=centered[i]/(norm*leaders.size());
            }
            double[] projections=new double[pool.size()];
            for(int i=0;i<pool.size();i++)projections[i]=profile.projection(pool.get(i));
            Arrays.sort(projections);
            profile.median=(projections[(projections.length-1)/2]+projections[projections.length/2])*.5;
            // 参考组的平均投影等于其均值向量的模长平方。区分度不足就沿用原有精排。
            for(double value:profile.direction)profile.spread+=value*value;
            profile.spread-=profile.median;
            return profile.spread>.10?profile:null;
        }
        private static double length(byte[] v){
            double sum=0;for(byte x:v)sum+=x*x;
            return Math.sqrt(Math.max(1,sum));
        }
        private double center(byte[] v,double[] out){
            double scale=1/length(v),sum=0;
            for(int i=0;i<v.length;i++){
                double x=v[i]*scale-background[i];out[i]=x;sum+=x*x;
            }
            return Math.sqrt(sum);
        }
        private double projection(byte[] v){
            double scale=1/length(v),sum=0,dot=0;
            for(int i=0;i<v.length;i++){
                double x=v[i]*scale-background[i];sum+=x*x;dot+=x*direction[i];
            }
            return sum<1e-12?0:dot/Math.sqrt(sum);
        }
        double adjustment(byte[] v){
            if(v.length!=background.length)return 0;
            double support=(projection(v)-median)/spread;
            return clamp(.045*(support-.74),-.016,.016);
        }
    }
    static double clamp(double value,double low,double high){return Math.max(low,Math.min(value,high));}
}
