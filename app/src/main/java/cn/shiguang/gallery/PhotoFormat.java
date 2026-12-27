package cn.shiguang.gallery;

import java.io.*;
import java.util.Locale;

/** 聊天软件导出的 .jpg 不一定是 JPEG。仅以原件字节决定能否写入、如何保护动画和副本后缀。 */
enum PhotoFormat {
    JPEG("image/jpeg",".jpg"), PNG("image/png",".png"), WEBP("image/webp",".webp"), UNKNOWN("","");
    final String mime,extension;
    PhotoFormat(String mime,String extension){this.mime=mime;this.extension=extension;}

    static PhotoFormat detect(BufferedInputStream in)throws IOException{
        // 内容提供程序允许短读。探测之后复位，让 EXIF 解析器从文件开头读取同一条流。
        in.mark(12);
        try{
            DataInputStream header=new DataInputStream(in);
            int first=header.readInt();
            if((first>>>8)==0xffd8ff)return JPEG;
            if(first==0x89504e47&&header.readInt()==0x0d0a1a0a)return PNG;
            if(first==0x52494646){header.readInt();if(header.readInt()==0x57454250)return WEBP;}
            return UNKNOWN;
        }catch(EOFException shortFile){return UNKNOWN;}
        finally{in.reset();}
    }
    static PhotoFormat detect(File file)throws IOException{
        try(BufferedInputStream in=new BufferedInputStream(new FileInputStream(file))){return detect(in);}
    }
    String copyName(String name){
        int dot=name.lastIndexOf('.');
        String suffix=dot<0?"":name.substring(dot).toLowerCase(Locale.ROOT);
        if(extension.equals(suffix)||this==JPEG&&suffix.equals(".jpeg"))return name;
        return (dot>0?name.substring(0,dot):name)+extension;
    }
    // 跳过压缩数据而不是在固定长度的前缀中搜索字符串。较大的色彩配置不会遮住动画标记。
    void checkStatic(File file)throws IOException{
        try(RandomAccessFile r=new RandomAccessFile(file,"r")){
            boolean png=this==PNG;
            long pos=png?8:12;
            if(!png){
                r.seek(4);
                if(Integer.toUnsignedLong(Integer.reverseBytes(r.readInt()))+8!=r.length())throw new IOException("WebP 长度不符");
            }
            boolean pixels=false;
            while(pos+8<=r.length()){
                r.seek(pos);
                int first=r.readInt(),second=r.readInt();
                int type=png?second:first;
                long length=Integer.toUnsignedLong(png?first:Integer.reverseBytes(second));
                pos+=8+length+(png?4:length%2);
                if(pos>r.length())throw new IOException("图片数据不完整");
                if(png){
                    if(type==0x6163544c||type==0x6663544c)throw new IOException("不能改写动画 PNG"); // acTL、fcTL
                    if(type==0x49444154)pixels=true; // IDAT
                    if(type==0x49454e44&&pixels&&pos==r.length())return; // IEND
                }else{
                    if(type==0x414e494d||type==0x414e4d46||type==0x56503858&&length>0&&(r.readUnsignedByte()&2)!=0)
                        throw new IOException("不能改写动画 WebP"); // ANIM、ANMF、VP8X 动画位
                    if(type==0x56503820||type==0x5650384c)pixels=true; // VP8、VP8L
                }
            }
            if(png||!pixels||pos!=r.length())throw new IOException("无法确认图片结构");
        }
    }
}
