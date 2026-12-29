package cn.shiguang.gallery;

import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.ParcelFileDescriptor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Base64;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import static cn.shiguang.gallery.MoveBook.*;

/** 直连和文档共用同一格式。先校验清单，逐项收取原始字节，全部核对后才提交整理记录。 */
final class MoveTransfer {
    private static final long MAGIC=0x53474d4f56453031L, END=0x5347454e44303031L;
    private static final int BLOCK=128*1024;
    interface Status {void show(String text,long n,long total);}
    interface Confirm {void ask(String text)throws Exception;}
    final Context c;
    final Status status;
    final byte[] buffer=new byte[BLOCK];
    final Result result=new Result();
    private byte[] verifiedArchive;
    private MoveJournal journal;
    interface ReadDeadline {void streaming(boolean active)throws IOException;}
    ReadDeadline deadline=active->{};
    MoveTransfer(Context c,Status s){this.c=c;status=s;}
    private boolean granted(String permission){return c.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED;}
    void ready()throws IOException{
        boolean all=Build.VERSION.SDK_INT>=33?granted(Manifest.permission.READ_MEDIA_IMAGES)&&granted(Manifest.permission.READ_MEDIA_VIDEO):granted(Manifest.permission.READ_EXTERNAL_STORAGE);
        if(!all||!granted(Manifest.permission.ACCESS_MEDIA_LOCATION))throw new IOException("请授予全部照片、视频及读取原件位置权限，再重新开始");
        if(WriteRecovery.pending(c))throw new IOException("请先到工具页处理上次中断的原件写入");
    }
    static String digest(byte[] data)throws Exception{return Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(data),Base64.NO_WRAP);}
    static String original(Context c,Media m)throws Exception{
        try{
            if(!m.matchesRecord(c,m.size))throw new IOException("记录正在变化");
            String hash=Metadata.hash(new FilterInputStream(m.open(c,true)){
                @Override public int read(byte[] b,int off,int len)throws IOException{active();return super.read(b,off,len);}
            },m.size);
            if(!m.matchesRecord(c,m.size))throw new IOException("核对时文件已变化");
            return hash;
        }catch(IOException|RuntimeException e){throw new IOException("无法核对原件："+m.name+"。请检查权限和文件状态后重试",e);}
    }
    private void pump(InputStream in,OutputStream out,long length,String title,long start,long total,MessageDigest hash)throws Exception{
        long left=length;
        while(left>0){
            active();int n=in.read(buffer,0,(int)Math.min(left,buffer.length));if(n<=0)throw new EOFException("传输中断或文件不完整，请重试");
            if(out!=null)out.write(buffer,0,n);if(hash!=null)hash.update(buffer,0,n);
            left-=n;status.show(title,start+length-left,total);
        }
    }
    private void sendBook(DataOutputStream out,File file)throws Exception{
        out.writeLong(MAGIC);out.writeLong(file.length());MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new FileInputStream(file)){pump(in,out,file.length(),"发送整理清单…",0,file.length(),digest);}
        out.write(digest.digest());out.flush();
    }
    private MoveBook receiveBook(DataInputStream in,File file)throws Exception{
        if(in.readLong()!=MAGIC)throw new IOException("不是拾光完整备份，请检查版本或改用整理记录恢复");
        long size=in.readLong();check(size>0&&size<=MAX_BOOK);space(file.getParentFile(),size);
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(OutputStream out=new FileOutputStream(file)){pump(in,out,size,"核对整理清单…",0,size,digest);}
        byte[] expected=new byte[32];in.readFully(expected);check(MessageDigest.isEqual(expected,digest.digest()));
        if(verifiedArchive!=null&&!MessageDigest.isEqual(expected,verifiedArchive))throw new IOException("两次读取的备份不同，请重新选择");
        verifiedArchive=expected;
        return MoveBook.read(file);
    }
    private void space(long needed)throws IOException{space(c.getNoBackupFilesDir(),needed);}
    private void space(File dir,long needed)throws IOException{
        long free=(dir==null?c.getNoBackupFilesDir():dir).getUsableSpace();
        if(free>0&&free<needed+(64L<<20))throw new IOException("空间不足，至少还需要 "+Media.size(needed+(64L<<20)-free)+" 可用空间");
    }
    private static void unchanged(List<Media> before,List<Media> after)throws IOException{
        Map<String,Media> current=new HashMap<>();for(Media m:after)current.put(m.key,m);
        if(after.size()!=before.size())throw new IOException("旧机图库发生变化，请重新迁移");
        for(Media old:before){
            Media now=current.get(old.key);
            if(now==null||!now.stamp().equals(old.stamp())||!now.name.equals(old.name)||!Objects.equals(now.relativePath,old.relativePath)||
                    !EditHistory.same(Metadata.localChanges(old),Metadata.localChanges(now)))throw new IOException("旧机文件或编辑已变化："+old.name+"，请重试");
        }
    }
    // 用同一个非截断描述符检查和写入，禁止文件选择器把旧备份或现有原件当作空目标。
    MoveBook export(Uri uri,boolean ai)throws Exception{
        ready();ContentResolver resolver=c.getContentResolver();MoveBook book;
        ParcelFileDescriptor fd;
        try{fd=resolver.openFileDescriptor(uri,"rw");}
        catch(UnsupportedOperationException|IllegalArgumentException unsupported){
            throw new IOException("所选存储位置不支持安全写入，请选择手机本地存储中的新文件",unsupported);
        }
        if(fd==null)throw new IOException("无法打开备份位置");
        try(ParcelFileDescriptor owned=fd){
            long stat=owned.getStatSize();
            if(stat!=0)throw new IOException(stat<0?"无法确认目标文件为空，请选择手机本地存储中的新文件":"不能覆盖已有文件，请选择新的本地文件");
            try(DataOutputStream out=MoveLink.output(new ParcelFileDescriptor.AutoCloseOutputStream(owned))){
                book=send(out,null,ai);out.flush();owned.getFileDescriptor().sync();
            }
        }
        try(DataInputStream in=read(uri)){verifyArchive(in);}
        return book;
    }
    private DataInputStream read(Uri uri)throws IOException{
        InputStream stream=c.getContentResolver().openInputStream(uri);
        if(stream==null)throw new IOException("无法读取备份文件");return MoveLink.input(stream);
    }
    Result restore(Uri uri,Confirm confirm)throws Exception{
        // 在创建第一个系统文件之前，先确认整份离线备份可读、内容完整且有结束标志。
        ready();try(DataInputStream in=read(uri)){verifyArchive(in);}
        try(DataInputStream in=read(uri)){return receive(in,null,confirm);}
    }
    MoveBook send(DataOutputStream out,DataInputStream requests,boolean ai)throws Exception{
        ready();File meta=File.createTempFile("sg-send-",".tmp",c.getNoBackupFilesDir());
        space(c.getNoBackupFilesDir(),0);
        try{
            List<Media> originals=Media.forMove(c);
            MoveBook book=MoveBook.write(c,meta,originals,ai,status);sendBook(out,meta);
            long done=0;int i=0;
            for(Item f:book.items){
                active();String title=(requests==null?"写入备份  ":"发送原件  ")+(++i)+" / "+book.items.size()+"\n"+f.name;
                long offset=requests==null?0:requests.readLong();check(offset>=0&&offset<=f.size);
                if(offset<f.size){
                    MessageDigest hash=MessageDigest.getInstance("SHA-256");
                    try(InputStream in=f.src.open(c,true)){
                        if(offset>0)pump(in,null,offset,"核对续传起点  ·  "+f.name,0,offset,hash);
                        pump(in,out,f.size-offset,title,done+offset,book.total,hash);
                        if(in.read()!=-1||!f.hash.equals(Base64.encodeToString(hash.digest(),Base64.NO_WRAP)))
                            throw new IOException("发送期间原件已变化："+f.name);
                    }
                    if(requests!=null)out.flush();
                }else if(!f.hash.equals(original(c,f.src)))throw new IOException("旧机原件已变化："+f.name);
                done+=f.size;
            }
            ready();unchanged(originals,Media.forMove(c));book.checkState(c);active();out.writeLong(END);out.flush();return book;
        }finally{meta.delete();}
    }
    void verifyArchive(DataInputStream in)throws Exception{
        File meta=File.createTempFile("sg-verify-",".tmp",c.getNoBackupFilesDir());
        try{
            MoveBook b=receiveBook(in,meta);long bytes=0;
            for(Item f:b.items){
                MessageDigest md=MessageDigest.getInstance("SHA-256");pump(in,null,f.size,"回读备份  ·  "+f.name,bytes,b.total,md);
                if(!f.hash.equals(Base64.encodeToString(md.digest(),Base64.NO_WRAP)))throw new IOException("备份文件校验失败："+f.name);
                bytes+=f.size;
            }
            check(in.readLong()==END&&in.read()==-1);
        }finally{meta.delete();}
    }
    // 用独立的来源编号跟踪每一份副本。同内容的两张照片仍需两个不同的目标，不能合并标签。
    private long match(MoveBook book)throws Exception{
        Map<String,Media> current=new HashMap<>();
        book.journal=journal=new MoveJournal(c,book.source);
        Set<Long> sizes=new HashSet<>();for(Item item:book.items)sizes.add(item.size);
        Map<Long,List<Media>> candidates=new HashMap<>();Set<String> used=new HashSet<>();
        Map<String,String> hashes=new HashMap<>();
        Set<Long> unreadableSizes=new HashSet<>();
        for(Media m:Media.forMove(c))if(sizes.contains(m.size)){
            current.put(m.key,m);candidates.computeIfAbsent(m.size,k->new ArrayList<>()).add(m);
        }
        for(Item item:book.items){
            active();journal.lookup(item);Media m=current.get(item.previous);
            if(m!=null&&m.video==item.video&&m.size==item.size&&!used.contains(m.key)&&matches(m,item,hashes,unreadableSizes)){
                item.dst=m;used.add(m.key);
            }else{item.merged=false;item.everMerged=false;}
        }
        // 先为整批保留精确位置，再处理改名或换目录的文件，不能让排序靠前的同内容副本抢走精确匹配。
        for(int pass=0;pass<3;pass++){
            int idx=0;Map<String,Integer> remaining=new HashMap<>();
            for(Item item:book.items)if(item.dst==null)remaining.merge(item.hash,1,Integer::sum);
            for(Item item:book.items){
                active();status.show("检查新机已有文件  "+(++idx)+" / "+book.items.size(),idx,book.items.size());
                if(item.dst!=null||pass==2&&remaining.get(item.hash)>1)continue;
                Media best=null;boolean tie=false;
                for(Media m:candidates.getOrDefault(item.size,Collections.emptyList())){
                    if(used.contains(m.key)||m.video!=item.video||pass<2&&!item.name.equals(m.name)||pass==0&&!item.path.equals(m.relativePath))continue;
                    if(!matches(m,item,hashes,unreadableSizes))continue;
                    if(best!=null){tie=true;break;}best=m;
                }
                if(best!=null&&!tie){item.dst=best;used.add(best.key);}
            }
        }
        // 核对是否存在同大小但暂不可读的候选，避免盲目另存出重复文件。
        for(Item item:book.items)if(item.dst==null&&unreadableSizes.contains(item.size))
            throw new IOException("新机存在同大小但暂不可读的文件，请检查权限后再重试："+item.name);
        // 新机已经单独编辑过（或曾合并后已撤销）的同一原件不能覆盖。另建一份保留两边状态。
        for(Item item:book.items)if(item.dst!=null){
            org.json.JSONObject local=Metadata.localChanges(item.dst);
            if(!item.merged&&(local.length()!=0||item.everMerged)&&(item.overrides==null||!EditHistory.same(local,item.overrides))){
                item.dst=null;item.everMerged=false;item.merged=false;result.separate++;
            }
        }
        long need=0,largest=0,stored=0;
        for(Item item:book.items)if(item.dst==null){
            stored+=Math.min(item.size,part(c,item).length());
            need=Math.addExact(need,item.size);largest=Math.max(largest,item.size);
        }
        space(Math.addExact(need-stored,largest));return need;
    }
    private boolean matches(Media m,Item item,Map<String,String> hashes,Set<Long> unreadableSizes)throws Exception{
        if(!hashes.containsKey(m.key))try{hashes.put(m.key,original(c,m));}catch(IOException unavailable){hashes.put(m.key,"");unreadableSizes.add(m.size);}
        return item.hash.equals(hashes.get(m.key));
    }
    static String directory(Item f){
        String path=f.path;
        if(path.length()<768&&path.endsWith("/")&&!path.contains("\\")&&!path.contains("//")&&
                (path.startsWith("DCIM/")||path.startsWith("Pictures/")||f.video&&path.startsWith("Movies/"))){
            for(String part:path.split("/"))if(part.startsWith(".")||part.trim().isEmpty()||part.indexOf(0)>=0)return "DCIM/拾光迁移/";
            return path;
        }
        return "DCIM/拾光迁移/";
    }
    private Uri insert(Item f,String path){
        ContentValues values=new ContentValues();values.put("_display_name",f.name);values.put("mime_type",f.mime);
        values.put("relative_path",path);values.put("is_pending",1);
        Uri collection=f.video?MediaStore.Video.Media.getContentUri("external_primary"):MediaStore.Images.Media.getContentUri("external_primary");
        return c.getContentResolver().insert(collection,values);
    }
    private Media publish(Item item,File part)throws Exception{
        ContentResolver resolver=c.getContentResolver();Uri uri=null;
        String targetDir=directory(item);
        try{uri=insert(item,targetDir);}catch(IllegalArgumentException path){uri=null;}
        if(uri==null&&!"DCIM/拾光迁移/".equals(targetDir))uri=insert(item,"DCIM/拾光迁移/");
        if(uri==null)throw new IOException("无法新建："+item.name);
        boolean publishRequested=false;
        String pendingKey=MoveJournal.pendingKey(c,uri);
        try{
            try(InputStream in=new FileInputStream(part);OutputStream out=resolver.openOutputStream(uri,"w")){
                if(out==null)throw new IOException("无法写入新文件："+item.name);
                pump(in,out,item.size,"保存到系统图库  ·  "+item.name,0,item.size,null);
            }
            InputStream read=resolver.openInputStream(MediaStore.setRequireOriginal(uri));
            if(read==null||!item.hash.equals(Metadata.hash(read,item.size)))throw new IOException("新文件回读校验失败："+item.name);
            active();ContentValues values=new ContentValues();values.put("is_pending",0);
            if(!pendingKey.equals(MoveJournal.pendingKey(c,uri)))throw new IOException("系统待发布项目发生变化");
            journal.beforePublish(item,pendingKey);
            // update 抛错也可能已生效。请求一旦发出，绝不能再对这一 URI 无条件执行删除。
            active();publishRequested=true;
            if(resolver.update(uri,values,null,null)!=1)throw new IOException("无法确认发布："+item.name);
            for(int delay:new int[]{0,150,350,700,1200}){
                if(delay>0)Thread.sleep(delay);
                Media m=Media.published(c,uri);
                if(m!=null&&m.size==item.size&&m.video==item.video)return m;
            }
            throw new IOException("正在等待系统扫描："+item.name+"，请稍后重试");
        }finally{
            if(!publishRequested)try{resolver.delete(uri,"is_pending=1 AND date_added=?",new String[]{Uri.parse(pendingKey).getFragment()});}catch(RuntimeException ignored){}
        }
    }
    static void sweepTemp(Context c){
        File[] list=c.getNoBackupFilesDir().listFiles((dir,name)->name.startsWith("sg-")&&name.endsWith(".tmp"));
        if(list!=null)for(File f:list)f.delete();
        File[] legacy=c.getCacheDir().listFiles((dir,name)->(name.startsWith("sg-send-")||name.startsWith("sg-verify-")||name.startsWith("sg-receive-"))&&name.endsWith(".tmp"));
        if(legacy!=null)for(File f:legacy)f.delete();
    }
    static File part(Context c,Item f){return new File(c.getNoBackupFilesDir(),"move-"+f.id.replace('/','_')+f.hash.replace('/','_')+".part");}
    private void receiveFile(Item f,DataInputStream in,DataOutputStream requests,String title,long done,long total)throws Exception{
        File part=part(c,f);boolean existing=f.dst!=null;
        long offset=existing?f.size:part.length();if(offset>f.size)offset=0;
        if(requests!=null){requests.writeLong(offset);requests.flush();}
        else if(offset>0){
            // 离线备份即使复用新机文件也要核对归档内的每一个字节。
            if(existing){
                MessageDigest md=MessageDigest.getInstance("SHA-256");pump(in,null,offset,title,done,total,md);
                if(!f.hash.equals(Base64.encodeToString(md.digest(),Base64.NO_WRAP)))throw new IOException("备份中的原件校验失败");
            }else offset=0;
        }
        if(!existing){
            if(offset<f.size)try(FileOutputStream out=new FileOutputStream(part,offset!=0)){
                // 旧机可能正在复核大视频的已有前缀。首字节到达后，才按网络正文空闲超时处理。
                if(requests!=null){
                    int first=in.read();if(first<0)throw new EOFException("传输已中断，请重新扫码");
                    out.write(first);offset++;deadline.streaming(true);
                }
                try{pump(in,out,f.size-offset,title,done+offset,total,null);}finally{if(requests!=null)deadline.streaming(false);}
                out.getFD().sync();
            }
            if(!f.hash.equals(Metadata.hash(new FileInputStream(part),f.size))){part.delete();throw new IOException("原件校验失败："+f.name+"。请重新迁移本项");}
            f.dst=publish(f,part);result.copied++;
        }else result.reused++;
        journal.fileReady(f);part.delete();
    }
    Result receive(DataInputStream in,DataOutputStream requests,Confirm confirm)throws Exception{
        ready();File meta=File.createTempFile("sg-receive-",".tmp",c.getNoBackupFilesDir());
        try{
            MoveBook b=receiveBook(in,meta);long need=match(b);
            String preview=MoveBook.state(c);
            int repeated=0;for(Item item:b.items)if(item.merged)repeated++;
            confirm.ask(b.summary()+"\n预计新增 "+Media.size(need)+"，其余已核对的原件将复用。"+
                    (repeated>0?"\n其中 "+repeated+" 项曾合并过，相同记录不重复应用，保留新机后续修改及撤销。":"")+
                    (result.separate>0?"\n其中 "+result.separate+" 项本机编辑不同，将另存以保留两份。":"")+"\n\n将合并相册、收藏、编辑、人物和搜索记录，保留新机已有的冲突值。不覆盖原件。"+
                    (Boolean.TRUE.equals(b.settings.get("autoIndex"))?"\n包含充电时自动分析设置。":"")+
                    (Integer.valueOf(Updates.AUTO).equals(b.settings.get("updateMode"))?"\n包含自动下载并更新设置。":""));
            ready();int i=0;long done=0;
            for(Item f:b.items){
                active();String title="接收原件  "+(++i)+" / "+b.items.size()+"\n"+f.name;
                try{receiveFile(f,in,requests,title,done,b.total);}catch(IOException e){throw new IOException(f.name+"："+e.getMessage(),e);}
                done+=f.size;
            }
            check(in.readLong()==END&&(requests!=null||in.read()==-1));ready();
            Map<String,Media> current=new HashMap<>();for(Media m:Media.forMove(c))current.put(m.key,m);
            i=0;
            for(Item f:b.items){
                active();status.show("复核新机原件  "+(++i)+" / "+b.items.size()+"\n"+f.name,i-1,b.items.size());
                Media m=current.remove(f.dst.key);
                if(m==null||!m.stamp().equals(f.dst.stamp())||!m.name.equals(f.dst.name)||!f.hash.equals(original(c,m)))
                    throw new IOException("文件已变化，未合并记录："+f.name+"，请重新迁移");
                if(!EditHistory.same(Metadata.localChanges(f.dst),Metadata.localChanges(m)))
                    throw new IOException("新机编辑已变化，未合并记录："+f.name+"，请重新预览");
                f.dst=m;if(!f.name.equals(m.name)||!f.path.equals(m.relativePath))result.renamed++;
            }
            status.show("保存整理记录并重新关联索引…",0,0);ready();
            List<Media> targets=new ArrayList<>();for(Item f:b.items)targets.add(f.dst);
            if(!targets.isEmpty())Media.requireCurrent(c,targets,false);
            if(!preview.equals(MoveBook.state(c)))throw new IOException("新机收藏、相册或历史已变化，请重新预览");
            b.apply(c,meta,result);return result;
        }finally{meta.delete();}
    }
}
