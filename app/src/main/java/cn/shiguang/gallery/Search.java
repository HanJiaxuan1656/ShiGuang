package cn.shiguang.gallery;

import android.database.Cursor;
import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.Pattern;
import static cn.shiguang.gallery.Media.*;

final class Search {
    static final class Hit{
        final double score;
        final String why;
        final long ms;
        Hit(double s,String w,long t){score=s;why=w;ms=t;}
    }
    String hint="";
    private Query parsed;
    private final Set<Media> screenshots=new HashSet<>();
    int relatedScreenshots;
    // 与检索共用后台线程。目录、文件名和标签只判断一次，切换筛选不在 UI 线程重新做文本归一化。
    void classifyScreenshots(){
        screenshots.clear();relatedScreenshots=0;
        if(parsed!=null&&parsed.filters.onlyScreenshots())return;
        for(Media m:matches.keySet()){
            if(superseded())return;
            if(SearchFilters.screenshot(m))screenshots.add(m);
        }
        for(Media m:related.keySet()){
            if(superseded())return;
            if(SearchFilters.screenshot(m)){screenshots.add(m);relatedScreenshots++;}
        }
    }
    int screenshotCount(){return screenshots.size();}
    boolean isScreenshot(Media item){return screenshots.contains(item);}
    boolean filtersFavorites(){
        return parsed!=null&&(parsed.filters.types.contains("收藏")||parsed.filters.natural.exclusions.contains("收藏"));
    }
    String explanation(Media m){
        Hit h=matches.getOrDefault(m,related.get(m));if(h==null)return "";
        List<String> reasons=new ArrayList<>();
        reasons.add((matches.containsKey(m)?"命中依据：":"可能相关：")+h.why);
        if(parsed!=null){
            String filters=parsed.filters.summary();if(!filters.isEmpty())reasons.add(filters);
            if(parsed.intent.dated()){
                long time=parsed.filters.saved?m.added:m.date();
                String label=parsed.filters.saved||parsed.intent.missingDate(m)?"系统添加：":"拍摄日期：";
                reasons.add(label+fmt(time,"yyyy-MM-dd"));
            }
            if(parsed.intent.channel.isEmpty()){
                if(!parsed.found(norm(m.tags())).isEmpty())reasons.add("标签："+m.tags());
                if(!parsed.found(norm(m.place())).isEmpty())reasons.add("地点："+m.place());
                if(!parsed.found(norm(m.str("people"))).isEmpty())reasons.add("人物："+m.str("people"));
                if(!parsed.found(norm(m.name)).isEmpty())reasons.add("文件名："+m.name);
            }
        }
        if(m.video&&h.ms>0)reasons.add("定位到 "+duration(h.ms));
        return String.join("\n",reasons);
    }
    boolean expanded;
    final Map<Media,Hit> matches=new LinkedHashMap<>(),related=new LinkedHashMap<>();
    private final Map<String,Media> media=new LinkedHashMap<>();
    private final Main a;
    private int runId=-1;
    private String exampleKey,exampleStamp;
    private boolean superseded(){return runId>=0&&(runId!=a.queryId||Thread.currentThread().isInterrupted());}
    String feedbackKey="";
    Map<Media,Integer> votes=Collections.emptyMap();
    private final Set<Media> uncertain=new HashSet<>();
    private final Map<Media,Double> coverage=new HashMap<>();
    Search(Main context,List<Media> items){
        a=context;
        // 搜索只使用正常图库，连标签、文件名和旧反馈也不能让已移入回收站的项目重新出现。
        Set<String> hidden=a.db.hiddenKeys();
        for(Media m:items)if(!m.trashed&&!hidden.contains(m.key))media.put(m.key,m);
    }

