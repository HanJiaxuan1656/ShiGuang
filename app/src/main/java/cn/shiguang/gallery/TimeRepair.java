package cn.shiguang.gallery;

import android.app.*;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.regex.*;
import org.json.JSONObject;
import static cn.shiguang.gallery.Media.*;

/** 补齐缺失时间，不用微信保存时间冒充拍摄时间。不自动覆盖原件。 */
final class TimeRepair {
    private static final Pattern CAMERA=Pattern.compile("(?i)^(?:IMG|DSC|PXL)[_-](\\d{8})[_-](\\d{6})(?:[_.-]\\d{1,4})?\\.(?:jpe?g|png|webp|heic|heif)$");
    private static final DateTimeFormatter CAMERA_TIME=DateTimeFormatter.ofPattern("uuuuMMddHHmmss",Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
    final Main a;
    TimeRepair(Main a){this.a=a;}
    static boolean missing(Media m){return !m.video&&!m.trashed&&m.captureDate()==null;}
    // 缺时间仍可在智能相册中查到，只有能复核原件的照片才进入修复清单。
    // 已读过的文件以真实格式为准；首轮扫描尚未完成时，按系统 MIME 初筛，保存前再读原件。
    static boolean candidate(Media m){
        if(!missing(m))return false;
        boolean scanned=m.str("stamp").equals(Metadata.stamp(m,true))||m.str("stamp").equals(Metadata.stamp(m,false));
        return Media.supportedPhotoType(scanned?m.str("imageMime"):m.mime);
    }
    static Long nameTime(Media m,long now){
        Matcher match=CAMERA.matcher(Objects.toString(m.name,""));if(!match.matches())return null;
        try{
            LocalDateTime date=LocalDateTime.parse(match.group(1)+match.group(2),CAMERA_TIME);
            // PXL 相机文件名按 UTC 命名；其他相机形式只是本机时区下的待确认建议。
            ZoneId zone=m.name.toUpperCase(Locale.ROOT).startsWith("PXL")?ZoneOffset.UTC:ZoneId.systemDefault();
            if(date.getYear()<1990||zone.getRules().getValidOffsets(date).size()!=1)return null;
            long ms=date.atZone(zone).toInstant().toEpochMilli();
            return ms<=now&&(m.added<=0||ms<=m.added+86400000L)?ms:null;
        }catch(DateTimeException invalid){return null;}
    }
    static Long referenceTime(Media m){
        // 不用拾光用户手填时间作“原片证据”，也不从保存时间生成建议。
        if(m.video||m.trashed||Metadata.localChanges(m).has("date"))return null;
        return m.captureDate();
    }
    private static long gap(Media x,Media y){return x.added>0&&y.added>0?Math.abs(x.added-y.added):Long.MAX_VALUE;}
    static List<Media> references(List<Media> library,Media target){
        List<Media> choices=new ArrayList<>();
        Set<String> tags=split(target.tags());
        Map<Media,Integer> scores=new HashMap<>();
        for(Media m:library)if(m!=target&&!Objects.equals(m.key,target.key)&&referenceTime(m)!=null){
            Set<String> common=split(m.tags());common.retainAll(tags);
            int evidence=common.isEmpty()?0:2;
            if(gap(target,m)<=3*86400000L)evidence++;
            if(evidence==0)continue;
            scores.put(m,evidence);choices.add(m);
        }
        choices.sort(Comparator.<Media>comparingInt(scores::get).reversed().thenComparingLong(m->gap(target,m)));
        return new ArrayList<>(choices.subList(0,Math.min(choices.size(),12)));
    }
    void open(){
        List<Media> candidates=new ArrayList<>();int unsupported=0;
        for(Media m:a.library)if(missing(m)){
            if(candidate(m))candidates.add(m);else unsupported++;
        }
        candidates.sort(Comparator.<Media>comparingInt(m->SmartAlbums.wechat(m)?0:1).thenComparing(Comparator.comparingLong((Media m)->m.added).reversed()));
        if(candidates.isEmpty()){
            a.showText("智能时间修复",unsupported==0?"当前图库没有明确缺少拍摄时间的照片。已有拍摄时间或本机手动日期的照片不会被列入。":
                    unsupported+" 张照片缺少时间，但无法复核原件格式。智能修复支持 JPEG、PNG 和 WebP。其他格式可在「编辑信息」中选择「仅保存在拾光内」。");return;
        }
        new AlertDialog.Builder(a).setTitle("缺少拍摄时间 · "+candidates.size()+" 张"+(unsupported==0?"":"\n另有 "+unsupported+" 张格式无法复核，未列入"))
                .setAdapter(rows(candidates,false),(d,i)->suggest(candidates.get(i)))
                .setNeutralButton("批量补齐…",(d,i)->batch(candidates)).setNegativeButton("关闭",null).show();
    }
    private BaseAdapter rows(List<Media> items,boolean refs){
        return new BaseAdapter(){
            public int getCount(){return items.size();}public Object getItem(int i){return items.get(i);}public long getItemId(int i){return i;}
            public View getView(int i,View v,ViewGroup parent){
                Media m=items.get(i);LinearLayout row=a.row();a.pad(row,14,8);ImageView image=new ImageView(a);
                a.thumb(m,image);row.addView(image,a.dp(54),a.dp(54));a.space(row,10);
                String label=refs?"参考拍摄时间 "+PhotoDates.format(referenceTime(m)):
                        (SmartAlbums.wechat(m)?"微信 · ":"")+"保存于 "+PhotoDates.format(m.added<=0?null:m.added);
                row.addView(a.body(m.name+"\n"+label),a.weight());return row;
            }
        };
    }
    private void suggest(Media m){
        Ui.Sheet s=a.new Sheet("补齐拍摄时间");
        s.box.addView(a.body(m.name+"\n无可靠拍摄时间。系统保存时间："+PhotoDates.format(m.added<=0?null:m.added)+"，仅用于参考。"));
        Long guessed=nameTime(m,System.currentTimeMillis());
        if(guessed!=null)s.option("calendar","使用文件名中的时间",PhotoDates.format(guessed)+" · 需要确认",()->preview(Collections.singletonMap(m,guessed)));
        List<Media> refs=references(a.library,m);
        if(!refs.isEmpty())s.option("photo","选一张原片做参考","按共同标签或相近保存时间排序；不会自动判断为同一次拍摄",()->
                new AlertDialog.Builder(a).setTitle("仅在确认同一场景时使用")
                        .setAdapter(rows(refs,true),(d,i)->{
                            Long time=referenceTime(refs.get(i));if(time!=null)preview(Collections.singletonMap(m,time));
                        }).setNegativeButton("取消",null).show());
        s.option("edit","手动指定日期和时间","",()->manual(Collections.singletonList(m)));s.open();
    }
    private void batch(List<Media> all){
        // 让用户明确勾选文件，不对整个微信目录一键猜日期。每次至多 300 张，避免确认对话框过大。
        List<Media> items=all.subList(0,Math.min(300,all.size()));
        String[] names=new String[items.size()];boolean[] checked=new boolean[items.size()];
        for(int i=0;i<names.length;i++)names[i]=items.get(i).name+" · 保存于 "+PhotoDates.format(items.get(i).added<=0?null:items.get(i).added);
        Runnable useNames=()->{
            Map<Media,Long> changes=new LinkedHashMap<>();int skipped=0;
            for(int i=0;i<items.size();i++)if(checked[i]){
                Media m=items.get(i);Long time=nameTime(m,System.currentTimeMillis());
                if(time!=null)changes.put(m,time);else skipped++;
            }
            if(changes.isEmpty()){a.toast("所选照片无可用的文件名时间");return;}
            preview(changes,skipped==0?"":"另有 "+skipped+" 张无可信的文件名格式，已跳过。\n");
        };
        new AlertDialog.Builder(a).setTitle(all.size()>300?"批量补齐 · 前 300 张":"批量补齐 · 先选照片")
                .setMultiChoiceItems(names,checked,(d,i,on)->checked[i]=on)
                .setPositiveButton("按文件名预览",(d,i)->useNames.run()).setNeutralButton("手动统一时间",(d,i)->{
                    List<Media> selected=new ArrayList<>();for(int j=0;j<items.size();j++)if(checked[j])selected.add(items.get(j));
                    if(selected.isEmpty())a.toast("请至少选择一张照片");else manual(selected);
                }).setNegativeButton("取消",null).show();
    }
    private void manual(List<Media> items){
        LocalDate today=LocalDate.now();
        new DatePickerDialog(a,(view,y,mo,d)->new TimePickerDialog(a,(v,h,mi)->{
            LocalDateTime time=LocalDate.of(y,mo+1,d).atTime(h,mi);ZoneId zone=ZoneId.systemDefault();
            if(zone.getRules().getValidOffsets(time).size()!=1){a.toast("该时间存在时区歧义，请另选时间");return;}
            long ms=time.atZone(zone).toInstant().toEpochMilli();
            if(ms>System.currentTimeMillis()){a.toast("请选择不晚于现在的拍摄时间");return;}
            Map<Media,Long> changes=new LinkedHashMap<>();for(Media m:items)changes.put(m,ms);preview(changes);
        },12,0,true).show(),today.getYear(),today.getMonthValue()-1,today.getDayOfMonth()).show();
    }
    private void preview(Map<Media,Long> changes){preview(changes,"");}
    private void preview(Map<Media,Long> changes,String note){
        List<String> rows=new ArrayList<>();changes.forEach((m,t)->rows.add(m.name+"\n缺失 → "+PhotoDates.format(t)));
        Ui.Sheet s=a.new Sheet("核对新增时间 · "+rows.size()+" 张");
        s.box.addView(a.body(note+"确认后只保存在拾光内，可从「修改历史」撤销。不会改写原件或系统图库；已有时间的照片会跳过。"));
        for(String row:rows)s.box.addView(a.body(row));
        s.confirm("确认仅本机保存",()->{
            s.d.dismiss();int[] counts={0};a.work("正在复核并补齐时间…",()->{
                counts[0]=apply(changes,Media.list(a));
            },()->{a.load();a.showText("时间修复结果","补齐 "+counts[0]+" 张，跳过 "+(changes.size()-counts[0])+" 张。没有修改照片原件。");});
        });s.open();
    }
    int apply(Map<Media,Long> plan,List<Media> current){
        Map<String,Media> byKey=new HashMap<>();for(Media m:current)byKey.put(m.key,m);
        EditHistory history=new EditHistory(a,"智能时间修复");int count=0;
        for(Map.Entry<Media,Long> e:plan.entrySet())try{
            Media previous=e.getKey(),m=byKey.get(previous.key);
            if(m==null||!m.stamp().equals(previous.stamp())||!m.name.equals(previous.name)||!missing(m)||!m.matchesRecord(a,m.size))continue;
            // 即使系统没有 datetaken，也要实际检查文件；权限不足或不能读取时宁可跳过。
            boolean full=a.has("ACCESS_MEDIA_LOCATION");
            JSONObject file=Metadata.readFile(a,m,full);
            if(!file.has("imageMime")||file.has("date")||!m.matchesRecord(a,m.size))continue;
            // 首轮元数据扫描可能还没完成。保存时用刚读到的文件字段做底稿，避免暂时丢失原片标签。
            JSONObject next=Metadata.localChanges(m);put(next,"date",e.getValue());put(file,"stamp",Metadata.stamp(m,full));history.local(m,next,file);count++;
        }catch(InterruptedException stopped){Thread.currentThread().interrupt();break;}
        catch(Exception unavailable){/* 不可读或写入失败，该项跳过；其他已保存项目仍可撤销。 */}
        return count;
    }
}
