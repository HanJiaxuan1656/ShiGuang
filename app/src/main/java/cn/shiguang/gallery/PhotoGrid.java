package cn.shiguang.gallery;

import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.*;

/** The grid owns a long-press gesture even when the adapter replaces the pressed tile. */
final class PhotoGrid extends ListView {
    private final Main a;
    private final Set<Media> before=new LinkedHashSet<>();
    private int anchor=-1,last=-1,pointer=-1,edge;
    private float x,y;
    private boolean cancelChild;
    private final Paint marker=new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean drawMarker;
    private View topButton,bottomButton,edgePanel;
    private final Runnable hideMarker=()->{drawMarker=false;invalidate();};

    PhotoGrid(Main activity){
        super(activity);a=activity;
        setFastScrollEnabled(false);setVerticalScrollBarEnabled(false);
        marker.setColor(a.accent);marker.setAlpha(185);
        setOnScrollListener(new OnScrollListener(){
            int first=-1,top;
            boolean scrolling;
            public void onScrollStateChanged(AbsListView v,int state){scrolling=state!=SCROLL_STATE_IDLE;}
            public void onScroll(AbsListView v,int index,int count,int total){
                updateEdges();
                if(count==0)return;
                int next=v.getChildAt(0).getTop();
                if(first>=0&&(scrolling||edge!=0)&&(first!=index||top!=next)){
                    drawMarker=index>first||index==first&&next<top;
                    removeCallbacks(hideMarker);
                    if(drawMarker)postDelayed(hideMarker,600);
                    invalidate();
                }
                first=index;top=next;
            }
        });
    }
    void addEdgeButtons(FrameLayout host){
        LinearLayout panel=a.col();panel.setGravity(Gravity.CENTER_HORIZONTAL);
        android.graphics.drawable.GradientDrawable bg=a.bg((a.surface&0x00ffffff)|0xd9000000,22);
        bg.setStroke(Math.max(1,a.dp(.5f)),a.line);panel.setBackground(bg);panel.setElevation(a.dp(2));
        topButton=a.icon("top","回到顶部",a.accent,()->jumpToEdge(false));
        bottomButton=a.icon("bottom","滑到底部",a.accent,()->jumpToEdge(true));
        panel.addView(topButton,a.dp(44),a.dp(44));
        View divider=new View(a);divider.setBackgroundColor(a.line);panel.addView(divider,a.dp(21),Math.max(1,a.dp(.5f)));
        panel.addView(bottomButton,a.dp(44),a.dp(44));
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT,Gravity.END|Gravity.CENTER_VERTICAL);
        lp.setMargins(0,0,a.dp(10),0);
        edgePanel=panel;host.addView(panel,lp);
        updateEdges();
    }
    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
        // 回收站进出多选时底栏改变网格高度，ListView 可能把半露的首行重新对齐。
        int first=getFirstVisiblePosition();
        boolean keepTop=changed&&a.inTrash&&getChildCount()>0;
        int oldTop=keepTop?getChildAt(0).getTop():0;
        super.onLayout(changed,left,top,right,bottom);
        if(keepTop){
            View row=getChildAt(first-getFirstVisiblePosition());
            if(row!=null&&row.getTop()!=oldTop)scrollListBy(row.getTop()-oldTop);
        }
        // 首次绑定适配器时尚无子行；筛选重建和 setSelectionFromTop 也可能只触发布局。
        updateEdges();
    }
    private void updateEdges(){
        if(topButton==null)return;
        boolean up=canScrollList(-1),down=canScrollList(1);
        setAvailable(topButton,up);setAvailable(bottomButton,down);
        if(edgePanel!=null)edgePanel.setVisibility(up||down?VISIBLE:INVISIBLE);
    }
    private void setAvailable(View button,boolean available){
        button.setEnabled(available);button.setAlpha(available?1f:.32f);
    }
    private void jumpToEdge(boolean bottom){
        if(a.grid!=this||getCount()==0||selecting())return;
        // 直接按适配器行跳转，几万张照片也不逐行滚动。横屏下最后一行可能比视口还高。
        a.scrollRow=bottom?getCount()-1:0;
        a.scrollY=bottom?Math.min(0,getHeight()-getListPaddingTop()-getListPaddingBottom()-getWidth()/a.span):0;
        setSelectionFromTop(a.scrollRow,a.scrollY);
    }
    @Override protected void dispatchDraw(Canvas canvas){
        super.dispatchDraw(canvas);
        if(!drawMarker)return;
        int range=computeVerticalScrollRange()-computeVerticalScrollExtent();
        if(range<=0)return;
        float portion=Math.max(0,Math.min(1,computeVerticalScrollOffset()/(float)range));
        int height=a.dp(38),right=getWidth()-a.dp(3);
        float start=a.dp(5)+portion*(getHeight()-height-a.dp(10));
        canvas.drawRoundRect(right-a.dp(5),start,right,start+height,a.dp(3),a.dp(3),marker);
    }
    boolean selecting(){return anchor>=0;}
    void beginSelection(int index){
        if(a.grid!=this||index<0||index>=a.shown.size())return;
        if(pointer==-1){a.toggle(a.shown.get(index));return;} // Accessibility long click.
        before.addAll(a.selected);anchor=index;cancelChild=true;
        selectThrough(index);
    }
    private void selectThrough(int index){
        if(a.grid!=this||last==index)return;
        last=index;
        a.selected.clear();a.selected.addAll(before);
        List<Media> range=a.shown.subList(Math.min(anchor,index),Math.max(anchor,index)+1);
        if(before.contains(a.shown.get(anchor)))a.selected.removeAll(range);
        else a.selected.addAll(range);
        a.refreshSelection();
    }
    private void selectAtFinger(){
        int row=pointToPosition((int)x,(int)Math.max(0,Math.min(y,getHeight()-1)));
        View child=getChildAt(row-getFirstVisiblePosition());
        if(!(child instanceof LinearLayout))return;
        LinearLayout tiles=(LinearLayout)child;
        float lx=x-tiles.getLeft();
        for(int i=0;i<tiles.getChildCount();i++){
            View tile=tiles.getChildAt(i);
            if(tile.getTag() instanceof Integer&&lx>=tile.getLeft()&&lx<tile.getRight()){
                selectThrough((Integer)tile.getTag());return;
            }
        }
    }
    private final Runnable scrollEdge=new Runnable(){
        public void run(){
            if(a.grid!=PhotoGrid.this||anchor<0||edge==0||!canScrollList(edge))return;
            scrollListBy(edge*a.dp(7));selectAtFinger();postOnAnimation(this);
        }
    };
    private void finishGesture(){
        removeCallbacks(scrollEdge);edge=0;anchor=last=pointer=-1;before.clear();cancelChild=false;
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            finishGesture();pointer=event.getPointerId(0);
        }
        boolean end=action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_UP;
        if(anchor<0){
            boolean handled=super.dispatchTouchEvent(event);
            if(end)finishGesture();
            return handled;
        }
        if(cancelChild){
            MotionEvent cancel=MotionEvent.obtain(event);cancel.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel);cancel.recycle();cancelChild=false;
        }
        int index=event.findPointerIndex(pointer);
        if(index<0||action==MotionEvent.ACTION_CANCEL||
                action==MotionEvent.ACTION_POINTER_UP&&index==event.getActionIndex()){
            finishGesture();return true;
        }
        x=event.getX(index);y=event.getY(index);
        selectAtFinger();
        if(end)finishGesture();
        else{
            int direction=y<a.dp(38)?-1:y>getHeight()-a.dp(38)?1:0;
            if(direction!=edge){
                edge=direction;removeCallbacks(scrollEdge);
                if(edge!=0)postOnAnimation(scrollEdge);
            }
        }
        return true;
    }
    @Override protected void onDetachedFromWindow(){
        finishGesture();removeCallbacks(hideMarker);super.onDetachedFromWindow();
    }
}
