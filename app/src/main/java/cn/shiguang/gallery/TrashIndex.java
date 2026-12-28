package cn.shiguang.gallery;

import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import java.util.*;

/** 在图库的串行 I/O 队列里核对回收站。索引本身保留在原表，不复制向量或修改版本戳。 */
final class TrashIndex {
    private final Main a;
    TrashIndex(Main a){this.a=a;}

    void libraryChanged(List<Media> active){
        if(Build.VERSION.SDK_INT<30)return;
        a.db.resumeAnalysis(active);
        Set<String> missing=a.db.tracked();
        for(Media item:active)missing.remove(item.key);
        if(!missing.isEmpty())reconcile(missing,Media.trashKeys(a));
    }

    void trashChanged(List<Media> trash){
        // 停留在“最近删除”时系统也可能自动清空；不在回收站并不代表已删除，还可能是还原。
        Set<String> hidden=new HashSet<>();
        for(Media m:trash)hidden.add(m.key);
        Set<String> tracked=a.db.hiddenKeys();tracked.addAll(hidden);reconcile(tracked,hidden);
    }

    private void reconcile(Set<String> missing,Set<String> hidden){
        hidden.retainAll(missing);
        a.db.suspendAnalysis(hidden);
        missing.removeAll(hidden);
        if(missing.isEmpty())return;

        retainReadable(missing);
        Set<String> gone=Media.confirmMissing(a,missing);
        if(!gone.isEmpty())retainReadable(gone);
        a.db.removeAnalysis(gone);
    }

    Set<String> confirmPermanent(Set<String> requested){
        // 系统确认框返回 OK 不保证每项都成功。权限或挂载状态也可能在确认框打开期间、
        // 甚至逐项核对期间变化。两次检查都能完整读取该类媒体时才允许清除本机整理记录。
        Set<String> eligible=new HashSet<>(requested);
        retainReadable(eligible);
        Set<String> gone=Media.confirmDeleted(a,eligible);
        if(!gone.isEmpty())retainReadable(gone);
        return gone;
    }

    private void retainReadable(Set<String> keys){
        // 过期时间只是预计清理时间。部分授权和存储卷离线时，空查询结果不是删除证据。
        Set<String> volumes=new HashSet<>(MediaStore.getExternalVolumeNames(a));
        String state=Environment.getExternalStorageState();
        if(Environment.MEDIA_MOUNTED.equals(state)||Environment.MEDIA_MOUNTED_READ_ONLY.equals(state))
            volumes.add(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        else volumes.remove(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        boolean images=Build.VERSION.SDK_INT>=33?a.has("READ_MEDIA_IMAGES"):a.has("READ_EXTERNAL_STORAGE");
        boolean videos=Build.VERSION.SDK_INT>=33?a.has("READ_MEDIA_VIDEO"):images;
        keys.removeIf(key->!canConfirm(key,volumes,images,videos));
    }

    private static boolean canConfirm(String key,Set<String> volumes,boolean images,boolean videos){
        List<String> path=Uri.parse(key).getPathSegments();
        if(path.size()!=4||!"media".equals(path.get(2)))return false;
        if(!("images".equals(path.get(1))&&images||"video".equals(path.get(1))&&videos))return false;
        return volumes.contains(path.get(0));
    }
}