    void exactTag(String tag){
        for(Media m:media.values())if(split(m.tags()).contains(tag))hit(m,6,"标签："+tag,0);
        media.clear();hint="精确标签 · "+tag;
    }
    void hit(Media m,double score,String why,long ms){
        if(!matches.containsKey(m)||matches.get(m).score<score)matches.put(m,new Hit(score,why,ms));
        related.remove(m);
    }
    private void suggest(Media m,double score,String why,long ms){
        if(!matches.containsKey(m)&&(!related.containsKey(m)||related.get(m).score<score))
            related.put(m,new Hit(score,why,ms));
    }
    private static List<Media> ranked(Map<Media,Hit> hits){
        List<Media> r=new ArrayList<>(hits.keySet());
        r.sort((x,y)->Double.compare(hits.get(y).score,hits.get(x).score));return r;
    }
    List<Media> sorted(){return ranked(matches);}
    List<Media> sortedRelated(){return ranked(related);}

    // 相似结果保存的是上一轮的 Media 对象。刷新后只保留键和版本都未变的命中，
    // 并换成新对象，让名称、收藏和文件操作都使用当前图库；不重新按日期排序。
    void refreshSimilar(List<Media> library){
        Map<String,Media> current=new HashMap<>();
        for(Media item:library)current.put(item.key,item);
        if(exampleKey!=null&&!sameVersion(current.get(exampleKey),exampleStamp)){
            matches.clear();related.clear();hint="参考图片已变化或不可用，请重新查找相似画面";
            return;
        }
        rebind(matches,current);rebind(related,current);
    }
    private static boolean sameVersion(Media item,String stamp){
        return item!=null&&!item.trashed&&item.stamp().equals(stamp);
    }
    private static void rebind(Map<Media,Hit> hits,Map<String,Media> current){
        Map<Media,Hit> kept=new LinkedHashMap<>();
        for(Map.Entry<Media,Hit> row:hits.entrySet()){
            Media old=row.getKey(),item=current.get(old.key);
            if(sameVersion(item,old.stamp()))kept.put(item,row.getValue());
        }
        hits.clear();hits.putAll(kept);
    }

    private static final Pattern SEP=Pattern.compile("[\\s\\p{Z}\\p{P}]+");
    private static final Pattern LINK=Pattern.compile("(?<=[\\u3400-\\u9fff]{2})的(?=[\\u3400-\\u9fff]{2})");
    static String norm(String text){
        if(text==null||text.isEmpty())return "";
        return SEP.matcher(Normalizer.normalize(text,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)).replaceAll("");
    }
    static final class Query {
        final String phrase,compact;
        final List<String> terms=new ArrayList<>();
        final boolean photos,videos,numeric;
        final SearchIntent intent;
        final SearchFilters filters;
        final String[] aliases;
        Query(String input){this(input,Collections.emptyList(),java.time.LocalDate.now());}
        Query(String input,Collection<Media> library,java.time.LocalDate today){
            String text=Normalizer.normalize(input,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).trim();
            filters=new SearchFilters(text);text=filters.remaining;
            // 媒体类型只从渠道前的条件中提取，类型和日期的先后顺序不影响正文。
            boolean bothTypes=text.matches(".*(?:照片|图片)(?:和|与|及|或)视频.*|.*视频(?:和|与|及|或)(?:照片|图片).*");
            if(bothTypes)text=text.replaceAll("(?:照片|图片)(?:和|与|及|或)视频|视频(?:和|与|及|或)(?:照片|图片)"," ");
            Set<String> words=split(text);
            boolean p=bothTypes||words.contains("照片")||words.contains("图片"),v=bothTypes||words.contains("视频");
            words.removeAll(Arrays.asList("照片","图片","视频"));
            text=join(words);
            if(text.endsWith("照片")||text.endsWith("图片")||text.endsWith("视频")){
                if(text.endsWith("视频"))v=true;else p=true;
                text=text.substring(0,text.length()-2).trim();
            }
            if((p||v)&&text.endsWith("的"))text=text.substring(0,text.length()-1).trim();
            photos=p;videos=v;
            intent=new SearchIntent(text.trim(),filters.channelText,library,today);
            phrase=intent.content;compact=norm(phrase);aliases=SearchIntent.aliases(compact);
            numeric=compact.matches("[0-9]+");
            text=intent.place.isEmpty()?phrase:intent.place+" "+intent.scene;
            // Keep the original sentence for CLIP, but allow "洛阳的汉服" to span place and tags.
            for(String token:split(intent.channel.isEmpty()?LINK.matcher(text).replaceAll(" "):text)){
                String t=norm(token);
                if(!t.isEmpty()&&!terms.contains(t))terms.add(t);
            }
        }
        boolean accepts(Media m){
            if(photos!=videos&&m.video!=videos)return false;
            if(intent.channel.equals("voice")&&!m.video)return false;
            if(!intent.dated())return true;
            if(filters.saved)return m.added>0&&m.added>=intent.from&&m.added<intent.until;
            // 只有系统添加时间时它可能是微信收图日期，不能据此硬排除。
            return intent.within(m)||!terms.isEmpty()&&intent.missingDate(m);
        }
        boolean typeOnly(){return terms.isEmpty()&&(photos||videos);}
        BitSet found(String field){
            BitSet seen=new BitSet();
            for(int i=0;i<terms.size();i++)if(field.contains(terms.get(i)))seen.set(i);
            return seen;
        }
    }

