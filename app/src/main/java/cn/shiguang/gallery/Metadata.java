package cn.shiguang.gallery;

import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.MediaStore;
import java.text.SimpleDateFormat;
import org.xmlpull.v1.XmlPullParser;
import android.util.Base64;
import androidx.exifinterface.media.ExifInterface;
import java.io.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import org.json.*;
import static cn.shiguang.gallery.Media.*;

final class Metadata {
    static final String[] EDITABLE={"tags","place","gps","title","note","author","model","stars","date","people"};
    static final String BEGIN="<!--sg-v1-->",END="<!--/sg-v1-->";
    static final byte[] XMP_ID={-66,122,-49,-53,-105,-87,66,-24,-100,113,-103,-108,-111,-29,-81,-84};
    static String xml(JSONObject o,byte[] old)throws Exception{
        String x=old==null?"":new String(old,StandardCharsets.UTF_8).trim();
        if(x.isEmpty())x="<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\"></rdf:RDF></x:xmpmeta>";
        int start=x.indexOf(BEGIN),end=x.indexOf(END);
        if(start>=0&&end>start)x=x.substring(0,start)+x.substring(end+END.length());
        // Replace a standard keyword bag only when the user changed its contents.
        if(o.has("tags")&&x.contains("<dc:subject")){
            JSONObject existing=new JSONObject();
            readTags(existing,x.getBytes(StandardCharsets.UTF_8));
            int from=x.indexOf("<dc:subject>"),to=x.indexOf("</dc:subject>",from);
            if(from>=0&&to>from&&!split(existing.optString("tags")).equals(split(o.optString("tags")))){
                String bag=x.substring(from+"<dc:subject>".length(),to).trim();
                if(bag.startsWith("<rdf:Bag>")&&bag.endsWith("</rdf:Bag>"))
                    x=x.substring(0,from)+x.substring(to+"</dc:subject>".length());
            }
        }
        int pos=x.lastIndexOf("</rdf:RDF>");
        if(pos<0||x.contains("\uFFFD")||x.contains("\u0000"))throw new IOException("原 XMP 格式不兼容");
        JSONObject exported=new JSONObject();
        for(String key:EDITABLE)
            if(o.has(key))exported.put(key,o.get(key));
        String data=Base64.encodeToString(exported.toString().getBytes(StandardCharsets.UTF_8),Base64.NO_WRAP);
        StringBuilder node=new StringBuilder(BEGIN+"<rdf:Description rdf:about=\"\" xmlns:sg=\"urn:shiguang:1/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><sg:data>"+data+"</sg:data>");
        if(!x.contains("dc:subject")&&!o.optString("tags").isEmpty()){
            node.append("<dc:subject><rdf:Bag>");
            for(String t:split(o.optString("tags")))node.append("<rdf:li>").append(android.text.TextUtils.htmlEncode(t)).append("</rdf:li>");
            node.append("</rdf:Bag></dc:subject>");
        }
        node.append("</rdf:Description>").append(END);
        x=x.substring(0,pos)+node+x.substring(pos);
        // AndroidX writes ASCII for XMP byte attributes. XML numeric references keep Unicode intact.
        StringBuilder ascii=new StringBuilder();
        for(int i=0;i<x.length();){
            int cp=x.codePointAt(i);i+=Character.charCount(cp);
            if(cp>127){if(cp!=65279)ascii.append("&#").append(cp).append(";");}
            else ascii.append((char)cp);
        }
        if(ascii.length()>60000)throw new IOException("元数据太长");
        return ascii.toString();
    }
    static void decode(JSONObject result,byte[] data){
        if(data==null)return;
        String s=new String(data,StandardCharsets.UTF_8);
        int a=s.lastIndexOf("<sg:data>"),b=s.lastIndexOf("</sg:data>");
        if(a<0||b<=a+9||b-a>60000)return;
        try{
            JSONObject q=new JSONObject(new String(Base64.decode(s.substring(a+9,b),Base64.DEFAULT),StandardCharsets.UTF_8));
            for(String k:EDITABLE)
                if(q.has(k))put(result,k,q.get(k));
        }catch(Exception ignored){}
    }
    static void readTags(JSONObject q,byte[] xmp){
        if(xmp==null||q.has("tags"))return;
        try{
            XmlPullParser xml=android.util.Xml.newPullParser();
            xml.setInput(new ByteArrayInputStream(xmp),"UTF-8");
            LinkedHashSet<String> tags=new LinkedHashSet<>();
            int subject=-1;
            for(int event=xml.next();event!=XmlPullParser.END_DOCUMENT;event=xml.next()){
                if(event==XmlPullParser.END_TAG&&xml.getDepth()==subject)subject=-1;
                if(event!=XmlPullParser.START_TAG)continue;
                if("subject".equals(xml.getName())&&"http://purl.org/dc/elements/1.1/".equals(xml.getNamespace()))
                    subject=xml.getDepth();
                if(subject>0&&"li".equals(xml.getName()))tags.addAll(split(xml.nextText()));
            }
            if(!tags.isEmpty())put(q,"tags",join(tags));
        }catch(Exception ignored){}
    }
    static Long parseExifTime(String date,String offset,String fraction){
        if(date==null)return null;
        try{
            SimpleDateFormat parser=new SimpleDateFormat("yyyy:MM:dd HH:mm:ss",Locale.ROOT);
            parser.setLenient(false);
            if("Z".equals(offset))parser.setTimeZone(TimeZone.getTimeZone("GMT+00:00"));
            else if(offset!=null&&offset.matches("[+-]\\d\\d:\\d\\d"))parser.setTimeZone(TimeZone.getTimeZone("GMT"+offset));
            int ms=fraction!=null&&fraction.matches("[0-9]+")?Integer.parseInt((fraction+"000").substring(0,3)):0;
            return parser.parse(date).getTime()+ms;
        }catch(Exception e1){return null;}
    }
    static Long captureTime(ExifInterface e){
        Long original=parseExifTime(e.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
            e.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL),
            e.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL));
        if(original!=null)return original;
        return parseExifTime(e.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED),
            e.getAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED),
            e.getAttribute(ExifInterface.TAG_SUBSEC_TIME_DIGITIZED));
    }
    static void readPhoto(JSONObject q,ExifInterface e){
        byte[] xmp=e.getAttributeBytes(ExifInterface.TAG_XMP);
        decode(q,xmp);readTags(q,xmp);
        Long captured=captureTime(e);
        if(captured!=null)put(q,"date",captured);
        double[] xy=e.getLatLong();
        if(xy!=null)put(q,"gps",String.format(Locale.ROOT,"%.6f,%.6f",xy[0],xy[1]));
        if(!q.has("model"))put(q,"model",e.getAttribute(ExifInterface.TAG_MODEL));
        if(!q.has("author"))put(q,"author",e.getAttribute(ExifInterface.TAG_ARTIST));
        if(!q.has("note"))put(q,"note",e.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION));
    }
    static double[] coords(String value){
        String[] parts=value.trim().split("[,，\\s]+");
        try{
            double a=Double.parseDouble(parts[0]),b=Double.parseDouble(parts[1]);
            if(parts.length==2&&Math.abs(a)<=90&&Math.abs(b)<=180)return new double[]{a,b};
        }catch(Exception ignored){}
        return null;
    }
    static String stamp(Media m,boolean original){return "2:"+m.stamp()+(original?"*":"");}
    // 写入和另存只能以磁盘内容为底稿；扫描、编辑界面另行叠加本机改动。
    static JSONObject readFile(Context ctx,Media m,boolean original)throws Exception{
        JSONObject q=new JSONObject();
        if(!m.video){
            PhotoFormat format;
            try(BufferedInputStream s=new BufferedInputStream(m.open(ctx,original))){
                format=PhotoFormat.detect(s);
                if(format!=PhotoFormat.UNKNOWN)put(q,"imageMime",format.mime);
                readPhoto(q,new ExifInterface(s));
            }
            if(format==PhotoFormat.JPEG)try(InputStream s=m.open(ctx,original)){
                long off=movieOffset(s,m.size);
                if(off>0)put(q,"motion",off);
            }
        }else{
            try(InputStream s=m.open(ctx,original)){
                long actual=m.size;
                try(android.os.ParcelFileDescriptor pfd=ctx.getContentResolver().openFileDescriptor(original?MediaStore.setRequireOriginal(m.uri):m.uri,"r")){
                    if(pfd!=null&&pfd.getStatSize()>0)actual=pfd.getStatSize();
                }catch(Exception ignored){}
                if(actual>65536)skip(s,actual-65536);
                ByteArrayOutputStream buf=new ByteArrayOutputStream();
                byte[] block=new byte[8192];int read;
                while((read=s.read(block))!=-1){
                    if(buf.size()+read>131072)throw new IOException("视频信息段异常");
                    buf.write(block,0,read);
                }
                decode(q,buf.toByteArray());
            }
            if(!q.has("gps")&&original){
                MediaMetadataRetriever r=new MediaMetadataRetriever();
                try{r.setDataSource(ctx,MediaStore.setRequireOriginal(m.uri));
                    String loc=r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION);
                    if(loc!=null){
                        java.util.regex.Matcher mt=java.util.regex.Pattern.compile("([+-][0-9.]+)([+-][0-9.]+)").matcher(loc);
                        if(mt.find())put(q,"gps",mt.group(1)+","+mt.group(2));
                    }
                }catch(Exception ignored){}finally{r.release();}
            }
        }
        // 自定义 XMP 和部分系统返回的 EXIF 仍可能带坐标。仅本机的手填值由上层单独叠加。
        if(!original)q.remove("gps");
        return q;
    }
    static JSONObject scan(Context ctx,Media m,boolean original)throws Exception{
        JSONObject q=withLocal(readFile(ctx,m,original),localChanges(m));
        put(q,"stamp",stamp(m,original));
        return q;
    }
    // 返回独立的改动集：文件保存失败或选择另存时，不能提前改变原件的本机记录。
    static JSONObject localChanges(Media m){return localChanges(m,m.meta);}
    static JSONObject localChanges(Media m,JSONObject cached){
        JSONObject changes=cached.optJSONObject("overrides");
        if(changes!=null)return json(changes.toString());
        changes=new JSONObject();
        if(cached.optBoolean("local")){
            // 旧版只保留合并后的快照，无法判断当时改了哪些字段。保留显示值，
            // 但绝不把这些值当作文件原值；旧版自动补上的添加日期不视为拍摄日期。
            for(String key:EDITABLE)if(cached.has(key)){
                if(key.equals("date")&&m.inferredDate&&cached.optLong(key)==m.time)continue;
                put(changes,key,cached.opt(key));
            }
        }
        return changes;
    }
    static JSONObject withLocal(JSONObject base,JSONObject changes){
        if(changes.length()==0&&!base.has("local")&&!base.has("overrides"))return base;
        JSONObject display=json(base.toString());
        display.remove("overrides");display.remove("local");
        if(changes.length()>0){
            for(String key:EDITABLE)if(changes.has(key))put(display,key,changes.opt(key));
            put(display,"overrides",changes);put(display,"local",true);
        }
        return display;
    }
    static void skip(InputStream s,long n)throws IOException{
        byte[] discard=null;
        while(n>0){
            long a=s.skip(n);
            if(a<=0){
                if(discard==null)discard=new byte[8192];
                int got=s.read(discard,0,(int)Math.min(n,discard.length));
                if(got<0)throw new EOFException();
                a=got;
            }
            n-=a;
        }
    }
    static long movieOffset(InputStream s,long size)throws IOException{
        // Standard motion JPEG contains a trailing ISO BMFF movie. Scan all blocks without skipping large tails.
        byte[] buf=new byte[65536+12];long start=0;
        int prev=0,n;
        while((n=s.read(buf,prev,65536))>0){
            int total=n+prev;
            for(int i=4;i+7<total;i++)if(buf[i]=='f'&&buf[i+1]=='t'&&buf[i+2]=='y'&&buf[i+3]=='p'
                    &&buf[i-4]==0&&buf[i-3]==0&&buf[i-2]==0&&(buf[i-1]&255)>=12)
                return start+i-4;
            int keep=Math.min(12,total);System.arraycopy(buf,total-keep,buf,0,keep);
            start+=total-keep;prev=keep;
        }return 0;
    }
    static void copy(InputStream src,OutputStream dst)throws IOException{
        byte[] b=new byte[65536];int n;while((n=src.read(b))!=-1)dst.write(b,0,n);
    }
    static String hash(InputStream s)throws Exception{return hash(s,-1);}
    static String hash(InputStream s,long expectedBytes)throws Exception{
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        long bytes=0;
        try(InputStream in=s){
            byte[] b=new byte[65536];int n;
            while((n=in.read(b))!=-1){
                bytes+=n;
                if(expectedBytes>=0&&bytes>expectedBytes)throw new IOException("文件长度已变化");
                md.update(b,0,n);
            }
        }
        if(expectedBytes>=0&&bytes!=expectedBytes)throw new IOException("文件未读取完整");
        return Base64.encodeToString(md.digest(),Base64.NO_WRAP);
    }
    static String tail(File f,long off)throws Exception{
        try(InputStream s=new FileInputStream(f)){skip(s,off);return hash(s);}
    }
    static void verifyMovie(File f)throws Exception{
        MediaMetadataRetriever mr=new MediaMetadataRetriever();
        try{mr.setDataSource(f.getAbsolutePath());if(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)==null)throw new IOException("视频校验失败");}finally{mr.release();}
    }
    static void mp4(File f,JSONObject meta)throws Exception{
        byte[] payload=xml(meta,null).getBytes(StandardCharsets.US_ASCII);
        try(RandomAccessFile r=new RandomAccessFile(f,"rw")){
            long len=r.length(),p=0,openEndBox=-1;
            while(p<len){
                r.seek(p);long sz=r.readInt()&0xffffffffL;int type=r.readInt();
                if(sz==0){sz=len-p;openEndBox=p;}
                else if(sz==1){
                    if(len-p<16)throw new IOException("不支持此视频封装");
                    sz=r.readLong();
                    if(sz<16||sz>len-p)throw new IOException("不支持此视频封装");
                }else if(sz<8||sz>len-p)throw new IOException("不支持此视频封装");
                if(type==0x75756964&&sz>=24&&sz<65536&&p+sz==len){
                    byte[] uuid=new byte[16];r.readFully(uuid);
                    if(Arrays.equals(XMP_ID,uuid)){
                        byte[] old=new byte[(int)sz-24];r.readFully(old);
                        if(new String(old,StandardCharsets.UTF_8).contains(BEGIN)){len=p;break;}
                        throw new IOException("保留视频已有的 XMP");
                    }
                }
                p+=sz;
            }
            // 若末尾原有 box 长度字段为 0（延伸至 EOF），追加 uuid 前必须先补齐其准确长度。
            if(openEndBox>=0){
                long boxSize=len-openEndBox;
                if(boxSize<8||boxSize>0xffffffffL)throw new IOException("不支持此视频封装");
                r.seek(openEndBox);r.writeInt((int)boxSize);
            }
            r.setLength(len);r.seek(len);r.writeInt(payload.length+24);r.writeBytes("uuid");r.write(XMP_ID);r.write(payload);
        }
        verifyMovie(f);
    }
    enum DateWrite { KEEP, ONLY, WITH_FIELDS }
    // 只对写入流打开之前确认的格式问题提供替代保存。权限、文件替换和回滚失败另行处理。
    static final class UnsupportedPhoto extends IOException {
        final boolean canSplit;
        UnsupportedPhoto(String message,boolean canSplit){super(message);this.canSplit=canSplit;}
    }
    // 仅在主动修改普通图片日期时，同步原 XMP 中已有的标准 ISO 日期字段，避免其他图库读到旧值。
    static byte[] syncXmpDates(byte[] old,long date){
        if(old==null||old.length==0)return old;
        String x=new String(old,StandardCharsets.UTF_8);
        String offset=fmt(date,"XXX");
        if("Z".equals(offset))offset="+00:00";
        String iso=fmt(date,"yyyy-MM-dd'T'HH:mm:ss.SSS")+offset;
        String value="\\d{4}-\\d{2}-\\d{2}(?:[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?(?:Z|[+-]\\d{2}:\\d{2})?)?";
        String tags="(?:xmp:CreateDate|xmp:ModifyDate|xmp:MetadataDate|photoshop:DateCreated|exif:DateTimeOriginal|exif:DateTimeDigitized)";
        String updated=x.replaceAll("(\\b"+tags+"\\s*=\\s*\")"+value+"(\")","$1"+iso+"$2")
                        .replaceAll("(<"+tags+"\\b[^>]*>)"+value+"(</"+tags+">)","$1"+iso+"$2");
        return updated.equals(x)?old:updated.getBytes(StandardCharsets.UTF_8);
    }
    static String safeRelativePath(Media m){
        String path=m.relativePath;
        if(path!=null&&path.length()<768&&path.endsWith("/")&&!path.contains("\\")&&!path.contains("//")&&
                (path.startsWith("DCIM/")||path.startsWith("Pictures/")||m.video&&path.startsWith("Movies/"))){
            for(String part:path.split("/"))if(part.startsWith(".")||part.trim().isEmpty()||part.indexOf(0)>=0)return "DCIM/拾光/";
            return path;
        }
        return "DCIM/拾光/";
    }
    static void prepare(File original,File staged,Media m,JSONObject q)throws Exception{
        prepare(original,staged,m,q,DateWrite.KEEP);
    }
    static boolean prepare(File original,File staged,Media m,JSONObject q,DateWrite dates)throws Exception{
        try(FileInputStream in=new FileInputStream(original);FileOutputStream o=new FileOutputStream(staged)){copy(in,o);}
        JSONObject check=new JSONObject();
        if(m.video){
            mp4(staged,q);
            try(RandomAccessFile r=new RandomAccessFile(staged,"r")){
                byte[] b=new byte[(int)Math.min(65536,r.length())];r.seek(r.length()-b.length);r.readFully(b);decode(check,b);
            }
        }else{
            PhotoFormat format=PhotoFormat.detect(original);
            if(format==PhotoFormat.UNKNOWN)throw new UnsupportedPhoto("实际图片格式不支持安全写入",false);
            // 此字段仅用于后续系统扫描，不在写入 XMP 的 EDITABLE 白名单中。
            put(q,"imageMime",format.mime);
            try{
                if(format==PhotoFormat.JPEG){
                    JpegTime layout=JpegTime.inspect(original);
                    if(layout.protectedImage){
                        if(dates!=DateWrite.ONLY||!q.has("date"))
                            throw new UnsupportedPhoto("多帧或增益图不能直接改写扩展信息",dates==DateWrite.WITH_FIELDS);
                        put(q,"date",layout.patch(original,staged,q.getLong("date")));
                        return true;
                    }
                }else format.checkStatic(original);
            }catch(UnsupportedPhoto special){throw special;}
            catch(IOException unsafe){throw new UnsupportedPhoto(unsafe.getMessage()==null?"图片结构不完整":unsafe.getMessage(),false);}
            long off=0;
            if(format==PhotoFormat.JPEG)try(InputStream in=new FileInputStream(original)){off=movieOffset(in,original.length());}
            ExifInterface e=new ExifInterface(staged);
            byte[] old=e.getAttributeBytes(ExifInterface.TAG_XMP);
            String x=old==null?"":new String(old,StandardCharsets.UTF_8);
            if(x.contains("hdrgm:")||x.contains("GainMap")||x.contains("HasExtendedXMP")||
                ((x.contains("MotionPhoto")||x.contains("MicroVideo")||m.motion())&&off<=0))
                throw new UnsupportedPhoto("特殊照片的附加内容无法安全改写",false);
            Long originalTime=captureTime(e);
            if(!q.has("date")&&originalTime!=null)put(q,"date",originalTime);
            if(!q.has("date")&&!m.inferredDate&&m.time!=0)put(q,"date",m.time);
            if(q.has("date")&&(dates!=DateWrite.KEEP||!Objects.equals(originalTime,q.getLong("date"))
                    ||e.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)==null)){
                long date=q.getLong("date");
                String dt=fmt(date,"yyyy:MM:dd HH:mm:ss"),offset=fmt(date,"XXX");
                if(dates!=DateWrite.KEEP&&format==PhotoFormat.JPEG){
                    // AndroidX can serialize these as LONG after reading a device screenshot.
                    // Use the preferred SHORT type for single values that fit without conversion loss.
                    for(String tag:new String[]{ExifInterface.TAG_IMAGE_WIDTH,ExifInterface.TAG_IMAGE_LENGTH,ExifInterface.TAG_ORIENTATION}){
                        byte[] raw=e.getAttributeBytes(tag);
                        int value=e.getAttributeInt(tag,-1);
                        if(raw!=null&&raw.length==4&&value>=0&&value<=65535)
                            e.setAttribute(tag,Integer.toString(value));
                    }
                }
                if("Z".equals(offset))offset="+00:00";
                for(String tag:new String[]{ExifInterface.TAG_DATETIME_ORIGINAL,ExifInterface.TAG_DATETIME_DIGITIZED,ExifInterface.TAG_DATETIME})
                    e.setAttribute(tag,dt);
                for(String tag:new String[]{ExifInterface.TAG_OFFSET_TIME_ORIGINAL,ExifInterface.TAG_OFFSET_TIME_DIGITIZED,ExifInterface.TAG_OFFSET_TIME})
                    e.setAttribute(tag,offset);
                for(String tag:new String[]{ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,ExifInterface.TAG_SUBSEC_TIME})
                    e.setAttribute(tag,fmt(date,"SSS"));
            }else if(dates!=DateWrite.KEEP&&originalTime!=null&&e.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)==null){
                String offset=fmt(originalTime,"XXX");
                e.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL,"Z".equals(offset)?"+00:00":offset);
            }
            double[] ll=coords(q.optString("gps")),existing=e.getLatLong();
            if(ll!=null&&(existing==null||Math.abs(existing[0]-ll[0])>0.00000051||Math.abs(existing[1]-ll[1])>0.00000051))
                e.setLatLong(ll[0],ll[1]);
            if(q.has("gps")&&q.optString("gps").isEmpty())
                for(String tag:new String[]{ExifInterface.TAG_GPS_LATITUDE,ExifInterface.TAG_GPS_LATITUDE_REF,
                        ExifInterface.TAG_GPS_LONGITUDE,ExifInterface.TAG_GPS_LONGITUDE_REF,
                        ExifInterface.TAG_GPS_ALTITUDE,ExifInterface.TAG_GPS_ALTITUDE_REF,
                        ExifInterface.TAG_GPS_DATESTAMP,ExifInterface.TAG_GPS_TIMESTAMP,
                        ExifInterface.TAG_GPS_PROCESSING_METHOD,ExifInterface.TAG_GPS_IMG_DIRECTION,
                        ExifInterface.TAG_GPS_IMG_DIRECTION_REF})
                    e.setAttribute(tag,null);
            for(String k:new String[]{"model","author"})if(q.has(k)){
                String val=q.getString(k),exifTag=k.equals("model")?ExifInterface.TAG_MODEL:ExifInterface.TAG_ARTIST;
                if(val.isEmpty())e.setAttribute(exifTag,null);
                else if(val.matches("[ -~]*"))e.setAttribute(exifTag,val);
            }
            byte[] xmpForWrite=dates!=DateWrite.KEEP&&q.has("date")?syncXmpDates(old,q.getLong("date")):old;
            e.setAttribute(ExifInterface.TAG_XMP,xml(q,xmpForWrite));e.saveAttributes();
            if(format!=PhotoFormat.JPEG)format.checkStatic(staged);
            if(off>0){
                long now;try(InputStream in=new FileInputStream(staged)){now=movieOffset(in,staged.length());}
                if(now<=0||!tail(original,off).equals(tail(staged,now)))throw new IOException("动态片段未通过校验");
                put(q,"motion",now);
            }
            ExifInterface saved=new ExifInterface(staged); readPhoto(check,saved);
            if(q.has("date")&&!Objects.equals(captureTime(saved),q.getLong("date")))throw new IOException("日期写入失败");
            if(dates!=DateWrite.KEEP){
                String dt=fmt(q.getLong("date"),"yyyy:MM:dd HH:mm:ss");
                for(String tag:new String[]{ExifInterface.TAG_DATETIME_ORIGINAL,ExifInterface.TAG_DATETIME_DIGITIZED,ExifInterface.TAG_DATETIME})
                    if(!dt.equals(saved.getAttribute(tag)))throw new IOException("日期字段校验失败，已保留原图");
                if(format==PhotoFormat.JPEG){
                    ExifInterface source=new ExifInterface(original);
                    for(String tag:new String[]{ExifInterface.TAG_IMAGE_WIDTH,ExifInterface.TAG_IMAGE_LENGTH,ExifInterface.TAG_ORIENTATION})
                        if(source.getAttributeInt(tag,-1)!=saved.getAttributeInt(tag,-1))throw new IOException("尺寸或方向校验失败，已保留原图");
                }
            }
            if(ll!=null){double[] v=saved.getLatLong();if(v==null||Math.abs(v[0]-ll[0])>0.00001||Math.abs(v[1]-ll[1])>0.00001)throw new IOException("坐标写入失败");}
            BitmapFactory.Options opts=new BitmapFactory.Options();opts.inJustDecodeBounds=true;
            BitmapFactory.decodeFile(staged.getPath(),opts);if(opts.outWidth<=0)throw new IOException("图像校验失败");
        }
        if(!check.has("tags")||!check.optString("tags").equals(q.optString("tags")))throw new IOException("标签未通过校验");
        if(m.video){
            for(String k:new String[]{"date","gps","note"})if(q.has(k)&&!Objects.equals(check.optString(k,""),q.optString(k,"")))
                throw new IOException("视频信息写入未通过校验");
        }
        return false;
    }
    // 只有在打开写入流前被拒绝才允许补授权。已经打开的流可能截断了文件，必须先回滚。
    static final class WriteDenied extends IOException {
        WriteDenied(Exception cause){super("没有获得此文件的写入权限",cause);}
    }
    private static OutputStream openForWrite(Context c,Media m)throws IOException{
        try{
            OutputStream out=c.getContentResolver().openOutputStream(m.uri,"rwt");
            if(out==null)throw new IOException("无法打开原件写入");
            return out;
        }catch(SecurityException denied){throw new WriteDenied(denied);}
        catch(FileNotFoundException error){
            // 有的媒体提供程序通过文件描述符返回 EACCES。文件不存在或存储异常不重试。
            if(error.getCause() instanceof android.system.ErrnoException&&
                    ((android.system.ErrnoException)error.getCause()).errno==android.system.OsConstants.EACCES)
                throw new WriteDenied(error);
            throw error;
        }
    }
    private static void send(Context c,Media m,File source,OutputStream stream,String expected)throws Exception{
        try(OutputStream out=stream;InputStream s=new FileInputStream(source)){copy(s,out);}
        if(!expected.equals(hash(m.open(c,true))))throw new IOException("文件回读失败");
    }
    static Uri duplicate(Context c,Media m,File file,String folder,String newName)throws Exception{
        return duplicate(c,m,file,folder,newName,null);
    }
    static Uri duplicate(Context c,Media m,File file,String folder,String newName,String expected)throws Exception{
        return duplicateAt(c,m,file,"DCIM/"+folder+"/",newName,expected,null,null);
    }
    // 另存和确认回收之间，用户可能切换到其他图库。用写入时的内容核对两份文件。
    static final class Replacement {
        final Media original;
        Media copy;
        private String originalHash,copyHash;
        private long copyBytes;
        Replacement(Media original){this.original=original;}
        void verifyCopy(Context c)throws Exception{
            if(copy==null||copy.size!=copyBytes||!copyHash.equals(hash(copy.open(c,true),copyBytes)))
                throw new IOException("新副本已变化，已保留原件");
        }
        void verifyBeforeTrash(Context c)throws Exception{
            verifyCopy(c);
            if(!originalHash.equals(hash(original.open(c,true),original.size)))
                throw new IOException("原件内容已变化，已取消回收");
            Store.get(c).checkedSnapshot(original);
            Store.get(c).checkedSnapshot(copy);
        }
    }
    private static Uri duplicateAt(Context c,Media m,File file,String relativePath,String newName,String expected,Long dateTaken,Replacement replacement)throws Exception{
        ContentResolver resolver=c.getContentResolver();ContentValues v=new ContentValues();
        String mime=m.mime;
        if(!m.video){
            PhotoFormat format=PhotoFormat.detect(file);
            if(format==PhotoFormat.UNKNOWN)throw new IOException("无法确认副本格式");
            mime=format.mime;newName=format.copyName(newName);
        }
        Uri collection=m.video?MediaStore.Video.Media.getContentUri("external_primary"):MediaStore.Images.Media.getContentUri("external_primary");
        v.put("_display_name",newName);v.put("mime_type",mime);v.put("relative_path",relativePath);v.put("is_pending",1);
        if(dateTaken!=null&&dateTaken>=0)v.put(MediaStore.MediaColumns.DATE_TAKEN,dateTaken);
        Uri dst=null;
        try{dst=resolver.insert(collection,v);}catch(IllegalArgumentException invalidPath){
            if("DCIM/拾光/".equals(relativePath))throw invalidPath;
        }
        if(dst==null&&!"DCIM/拾光/".equals(relativePath)){
            v.put("relative_path","DCIM/拾光/");
            dst=resolver.insert(collection,v);
        }
        if(dst==null)throw new IOException("无法新建");
        boolean discardPending=true;
        try{
            // 普通另存边写边计算源文件摘要；恢复副本仍以写入日志里的原件摘要为准。
            // 写入流正常关闭并不保证系统实际保存了全部字节，校验通过之前保持待发布状态。
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            try(InputStream in=new DigestInputStream(new FileInputStream(file),digest);OutputStream o=resolver.openOutputStream(dst)){
                if(o==null)throw new IOException("无法写入副本");copy(in,o);
            }
            String source=expected==null?Base64.encodeToString(digest.digest(),Base64.NO_WRAP):expected;
            InputStream saved=resolver.openInputStream(dst);
            if(saved==null||!source.equals(hash(saved)))throw new IOException(expected==null?
                    "副本回读校验失败，未发布到系统图库":"恢复副本校验失败，临时原件已保留");
            if(replacement!=null){replacement.copyHash=source;replacement.copyBytes=file.length();}
            v.clear();v.put("is_pending",0);
            // 系统可能已经发布成功却丢失回执。只有确认仍待发布时才清理，绝不盲删或再次写入。
            discardPending=false;
            Exception failure;
            try{
                if(resolver.update(dst,v,null,null)==1)return dst;
                failure=new IOException("副本未能发布到系统图库");
            }catch(RuntimeException lost){failure=lost;}
            try(Cursor row=resolver.query(dst,new String[]{"_id","is_pending","_size"},null,null,null)){
                if(row!=null&&row.getCount()==1&&row.moveToFirst()&&!row.isNull(0)&&!row.isNull(1)
                        &&row.getLong(0)==ContentUris.parseId(dst)){
                    discardPending=row.getInt(1)==1;
                    if(row.getInt(1)==0&&row.getLong(2)==file.length()){
                        InputStream confirmed=resolver.openInputStream(dst);
                        if(confirmed!=null&&source.equals(hash(confirmed,file.length())))return dst;
                    }
                }
            }catch(Exception unavailable){failure.addSuppressed(unavailable);}
            throw new IOException(discardPending?"副本未能发布到系统图库":"副本发布状态未知，请先核对系统图库，不要重复另存",failure);
        }catch(Exception ex){
            if(discardPending)try{resolver.delete(dst,"is_pending=1",null);}catch(RuntimeException cleanup){ex.addSuppressed(cleanup);}
            throw ex;
        }
    }
    static Uri edit(Context c,Media m,JSONObject q,boolean asCopy)throws Exception{
        return edit(c,m,q,asCopy,DateWrite.KEEP);
    }
    // 只有用户明确选择后才把主画面转成普通 JPEG；绝不把重新编码的画面写回原件。
    static Uri staticCopy(Context c,Media m,JSONObject q,DateWrite mode)throws Exception{
        if(m.video||q.optBoolean("local")||q.has("overrides"))throw new IOException("请重新读取原件后再另存");
        File plain=File.createTempFile("still-",".jpg",c.getCacheDir()),staged=null;
        try{
            staged=File.createTempFile("still-edit-",".jpg",c.getCacheDir());
            Bitmap image;
            try{image=Engine.photo(c,m,5120,16000000);}
            catch(IOException|IllegalArgumentException e){throw new UnsupportedPhoto("无法解码静态画面",false);}
            try(FileOutputStream out=new FileOutputStream(plain)){
                if(android.os.Build.VERSION.SDK_INT>=34&&image.hasGainmap())image.setGainmap(null);
                if(!image.compress(Bitmap.CompressFormat.JPEG,96,out))throw new IOException("不能生成静态照片");
            }finally{image.recycle();}
            q.remove("motion");
            Media still=new Media();still.mime="image/jpeg";
            prepare(plain,staged,still,q,mode);
            // 另存不会写原件，但也不能把已经换掉的素材作为用户选中的照片发布。
            requireSource(c,m,m.size);
            return duplicate(c,still,staged,"拾光","SG_"+m.name);
        }finally{
            plain.delete();if(staged!=null)staged.delete();
        }
    }
    static void requireSource(Context c,Media m,long size)throws IOException,InterruptedException{
        if(!m.matchesRecord(c,size))throw new IOException("文件仍在变化或原件已更换，请刷新后重试");
    }
    // 此异常只能出现在原件已通过逐字节回读之后，绝不能再进入覆盖或补授权队列。
    static final class LocalSaveFailed extends IOException {
        LocalSaveFailed(RuntimeException cause){super("原件已写入，但本机记录未更新",cause);}
    }
    static Uri edit(Context c,Media m,JSONObject q,boolean asCopy,DateWrite dates)throws Exception{
        return edit(c,m,q,asCopy,dates,Collections.emptySet());
    }
    static Uri edit(Context c,Media m,JSONObject q,boolean asCopy,DateWrite dates,Set<String> changed)throws Exception{
        return edit(c,m,q,asCopy,dates,changed,null);
    }
    static Uri edit(Context c,Media m,JSONObject q,boolean asCopy,DateWrite dates,Set<String> changed,Replacement replacement)throws Exception{
        if(q.optBoolean("local")||q.has("overrides"))throw new IOException("请重新读取原件后再保存");
        if(!asCopy&&android.os.Build.VERSION.SDK_INT<30)throw new IOException("Android 10 请使用另存新图");
        if(!m.writable())throw new IOException("暂不支持此格式");
        File dir=c.getCacheDir();
        if(dir.getUsableSpace()<m.size*3+67108864L)throw new IOException("空间不足");
        File source=asCopy?File.createTempFile("source-", ".tmp",dir):WriteRecovery.create(c);
        File tmp=null;
        boolean incomplete=false;
        try{
            tmp=File.createTempFile("stage-", ".tmp",dir);
            MessageDigest digest=replacement==null?null:MessageDigest.getInstance("SHA-256");
            try(InputStream s=m.open(c,true);FileOutputStream out=new FileOutputStream(source)){
                copy(digest==null?s:new DigestInputStream(s,digest),out);out.getFD().sync();
            }
            if(replacement!=null)replacement.originalHash=Base64.encodeToString(digest.digest(),Base64.NO_WRAP);
            if(source.length()!=m.size){
                if(dates!=DateWrite.ONLY||!m.matchesCompletedPhoto(c,source.length()))
                    throw new IOException("文件仍在变化或原件已更换，请刷新后重试");
                // 使用这次完整读取的原件重新取元数据，不沿用相机写入期间读到的旧字段。
                long target=q.getLong("date");
                for(Iterator<String> it=q.keys();it.hasNext();){it.next();it.remove();}
                readPhoto(q,new ExifInterface(source));
                if(!q.has("tags"))put(q,"tags","");
                put(q,"date",target);
            }
            prepare(source,tmp,m,q,dates);
            if(asCopy){
                requireSource(c,m,source.length());
                String relativePath=replacement!=null?safeRelativePath(m):"DCIM/拾光/";
                Long dateTaken=q.has("date")?q.getLong("date"):null;
                return duplicateAt(c,m,tmp,relativePath,"SG_"+m.name,null,dateTaken,replacement);
            }
            String savedHash=hash(new FileInputStream(tmp)),originalHash=hash(new FileInputStream(source));
            if(!originalHash.equals(hash(m.open(c,true))))throw new IOException("文件正在被其他应用修改");
            Store.get(c).checkedSnapshot(m);
            WriteRecovery.arm(source,m,originalHash,savedHash);
            // 大小相同也可能是同一地址的新记录。先完成耗时的准备和散列，再紧贴写入操作复核身份。
            requireSource(c,m,source.length());
            incomplete=true;
            OutputStream stream;
            try{stream=openForWrite(c,m);}catch(WriteDenied denied){incomplete=false;throw denied;}
            boolean wroteTmp=false;
            try{
                try(OutputStream out=stream;InputStream s=new FileInputStream(tmp)){copy(s,out);}
                wroteTmp=true;
                if(!savedHash.equals(hash(m.open(c,true))))throw new IOException("文件回读失败");
                incomplete=false;
            }catch(Exception ex){
                try{
                    if(!m.matchesRecord(c,-1))throw new IOException("记录已变化");
                    // 若回读成功且内容既非原件也非本次写入版本，说明期间被外部应用改写，绝不覆盖回滚。
                    if(wroteTmp){
                        String currentHash=null;
                        try{currentHash=hash(m.open(c,true));}catch(IOException unreadable){currentHash=null;}
                        if(currentHash!=null&&!currentHash.equals(originalHash)&&!currentHash.equals(savedHash))
                            throw new IOException("文件已被其他应用修改");
                    }
                    send(c,m,source,openForWrite(c,m),originalHash);incomplete=false;
                }catch(Exception failed){
                    throw new IOException("未能确认原件完整，请到工具页恢复为副本，不要卸载应用",failed);
                }
                throw ex;
            }
            // 只有原件回读成功后，才撤下本次明确写入的字段对应的本机覆盖值。
            // q 保持为文件数据，调用方还要用它核对系统时间，不能混入本机日期。
            JSONObject remaining=localChanges(m);
            for(String key:changed)remaining.remove(key);
            if(dates!=DateWrite.KEEP)remaining.remove("date");
            q.remove("stamp");
            try{Store.get(c).saveFileEdit(m,withLocal(q,remaining));}catch(RuntimeException failed){throw new LocalSaveFailed(failed);}
            return m.uri;
        }finally{
            if(tmp!=null)tmp.delete();
            if(asCopy)source.delete();else WriteRecovery.finish(source,incomplete);
        }
    }
}
