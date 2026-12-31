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
        final Map<Long,Entry> entries=new ConcurrentHashMap<>();long next=100;boolean breakWrite,unavailable,lateError;
        volatile Thread sender;
        boolean visible(long id){return sender==null||(Thread.currentThread()==sender)==(id<100);}
        public Uri insert(Uri uri,ContentValues v){
            assertEquals(Integer.valueOf(1),v.getAsInteger("is_pending"));long id=next++;
            Entry e=new Entry(id,new File(getContext().getFilesDir(),"new-"+id),v.getAsString("_display_name"),v.getAsString("mime_type"),v.getAsString("relative_path"));
            e.pending=true;entries.put(id,e);return ContentUris.withAppendedId(uri,id);
        }
        public int update(Uri uri,ContentValues v,String where,String[] args){
            Entry e=entries.get(ContentUris.parseId(uri));assertTrue(e.pending);assertTrue(e.file.length()>0);
            assertEquals(Integer.valueOf(0),v.getAsInteger("is_pending"));e.pending=false;if(lateError)throw new IllegalStateException("发布成功但提供程序未返回");return 1;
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
            if(e!=null)c.addRow(Arrays.copyOf(new Object[]{e.id,1000+e.id,e.name,e.mime,e.file.length(),e.pending?1:0,0},fields.length));return c;
        }
        public Cursor query(Uri uri,String[] fields,Bundle args,CancellationSignal signal){
            if(fields.length==6||fields.length==7)return query(uri,fields,null,null,null);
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
        for(String t:new String[]{"info","edit_history","feedback","done","features","move_dates","move_files","move_targets","move_merged","move_seen"})a.db.getWritableDatabase().delete(t,null,null);
        a.db.recheckIndexes();
    }
    @Test public void disabledSearchHistoryIsNotSentToAnotherPhone()throws Exception{
        add(1,"image.jpg",photo);
        a.p.edit().putBoolean("historyOn",false).putString("history","[\"不应迁移的查询\"]").commit();
        byte[] data=archive(false);
        assertFalse(new String(data,java.nio.charset.StandardCharsets.UTF_8).contains("不应迁移的查询"));
        switchPhone();restore(data);assertFalse(a.p.contains("history"));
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
    private X509Certificate leaf;
    @SuppressWarnings("deprecation")
    private SSLServerSocket listener()throws Exception{
        KeyPairGenerator g=KeyPairGenerator.getInstance("EC");g.initialize(256);KeyPair pair=g.generateKeyPair();
        X509V3CertificateGenerator cert=new X509V3CertificateGenerator();X500Principal name=new X500Principal("CN=ShiGuang Test");
        cert.setSubjectDN(name);cert.setIssuerDN(name);cert.setSerialNumber(BigInteger.ONE);cert.setPublicKey(pair.getPublic());
        cert.setNotBefore(new Date(System.currentTimeMillis()-10000));cert.setNotAfter(new Date(System.currentTimeMillis()+100000));cert.setSignatureAlgorithm("SHA256withECDSA");
        leaf=cert.generate(pair.getPrivate());SSLContext server=MoveLink.serverContext(pair.getPrivate(),leaf);
        return (SSLServerSocket)server.getServerSocketFactory().createServerSocket(0,1,InetAddress.getLoopbackAddress());
    }
    @Test public void encryptedLoopbackRequiresBothConfirmationsAndReturnsVerifiedReceipt()throws Exception{
        add(1,"photo.jpg",photo);
        try(SSLServerSocket listener=listener()){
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
    @Test public void retryAfterLostAckDoesNotReapplyUndoOrDeletedMemberships()throws Exception{
        Media x=add(1,"x.jpg",photo);EditHistory h=new EditHistory(a,"原机修改");h.local(x,new JSONObject().put("tags","旧标签"));
        a.p.edit().putBoolean("fav:"+x.key,true).putStringSet("album:周末",Collections.singleton(x.key)).putString("tagGroup:旧标签","之前").commit();
        a.db.vote("周末",x,1);byte[] data=archive(false);switchPhone();restore(data);
        Media y=Media.forMove(a).get(0);assertEquals(1,EditHistory.undo(a,h.batch,Media.forMove(a)));
        a.p.edit().putBoolean("fav:"+y.key,false).remove("album:周末").remove("tagGroup:旧标签").commit();a.db.resetVotes("周末");
        assertEquals(0,restore(data).copied);assertEquals(1,store.entries.size());
        assertEquals(0,Metadata.localChanges(Media.forMove(a).get(0)).length());assertFalse(a.fav(y));
        assertFalse(a.p.contains("album:周末"));assertFalse(a.p.contains("tagGroup:旧标签"));
        assertTrue(a.db.votes("周末",Collections.singletonMap(y.key,y)).isEmpty());
    }
    @Test public void retryAfterNewEditsDoesNotCloneAnAlreadyMigratedFile()throws Exception{
        Media x=add(1,"x.jpg",photo);new EditHistory(a,"旧机").local(x,new JSONObject().put("date",1484444444444L));
        byte[] data=archive(false);switchPhone();restore(data);Media y=Media.forMove(a).get(0);
        new EditHistory(a,"新机").local(y,new JSONObject().put("tags","新机标签"));
        for(int i=0;i<2;i++)assertEquals(0,restore(data).copied);
        assertEquals(1,store.entries.size());assertEquals("新机标签",Media.forMove(a).get(0).tags());assertEquals(2,EditHistory.groups(a).size());
    }
    @Test public void reusedItemMustNotAcquireFieldsIfReeditedDuringConfirmation()throws Exception{
        Media x=add(1,"x.jpg",photo);new EditHistory(a,"旧机").local(x,new JSONObject().put("place","北京"));
        byte[] data=archive(false);switchPhone();Media y=add(2,"x.jpg",photo);
        assertThrows(IOException.class,()->new MoveTransfer(a,silent).receive(read(data),null,t->new EditHistory(a,"刚刚编辑").local(y,new JSONObject().put("tags","新机"))));
        Media m=Media.forMove(a).get(0);assertEquals("新机",m.tags());assertEquals("",m.place());
    }
    @Test public void publishedBeforeProviderErrorIsNeverDeletedAndRetryFindsCorrectTwin()throws Exception{
        Media x=add(1,"x.jpg",photo);new EditHistory(a,"旧机").local(x,new JSONObject().put("tags","第一次"));
        byte[] data=archive(false);switchPhone();store.lateError=true;
        assertThrows(Exception.class,()->restore(data));assertEquals(1,store.entries.size());assertFalse(store.entries.get(100L).pending);
        store.lateError=false;add(9,"x.jpg",photo);assertEquals(0,restore(data).copied);
        for(Media m:Media.forMove(a))assertEquals(ContentUris.parseId(m.uri)==100?"第一次":"",m.tags());
    }
    @Test public void noSuccessWhenReusedSourceChangedWithoutLengthOrTimestampChange()throws Exception{
        add(1,"x.jpg",photo);ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream offsets=new DataOutputStream(bytes)){offsets.writeLong(photo.length);}
        MoveTransfer task=new MoveTransfer(a,(t,n,total)->{
            if(t.startsWith("发送整理清单"))try{byte[] changed=photo.clone();changed[0]^=3;Files.write(store.entries.get(1L).file.toPath(),changed);}catch(Exception e){throw new AssertionError(e);}
        });
        assertThrows(IOException.class,()->task.send(new DataOutputStream(new ByteArrayOutputStream()),read(bytes.toByteArray()),false));
    }
    @Test public void noSuccessWhenSourceCollectionChangesDuringSend()throws Exception{
        Media x=add(1,"x.jpg",photo);MoveTransfer task=new MoveTransfer(a,(t,n,total)->{
            if(t.startsWith("写入备份"))a.p.edit().putBoolean("fav:"+x.key,true).commit();
        });
        assertThrows(IOException.class,()->task.send(new DataOutputStream(new ByteArrayOutputStream()),null,false));
    }
    @Test public void alternateBackupVersionsReuseTheRightEditedTwin()throws Exception{
        Media x=add(1,"x.jpg",photo);new EditHistory(a,"旧机 A").local(x,new JSONObject().put("tags","版本A"));byte[] a1=archive(false);
        new EditHistory(a,"旧机 B").local(x,new JSONObject().put("tags","版本B"));byte[] a2=archive(false);switchPhone();
        restore(a1);restore(a2);for(byte[] data:new byte[][]{a1,a2,a1,a2})assertEquals(0,restore(data).copied);
        assertEquals(2,store.entries.size());Set<String> tags=new HashSet<>();for(Media m:Media.forMove(a))tags.add(m.tags());
        assertEquals(new HashSet<>(Arrays.asList("版本A","版本B")),tags);
    }
    @Test public void newIndexOnReceiverSurvivesReplayingOlderBackup()throws Exception{
        Media x=add(1,"x.jpg",photo);a.db.add(x,"ocr",0,null,"旧文字");a.db.mark(x,"ocr");byte[] data=archive(true);
        switchPhone();restore(data);Media dst=Media.forMove(a).get(0);a.db.begin(dst,"ocr");a.db.add(dst,"ocr",0,null,"新文字");a.db.mark(dst,"ocr");
        restore(data);try(Cursor cur=a.db.rows("ocr")){assertTrue(cur.moveToFirst());assertEquals("新文字",cur.getString(3));}
    }
    @Test public void offlineDocumentRejectsOverwriteAndTruncationBeforeCreatingPhotos()throws Exception{
        Media m=add(1,"first.jpg",photo);add(2,"second.jpg",photo);
        new EditHistory(a,"日期").local(m,new JSONObject().put("date",1234567890L));
        OrganizerTest.Documents docs=Robolectric.setupContentProvider(OrganizerTest.Documents.class,"move-docs");
        docs.file=File.createTempFile("archive-", ".sgmove",a.getFilesDir());Uri uri=Uri.parse("content://move-docs/backup");
        MoveBook exported=new MoveTransfer(a,silent).export(uri,true);assertEquals(2,exported.items.size());
        byte[] original=Files.readAllBytes(docs.file.toPath());assertTrue(original.length>2*photo.length);
        assertThrows(IOException.class,()->new MoveTransfer(a,silent).export(uri,true));assertArrayEquals(original,Files.readAllBytes(docs.file.toPath()));
        switchPhone();Files.write(docs.file.toPath(),Arrays.copyOf(original,original.length-1));
        assertThrows(IOException.class,()->new MoveTransfer(a,silent).restore(uri,t->fail("不完整的归档不应进入确认")));
        assertTrue(store.entries.isEmpty());Files.write(docs.file.toPath(),original);
        assertEquals(2,new MoveTransfer(a,silent).restore(uri,t->{}).copied);assertEquals(2,store.entries.size());
    }
    @Test public void transactionFailureLeavesFilesRetryableWithoutHalfMergedChanges()throws Exception{
        Media x=add(1,"x.jpg",photo),y=add(2,"y.jpg",photo);EditHistory h=new EditHistory(a,"同一批");
        h.local(x,new JSONObject().put("tags","甲"));h.local(y,new JSONObject().put("tags","乙"));
        a.p.edit().putStringSet("album:两张",new HashSet<>(Arrays.asList(x.key,y.key))).commit();byte[] data=archive(true);switchPhone();
        android.database.sqlite.SQLiteDatabase db=a.db.getWritableDatabase();
        db.execSQL("CREATE TRIGGER fail_log BEFORE INSERT ON edit_history BEGIN SELECT RAISE(ABORT,'模拟记录写入失败'); END");
        assertThrows(Exception.class,()->restore(data));assertEquals(2,store.entries.size());assertTrue(a.db.allMeta().isEmpty());
        assertFalse(a.p.contains("album:两张"));assertTrue(EditHistory.groups(a).isEmpty());
        db.execSQL("DROP TRIGGER fail_log");assertEquals(2,restore(data).reused);assertEquals(2,a.p.getStringSet("album:两张",null).size());
        assertEquals(1,EditHistory.groups(a).size());assertEquals(2,a.db.allMeta().size());assertEquals(2,store.entries.size());
    }
    @Test public void conflictIsStillReportedOnRetryAndNeverOverridesNewerFeedback()throws Exception{
        Media x=add(1,"x.jpg",photo);a.db.vote("天空",x,1);a.p.edit().putString("tagGroup:天空","蓝色").commit();byte[] data=archive(false);
        switchPhone();Media y=add(2,"x.jpg",photo);a.db.vote("天空",y,-1);a.p.edit().putString("tagGroup:天空","风景").commit();
        for(int i=0;i<2;i++)assertEquals(2,restore(data).conflicts);
        assertEquals(Integer.valueOf(-1),a.db.votes("天空",Collections.singletonMap(y.key,y)).get(y));assertEquals("风景",a.p.getString("tagGroup:天空",null));
    }
    @Test public void retryAfterAppRestartKeepsNewEditsAndAppliesNewAlbumOnly()throws Exception{
        Media m=add(1,"x.jpg",photo);new EditHistory(a,"旧机").local(m,new JSONObject().put("note","最初"));
        a.p.edit().putBoolean("fav:"+m.key,true).commit();byte[] first=archive(false);
        a.p.edit().putStringSet("album:新增",Collections.singleton(m.key)).commit();byte[] second=archive(true);
        switchPhone();restore(first);Media y=Media.forMove(a).get(0);new EditHistory(a,"新机").local(y,new JSONObject().put("note","新机改动"));
        a.p.edit().putBoolean("fav:"+y.key,false).commit();a.db.close();Media.Store.instance=null;a.db=Media.Store.get(a);
        assertEquals(1,restore(second).reused);assertEquals(1,store.entries.size());assertFalse(a.fav(y));
        assertEquals(Collections.singleton(y.key),a.p.getStringSet("album:新增",null));assertEquals("新机改动",Media.forMove(a).get(0).str("note"));
    }
    @Test public void legacyVersionFiveMigrationPreservesUndoneEdits()throws Exception{
        Media m=add(1,"old.jpg",photo);EditHistory h=new EditHistory(a,"旧机");h.local(m,new JSONObject().put("tags","测试"));
        byte[] data=archive(false);String origin=a.p.getString("moveOrigin",null);
        String id=MoveTransfer.digest((origin+":"+m.key).getBytes(java.nio.charset.StandardCharsets.UTF_8));switchPhone();restore(data);
        Media dst=Media.forMove(a).get(0);assertEquals(1,EditHistory.undo(a,h.batch,Media.forMove(a)));
        android.database.sqlite.SQLiteDatabase db=a.db.getWritableDatabase();db.execSQL("DROP TABLE move_targets");db.execSQL("DROP TABLE move_seen");
        db.execSQL("INSERT INTO move_files VALUES(?,?,?)",new Object[]{id,MoveTransfer.digest(photo),dst.key});db.setVersion(5);
        a.db.close();Media.Store.instance=null;a.db=Media.Store.get(a);assertEquals(7,a.db.getReadableDatabase().getVersion());
        assertEquals(0,restore(data).copied);assertEquals(0,Metadata.localChanges(Media.forMove(a).get(0)).length());
    }
    @Test public void subnetMatchingAlsoWorksBeforeAndroidThirteen()throws Exception{
        InetAddress local=InetAddress.getByName("192.168.11.129");
        assertTrue(MoveLink.sameSubnet(local,25,InetAddress.getByName("192.168.11.255")));
        assertFalse(MoveLink.sameSubnet(local,25,InetAddress.getByName("192.168.11.127")));
        assertFalse(MoveLink.sameSubnet(local,24,InetAddress.getByName("192.168.12.129")));
        assertFalse(MoveLink.sameSubnet(local,-1,local));assertFalse(MoveLink.sameSubnet(local,0,local));
    }
    @Test public void realTlsDisconnectInSecondFileThenLostAckAndRepeatedTransfer()throws Exception{
        byte[] video=new byte[1390201];new Random(90).nextBytes(video);Media x=add(1,"trip.mp4",video);add(2,"first.jpg",photo);
        new EditHistory(a,"测试断网").local(x,new JSONObject().put("tags","旅行").put("date",890000L));
        long[] firstProgress={0};
        for(int turn=0;turn<3;turn++){
            int round=turn;
            try(SSLServerSocket listener=listener()){
                MoveLink.Ticket t=new MoveLink.Ticket(MoveLink.invite(InetAddress.getByName("192.168.0.2"),listener.getLocalPort(),leaf));
                Future<String> old=a.io.submit(()->{store.sender=Thread.currentThread();try(SSLSocket s=(SSLSocket)listener.accept()){
                    s.setSoTimeout(15000);s.startHandshake();return MoveLink.send(s,t,new MoveTransfer(a,silent),false,text->{});
                }});
                try(SSLSocket s=(SSLSocket)MoveLink.clientContext(t.pin).getSocketFactory().createSocket(InetAddress.getLoopbackAddress(),t.port)){
                    s.setSoTimeout(15000);s.startHandshake();MoveTransfer receiver=new MoveTransfer(a,(title,n,total)->{
                        if(title.startsWith("接收原件")&&title.contains("trip.mp4")){
                            if(round==1&&firstProgress[0]==0)firstProgress[0]=n-photo.length;
                            if(round==0&&n>photo.length+400000)try{s.close();}catch(IOException ignored){}
                        }
                        if(round==1&&title.startsWith("保存整理记录"))try{s.close();}catch(IOException ignored){}
                    });
                    if(round==0){
                        assertThrows(IOException.class,()->MoveLink.receive(s,t,receiver,text->{}));
                        assertEquals(1,Media.forMove(a).size());assertEquals("first.jpg",Media.forMove(a).get(0).name);
                    }else{
                        MoveBook.Result r=MoveLink.receive(s,t,receiver,text->{});assertEquals(round==1?1:0,r.copied);assertEquals(2,Media.forMove(a).size());
                        Media dst=Media.forMove(a).stream().filter(m->m.video).findFirst().get();
                        assertEquals("旅行",dst.tags());assertEquals(890000L,dst.date());
                        assertArrayEquals(video,Files.readAllBytes(store.entries.get(ContentUris.parseId(dst.uri)).file.toPath()));
                    }
                }
                if(round<2)assertThrows(ExecutionException.class,()->old.get(20,TimeUnit.SECONDS));
                else {
                    // 两个线程用不同的媒体集合，但测试进程共用一个 SQLite 库，旧端会看到新端历史的库外引用。
                    String receipt=old.get(20,TimeUnit.SECONDS);assertTrue(receipt,receipt.contains("新复制 0，复用 2"));
                }
            }
        }
        assertTrue("必须从已收偏移量继续",firstProgress[0]>400000);assertEquals(4,store.entries.size());
        try(Cursor cur=a.db.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM edit_history",null)){cur.moveToFirst();assertEquals(2,cur.getInt(0));}
    }
    @Test public void retryAfterUndoAndOldPhoneNewEditDoesNotOverwriteUndoneTarget()throws Exception{
        Media x=add(1,"u.jpg",photo);EditHistory h1=new EditHistory(a,"旧机 E1");h1.local(x,new JSONObject().put("tags","旧1"));
        a.db.vote("门票",x,-1);byte[] b1=archive(false);String oldOrigin=a.p.getString("moveOrigin",null);
        switchPhone();restore(b1);
        Media dst1=Media.forMove(a).get(0);assertEquals(1,EditHistory.undo(a,h1.batch,Media.forMove(a)));
        a.db.resetVotes("门票");
        assertEquals(0,Metadata.localChanges(Media.forMove(a).get(0)).length());
        // 模拟同一旧机在 E1 基础上改出 E2 后再次发送：不能覆盖已撤销的 dst1。
        byte[] b2;
        {
            store.entries.clear();a.p.edit().putString("moveOrigin",oldOrigin).commit();
            a.db.getWritableDatabase().delete("info",null,null);
            a.db.getWritableDatabase().delete("feedback",null,null);
            Media x2=add(1,"u.jpg",photo);
            new EditHistory(a,"旧机 E2").local(x2,new JSONObject().put("tags","旧2"));
            a.db.vote("门票",x2,-1);
            b2=archive(false);
            store.entries.clear();
            File f=new File(a.getFilesDir(),"entry-100");Files.write(f.toPath(),photo);
            store.entries.put(100L,new Entry(100L,f,"u.jpg","image/jpeg","DCIM/Camera/"));
            a.db.getWritableDatabase().delete("info",null,null);
            a.db.getWritableDatabase().delete("feedback",null,null);
        }
        MoveBook.Result r=restore(b2);
        assertEquals(1,r.separate);
        assertEquals(2,store.entries.size());
        for(Media m:Media.forMove(a)){
            if(m.key.equals(dst1.key))assertEquals("",m.tags());
            else assertEquals("旧2",m.tags());
        }
        // 新机已删除的搜索反馈也不应被旧机重试复活。
        assertTrue(a.db.votes("门票",Collections.singletonMap(dst1.key,dst1)).isEmpty());
    }
    @Test public void updateInstallFailureClearsDeferredWhileAbortKeepsIt(){
        SharedPreferences p=Updates.prefs(a);
        p.edit().putInt("session",91).putString("deferred","abc").commit();
        Intent fail=new Intent(a.getPackageName()+".INSTALL.91")
            .putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS,android.content.pm.PackageInstaller.STATUS_FAILURE);
        new InstallResult().onReceive(a,fail);
        assertFalse(p.contains("deferred"));
        p.edit().putInt("session",92).putString("deferred","def").commit();
        Intent abort=new Intent(a.getPackageName()+".INSTALL.92")
            .putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS,android.content.pm.PackageInstaller.STATUS_FAILURE_ABORTED);
        new InstallResult().onReceive(a,abort);
        assertEquals("def",p.getString("deferred",null));
    }
    @Test public void moveBookRejectsOutOfOrderFileRow()throws Exception{
        File meta=File.createTempFile("bad-order",".tmp",a.getCacheDir());
        try{
            try(java.io.DataOutputStream out=new java.io.DataOutputStream(new FileOutputStream(meta))){
                String hash=MoveTransfer.digest(photo);
                Object[][] rows={
                    {"header",MoveBook.MODEL,false,1,MoveJournal.token("origin-1")},
                    {"file",hash,"a.jpg","image/jpeg","DCIM/Camera/",(long)photo.length,false,hash,1000L,1000L,false,false,new org.json.JSONArray(),new JSONObject(),"DCIM/Camera/"},
                    {"vote",0,"猫",1},
                    {"album","倒序非法相册"},
                    {"end",0}
                };
                for(Object[] r:rows){
                    org.json.JSONArray arr=new org.json.JSONArray();
                    for(Object x:r)arr.put(x);
                    byte[] bytes=arr.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    out.writeInt(bytes.length);out.write(bytes);
                }
            }
            assertThrows(Exception.class,()->MoveBook.read(meta));
        }finally{meta.delete();}
    }
    @Test public void editHistoryUndoAllowsLocalSaveFailedVariant()throws Exception{
        Media m=add(1,"h.jpg",photo);
        EditHistory h=new EditHistory(a,"本机改");
        h.local(m,new JSONObject().put("tags","旧标签"));
        h.file(m,new JSONObject(),new JSONObject(),"另存新文件（本机记录未更新）");
        assertEquals(1,EditHistory.groups(a).get(0).available);
    }
}