    /** Keep timestamps for transcript and OCR hits, even if a different field supplies a term. */
    private static final class Evidence {
        final BitSet fields=new BitSet();
        final BitSet all=new BitSet();
        int bestCount;
        long ms;
        String reason="部分匹配";
        void add(BitSet terms,String source,long at){
            all.or(terms);
            if(terms.cardinality()>bestCount){
                bestCount=terms.cardinality();ms=at;reason=source;
            }
        }
    }

    void keywords(Query q){
        parsed=q;q.filters.narrow(a,media);
        if(q.filters.invalid){hint="请检查时间或媒体类型";return;}
        int count=q.terms.size();
        Map<Media,Evidence> found=new LinkedHashMap<>();
        SimpleDateFormat date=q.compact.matches(".*[0-9].*")?new SimpleDateFormat("yyyy年M月d日 yyyyMMdd",Locale.CHINA):null;
        for(Media m:media.values()){
            if(superseded())return;
            if(!q.accepts(m))continue;
            if(count==0&&q.intent.dated()){hit(m,4,q.filters.saved||q.intent.missingDate(m)?"添加日期":"日期",0);continue;}
            if(count==0&&q.filters.any()){hit(m,5,q.filters.summary(),0);continue;}
            if(q.typeOnly()){hit(m,4,m.video?"视频":"照片",0);continue;}
            if(count==0)continue;
            Evidence e=new Evidence();found.put(m,e);
            if(!q.intent.channel.isEmpty())continue;
            Set<String> labels=new LinkedHashSet<>();
            for(String t:split(m.tags()+" "+m.str("people")))labels.add(norm(t));
            BitSet tags=q.found(join(labels)),places=q.found(norm(m.place()));
            String info=String.join(" ",date==null?"":date.format(new Date(m.date())),norm(m.name),norm(m.dir),
                norm(m.str("note")),norm(m.str("title")),norm(m.str("model")),norm(m.str("author")));
            e.fields.or(tags);e.fields.or(places);e.fields.or(q.found(info));
            e.all.or(e.fields);
            if(e.fields.isEmpty()&&q.aliases.length>0){
                for(String alias:q.aliases)if(labels.contains(alias)){
                    suggest(m,1.65,"相近标签",0);coverage.put(m,.6);break;
                }
            }
            if(e.fields.cardinality()==count){
                boolean label=tags.cardinality()==count,place=places.cardinality()==count;
                boolean exact=label&&labels.contains(q.compact);
                double infoScore=q.intent.textFirst||q.numeric?4.5:2.65;
                hit(m,exact?6:label?5:place?4.8:infoScore,label?"标签":place?"地点":"信息",0);
            }
        }
        if(found.isEmpty()||superseded())return;
        if(q.intent.channel.isEmpty()&&Indexer.hasNames(a.p))namedFaces(q,found);
        List<String> keys=null;
        if(found.size()<=400){keys=new ArrayList<>();for(Media m:found.keySet())keys.add(m.key);}
        for(String kind:new String[]{"ocr",Indexer.STRIPS,"voice"}){
            if(!q.intent.channel.isEmpty()&&!"text".equals(q.intent.channel)&&q.intent.channel.equals("voice")!=kind.equals("voice"))continue;
            try(Cursor c=a.db.rows(kind,keys)){
                while(c.moveToNext()){
                    if(superseded())return;
                    Media m=media.get(c.getString(0));Evidence e=found.get(m);
                    if(e==null||!m.stamp().equals(c.getString(4)))continue;
                    String text=norm(c.getString(3));BitSet present=q.found(text);
                    if(present.isEmpty())continue;
                    String source=kind.equals("voice")?"对白":"画面文字";
                    long ms=m.video?c.getLong(1):0;e.add(present,source,ms);
                    if(present.cardinality()==count){
                        // 搜「猫」时，聊天截图里恰好出现一个猫字不应盖过真实画面。
                        boolean literal=q.intent.textFirst||q.numeric||q.compact.length()>=4;
                        hit(m,(literal?4:2.5)-(text.contains(q.compact)?0:.2),source,ms);
                    }else{
                        present.or(e.fields);
                        if(present.cardinality()==count)hit(m,3.6,source,ms);
                    }
                }
            }
        }
        for(Map.Entry<Media,Evidence> row:found.entrySet()){
            Media m=row.getKey();Evidence e=row.getValue();
            // 地点也可能来自标签或截图正文，要在所有通道都查完后判断是否缺失。
            boolean missingDate=q.intent.dated()&&!q.filters.saved&&q.intent.missingDate(m);
            boolean missingPlace=!q.intent.place.isEmpty()&&!e.all.get(0);
            if(missingDate||missingPlace)uncertain.add(m);
            int covered=e.all.cardinality();
            if(covered==count&&!matches.containsKey(m))hit(m,3.2,e.reason,e.ms);
            else if(covered>0&&covered<count){
                double fraction=covered/(double)count;coverage.put(m,fraction);
                suggest(m,1+fraction,"部分匹配",e.ms);
            }
        }
    }
    private void namedFaces(Query q,Map<Media,Evidence> found){
        Map<String,List<byte[]>> persons=new LinkedHashMap<>();
        for(Map.Entry<String,?> entry:a.p.getAll().entrySet())if(entry.getKey().startsWith("person:")){
            String name=norm(String.valueOf(entry.getValue()));
            if(!name.isEmpty()&&q.terms.contains(name))try{
                persons.computeIfAbsent(name,k->new ArrayList<>()).add(android.util.Base64.decode(entry.getKey().substring(7),2));
            }catch(IllegalArgumentException malformed){/* 忽略损坏的人脸键，避免中断其余文本检索。 */}
        }
        if(persons.isEmpty())return;
        List<String> keys=found.size()<=400?new ArrayList<>():null;
        if(keys!=null)for(Media m:found.keySet())keys.add(m.key);
        try(Cursor c=a.db.faceRows(keys)){
            while(c.moveToNext()){
                if(superseded())return;
                Media m=media.get(c.getString(0));Evidence e=found.get(m);
                if(e==null||!m.stamp().equals(c.getString(4)))continue;
                byte[] vector=c.getBlob(2);
                for(Map.Entry<String,List<byte[]>> person:persons.entrySet())for(byte[] ref:person.getValue())if(Engine.sim(vector,ref)>.47){
                    BitSet names=new BitSet();int idx=q.terms.indexOf(person.getKey());if(idx>=0)names.set(idx);
                    if(names.isEmpty())break;
                    e.fields.or(names);
                    e.add(names,"人物",c.getLong(1));
                    if(e.fields.cardinality()==q.terms.size())hit(m,4.2,"人物",c.getLong(1));
                    break;
                }
            }
        }
    }

