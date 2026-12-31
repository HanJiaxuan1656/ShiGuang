package cn.shiguang.gallery;

import android.app.*;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.*;
import android.text.style.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import android.os.Build;
import org.json.*;
import java.util.*;
import static cn.shiguang.gallery.Media.*;
import static cn.shiguang.gallery.Ui.*;

final class Editor {
    final Main a;final List<Media> items;
    final Map<String,EditText> fields=new LinkedHashMap<>();
    final Map<String,String> titles=new LinkedHashMap<>();
    final Map<String,String> initial=new LinkedHashMap<>();
    static final String[] METHODS={"覆盖原件",EditHistory.COPY,"仅保存在拾光内",EditHistory.REBUILD};
    int save,offset,step;
    // 1970 年以前的时间戳为负，只有 null 表示用户没改这个字段。
    Long day,hour;
    Ui.Sheet s;
    TextView dateButton,timeButton,shiftButton,saveButton,saveHint,moreHint;
    LinearLayout more;
    View moreArrow;
    Editor(Main activity,List<Media> input){a=activity;items=new ArrayList<>(input);}
    String common(String key){
        String value=items.get(0).str(key);
        for(Media m:items)if(!value.equals(m.str(key)))return null;
        return value;
    }
    EditText field(String key,String label){
        String value=common(key);
        String old=value==null?"":value;
        EditText e=a.field(value==null&&!key.equals("tags")?"多项不同，留空保留各自的值":label,old);
        initial.put(key,old.trim());fields.put(key,e);titles.put(key,label);
        return e;
    }
    void add(String key,String label){
        EditText e=field(key,label);
        more.addView(a.txt(title(key),13,a.muted,false));a.space(more,5);more.addView(e);a.space(more,12);
    }
    Map<Media,String> plannedTags,previousTags;
    String rememberTags,renameFrom,renameTo;
    void open(){prepare(this::form);}
    void prepare(Runnable ready){
        boolean original=a.has("ACCESS_MEDIA_LOCATION");
        List<Media> pending=new ArrayList<>();
        for(Media m:items)if(!m.str("stamp").equals(Metadata.stamp(m,original)))pending.add(m);
        if(pending.isEmpty()){ready.run();return;}
        // A newly opened item may still be waiting for the library-wide metadata scan.
        a.work("正在读取已有信息…",()->{
            int failed=0;
            for(Media m:pending){
                try{
                    JSONObject before=m.meta;
                    if(!a.db.saveRead(m,before,Metadata.scan(a,m,original)))failed++;
                }
                catch(Exception e){failed++;}
            }
            if(failed>0)a.toast(failed+" 项无法读取完整信息，已保留可用内容");
        },ready);
    }
    void form(){
        boolean hasVideo=items.stream().anyMatch(m->m.video);
        boolean single=items.size()==1;
        s=a.new Sheet(single?(hasVideo?"编辑视频信息":"编辑照片信息"):"批量编辑  ·  "+items.size()+" 项");
        s.wrap.setFocusableInTouchMode(true);s.wrap.requestFocus();
        if(single)s.preview(items.get(0));else batchHeader();
        tagInput();
        if(!single)s.option("select","追加、删除或合并标签","进入独立标签操作，未保存的其他输入会丢弃",()->new Tags(a).edit(items));
        a.space(s.box,8);
        LinearLayout placeRow=infoRow("pin","地点");
        EditText place=field("place","地点名称，例如 洛阳 · 应天门");
        place.setBackground(null);place.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);a.pad(place,0,8);
        place.setHorizontallyScrolling(false);place.setMaxLines(3);
        place.setOnFocusChangeListener((v,focused)->{
            place.setHorizontallyScrolling(focused);place.setMaxLines(focused?1:3);
            place.setGravity((focused?Gravity.START:Gravity.END)|Gravity.CENTER_VERTICAL);
        });
        a.click(placeRow,()->focus(place));
        place.setImeOptions(EditorInfo.IME_ACTION_DONE);placeRow.addView(place,a.weight());a.rule(s.box,0);
        timeFields();a.rule(s.box,0);advancedFields(hasVideo);update();
        saveOptions(hasVideo);s.open();
    }
    private void timeFields(){
        LinearLayout timeRow=infoRow("calendar","拍摄时间");
        LinearLayout values=new LinearLayout(a){
            @Override protected void onMeasure(int w,int h){
                // 大字体或分屏时让两个完整的值分行，不把最后一位数字折到下一行。
                float needed=dateButton.getPaint().measureText(dateButton.getText().toString())+
                        timeButton.getPaint().measureText(timeButton.getText().toString())+a.dp(18);
                setOrientation(MeasureSpec.getSize(w)<needed?VERTICAL:HORIZONTAL);
                super.onMeasure(w,h);
            }
        };
        values.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);timeRow.addView(values,a.weight());
        dateButton=a.textAction("选择日期",this::date);timeButton=a.textAction("选择时间",this::time);
        for(TextView button:new TextView[]{dateButton,timeButton}){
            a.pad(button,0,5);button.setGravity(Gravity.CENTER_VERTICAL|Gravity.END);button.setTextColor(a.ink);
            button.setTypeface(Typeface.DEFAULT);values.addView(button,WRAP,WRAP);
        }
        timeButton.setPaddingRelative(a.dp(15),0,0,0);
    }
    void batchHeader(){
        LinearLayout row=a.row();s.box.addView(row);
        for(int i=0;i<Math.min(5,items.size());i++){
            ImageView image=new ImageView(a);a.thumb(items.get(i),image);image.setBackground(a.bg(a.faint,7));image.setClipToOutline(true);
            row.addView(image,a.dp(40),a.dp(40));a.space(row,5);
        }
        if(items.size()>5)row.addView(a.txt("+"+(items.size()-5),13,a.muted,false),a.weight());
        s.box.addView(a.menu("info","逐项查看原信息","只修改填过的字段，不同的原值会分别保留。",this::originals));
    }
    private void focus(EditText input){
        input.requestFocus();input.setSelection(input.length());
        a.getSystemService(InputMethodManager.class).showSoftInput(input,InputMethodManager.SHOW_IMPLICIT);
    }
    void tagInput(){
        LinearLayout head=a.row();s.box.addView(head);head.addView(a.txt("标签",15,a.ink,true),a.weight());
        TextView copy=a.textAction("从其他照片复制",this::reference);copy.setTextSize(13);a.pad(copy,0,4);head.addView(copy);
        if(items.size()>1)s.box.addView(a.body(common("tags")==null?"原标签不同，留空分别保留，输入新标签将统一替换。":"修改标签会应用到所有选中项。"));
        EditText input=field("tags","请添加标签，用空格分隔");s.box.addView(input);
        LinearLayout row=a.row();s.box.addView(row);
        HorizontalScrollView strip=new HorizontalScrollView(a);strip.setHorizontalScrollBarEnabled(false);
        LinearLayout chips=a.row();strip.addView(chips);row.addView(strip,a.weight());
        Runnable type=()->{
            row.setVisibility(View.GONE);input.setVisibility(View.VISIBLE);focus(input);
            if(input.length()>0&&!Character.isWhitespace(input.getText().charAt(input.length()-1)))input.append(" ");
        };
        TextView add=a.textAction("添加标签",type);a.pad(add,0,4);a.space(row,8);row.addView(add);
        // 所有入口都读写同一个输入框，复制、删除、键入和保存不会各自维护一份标签。
        Runnable refresh=()->{
            Set<String> tags=split(input.getText().toString());
            input.setVisibility(tags.isEmpty()?View.VISIBLE:View.GONE);row.setVisibility(tags.isEmpty()?View.GONE:View.VISIBLE);
            chips.removeAllViews();int n=0;
            for(String tag:tags){
                if(n++==12){chips.addView(a.textAction("另有 "+(tags.size()-12)+" 个",type));break;}
                TextView chip=a.pill(tag+"  ×",true,()->input.setText(Tags.apply(input.getText().toString(),1,tag,"")));
                chip.setContentDescription("移除标签："+tag);chip.setTextSize(13);chip.setTypeface(Typeface.DEFAULT);
                chip.setMaxLines(1);chip.setMaxWidth(a.dp(180));chip.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                chips.addView(chip);a.space(chips,6);
            }
        };
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setOnEditorActionListener((v,id,event)->{
            if(id!=EditorInfo.IME_ACTION_DONE)return false;
            a.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(v.getWindowToken(),0);s.wrap.requestFocus();return true;
        });
        input.setOnFocusChangeListener((v,focused)->{if(!focused)refresh.run();});
        input.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence text,int start,int count,int after){}
            public void onTextChanged(CharSequence text,int start,int before,int count){}
            public void afterTextChanged(Editable text){if(!input.hasFocus())refresh.run();}
        });
        refresh.run();
    }
    LinearLayout infoRow(String icon,String title){
        LinearLayout row=a.row();row.setMinimumHeight(a.dp(51));s.box.addView(row);
        row.addView(a.glyph(icon,18,a.accent));a.space(row,10);row.addView(a.txt(title,14,a.ink,false));a.space(row,10);return row;
    }
    void advancedFields(boolean hasVideo){
        LinearLayout toggle=a.row();a.pad(toggle,0,10);s.box.addView(toggle);
        toggle.addView(a.glyph("details",18,a.accent));a.space(toggle,10);
        LinearLayout labels=a.col();labels.addView(a.txt("更多信息",14,a.ink,false));a.space(labels,3);
        moreHint=a.txt("",12,a.muted,false);labels.addView(moreHint);toggle.addView(labels,a.weight());
        moreArrow=a.glyph("expand",17,a.muted);toggle.addView(moreArrow);
        more=a.col();s.box.addView(more);
        a.click(toggle,()->{
            boolean open=more.getVisibility()!=View.VISIBLE;showMore(open);
            if(open)s.scrollToSection(toggle);
        });
        shiftButton=a.pill("",false,this::shift);more.addView(shiftButton);a.space(more,12);
        add("gps","坐标（纬度,经度，WGS84）");
        if(!a.has("ACCESS_MEDIA_LOCATION"))more.addView(a.menu("pin","读取原图位置","授权后重新打开编辑信息可查看原始 GPS",a::original));
        more.addView(a.body("地点名称用于检索。要在地图显示准确位置，请填写坐标或复制参考照片的位置。"));
        add("people","人物，多个名字用空格分隔");add("title","标题");add("note","文字描述");add("model","拍摄设备型号");add("author","摄影者");add("stars","评分 1–5");
        more.addView(a.body(hasVideo?"常规 MP4 / MOV 可另存，Android 11 起也可选择覆盖。其他图库未必显示写入的信息。":"写入文件时，英文型号与摄影者同时写入 EXIF，中文及扩展信息写入 XMP。"));
        showMore(false);
    }
    void showMore(boolean open){
        more.setVisibility(open?View.VISIBLE:View.GONE);moreArrow.setRotation(open?180:0);
        moreArrow.setContentDescription(open?"收起":"展开");
        if(!open)updateSummary();
    }
    void updateSummary(){
        List<String> changed=new ArrayList<>();
        if(offset!=0||step!=0)changed.add("时间偏移");
        for(String key:changes().keySet())if(!key.equals("tags")&&!key.equals("place"))changed.add(title(key));
        moreHint.setText(changed.isEmpty()?"人物、坐标、备注、时间偏移":"已修改："+String.join("、",changed));
    }
    void invalid(String key,String reason){
        showMore(true);EditText field=fields.get(key);field.setError(reason);field.requestFocus();
        field.post(()->field.requestRectangleOnScreen(new android.graphics.Rect(0,0,field.getWidth(),field.getHeight())));
    }
    void saveOptions(boolean hasVideo){
        // 视频及混合批次不沿用也不改变照片的覆盖、另存偏好。
        save=hasVideo?2:a.p.getInt("saveMethod",0);
        if(save<0||save>=METHODS.length)save=0;
        if(Build.VERSION.SDK_INT<30&&(save==0||save==3))save=1;
        saveButton=a.textAction("",()->choose("保存方式",METHODS,i->{
            if((i==0||i==3)&&Build.VERSION.SDK_INT<30){a.toast("Android 10 请使用另存新文件");return;}
            if(i!=2&&items.stream().noneMatch(Media::writable)){a.toast("所选格式仅支持保存在拾光内");return;}
            save=i;
            if(!hasVideo)a.p.edit().putInt("saveMethod",i).apply();
            labelSave();
        }));
        a.pad(saveButton,0,3);saveButton.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        saveHint=a.txt("",12,a.muted,false);saveHint.setPadding(0,0,0,a.dp(10));
        labelSave();s.confirm(saveButton,saveHint,"预览修改",this::preview);
    }
    void labelSave(){
        saveButton.setText(METHODS[save]+"\u00a0▾");saveButton.setContentDescription("保存方式："+METHODS[save]+"，点击切换");
        saveButton.setTextColor(save==0?a.warm:a.accent);
        saveHint.setText(new String[]{"直接修改原文件，保存后无法撤销。","另存新文件，保留原件。","原文件不变，可在修改历史中撤销。","校验新副本后，再确认是否回收原件。"}[save]);
    }
    void originals(){
        new AlertDialog.Builder(a).setTitle("原信息").setAdapter(new BaseAdapter(){
            public int getCount(){return items.size();}
            public Object getItem(int i){return items.get(i);}
            public long getItemId(int i){return i;}
            public android.view.View getView(int i,android.view.View v,android.view.ViewGroup g){
                Media m=items.get(i);
                StringBuilder details=new StringBuilder(m.name+"\n"+fmt(m.date(),"yyyy-MM-dd HH:mm:ss"));
                for(String k:fields.keySet())if(!m.str(k).isEmpty())
                    details.append("\n").append(title(k)).append("  ").append(m.str(k));
                TextView text=a.body(details.toString());text.setBackgroundColor(a.surface);a.pad(text,18,10);return text;
            }
        },null).setPositiveButton("关闭",null).show();
    }
    String title(String k){return k.equals("tags")?"标签":titles.get(k).split("[，, （]")[0];}
    interface Choice{void pick(int i);}
    void choose(String title,String[] names,Choice action){
        new AlertDialog.Builder(a).setTitle(title).setItems(names,(d,i)->action.pick(i)).show();
    }
    void date(){
        Calendar c=Calendar.getInstance();c.setTimeInMillis(day==null?items.get(0).date():day);
        new DatePickerDialog(a,(v,y,m,d)->{c.set(y,m,d);day=c.getTimeInMillis();update();},c.get(1),c.get(2),c.get(5)).show();
    }
    void time(){
        Calendar c=Calendar.getInstance();c.setTimeInMillis(hour==null?items.get(0).date():hour);
        a.pickTime(c.get(11),c.get(12),c.get(13),true,(h,min,sec)->{
            c.set(11,h);c.set(12,min);c.set(13,sec);c.set(Calendar.MILLISECOND,0);hour=c.getTimeInMillis();update();
        });
    }
    void update(){
        dateButton.setText(day==null?commonTime("yyyy-MM-dd","日期不同"):fmt(day,"yyyy-MM-dd"));
        timeButton.setText(hour==null?commonTime("HH:mm:ss","时间不同"):fmt(hour,"HH:mm:ss"));
        dateButton.setContentDescription("拍摄日期："+dateButton.getText());timeButton.setContentDescription("拍摄时间："+timeButton.getText());
        shiftButton.setText(offset!=0||step!=0?"偏移 "+offset+" 分钟，每项间隔 "+step+" 秒":"整体偏移 / 按顺序分配时间");
    }
    String commonTime(String pattern,String mixed){
        String first=fmt(items.get(0).date(),pattern);
        for(Media m:items)if(!first.equals(fmt(m.date(),pattern)))return mixed;
        return first;
    }
    void shift(){
        Ui.Sheet b=a.new Sheet("调整时间");
        b.box.addView(a.body("正数向后，负数向前。间隔按选择顺序累计。若要均匀排列，请先指定统一日期和时间。"));
        EditText min=a.field("整体偏移（分钟）",String.valueOf(offset)),sec=a.field("每项间隔（秒）",String.valueOf(step));
        a.section(b.box,"整体偏移 · 分钟");b.box.addView(min);a.section(b.box,"逐项间隔 · 秒");b.box.addView(sec);
        b.box.addView(a.menu("close","取消全部时间修改","",()->{day=hour=null;offset=step=0;b.d.dismiss();update();}));
        b.confirm("应用",()->{try{
            int x=Integer.parseInt(min.getText().toString()),y=Integer.parseInt(sec.getText().toString());
            if(Math.abs((long)x)>52560000||Math.abs((long)y)>86400)throw new NumberFormatException();
            offset=x;step=y;b.d.dismiss();update();
        }catch(Exception e){a.toast("请输入有效整数");}});b.open();
    }
    private String referenceLabel(Media m,Long time){
        if(time==null)return "无拍摄时间，只能复制地点和标签";
        String source=Metadata.localChanges(m).has("date")?"仅本机时间":m.meta.has("date")?"原图拍摄时间":"系统拍摄时间";
        return source+"  "+PhotoDates.format(time);
    }
    void reference(){
        AlertDialog.Builder b=new AlertDialog.Builder(a).setTitle("选择本机参考照片");
        List<Media> refs=new ArrayList<>();for(Media m:a.library)if(!m.video)refs.add(m);
        b.setAdapter(new BaseAdapter(){
            public int getCount(){return refs.size();}public Object getItem(int i){return refs.get(i);}public long getItemId(int i){return i;}
            public android.view.View getView(int i,android.view.View v,android.view.ViewGroup g){
                Media m=refs.get(i);LinearLayout r=a.row();r.setBackgroundColor(a.surface);a.pad(r,14,5);
                ImageView img=new ImageView(a);a.thumb(m,img);r.addView(img,a.dp(62),a.dp(62));a.space(r,9);
                r.addView(a.txt(referenceLabel(m,m.captureDate())+"\n"+m.name+"  "+(m.place().isEmpty()?m.str("gps"):m.place()),14,a.ink,false),a.weight());return r;
            }
        },(dialog,i)->{
            Media m=refs.get(i);Long time=m.captureDate();
            // 固定用户看到的参考时间，不在确认时重新取可能回退到添加日期的 m.date()。
            // 没有拍摄时间就不提供这两个选项；手工修正的本机日期仍可主动勾选。
            String[] options=time==null?new String[]{"地点名称与坐标","标签"}:
                    new String[]{"拍摄日期","拍摄时间","地点名称与坐标","标签"};
            int location=options.length-2;
            boolean[] chosen=new boolean[options.length];chosen[location]=true;
            if(time!=null)chosen[0]=!Metadata.localChanges(m).has("date");
            new AlertDialog.Builder(a).setTitle("复制参考信息\n"+referenceLabel(m,time)).setMultiChoiceItems(options,chosen,(d,k,on)->chosen[k]=on)
                .setPositiveButton("复制",(d,k)->{
                    if(time!=null){if(chosen[0])day=time;if(chosen[1])hour=time;}
                    if(chosen[location]){
                        if(!m.place().isEmpty())fields.get("place").setText(m.place());
                        if(!m.str("gps").isEmpty())fields.get("gps").setText(m.str("gps"));
                        else a.toast("这张照片没有可读取的 GPS");
                    }
                    if(chosen[location+1])fields.get("tags").setText(m.tags());
                    update();updateSummary();
                }).show();
        }).show();
    }
    long dateFor(Media m,int index){
        Calendar src=Calendar.getInstance(),dst=Calendar.getInstance();dst.setTimeInMillis(m.date());
        if(day!=null){src.setTimeInMillis(day);dst.set(src.get(1),src.get(2),src.get(5));}
        // 指定时间时共用同一毫秒基准。仅改日期或做相对偏移时，保留原图的亚秒信息。
        if(hour!=null){
            src.setTimeInMillis(hour);
            for(int k:new int[]{Calendar.HOUR_OF_DAY,Calendar.MINUTE,Calendar.SECOND,Calendar.MILLISECOND})dst.set(k,src.get(k));
        }
        return dst.getTimeInMillis()+offset*60000L+step*1000L*index;
    }
    private long[] dateTargets(List<Media> list){
        long[] times=new long[list.size()];
        for(int i=0;i<times.length;i++)times[i]=dateFor(list.get(i),i);
        return times;
    }
    Map<String,String> changes(){
        Map<String,String> edits=new LinkedHashMap<>();
        for(Map.Entry<String,EditText> entry:fields.entrySet()){
            String key=entry.getKey(),value=entry.getValue().getText().toString().trim();
            if(value.equals(initial.get(key)))continue;
            if(key.equals("tags"))value=join(split(value));
            else if(key.equals("gps")&&!value.isEmpty()){
                double[] xy=Metadata.coords(value);
                if(xy!=null)value=String.format(Locale.ROOT,"%.6f,%.6f",xy[0],xy[1]);
            }
            edits.put(key,value);
        }
        return edits;
    }
    void preview(){
        Map<String,String> edits=changes();
        boolean dateChange=hour!=null||day!=null||offset!=0||step!=0;
        if(!dateChange&&edits.isEmpty()){a.toast("请先填写要修改的信息");return;}
        if(!edits.getOrDefault("gps","").isEmpty()&&Metadata.coords(edits.get("gps"))==null){invalid("gps","坐标格式应为 纬度,经度");return;}
        if(!edits.getOrDefault("stars","").isEmpty()&&!edits.get("stars").matches("[1-5]")){invalid("stars","评分范围 1–5");return;}
        List<Media> eligible=new ArrayList<>();
        for(Media m:items)if(save==2||m.writable())eligible.add(m);
        if(eligible.isEmpty()){a.toast("所选格式暂不支持写入，请选仅保存在拾光内");return;}
        SpannableStringBuilder text=new SpannableStringBuilder();
        text.append(METHODS[save],new ForegroundColorSpan(save==0?a.warm:a.accent),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.append("  ·  "+eligible.size()+" 项");
        if(items.size()!=eligible.size())text.append("，跳过 "+(items.size()-eligible.size())+" 项");
        text.append('\n');
        if(save==0)text.append("将直接覆盖原文件，保存后无法撤销。\n");
        if(save==2)text.append("仅在拾光内显示，系统图库不会改变。\n");
        if(save==1)text.append("仅复制并写入本次修改，未写入原件的其他仅本机字段仍保留在原件记录中。\n");
        if(save==3)text.append("将先另存并校验新副本（优先原目录，必要时退回 DCIM/拾光/），迁移收藏、虚拟相册、未改动的仅本机信息与索引，再弹出系统确认将原件移入回收站（30 天内可恢复）。\n");
        CheckBox syncModified=new CheckBox(a);
        boolean photoDate=dateChange&&save!=2&&eligible.stream().anyMatch(item->!item.video);
        if(photoDate){
            syncModified.setText("将照片的文件修改时间同步为拍摄时间");
            syncModified.setChecked(true);
        }
        // 后台扫描可能在弹窗显示期间更新 m.date()。预览、授权和重试必须用同一组目标值，
        // 只有“同步文件修改时间”这个开关需要等到用户点确认时再取值。
        long[] targets=dateChange?dateTargets(eligible):null;
        if(dateChange){
            if(save!=2){
                if(photoDate)text.append("写入照片拍摄时间并刷新系统媒体库。取消下方勾选，文件修改时间将由系统决定。\n");
                if(save==0&&photoDate)text.append("提示：荣耀等部分系统图库不会刷新原地覆盖后的旧记录时间线；如需立即更新，可切换为「另存并回收原件」。\n");
                if(eligible.stream().anyMatch(item->item.video))text.append("视频日期写入拾光扩展信息，系统图库可能仍显示原日期。\n");
            }
            text.append(targets.length==1?"拍摄时间  ":"首项  ").append(fmt(targets[0],"yyyy-MM-dd HH:mm:ss")).append('\n');
            if(targets.length>1)text.append("末项  "+fmt(targets[targets.length-1],"yyyy-MM-dd HH:mm:ss")+"\n");
        }
        for(String k:edits.keySet()){
            text.append('\n').append(title(k),new StyleSpan(Typeface.BOLD),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.append("    ").append(edits.get(k).isEmpty()?"清空":edits.get(k)).append('\n');
        }
        if(edits.containsKey("place")&&!edits.containsKey("gps"))text.append("保留原始 GPS 坐标。\n");
        if(save==0&&eligible.size()>400)text.append("提示：单批项目较多，若系统拒绝写入授权，请分批处理。\n");
        AlertDialog.Builder dialog=new AlertDialog.Builder(a).setTitle("修改预览").setMessage(text);
        if(photoDate)dialog.setView(syncModified);
        dialog.setNegativeButton("返回",null).setPositiveButton("确认保存",(d,i)->{
            if(save!=2&&!a.original()){s.d.dismiss();return;}
            Runnable go=new Batch(eligible,edits,targets,syncModified.isChecked())::start;
            if(save==0)a.authorize(eligible,go);else go.run();
        }).show();
    }
    JSONObject edited(Media m,JSONObject source,Map<String,String> changes,Long target){
        JSONObject q=json(source.toString());
        for(String k:changes.keySet())put(q,k,changes.get(k));
        if(!q.has("tags"))put(q,"tags","");
        // m.date() 可能是仅本机的修改或系统添加日期，都不能自动写进原件。
        if(target!=null)put(q,"date",target);
        else if(!q.has("date")&&!m.inferredDate&&m.time!=0)put(q,"date",m.time);
        return q;
    }
    enum Alternative { LOCAL, SPLIT, STILL }
    // 每张照片固定对应最初确认的目标时间。补授权时保留原来的顺序和间隔，
    // 已写入的项目（包括只剩系统日期待刷新的项目）不会再次覆盖。
    final class Batch {
        final List<Media> list;
        final Map<String,String> changes;
        final boolean dates,syncModified;
        final long[] targets;
        final Map<Integer,String> errors=new LinkedHashMap<>();
        final Deque<Integer> denied=new ArrayDeque<>();
        final Map<Integer,Alternative> pending=new LinkedHashMap<>(),confirmed=new LinkedHashMap<>();
        final StringBuilder warnings=new StringBuilder();
        int unconfirmed;
        final Set<Integer> localFailures=new LinkedHashSet<>();
        final List<Metadata.Replacement> trashCandidates=new ArrayList<>();
        final EditHistory history=new EditHistory(a,"编辑信息");
        Timeline.Position position;
        Batch(List<Media> list,Map<String,String> changes,boolean dates,boolean syncModified){
            this(list,changes,dates?dateTargets(list):null,syncModified);
        }
        Batch(List<Media> list,Map<String,String> changes,long[] targets,boolean syncModified){
            this.list=list;this.changes=changes;this.dates=targets!=null;this.syncModified=syncModified;
            this.targets=targets;
        }
        void start(){
            position=a.capturePosition(dates?list:Collections.emptyList());
            s.d.dismiss();a.epoch++;
            a.work("正在逐项保存，请保持应用在前台…",()->{
                for(int i=0;i<list.size();i++)write(i,true);
            },this::afterBatch);
        }
        Map<String,String> editsFor(Media item){
            return plannedTags==null?changes:Collections.singletonMap("tags",plannedTags.get(item));
        }
        void local(int i,boolean includeDate){
            Map<String,String> changes=editsFor(list.get(i));
            Media m=list.get(i);
            // 仅记录用户真的改过的字段，包括主动清空的空字符串。已写入原件的日期不再覆盖。
            JSONObject local=Metadata.localChanges(m);
            for(String key:changes.keySet())put(local,key,changes.get(key));
            if(includeDate)put(local,"date",targets[i]);
            // 兼容保存中的原件日期已经被写入，不能把整次操作标为可撤销。
            if(confirmed.get(i)==Alternative.SPLIT){
                a.db.saveFileEdit(m,Metadata.withLocal(m.meta,local));
            }else history.local(m,local,null,previousTags==null?null:previousTags.get(m));
        }
        void write(int i,boolean first){
            Media m=list.get(i);
            Alternative choice=confirmed.get(i);
            boolean split=choice==Alternative.SPLIT,still=choice==Alternative.STILL;
            try{
                if(previousTags!=null&&!Objects.equals(previousTags.get(m),m.tags()))
                    throw new java.io.IOException("标签在预览后发生变化，请重新选择");
                if(save==2||choice==Alternative.LOCAL)local(i,dates);
                else{
                    // 分开保存时重新读原件，不把本机标签、坐标或本次扩展字段交给文件写入器。
                    Map<String,String> fields=split?Collections.emptyMap():editsFor(m);
                    JSONObject original=Metadata.readFile(a,m,true);
                    if(previousTags!=null&&!Metadata.localChanges(m).has("tags")
                            &&!previousTags.get(m).equals(original.optString("tags","")))
                        throw new java.io.IOException("原件标签已变化，请刷新后重试");
                    JSONObject q=edited(m,original,fields,dates?targets[i]:null);
                    Metadata.DateWrite mode=!dates?Metadata.DateWrite.KEEP:
                            fields.isEmpty()?Metadata.DateWrite.ONLY:Metadata.DateWrite.WITH_FIELDS;
                    Uri written;
                    Metadata.Replacement replacement=save==3&&!still?new Metadata.Replacement(m):null;
                    try{written=still?Metadata.staticCopy(a,m,q,mode):Metadata.edit(a,m,q,save==1||save==3,mode,fields.keySet(),replacement);}
                    catch(Metadata.LocalSaveFailed failure){
                        // 原件已通过回读，继续核对系统日期。不能再基于未更新的本机记录合并兼容字段。
                        written=m.uri;localFailures.add(i);
                    }catch(Metadata.UnsupportedPhoto unsafe){
                        if(!split)throw unsafe;
                        // 兼容保存已明确征得同意：若连时间都无法安全替换，就把这项全部保存在本机。
                        confirmed.put(i,Alternative.LOCAL);local(i,true);errors.remove(i);return;
                    }
                    boolean dateVerified=true,needsReview=false;
                    if(!m.video)try{
                        Long expected=q.has("date")?q.getLong("date"):null;
                        Long modified=dates&&syncModified?expected:null;
                        if(!dates&&!still&&save==0&&m.version>0)modified=m.version*1000L;
                        PhotoDates system=PhotoDates.afterWrite(a,written,q.optString("imageMime",m.mime),expected,modified,dates);
                        if(expected!=null&&!PhotoDates.sameSecond(system.taken,expected))dateVerified=false;
                        String warning=system.warning(expected,modified);
                        if(!warning.isEmpty()){
                            needsReview=true;
                            if(warnings.length()<1000)warnings.append("\n").append(m.name).append(" · ").append(warning);
                        }
                    }catch(Exception systemFailure){
                        // 已发布的文件不能因系统图库查询失败而计作未保存。
                        dateVerified=false;needsReview=true;
                        if(warnings.length()<1000)warnings.append("\n").append(m.name).append(" · 请在详情中核对系统时间");
                    }
                    if(replacement!=null&&!checkReplacement(replacement,written,fields.keySet(),dateVerified))needsReview=true;
                    if(needsReview)unconfirmed++;
                    String method=still?EditHistory.STILL_COPY:split?"兼容保存":METHODS[save];
                    if(split&&!localFailures.contains(i))try{local(i,false);}
                    catch(RuntimeException failure){localFailures.add(i);}
                    // 文件已经回读成功。历史存储故障只能单独提示，不能触发重复写入。
                    if(localFailures.contains(i))method+="（本机记录未更新）";
                    history.file(m,original,q,method);
                }
                errors.remove(i);
            }catch(Metadata.WriteDenied e){
                errors.put(i,e.getMessage());
                if(first&&save==0&&(list.size()>1||split))denied.add(i);
            }catch(Metadata.UnsupportedPhoto e){
                errors.put(i,e.getMessage());
                pending.put(i,!still&&save==0&&e.canSplit?Alternative.SPLIT:Alternative.LOCAL);
            }catch(Exception e){
                String reason=e.getMessage();
                errors.put(i,reason==null||reason.trim().isEmpty()?"请检查读写权限":reason);
            }
        }
        // 副本已发布。入库查询或本机迁移失败时，保留原件、记录成功的另存，避免重复生成副本。
        boolean checkReplacement(Metadata.Replacement pair,Uri written,Set<String> fields,boolean dateVerified){
            Media m=pair.original;
            String reason="未能确认新副本入库和内容";
            try{
                if(written==null||written.equals(m.uri))throw new java.io.IOException();
                for(int delay:new int[]{0,150,350,700}){
                    if(delay>0)Thread.sleep(delay);
                    pair.copy=Media.published(a,written);
                    if(pair.copy!=null&&pair.copy.size>0)break;
                }
                pair.verifyCopy(a);
                reason="未能完整迁移本机信息";
                a.db.checkedSnapshot(m);
                if(migrateAssociations(m,pair.copy,fields,dates)){
                    if(dateVerified){trashCandidates.add(pair);return true;}
                    reason="新副本日期尚未确认";
                }
            }catch(InterruptedException stopped){Thread.currentThread().interrupt();}
            catch(Exception unavailable){/* 核对失败时不加入回收队列。 */}
            if(warnings.length()<1000)warnings.append("\n").append(m.name).append(" · ").append(reason).append("，已保留原件");
            return false;
        }
        void afterBatch(){
            if(!pending.isEmpty()){
                boolean split=pending.containsValue(Alternative.SPLIT);
                boolean offerStill=!confirmed.containsValue(Alternative.STILL);
                StringBuilder message=new StringBuilder();
                for(int i:pending.keySet()){
                    if(message.length()>360){message.append("…\n");break;}
                    message.append(list.get(i).name).append(" · ").append(errors.get(i)).append("\n");
                }
                message.append(split?"\n兼容保存：多帧或增益图只将可安全修改的时间写入原件，其他改动仅保存在拾光内。无法安全改时间的图片，所有改动仅保存在拾光内。":
                        "\n仅本机：将这些改动保存在拾光内，原件和系统图库不变。");
                if(offerStill)message.append("\n\n另存静态图：生成普通 JPEG，不更改原件。可能缩小尺寸，丢失 HDR、动画或透明度。副本可能包含原图的定位信息。");
                AlertDialog.Builder dialog=new AlertDialog.Builder(a).setTitle(pending.size()+" 项需要换种方式保存").setMessage(message)
                        .setPositiveButton(split?"兼容保存":"仅本机",(d,i)->savePending(false))
                        .setNegativeButton("跳过",(d,i)->checkDenied()).setOnCancelListener(d->checkDenied());
                if(offerStill)dialog.setNeutralButton("另存静态图",(d,i)->savePending(true));
                dialog.show();
                return;
            }
            checkDenied();
        }
        void savePending(boolean still){
            a.work("正在保存特殊图片…",()->{
                // 先清空上一轮队列。静态图也无法解码时，仅询问这些未保存项是否改存本机。
                Map<Integer,Alternative> batch=new LinkedHashMap<>(pending);pending.clear();
                for(int i:batch.keySet()){
                    confirmed.put(i,still?Alternative.STILL:batch.get(i));
                    write(i,true);
                }
            },this::afterBatch);
        }
        void checkDenied(){
            if(denied.isEmpty()){finish();return;}
            new AlertDialog.Builder(a).setTitle(denied.size()+" 项需要单独授权")
                    .setMessage("系统未允许写入部分原件。可以逐张申请权限继续保存，已保存的项目不会重复修改。")
                    .setPositiveButton("逐张授权",(d,i)->retryNext())
                    .setNegativeButton("跳过",(d,i)->finish())
                    .setOnCancelListener(d->finish()).show();
        }
        void retryNext(){
            if(denied.isEmpty()){finish();return;}
            int i=denied.removeFirst();
            a.authorize(Collections.singletonList(list.get(i)),
                    ()->a.work("正在保存 "+list.get(i).name,()->write(i,false),this::retryNext),this::finish);
        }
        boolean migrateAssociations(Media oldItem,Media newItem,Set<String> writtenFields,boolean wroteDate){
            // 只向新副本追加收藏、虚拟相册、未覆盖的仅本机字段与已完成索引，保留原件记录供取消回收或恢复时使用。
            boolean ok=true;
            try{a.db.copyAnalysis(oldItem,newItem);}catch(RuntimeException failed){ok=false;}
            JSONObject carry=Metadata.localChanges(oldItem);
            for(String key:writtenFields)carry.remove(key);
            if(wroteDate)carry.remove("date");
            if(carry.length()>0){
                try{
                    JSONObject base=Metadata.readFile(a,newItem,true);
                    a.db.saveFileEdit(newItem,Metadata.withLocal(base,carry));
                }catch(Exception failed){ok=false;}
            }
            if(!ok)return false;
            android.content.SharedPreferences.Editor prefsEdit=a.p.edit();
            boolean changed=false;
            if(a.fav(oldItem)){prefsEdit.putBoolean("fav:"+newItem.key,true);changed=true;}
            for(String key:a.p.getAll().keySet())if(key.startsWith("album:")){
                Set<String> members=a.p.getStringSet(key,Collections.emptySet());
                if(members.contains(oldItem.key)&&!members.contains(newItem.key)){
                    Set<String> next=new LinkedHashSet<>(members);next.add(newItem.key);
                    prefsEdit.putStringSet(key,next);changed=true;
                }
            }
            return !changed||prefsEdit.commit();
        }
        void finish(){
            for(int i=0;i<list.size();i++)if(!errors.containsKey(i)&&!localFailures.contains(i)){
                String tags=rememberTags!=null?rememberTags:editsFor(list.get(i)).get("tags");
                if(tags!=null&&!tags.isEmpty()){
                    Tags.copyStyle(a,renameFrom,renameTo);
                    Tags.remember(a,tags);break;
                }
            }
            a.afterEdit(position);
            int ok=list.size()-errors.size(),unsupported=items.size()-list.size();
            String title="已保存 "+ok+" / "+items.size()+" 项";
            StringBuilder details=new StringBuilder();
            if(!confirmed.isEmpty()){
                int local=0,split=0,still=0;
                for(int i:confirmed.keySet())if(!errors.containsKey(i))switch(confirmed.get(i)){
                    case LOCAL:local++;break;
                    case SPLIT:if(!localFailures.contains(i))split++;break;
                    case STILL:still++;break;
                }
                int ordinary=ok-local-split-still-localFailures.size();
                if(ordinary>0)details.append(METHODS[save]).append(" ").append(ordinary).append(" 项。\n");
                if(split>0)details.append(split).append(" 项已写入原件时间，其他改动仅保存在拾光内。\n");
                if(local>0)details.append(local).append(" 项仅保存在拾光内，原件未修改。\n");
                if(still>0)details.append(still).append(" 项已另存静态 JPEG，原件未修改。\n");
            }
            if(history.logFailed)details.append("部分文件已保存，但未能写入修改历史。\n");
            if(!localFailures.isEmpty()){
                title="已写入 "+ok+" / "+items.size()+" 项 · 请核对本机记录";
                details.append(localFailures.size()).append(" 项原件已写入，但本机记录未更新。请刷新并核对原件，不要重复偏移时间。");
                for(int i:localFailures){
                    if(details.length()>1000){details.append("\n…");break;}
                    details.append("\n").append(list.get(i).name);
                    if(confirmed.get(i)==Alternative.SPLIT)details.append(" · 仅时间已写入，其他信息未保存");
                }
                details.append("\n");
            }
            if(unsupported>0)details.append("格式不支持写入，跳过 ").append(unsupported).append(" 项。\n");
            if(!errors.isEmpty()){
                details.append("未确认保存成功 ").append(errors.size()).append(" 项");
                for(Map.Entry<Integer,String> entry:errors.entrySet()){
                    if(details.length()>1600){details.append("\n…");break;}
                    details.append("\n").append(list.get(entry.getKey()).name).append(" · ").append(entry.getValue());
                }
            }
            if(unconfirmed>0)details.append(save==3?"\n已另存，仍需核对 ":"\n已写入但未确认时间同步 ").append(unconfirmed).append(" 项").append(warnings);
            if(!trashCandidates.isEmpty()&&Build.VERSION.SDK_INT>=30){
                List<Metadata.Replacement> toTrash=new ArrayList<>(trashCandidates);
                StringBuilder prompt=new StringBuilder();
                if(details.length()>0)prompt.append(details.toString().trim()).append("\n\n");
                prompt.append("新副本已通过校验并迁移收藏、虚拟相册与索引。现在将对应的 ").append(toTrash.size()).append(" 项原件移入系统回收站（30 天内可恢复）？");
                new AlertDialog.Builder(a).setTitle(title).setMessage(prompt)
                        .setNegativeButton("暂保留原件",null)
                        .setPositiveButton("移入回收站",(d,i)->a.trashOriginals(toTrash)).show();
            }else if(details.length()>0)a.showText(title,details.toString().trim());
            else if(dates&&save!=2&&items.size()==1&&!list.get(0).video)
                a.toast(syncModified?"已核对系统拍摄时间和文件修改时间":"已核对系统拍摄时间");
            else a.toast(title);
        }
    }
}
