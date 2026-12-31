package cn.shiguang.gallery;

import android.Manifest;
import android.net.Uri;
import android.os.*;
import android.database.*;
import android.provider.MediaStore;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowEnvironment;
import static org.junit.Assert.*;
import java.util.*;
import java.util.concurrent.*;

/** 只计数，不把本机 Robolectric 的时间当成手机耗时。模拟用户用其他相册批量移除照片。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class RefreshMeasure {
    public static class CountingProvider extends GalleryTest.ChangingProvider {
        int individualReads,trashReads,batches,singleReads;
        boolean singleUnavailable;
        boolean failBatch;
        Set<String> present=new HashSet<>();
        public Cursor query(Uri uri,String[] fields,Bundle args,CancellationSignal signal){
            if(fields.length==13&&uri.getPathSegments().size()==4){
                singleReads++;MatrixCursor c=new MatrixCursor(fields);
                if(!singleUnavailable)c.addRow(new Object[]{4,"new.jpg","folder","image/jpeg",1000,date+1,1000,123,100,100,0,"external_primary","Pictures/folder/"});
                return c;
            }
            if(fields.length==2){
                String selection=args.getString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,"");
                if(!selection.startsWith("_id IN (")){
                    individualReads++;return super.query(uri,fields,args,signal);
                }
                batches++;if(failBatch)throw new SecurityException();
                MatrixCursor c=new MatrixCursor(fields);
                assertEquals(MediaStore.MATCH_INCLUDE,args.getInt(MediaStore.QUERY_ARG_MATCH_PENDING));
                for(String id:args.getStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS))
                    if(present.contains(id))c.addRow(new Object[]{Long.parseLong(id),1000});
                return c;
            }
            if(args.containsKey(MediaStore.QUERY_ARG_MATCH_TRASHED))trashReads++;
            return super.query(uri,fields,args,signal);
        }
    }
    @Test public void onePublishedInsertSkipsFullCollectionUntilAmbiguous()throws Exception{
        Main a=Robolectric.buildActivity(Main.class).setup().get();
        try{
            CountingProvider p=Robolectric.setupContentProvider(CountingProvider.class,"media");
            p.count=1;List<Media> before=Media.list(a);assertEquals(1,p.reads);
            Uri uri=Uri.parse("content://media/external_primary/images/media/4");
            assertTrue(Media.singleChange(uri,android.content.ContentResolver.NOTIFY_INSERT));
            assertFalse(Media.singleChange(uri,android.content.ContentResolver.NOTIFY_DELETE));
            assertFalse(Media.singleChange(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,android.content.ContentResolver.NOTIFY_UPDATE));
            List<Media> after=Media.refresh(a,before,uri);assertEquals(1,p.singleReads);assertEquals(1,p.reads);
            assertEquals(2,after.size());assertEquals("new.jpg",after.get(0).name);assertSame(before.get(0),after.get(1));
            p.singleUnavailable=true;List<Media> reconciled=Media.refresh(a,after,uri);
            assertEquals(2,p.reads);assertEquals(1,reconciled.size());assertEquals(1,before.size());
        }finally{
            if(a.foreground)a.onPause();
            for(ExecutorService pool:Arrays.asList(a.io,a.scan,a.thumbs,a.searchThread)){pool.shutdown();pool.awaitTermination(10,TimeUnit.SECONDS);}
            if(Media.Store.instance!=null){Media.Store.instance.close();Media.Store.instance=null;}
        }
    }
    @Test public void inventoryScale()throws Exception{
        android.content.Context ctx=RuntimeEnvironment.getApplication();
        try{
            for(int count:new int[]{10000,30000,50000}){
                List<Media> old=new ArrayList<>(),current=new ArrayList<>();
                for(int i=0;i<count;i++){
                    Media m=new Media();m.key="id"+i;m.time=count-i;old.add(m);
                    Media n=new Media();n.key=m.key;n.time=m.time;current.add(n);
                }
                long t=System.nanoTime();
                assertSame(old,Media.hydrate(ctx,current,old,false));
                System.out.println("Unchanged metadata reuse: "+count+" / "+count+", JVM ms="+(System.nanoTime()-t)/1000000);
                Media added=new Media();added.key="new";added.time=count+1;added.meta.put("tags","新增");Media.Store.get(ctx).save(added);
                Media fresh=new Media();fresh.key=added.key;fresh.time=added.time;current.add(fresh);
                List<Media> merged=Media.hydrate(ctx,current,old,false);
                assertEquals("新增",merged.get(0).tags());assertSame(old.get(count-1).meta,merged.get(count).meta);
            }
        }finally{if(Media.Store.instance!=null){Media.Store.instance.close();Media.Store.instance=null;}}
    }
    @Test public void countReadsForMissingRecords() throws Exception {
        Main a=Robolectric.buildActivity(Main.class).setup().get();
        try{
            Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO);
            ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED);
            CountingProvider p=Robolectric.setupContentProvider(CountingProvider.class,"media");
            p.count=1000;List<Media> before=Media.list(a);assertEquals(1000,before.size());
            assertTrue(a.db.analysisKeys().isEmpty());a.trashIndex.libraryChanged(before);
            p.count=0;List<Media> after=Media.list(a);assertTrue(after.isEmpty());a.trashIndex.libraryChanged(after);
            System.out.println("External removal: previous="+before.size()+", current="+after.size()+", indexed=0, trashCollectionQueries="+p.trashReads+", individualRecordQueries="+p.individualReads);
            assertEquals(0,p.individualReads);assertEquals(0,p.trashReads);
            for(Media m:before)a.db.mark(m,"visual");
            p.present.add("7");p.failBatch=true;a.trashIndex.libraryChanged(after);assertEquals(1000,a.db.analysisKeys().size());
            p.batches=0;p.failBatch=false;a.trashIndex.libraryChanged(after);
            // 分类集合 4 批 + MediaStore.Files 兜底复核 4 批（防部分 ROM 隐藏回收站项）。
            assertEquals(8,p.batches);assertEquals(0,p.individualReads);assertEquals(1,a.db.analysisKeys().size());
            System.out.println("Indexed removal: batches="+p.batches+", retained="+a.db.analysisKeys().size());
            p.present.clear();a.trashIndex.libraryChanged(after);assertTrue(a.db.analysisKeys().isEmpty());
            p.individualReads=0;p.trashReads=0;a.trashIndex.libraryChanged(after);
            System.out.println("Next unchanged refresh: trashCollectionQueries="+p.trashReads+", individualRecordQueries="+p.individualReads);
        }finally{
            if(a.foreground)a.onPause();
            for(ExecutorService pool:Arrays.asList(a.io,a.scan,a.thumbs,a.searchThread)){pool.shutdown();pool.awaitTermination(10,TimeUnit.SECONDS);}
            if(Media.Store.instance!=null){Media.Store.instance.close();Media.Store.instance=null;}
        }
    }
}
