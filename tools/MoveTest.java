package cn.shiguang.gallery;

import android.Manifest;
import android.content.*;
import android.database.*;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import com.google.zxing.RGBLuminanceSource;
import java.io.*;
import java.math.BigInteger;
import java.net.*;
import java.nio.file.Files;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import javax.security.auth.x500.X500Principal;
import org.bouncycastle.x509.X509V3CertificateGenerator;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w363dp-h800dp-420dpi")
public class MoveTest {
    static final class Entry {
        long id;File file;String name,mime,path;boolean pending;
        Entry(long id,File file,String name,String mime,String path){this.id=id;this.file=file;this.name=name;this.mime=mime;this.path=path;}
    }
    public static final class Store extends GalleryTest.GalleryProvider {
        final Map<Long,Entry> entries=new ConcurrentHashMap<>();long next=100;boolean breakWrite,unavailable;
        volatile Thread sender;
        boolean visible(long id){return sender==null||(Thread.currentThread()==sender)==(id<100);}
        public Uri insert(Uri uri,ContentValues v){
            assertEquals(Integer.valueOf(1),v.getAsInteger("is_pending"));long id=next++;
            Entry e=new Entry(id,new File(getContext().getFilesDir(),"new-"+id),v.getAsString("_display_name"),v.getAsString("mime_type"),v.getAsString("relative_path"));
            e.pending=true;entries.put(id,e);return ContentUris.withAppendedId(uri,id);
        }
        public int update(Uri uri,ContentValues v,String where,String[] args){
            Entry e=entries.get(ContentUris.parseId(uri));assertTrue(e.pending);assertTrue(e.file.length()>0);
            assertEquals(Integer.valueOf(0),v.getAsInteger("is_pending"));e.pending=false;return 1;
        }
        public int delete(Uri uri,String s,String[] args){Entry e=entries.remove(ContentUris.parseId(uri));assertTrue(e.pending);e.file.delete();return 1;}
        public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
            Entry e=entries.get(ContentUris.parseId(uri));if(e==null)throw new FileNotFoundException();
            if(!mode.equals("r"))assertTrue("不能覆盖已有文件",e.pending);
            if(mode.equals("r")&&e.pending&&breakWrite)throw new FileNotFoundException();
            return ParcelFileDescriptor.open(e.file,ParcelFileDescriptor.parseMode(mode));
        }
        public Cursor query(Uri uri,String[] fields,String filter,String[] args,String order){
            MatrixCursor c=new MatrixCursor(fields);Entry e=entries.get(ContentUris.parseId(uri));
            if(e!=null)c.addRow(new Object[]{e.id,1000+e.id,e.name,e.mime,e.file.length(),e.pending?1:0,0});return c;
        }
        public Cursor query(Uri uri,String[] fields,Bundle args,CancellationSignal signal){
            if(fields.length==7)return query(uri,fields,null,null,null);
            if(unavailable&&uri.toString().contains("/video/"))return null;
            MatrixCursor c=new MatrixCursor(fields);if(fields.length!=13)return c;
            for(Entry e:entries.values()){
                if(!visible(e.id)||e.pending||uri.toString().contains("/video/")!=e.mime.startsWith("video/"))continue;
                if(uri.getPathSegments().size()==4&&ContentUris.parseId(uri)!=e.id)continue;
                c.addRow(new Object[]{e.id,e.name,"Camera",e.mime,e.file.length(),null,1000+e.id,100+e.id,100,80,0,"external_primary",e.path});
            }return c;
        }
    }
    Main a;Store store;byte[] photo;final MoveTransfer.Status silent=(t,n,d)->{};
    @Before public void setup()throws Exception{
        a=Robolectric.buildActivity(Main.class).create().get();a.loaded=true;
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO,Manifest.permission.ACCESS_MEDIA_LOCATION);
        store=Robolectric.setupContentProvider(Store.class,"media");photo=Files.readAllBytes(new File(System.getProperty("sample")).toPath());
    }
    @After public void finish()throws Exception{
        for(ExecutorService pool:Arrays.asList(a.io,a.scan,a.thumbs,a.searchThread)){pool.shutdown();pool.awaitTermination(5,TimeUnit.SECONDS);}
        a.db.close();Media.Store.instance=null;
    }
    Media add(long id,String name,byte[] data)throws Exception{
        File file=new File(a.getFilesDir(),"entry-"+id);Files.write(file.toPath(),data);
        store.entries.put(id,new Entry(id,file,name,name.endsWith(".mp4")?"video/mp4":"image/jpeg","DCIM/Camera/"));
        for(Media m:Media.forMove(a))if(ContentUris.parseId(m.uri)==id)return m;throw new AssertionError();
    }
    byte[] archive(boolean ai)throws Exception{
        ByteArrayOutputStream out=new ByteArrayOutputStream();new MoveTransfer(a,silent).send(new DataOutputStream(out),null,ai);return out.toByteArray();
    }
    DataInputStream read(byte[] data){return new DataInputStream(new ByteArrayInputStream(data));}
    MoveBook.Result restore(byte[] data)throws Exception{return new MoveTransfer(a,silent).receive(read(data),null,text->{});}
    void switchPhone(){
        store.entries.clear();a.p.edit().clear().commit();Updates.prefs(a).edit().clear().commit();
        for(String t:new String[]{"info","edit_history","feedback","done","features","move_dates","move_files"})a.db.getWritableDatabase().delete(t,null,null);
        a.db.recheckIndexes();
    }
    @Test public void allEditsIndexesHistoryAndDatesFollowNewIdsAndRemainUndoable()throws Exception{
        Media m=add(1,"image.jpg",photo);byte[] video=new byte[290123];new Random(22).nextBytes(video);add(2,"trip.mp4",video);
        JSONObject local=new JSONObject().put("date",1577808000000L).put("tags","旅途 上海").put("place","上海").put("gps","31,121").put("title","外滩")
                .put("note","夜景").put("author","小王").put("people","小林").put("model","相机").put("stars","5");
        EditHistory h=new EditHistory(a,"首次编辑");h.local(m,local);
        String face="person:"+android.util.Base64.encodeToString(new byte[128],2);
        a.p.edit().putBoolean("fav:"+m.key,true).putStringSet("album:旅游",Collections.singleton(m.key)).putStringSet("album:空",Collections.emptySet())
                .putString("history","[\"夜景\"]").putBoolean("historyOn",true).putString(face,"小林").putInt("span",4).putBoolean("motionMute",true)
                .putString("tagGroup:上海","城市").putInt("tagColor:上海",Tags.shades[0]).putBoolean("enableocr",true).putString("tagRecent","上海")
                .putString("smart:旅途",new SmartAlbums.Rule(1,2,2,1,0,false,false).encode().toString()).putBoolean("indexRunning",true).commit();
        a.db.vote("夜景",m,-1);byte[] v=new byte[512];v[5]=53;a.db.add(m,"visual",0,v,null);a.db.mark(m,"visual");
        a.db.add(m,"ocr",0,null,"外滩");a.db.mark(m,"ocr");a.db.mark(m,"voice");a.db.add(m,"face",0,new byte[128],"abc");a.db.mark(m,"face");
        byte[] data=archive(true);new MoveTransfer(a,silent).verifyArchive(read(data));switchPhone();
        MoveBook.Result result=restore(data);assertTrue(result.message(),result.complete());assertEquals(2,result.copied);
        List<Media> all=Media.forMove(a);Media moved=all.stream().filter(x->!x.video).findFirst().get();
        assertNotEquals(m.key,moved.key);assertEquals(m.added,moved.added);assertTrue(EditHistory.same(local,Metadata.localChanges(moved)));
        for(Media item:all)assertArrayEquals(item.video?video:photo,Files.readAllBytes(store.entries.get(ContentUris.parseId(item.uri)).file.toPath()));
        assertTrue(a.fav(moved));assertEquals(Collections.singleton(moved.key),a.p.getStringSet("album:旅游",null));assertTrue(a.p.contains("album:空"));
        assertEquals("小林",a.p.getString(face,null));assertTrue(a.p.contains("smart:旅途"));assertEquals(4,a.p.getInt("span",3));assertFalse(a.p.contains("indexRunning"));
        assertEquals(Arrays.asList("夜景"),new SearchShortcuts(a).history());assertArrayEquals(v,a.db.first(moved,"visual"));
        assertEquals(moved.stamp(),a.db.done("voice").get(moved.key));assertEquals(Integer.valueOf(-1),a.db.votes("夜景",Collections.singletonMap(moved.key,moved)).get(moved));
        assertEquals(2,restore(data).reused);assertEquals(2,store.entries.size());assertEquals(1,EditHistory.groups(a).size());
        assertEquals(1,EditHistory.undo(a,h.batch,Media.forMove(a)));assertEquals(0,Metadata.localChanges(Media.forMove(a).stream().filter(x->!x.video).findFirst().get()).length());
    }
    @Test public void identicalCopiesRetainSeparateAlbumsAndEdits()throws Exception{
        Media x=add(1,"a.jpg",photo),y=add(2,"b.jpg",photo);new EditHistory(a,"标签").local(x,new JSONObject().put("tags","甲"));
        new EditHistory(a,"标签").local(y,new JSONObject().put("tags","乙"));a.p.edit().putBoolean("fav:"+x.key,true).commit();
        byte[] data=archive(false);switchPhone();add(3,"a.jpg",photo);MoveBook.Result r=restore(data);assertEquals(1,r.copied);assertEquals(1,r.reused);
        for(Media m:Media.forMove(a)){assertEquals(m.name,m.name.equals("a.jpg")?"甲":"乙",m.tags());assertEquals(m.name.equals("a.jpg"),a.fav(m));}
        assertEquals(2,restore(data).reused);assertEquals(2,store.entries.size());
    }
    @Test public void conflictAndChangedNameNeverOverwriteLocalEditsOrOriginal()throws Exception{
        Media x=add(1,"a.jpg",photo);new EditHistory(a,"旧").local(x,new JSONObject().put("tags","甲").put("place","上海"));
        byte[] data=archive(false);switchPhone();Media y=add(8,"renamed.jpg",photo);new EditHistory(a,"新").local(y,new JSONObject().put("tags","乙"));
        MoveBook.Result r=restore(data);assertTrue(r.complete());assertEquals(1,r.separate);assertEquals(1,r.copied);
        Media target=Media.forMove(a).stream().filter(m->!m.key.equals(y.key)).findFirst().get();
        assertEquals("甲",target.tags());assertEquals("上海",target.place());assertEquals(x.date(),target.date());
        assertEquals("乙",Media.forMove(a).stream().filter(m->m.key.equals(y.key)).findFirst().get().tags());
        assertEquals(1,restore(data).reused);assertEquals(2,store.entries.size());
        assertArrayEquals(photo,Files.readAllBytes(store.entries.get(8L).file.toPath()));
    }
    @Test public void archiveDamageAndFailedReadbackDoNotCommitEditsOrPublishBadData()throws Exception{
        Media m=add(1,"image.jpg",photo);a.p.edit().putBoolean("fav:"+m.key,true).commit();byte[] data=archive(false);switchPhone();
        byte[] bad=data.clone();bad[20]^=1;final byte[] header=bad;assertThrows(IOException.class,()->restore(header));assertTrue(store.entries.isEmpty());
        bad=data.clone();bad[bad.length-9]^=1;final byte[] damaged=bad;assertThrows(IOException.class,()->restore(damaged));assertTrue(store.entries.isEmpty());
        store.breakWrite=true;assertThrows(IOException.class,()->restore(data));assertTrue(store.entries.isEmpty());store.breakWrite=false;
        assertThrows(IOException.class,()->restore(Arrays.copyOf(data,data.length-1)));assertEquals(1,store.entries.size());assertFalse(a.fav(Media.forMove(a).get(0)));
        assertEquals(1,restore(data).reused);assertTrue(a.fav(Media.forMove(a).get(0)));
    }
    @Test public void cancelBeforeWritesAndResumeHalfFile()throws Exception{
        add(1,"a.jpg",photo);byte[] data=archive(false);switchPhone();
        assertThrows(IOException.class,()->new MoveTransfer(a,silent).receive(read(data),null,x->{throw new IOException("取消");}));assertTrue(store.entries.isEmpty());
        int n=photo.length/2;assertThrows(IOException.class,()->restore(Arrays.copyOf(data,data.length-8-n)));assertTrue(store.entries.isEmpty());
        ByteArrayOutputStream requests=new ByteArrayOutputStream();ByteArrayOutputStream wire=new ByteArrayOutputStream();
        wire.write(data,0,data.length-photo.length-8);wire.write(data,data.length-n-8,n+8);
        new MoveTransfer(a,silent).receive(read(wire.toByteArray()),new DataOutputStream(requests),x->{});
        assertEquals(photo.length-n,read(requests.toByteArray()).readLong());assertArrayEquals(photo,Files.readAllBytes(store.entries.get(100L).file.toPath()));
    }
    @Test public void sourceRulesAndSavedDatePersistAcrossFolderFallbackAndSecondMove()throws Exception{
        add(1,"a.jpg",photo);store.entries.get(1L).path="Android/media/com.tencent.mm/WeChat/";
        for(int i=0;i<2;i++){
            byte[] data=archive(false);switchPhone();restore(data);Media m=Media.forMove(a).get(0);
            assertEquals("DCIM/拾光迁移/",m.relativePath);assertTrue(SmartAlbums.wechat(m));assertEquals(1001000L,m.date());assertTrue(m.missingTime());
        }
    }
    @Test public void changedDuringTransferPreventsRecordMerge()throws Exception{
        Media m=add(1,"a.jpg",photo);a.p.edit().putBoolean("fav:"+m.key,true).commit();byte[] data=archive(false);switchPhone();add(2,"a.jpg",photo);
        assertThrows(IOException.class,()->new MoveTransfer(a,silent).receive(read(data),null,text->{
            byte[] replaced=photo.clone();replaced[0]^=1;Files.write(store.entries.get(2L).file.toPath(),replaced);
        }));assertFalse(a.fav(Media.forMove(a).get(0)));
    }
    @Test public void incompleteAccessAndMissingCollectionsAreNotSuccess()throws Exception{
        store.unavailable=true;assertThrows(IllegalStateException.class,()->archive(true));store.unavailable=false;
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.READ_MEDIA_VIDEO);assertThrows(IOException.class,()->archive(true));
    }
    @Test public void excludesStaleFeaturesAndUnrelatedSettingsAndReportsMissingReferences()throws Exception{
        Media x=add(1,"a.jpg",photo);x.version++;a.db.mark(x,"visual");a.db.vote("天空",x,1);
        a.p.edit().putStringSet("album:失效",Collections.singleton("gone")).putString("lastIndex","old").putBoolean("indexRunning",true).commit();
        byte[] data=archive(true);switchPhone();MoveBook.Result result=restore(data);assertEquals(1,result.excluded);assertFalse(result.complete());
        assertTrue(a.db.done("visual").isEmpty());assertTrue(a.db.analysisKeys().isEmpty());assertFalse(a.p.contains("lastIndex"));
    }
    @Test public void qrRoundTripAndLocalOnlyTickets()throws Exception{
        String code="SGMOVE1|192.168.10.2|45001|"+MoveTransfer.digest(photo)+"|"+MoveTransfer.digest(new byte[10]);
        Bitmap b=MoveQr.encode(code);int w=b.getWidth();int[] p=new int[w*w];b.getPixels(p,0,w,0,0,w,w);
        assertEquals(code,MoveQr.decode(new RGBLuminanceSource(w,w,p)));b.recycle();
        for(String invalid:new String[]{"https://example.org",code.replace("192.168.10.2","8.8.8.8"),code.replace("45001","88888"),code+"|more"})
            assertThrows(IOException.class,()->new MoveLink.Ticket(invalid));
    }
    @SuppressWarnings("deprecation")
    @Test public void encryptedLoopbackRequiresBothConfirmationsAndReturnsVerifiedReceipt()throws Exception{
        add(1,"photo.jpg",photo);KeyPairGenerator g=KeyPairGenerator.getInstance("EC");g.initialize(256);KeyPair pair=g.generateKeyPair();
        X509V3CertificateGenerator cert=new X509V3CertificateGenerator();X500Principal name=new X500Principal("CN=ShiGuang Test");
        cert.setSubjectDN(name);cert.setIssuerDN(name);cert.setSerialNumber(BigInteger.ONE);cert.setPublicKey(pair.getPublic());
        cert.setNotBefore(new Date(System.currentTimeMillis()-10000));cert.setNotAfter(new Date(System.currentTimeMillis()+100000));cert.setSignatureAlgorithm("SHA256withECDSA");
        X509Certificate leaf=cert.generate(pair.getPrivate());SSLContext server=MoveLink.serverContext(pair.getPrivate(),leaf);
        try(SSLServerSocket listener=(SSLServerSocket)server.getServerSocketFactory().createServerSocket(0,1,InetAddress.getLoopbackAddress())){
            MoveLink.Ticket t=new MoveLink.Ticket(MoveLink.invite(InetAddress.getByName("192.168.0.2"),listener.getLocalPort(),leaf));
            List<String> steps=Collections.synchronizedList(new ArrayList<>());
            Future<String> old=a.io.submit(()->{store.sender=Thread.currentThread();try(SSLSocket s=(SSLSocket)listener.accept()){
                s.setSoTimeout(10000);s.startHandshake();return MoveLink.send(s,t,new MoveTransfer(a,silent),true,steps::add);
            }});
            try(SSLSocket s=(SSLSocket)MoveLink.clientContext(t.pin).getSocketFactory().createSocket(InetAddress.getLoopbackAddress(),t.port)){
                s.setSoTimeout(10000);s.startHandshake();assertEquals(1,MoveLink.receive(s,t,new MoveTransfer(a,silent),steps::add).copied);
            }
            assertTrue(old.get(10,TimeUnit.SECONDS).contains("新机已完成核对"));assertEquals(2,steps.size());assertTrue(steps.get(0).contains("核对"));
            assertArrayEquals(photo,Files.readAllBytes(store.entries.get(100L).file.toPath()));
        }
    }
    @Test public void entryPageOpensWithoutCameraAndLeavesNoRunningJob(){
        org.robolectric.android.controller.ActivityController<MoveActivity> screen=Robolectric.buildActivity(MoveActivity.class).create().start().resume();
        assertNotNull(screen.get().root);assertFalse(MoveActivity.running);screen.pause().stop().destroy();
    }
}
