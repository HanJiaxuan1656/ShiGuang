package cn.shiguang.gallery;

import android.app.AlertDialog;
import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.util.*;

/** 只保护正在写入的原件。恢复只另存，不会把旧内容重新写到可能已被复用的 URI。 */
final class WriteRecovery {
    private static final Set<String> active=new HashSet<>();
    private final File source;
    private final Media item;
    private final String original,target;

    private WriteRecovery(File source,Media item,String original,String target){
        this.source=source;this.item=item;this.original=original;this.target=target;
    }
    private static File dir(Context c){return new File(c.getNoBackupFilesDir(),"writes");}
    static synchronized File create(Context c)throws IOException{
        File folder=dir(c);
        if(!folder.isDirectory()&&!folder.mkdirs())throw new IOException("无法建立原件保护目录");
        File f=File.createTempFile("original-",".bin",folder);active.add(f.getPath());return f;
    }
    static synchronized void finish(File f,boolean keep){
        active.remove(f.getPath());
        if(!keep){
            File marker=new File(f.getPath()+".pending");
            if(!marker.exists()||marker.delete())f.delete();
        }
    }
    static void arm(File source,Media m,String before,String after)throws IOException{
        // 原件已 sync。先写完并同步日志，再原子改名；在此之前绝不能打开会截断原件的流。
        File temp=new File(source.getPath()+".preparing");
        try{
            try(FileOutputStream stream=new FileOutputStream(temp);DataOutputStream out=new DataOutputStream(stream)){
                out.writeUTF(m.uri.toString());out.writeUTF(m.name);out.writeUTF(m.mime);out.writeBoolean(m.video);
                out.writeUTF(before);out.writeUTF(after);out.flush();stream.getFD().sync();
            }
            if(!temp.renameTo(new File(source.getPath()+".pending")))throw new IOException("无法记录原件保护信息");
        }finally{temp.delete();}
    }
    private static synchronized List<File> files(Context c,boolean sweep){
        List<File> pending=new ArrayList<>();File[] all=dir(c).listFiles();
        if(all!=null)for(File f:all){
            if(!f.getName().endsWith(".bin")||active.contains(f.getPath()))continue;
            if(new File(f.getPath()+".pending").isFile())pending.add(f);
            else if(sweep){new File(f.getPath()+".preparing").delete();f.delete();}
        }
        return pending;
    }
    static boolean pending(Context c){return !files(c,false).isEmpty();}
    static WriteRecovery read(File file)throws IOException{
        try(DataInputStream in=new DataInputStream(new FileInputStream(file.getPath()+".pending"))){
            Media m=new Media();m.uri=Uri.parse(in.readUTF());m.name=in.readUTF();m.mime=in.readUTF();m.video=in.readBoolean();
            return new WriteRecovery(file,m,in.readUTF(),in.readUTF());
        }
    }
    boolean intact(Context c){
        try{
            String hash=Metadata.hash(item.open(c,true));
            return original.equals(hash)||target.equals(hash);
        }catch(Exception unavailable){return false;}
    }
    Uri recover(Context c)throws Exception{
        if(!original.equals(Metadata.hash(new FileInputStream(source))))throw new IOException("恢复文件校验失败，已保留，请勿卸载应用");
        Uri copy=Metadata.duplicate(c,item,source,"拾光","恢复_"+item.name,original);
        finish(source,false);return copy;
    }
    static void checkOnStart(Main a){
        a.io.execute(()->{
            for(File file:files(a,true))try{
                // 已写完、已回滚或还没开始截断时，没有必要再生成重复照片。
                if(read(file).intact(a))finish(file,false);
            }catch(IOException damaged){/* 信息不全也不丢弃唯一副本。 */}
            if(pending(a))a.ui.post(()->offer(a));
        });
    }
    static void offer(Main a){
        if(a.isFinishing()||a.isDestroyed()||a.busy)return;
        List<File> files=files(a,false);if(files.isEmpty())return;
        WriteRecovery entry;
        try{entry=read(files.get(0));}catch(IOException error){a.toast("恢复记录不可读，已保留临时原件");return;}
        new AlertDialog.Builder(a).setTitle("上次写入未确认完成")
            .setMessage(entry.item.name+"\n请检查原件。可将写入前的内容恢复为新文件，当前文件不会被覆盖。稍后可在工具页处理，请勿卸载或清除应用数据。")
            .setNegativeButton("稍后",null).setPositiveButton("恢复为副本",(d,i)->
                a.work("正在校验并恢复…",()->entry.recover(a),()->{a.toast("已恢复到 DCIM/拾光");a.load();offer(a);}))
            .setNeutralButton("已自行处理",(d,i)->new AlertDialog.Builder(a).setTitle("移除这份临时原件？")
                .setMessage("仅在确认文件完整或已另有副本时移除。此操作不可撤销。")
                .setNegativeButton("取消",null).setPositiveButton("移除",(v,n)->{finish(entry.source,false);a.render();offer(a);}).show()).show();
    }
}
