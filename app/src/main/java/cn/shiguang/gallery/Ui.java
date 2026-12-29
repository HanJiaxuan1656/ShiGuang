package cn.shiguang.gallery;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.util.*;
import android.view.*;
import android.widget.*;
import java.util.concurrent.*;
import java.io.*;

abstract class Ui extends Activity {
    int ink,muted,base,surface,faint,accent,tint,line,warm;
    boolean dark;
    static final int MATCH=-1,WRAP=-2;
    LinearLayout root;
    final Handler ui=new Handler(Looper.getMainLooper());
    final ExecutorService io=Executors.newSingleThreadExecutor(),searchThread=Executors.newSingleThreadExecutor();
    final ExecutorService thumbs=new ThreadPoolExecutor(3,3,15L,TimeUnit.SECONDS,new ArrayBlockingQueue<>(192),new ThreadPoolExecutor.DiscardOldestPolicy());
    final ExecutorService viewers=Executors.newFixedThreadPool(2);
    final LruCache<String,Bitmap> images=new LruCache<String,Bitmap>((int)Math.min(Runtime.getRuntime().maxMemory()/8,72<<20)){
        protected int sizeOf(String k,Bitmap b){return b.getAllocationByteCount();}
    };
    void colors(){
        dark=(getResources().getConfiguration().uiMode&48)==32;
        ink=dark?0xffeff6f3:0xff162725;muted=dark?0xffa5b6b3:0xff687673;base=dark?0xff0f1616:0xfffafbf9;
        surface=dark?0xff192120:0xffffffff;faint=dark?0xff202c2b:0xffeef2ef;line=dark?0xff344441:0xffdfe7e3;
        accent=dark?0xff81dfcb:0xff086e60;tint=dark?0xff1a4038:0xffdff3ea;warm=dark?0xffffaa87:0xffb44b30;
    }
    void window(boolean black){
        if(android.os.Build.VERSION.SDK_INT>=30){
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController ctl=getWindow().getInsetsController();
            if(ctl!=null){
                int mask=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctl.setSystemBarsAppearance(black||dark?0:mask,mask);
            }
        }else{
            int light=black||dark?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            getWindow().getDecorView().setSystemUiVisibility(light|View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        root.setBackgroundColor(black?Color.BLACK:base);
    }
    protected void onCreate(Bundle b){
        super.onCreate(b);colors();
        root=col();root.setOnApplyWindowInsetsListener((v,in)->{
            if(android.os.Build.VERSION.SDK_INT>=30){
                android.graphics.Insets box=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
                v.setPadding(box.left,box.top,box.right,box.bottom);
            }else{
                v.setPadding(in.getSystemWindowInsetLeft(),in.getSystemWindowInsetTop(),in.getSystemWindowInsetRight(),in.getSystemWindowInsetBottom());
            }
            return in;
        });
        setContentView(root);window(false);
    }
    protected void onDestroy(){ui.removeCallbacksAndMessages(null);thumbs.shutdownNow();viewers.shutdownNow();io.shutdown();finishSearch();super.onDestroy();}
    void finishSearch(){searchThread.shutdownNow();}
    int dp(float d){return Math.round(getResources().getDisplayMetrics().density*d);}
    int width(){return root.getWidth()>0?root.getWidth():getResources().getDisplayMetrics().widthPixels;}
    void pad(View v,int x,int y){v.setPadding(dp(x),dp(y),dp(x),dp(y));}
    LinearLayout col(){LinearLayout l=new LinearLayout(this);l.setOrientation(1);return l;}
    LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    LinearLayout.LayoutParams weight(){return new LinearLayout.LayoutParams(0,WRAP,1);}
    void fill(LinearLayout l,View child){l.addView(child,new LinearLayout.LayoutParams(MATCH,0,1));}
    void space(LinearLayout l,int d){l.addView(new Space(this),dp(d),dp(d));}
    GradientDrawable bg(int color,int r){GradientDrawable b=new GradientDrawable();b.setColor(color);b.setCornerRadius(dp(r));return b;}
    void click(View v,Runnable r){
        v.setClickable(true);v.setFocusable(true);v.setOnClickListener(x->r.run());
        v.setForeground(new RippleDrawable(android.content.res.ColorStateList.valueOf(0x29028976),null,bg(Color.WHITE,14)));
    }
    TextView txt(String s,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);t.setIncludeFontPadding(false);
        if(bold)t.setTypeface(Typeface.create("sans-serif-medium",Typeface.BOLD));
        t.setGravity(Gravity.CENTER_VERTICAL);t.setLineSpacing(dp(2),1);return t;
    }
    TextView body(String s){TextView t=txt(s,14,muted,false);t.setLineSpacing(dp(5),1);pad(t,2,7);return t;}
    TextView pill(String s,boolean on,Runnable action){
        TextView t=txt(s,14,on?accent:muted,on);t.setGravity(Gravity.CENTER);t.setMinHeight(dp(38));pad(t,15,7);
        t.setBackground(bg(on?tint:faint,24));click(t,action);return t;
    }
    TextView primary(String s,Runnable a){
        TextView t=txt(s,16,Color.WHITE,true);t.setGravity(Gravity.CENTER);t.setMinHeight(dp(50));pad(t,14,12);
        t.setBackground(bg(0xff087465,18));click(t,a);return t;
    }
    EditText field(String hint,String value){
        EditText e=new EditText(this);e.setHint(hint);e.setText(value);e.setTextColor(ink);e.setHintTextColor(muted);e.setTextSize(15);
        e.setSingleLine();e.setBackground(bg(faint,15));pad(e,15,11);e.setMinHeight(dp(49));return e;
    }
    void section(LinearLayout l,String s){
        TextView t=txt(s,14,accent,true);t.setPadding(0,dp(15),0,dp(8));l.addView(t);
    }
    View glyph(String key,int size,int color){
        View v=new View(this){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                // A plain View takes the entire AT_MOST bound, even with wrap_content.
                setMeasuredDimension(resolveSize(getSuggestedMinimumWidth(),widthSpec),
                        resolveSize(getSuggestedMinimumHeight(),heightSpec));
            }
            protected void onDraw(Canvas c){
                c.save();float f=dp(size)/24f;
                c.translate((getWidth()-dp(size))/2f,(getHeight()-dp(size))/2f);c.scale(f,f);
                Paint p=new Paint(3);p.setColor(color);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.85f);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
                Path a=new Path();
                switch(key){
                    case "photo":c.drawRoundRect(3,3,21,21,4,4,p);c.drawCircle(8.5f,8.5f,1.7f,p);
                        a.moveTo(4,18);a.lineTo(9,13);a.lineTo(12,16);a.lineTo(17,10);a.lineTo(21,14);break;
                    case "albums":c.drawRoundRect(2,8,22,21,3,3,p);c.drawLine(5,5,19,5,p);c.drawLine(8,2,16,2,p);break;
                    case "calendar":c.drawRoundRect(3,5,21,21,3,3,p);c.drawLine(3,10,21,10,p);
                        c.drawLine(8,3,8,7,p);c.drawLine(16,3,16,7,p);c.drawLine(9,15,15,15,p);break;
                    case "search":c.drawCircle(10.5f,10.5f,7.3f,p);c.drawLine(16,16,21,21,p);break;
                    case "tools":for(int x=0;x<2;x++)for(int y=0;y<2;y++)c.drawRoundRect(3+x*11,3+y*11,10+x*11,10+y*11,2,2,p);break;
                    case "plus":c.drawLine(12,4,12,20,p);c.drawLine(4,12,20,12,p);break;
                    case "check":a.moveTo(4,12);a.lineTo(10,18);a.lineTo(20,6);break;
                    case "empty":c.drawCircle(12,12,9.3f,p);break;
                    case "select":c.drawCircle(12,12,9.3f,p);a.moveTo(8,12);a.lineTo(11,15);a.lineTo(16.5f,9);break;
                    case "back":a.moveTo(15,4);a.lineTo(7,12);a.lineTo(15,20);break;
                    case "next":a.moveTo(9,6);a.lineTo(15,12);a.lineTo(9,18);break;
                    case "top":case "bottom":
                        if(key.equals("bottom"))c.rotate(180,12,12);
                        c.drawLine(5,3,19,3,p);c.drawLine(12,7,12,21,p);
                        a.moveTo(5.5f,13.5f);a.lineTo(12,7);a.lineTo(18.5f,13.5f);break;
                    case "close":c.drawLine(5,5,19,19,p);c.drawLine(19,5,5,19,p);break;
                    case "favorite":case "heart":a.moveTo(12,21);a.cubicTo(7,17,1,13,2,7);a.cubicTo(3,2,9,2,12,6);a.cubicTo(16,1,22,3,22,9);a.quadTo(22,13,12,21);if(key.equals("heart"))p.setStyle(Paint.Style.FILL);break;
                    case "share":c.drawCircle(6,12,3,p);c.drawCircle(18,5,3,p);c.drawCircle(18,19,3,p);c.drawLine(8.5f,10.5f,15.5f,6.5f,p);c.drawLine(8.5f,13.5f,15.5f,17.5f,p);break;
                    case "edit":a.moveTo(4,16);a.lineTo(17,3);a.lineTo(21,7);a.lineTo(8,20);a.lineTo(3,21);a.close();c.drawLine(14,6,18,10,p);break;
                    case "info":c.drawCircle(12,12,9,p);c.drawLine(12,11,12,16,p);c.drawPoint(12,7.5f,p);break;
                    case "trash":c.drawLine(3,6,21,6,p);c.drawLine(9,3,15,3,p);a.moveTo(5,6);a.lineTo(6,21);a.lineTo(18,21);a.lineTo(19,6);c.drawLine(10,10,10,17,p);c.drawLine(14,10,14,17,p);break;
                    case "pin":a.moveTo(12,22);a.cubicTo(-13,-3,37,-3,12,22);c.drawCircle(12,10,2.4f,p);break;
                    case "face":c.drawCircle(12,12,9.6f,p);c.drawLine(8,9,8,10,p);c.drawLine(16,9,16,10,p);a.moveTo(8,14);a.quadTo(12,19,16,14);break;
                    case "spark":a.moveTo(10,3);a.quadTo(11,11,19,12);a.quadTo(11,13,10,21);a.quadTo(9,13,2,12);a.quadTo(9,11,10,3);c.drawLine(19,2,19,7,p);c.drawLine(16.5f,4.5f,21.5f,4.5f,p);break;
                    case "filter":for(int i=0;i<2;i++){int y=7+10*i,x=8+8*i;c.drawLine(3,y,x-3,y,p);c.drawLine(x+3,y,21,y,p);c.drawCircle(x,y,2.6f,p);}break;
                    case "play":a.moveTo(6,3);a.lineTo(21,12);a.lineTo(6,21);a.close();p.setStyle(Paint.Style.FILL);break;
                    default:for(int x=5;x<22;x+=7)c.drawCircle(x,12,1,p);
                }
                c.drawPath(a,p);c.restore();
            }
        };
        v.setMinimumWidth(dp(size));v.setMinimumHeight(dp(size));return v;
    }
    View icon(String kind,String label,int color,Runnable a){View v=glyph(kind,23,color);v.setMinimumWidth(dp(44));v.setMinimumHeight(dp(44));v.setContentDescription(label);click(v,a);return v;}
    View menu(String key,String title,String sub,Runnable a){
        LinearLayout l=row();pad(l,4,12);View icon=glyph(key,22,accent);l.addView(icon,dp(32),dp(32));space(l,10);
        LinearLayout labels=col();labels.addView(txt(title,16,ink,true));
        if(!sub.isEmpty()){space(labels,4);labels.addView(txt(sub,12,muted,false));}l.addView(labels,weight());l.addView(glyph("next",17,muted),dp(27),dp(28));
        click(l,a);return l;
    }
    LinearLayout action(String key,String label,int color,Runnable r){
        LinearLayout item=col();item.setGravity(Gravity.CENTER);pad(item,0,6);item.addView(glyph(key,23,color),dp(42),dp(29));
        TextView t=txt(label,12,color,false);t.setGravity(Gravity.CENTER);item.addView(t);click(item,r);return item;
    }
    void toast(String msg){ui.post(()->{if(!isFinishing()&&!isDestroyed())Toast.makeText(this,msg,Toast.LENGTH_SHORT).show();});}
    void showText(String title,String s){if(!isFinishing()&&!isDestroyed())new AlertDialog.Builder(this).setTitle(title).setMessage(s).setPositiveButton("知道了",null).show();}
    interface TimeChoice {void pick(int hour,int minute,int second);}
    /** 直接输入数字时间，不展示圆形钟表表盘。 */
    void pickTime(int hour,int minute,int second,boolean withSecond,TimeChoice choice){
        if(isFinishing()||isDestroyed())return;
        LinearLayout box=col();pad(box,20,16);
        LinearLayout inputs=row();inputs.setGravity(Gravity.CENTER);box.addView(inputs);
        EditText h=timeBox(String.format(java.util.Locale.ROOT,"%02d",hour),"时");
        EditText m=timeBox(String.format(java.util.Locale.ROOT,"%02d",minute),"分");
        EditText s=withSecond?timeBox(String.format(java.util.Locale.ROOT,"%02d",second),"秒"):null;
        inputs.addView(h,weight());inputs.addView(txt("  :  ",20,ink,true));inputs.addView(m,weight());
        if(s!=null){inputs.addView(txt("  :  ",20,ink,true));inputs.addView(s,weight());}
        TextView hint=body(withSecond?"24 小时制（00–23 时，00–59 分、00–59 秒）":"24 小时制（00–23 时，00–59 分）");
        hint.setGravity(Gravity.CENTER);box.addView(hint);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("输入时间").setView(box)
                .setNegativeButton("取消",null).setPositiveButton("确定",null).create();
        dialog.setOnShowListener(x->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try{
                int hh=Integer.parseInt(h.getText().toString().trim());
                int mm=Integer.parseInt(m.getText().toString().trim());
                int ss=s==null?0:Integer.parseInt(s.getText().toString().trim());
                if(hh<0||hh>23||mm<0||mm>59||ss<0||ss>59)throw new NumberFormatException();
                dialog.dismiss();choice.pick(hh,mm,ss);
            }catch(NumberFormatException invalid){toast("请输入有效时间（00–23 时，00–59 分秒）");}
        }));
        if(dialog.getWindow()!=null)dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        dialog.show();h.requestFocus();h.selectAll();
    }
    private EditText timeBox(String value,String hint){
        EditText e=field(hint,value);
        e.setGravity(Gravity.CENTER);e.setTextSize(20);
        e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        e.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(2)});
        return e;
    }
    ArrayAdapter<String> spinnerAdapter(String[] items){
        return new ArrayAdapter<String>(this,android.R.layout.simple_spinner_item,items){
            @Override public View getView(int i,View recycled,ViewGroup parent){
                TextView label=txt(items[i]+"  ▾",15,ink,true);pad(label,10,10);return label;
            }
            @Override public View getDropDownView(int i,View recycled,ViewGroup parent){
                TextView label=txt(items[i],15,ink,false);pad(label,16,12);label.setBackgroundColor(surface);return label;
            }
        };
    }
    class Sheet {
        final Dialog d=new Dialog(Ui.this,android.R.style.Theme_Material_Light_NoActionBar);
        final LinearLayout wrap,box=col(),footer=col();
        Sheet(String title){
            d.requestWindowFeature(Window.FEATURE_NO_TITLE);
            wrap=new LinearLayout(Ui.this){
                @Override protected void onMeasure(int wSpec,int hSpec){
                    int max=(int)(getResources().getDisplayMetrics().heightPixels*.86);
                    int mode=MeasureSpec.getMode(hSpec);
                    int cap=mode==MeasureSpec.UNSPECIFIED?max:Math.min(max,MeasureSpec.getSize(hSpec));
                    super.onMeasure(wSpec,MeasureSpec.makeMeasureSpec(cap,MeasureSpec.AT_MOST));
                }
            };
            wrap.setOrientation(LinearLayout.VERTICAL);
            wrap.setBackground(bg(surface,24));LinearLayout head=row();pad(head,12,5);space(head,8);
            head.addView(txt(title,20,ink,true),weight());head.addView(icon("close","关闭",muted,d::dismiss));wrap.addView(head);
            ScrollView sc=new ScrollView(Ui.this);sc.setVerticalScrollBarEnabled(false);
            box.setPadding(dp(20),0,dp(20),dp(16));sc.addView(box);wrap.addView(sc,new LinearLayout.LayoutParams(MATCH,WRAP,1));
            int bottom=root.getPaddingBottom();
            footer.setPadding(dp(20),0,dp(20),Math.max(dp(18),bottom+dp(8)));wrap.addView(footer);d.setContentView(wrap);d.setCanceledOnTouchOutside(true);
        }
        void option(String kind,String title,String sub,Runnable a){box.addView(menu(kind,title,sub,()->{d.dismiss();a.run();}));}
        void confirm(String label,Runnable a){footer.addView(primary(label,a));}
        void open(){
            Window w=d.getWindow();w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));w.setGravity(Gravity.BOTTOM);
            w.setDimAmount(.38f);w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            int sw=Math.min(width(),dp(570));
            d.show();w.setLayout(sw,WRAP);
        }
    }
    void thumb(Media m,ImageView v){
        String key=m.key+m.stamp();v.setTag(key);v.setScaleType(ImageView.ScaleType.CENTER_CROP);v.setBackgroundColor(faint);
        Bitmap found=images.get(key);v.setImageBitmap(found);
        if(found!=null||thumbs.isShutdown())return;
        thumbs.execute(()->{
            if(!key.equals(v.getTag()))return;
            try{
                Bitmap b=thumbnail(m);
                images.put(key,b);ui.post(()->{if(key.equals(v.getTag()))v.setImageBitmap(b);});
            }catch(Exception ignored){
                if(m.trashed)ui.post(()->{
                    if(key.equals(v.getTag())){
                        v.setImageResource(R.drawable.logo);
                        v.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                    }
                });
            }
        });
    }
    private Bitmap thumbnail(Media m)throws IOException{
        try{return getContentResolver().loadThumbnail(m.uri,new Size(390,390),null);}
        catch(IOException e){
            // Some providers hide trashed files from their thumbnail cache.
            if(!m.trashed||m.video)throw e;
            return Engine.photo(this,m,390);
        }
    }
}