    // 仅由搜索页的串行线程调用。快速连续输入时旧任务直接结束，不阻塞下一条查询。
    void typed(String term,int id,Engine engine)throws Exception{
        runId=id;find(term,null,engine);
    }
    // 区域和外部照片直接编码，不要求参考图已建立索引。候选仍遵循图库权限和版本检查。
    void byPixels(Media source,VisualRank rank){
        if(source!=null){
            exampleKey=source.key;exampleStamp=source.stamp();
            media.remove(exampleKey);
        }
        try(Cursor c=a.db.visualRows()){
            if(c.moveToFirst())visual(new Query(""),source,rank,c);
        }finally{media.clear();}
    }
    String highlight(){
        return parsed==null||"voice".equals(parsed.intent.channel)?"":parsed.phrase;
    }
    void find(String term,Media example)throws Exception{find(term,example,null);}
    private void find(String term,Media example,Engine shared)throws Exception{
        if(example!=null){exampleKey=example.key;exampleStamp=example.stamp();}
        Query q=new Query(term,media.values(),java.time.LocalDate.now());
        if(example==null){
            keywords(q);
            if(superseded()||q.filters.invalid)return;
            if(!q.terms.isEmpty()){
                // 保留词边界和媒体类型，避免「猫 视频」的反馈影响「猫」或下一年的「去年」。
                feedbackKey=Normalizer.normalize(term.trim(),Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                        .replaceAll("\\s+"," ")+"\n"+q.intent.from;
                votes=a.db.votes(feedbackKey,media);
            }
        }
        try{
            if(example==null&&(q.terms.isEmpty()||q.numeric||!q.intent.channel.isEmpty()||q.intent.knownPlace&&q.intent.scene.isEmpty()))return;
            List<String> candidates=new ArrayList<>();
            for(Media m:media.values())if(q.accepts(m)){
                candidates.add(m.key);if(candidates.size()>400)break;
            }
            if(candidates.isEmpty())return;
            try(Cursor c=a.db.visualRows(candidates)){
                // 存在向量不等于有可搜索的画面：索引可能全部来自回收站或旧文件。
                // 先定位第一条可用记录，否则会为一个空结果无谓地加载文本模型。
                while(c.moveToNext())if(sameVersion(media.get(c.getString(0)),c.getString(3)))break;
                if(c.isAfterLast()||c.getCount()==0){if(matches.isEmpty())hint="暂未分析画面 · 可在工具中建立索引";return;}
                VisualRank rank;
                if(example==null){
                    if(shared!=null)rank=VisualRank.text(shared,q);
                    else try(Engine engine=new Engine(a)){rank=VisualRank.text(engine,q);}
                }else{
                    byte[] image=a.db.first(example,"visual");
                    if(image==null){hint="请先分析这张照片";return;}
                    rank=VisualRank.image(image,a.db.first(example,"visualFull"));
                }
                visual(q,example,rank,c);
            }
        }finally{
            for(Media m:uncertain){
                Hit h=matches.remove(m);
                if(h!=null)suggest(m,h.score,"时间或地点待确认",h.ms);
            }
            for(Map.Entry<Media,Integer> entry:votes.entrySet()){
                Media m=entry.getKey();if(!q.accepts(m))continue;
                if(entry.getValue()<0){matches.remove(m);related.remove(m);}
                else{
                    Hit h=matches.getOrDefault(m,related.get(m));
                    hit(m,8,"已标相关",h==null?0:h.ms);
                }
            }
            uncertain.clear();coverage.clear();media.clear();
        }
    }

    static final class Candidate {
        final Media item;
        double score=Double.NEGATIVE_INFINITY;
        long ms;
        boolean local;
        byte[] vector;
        Candidate(Media item){this.item=item;}
        void offer(double value,long time,boolean detail,byte[] v){
            if(value>score){score=value;ms=time;local=detail;vector=v;}
        }
    }

    // 每个文件取一次最高分，先粗召回再精排。只给靠前的候选保留向量，不限制最终命中数。
    void visual(Query q,Media example,VisualRank rank,Cursor c){
        List<Candidate> best=new ArrayList<>();
        PriorityQueue<Candidate> retained=new PriorityQueue<>(Comparator.comparingDouble(x->x.score));
        Candidate current=null;
        do{
            if(superseded())return;
            Media m=media.get(c.getString(0));
            if(m==null||m==example||!q.accepts(m)||!m.stamp().equals(c.getString(3)))continue;
            if(current==null||current.item!=m){
                collect(current,best,retained);current=new Candidate(m);
            }
            byte[] v=c.getBlob(2);
            boolean detail=Indexer.DETAIL.equals(c.getString(4))&&!m.video;
            // 多裁剪会增加偶然命中，局部证据需要略高的相似度。以图搜图优先比较整体布局。
            double score=rank.score(v)-(detail?(rank.byImage()?.055:.012):0);
            current.offer(score,m.video?c.getLong(1):0,detail,v);
        }while(c.moveToNext());
        collect(current,best,retained);
        if(best.isEmpty())return;
        double[] scores=new double[best.size()];int i=0;
        for(Candidate h:best)scores[i++]=h.score;
        VisualRank.Cutoffs limits=new VisualRank.Cutoffs(scores,rank.byImage());
        List<byte[]> leaders=new ArrayList<>();
        List<Candidate> pool=new ArrayList<>(retained);
        pool.sort((x,y)->Double.compare(y.score,x.score));
        // 只用当前查询的有效候选，不把被用户否定或时间地点待确认的项目当作参考图。
        List<byte[]> background=new ArrayList<>();
        if(limits.clustered)for(Candidate h:pool){
            if(negative(h.item)||uncertain.contains(h.item))continue;
            background.add(h.vector);
            if(leaders.size()<VisualRank.Contrast.LEADERS&&h.score>=limits.strong-.008)leaders.add(h.vector);
        }
        if(superseded())return;
        VisualRank.Refine refine=new VisualRank.Refine(limits,leaders,background);
        Feedback feedback=new Feedback(votes,best);
        for(Candidate h:best){
            if(superseded())return;
            if(h.score<limits.related-.04)continue;
            Media m=h.item;
            double rated=h.score+feedback.adjustment(h.vector);
            double delta=refine.adjustment(h.vector);
            double fine=rated+delta;
            Hit direct=matches.get(m);
            if(direct!=null){
                // 文字命中仍保留原来源和片段位置，画面证据只用于区分同类结果。
                if(fine>=limits.related)hit(m,direct.score+Math.min(.8,2*fine),direct.why,direct.ms);
                continue;
            }
            double fraction=coverage.getOrDefault(m,0d);
            boolean partial=fraction>0;
            // 日常找实物时，截图里的图标或缩略图常恰好相似。仅提高弱截图进入默认区的门槛，
            // 不影响以图搜图、明确搜截图/文字、标签直接命中和“更多相关”的召回。
            boolean incidental=!rank.byImage()&&!q.intent.textFirst&&!q.filters.onlyScreenshots()
                    &&!partial&&fine>=limits.strong&&fine<limits.strong+.012
                    &&SearchFilters.screenshot(m);
            if(!incidental&&(fine>=limits.strong||partial&&fine>=limits.related&&fine+.035*fraction>=limits.strong)){
                String why=partial?"文字和画面":h.local?"局部画面":"画面";
                hit(m,3+fine+.45*fraction,why,h.ms);
            }else if(incidental||rated+refine.relatedWeight()*delta>=limits.related)suggest(m,fine,"可能相关",h.ms);
        }
    }
    private boolean negative(Media m){return votes.getOrDefault(m,0)<0;}
    private void collect(Candidate h,List<Candidate> best,PriorityQueue<Candidate> retained){
        if(h==null||h.score<=0)return;
        best.add(h);retained.add(h);
        if(retained.size()>8192){
            Candidate removed=retained.remove();
            if(!votes.containsKey(removed.item))removed.vector=null;
        }
    }

    /** 反馈只修正同一查询。每种最多使用最近 4 个样本，低相似度不加减分。 */
    static final class Feedback {
        final List<byte[]> yes=new ArrayList<>(),no=new ArrayList<>();
        Feedback(Map<Media,Integer> votes,List<Candidate> best){
            if(votes.isEmpty())return;
            Map<Media,byte[]> vectors=new HashMap<>();
            for(Candidate h:best)if(votes.containsKey(h.item))vectors.put(h.item,h.vector);
            for(Map.Entry<Media,Integer> entry:votes.entrySet()){
                byte[] vector=vectors.get(entry.getKey());
                List<byte[]> group=entry.getValue()>0?yes:no;
                if(vector!=null&&group.size()<4)group.add(vector);
            }
        }
        private double support(byte[] v,List<byte[]> group){
            double best=0;
            for(byte[] other:group)best=Math.max(best,Engine.sim(v,other));
            return VisualRank.clamp((best-.78)*.14,0,.028);
        }
        double adjustment(byte[] v){return v==null?0:support(v,yes)-support(v,no);}
    }
}
