package cn.shiguang.gallery;

import android.graphics.*;
import android.hardware.Camera;
import android.view.*;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.google.zxing.qrcode.QRCodeWriter;
import java.util.*;

/** 单帧解码，只在扫码页面打开相机。不拍照、不向相册写入预览帧。 */
@SuppressWarnings("deprecation")
final class MoveQr implements TextureView.SurfaceTextureListener {
    final MoveActivity a;
    final TextureView view;
    private Camera camera;
    private boolean closed;
    MoveQr(MoveActivity a){this.a=a;view=new TextureView(a);view.setSurfaceTextureListener(this);}
    static Bitmap encode(String text)throws Exception{
        BitMatrix bits=new QRCodeWriter().encode(text,BarcodeFormat.QR_CODE,720,720);
        int n=bits.getWidth();int[] pixels=new int[n*n];
        for(int y=0;y<n;y++)for(int x=0;x<n;x++)pixels[y*n+x]=bits.get(x,y)?0xff102622:Color.WHITE;
        return Bitmap.createBitmap(pixels,n,n,Bitmap.Config.ARGB_8888);
    }
    static String decode(LuminanceSource source)throws Exception{
        String value=new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(source)),Collections.singletonMap(DecodeHintType.TRY_HARDER,true)).getText();
        new MoveLink.Ticket(value);return value;
    }
    public void onSurfaceTextureAvailable(SurfaceTexture surface,int w,int h){
        if(closed)return;
        try{
            int id=0;Camera.CameraInfo info=new Camera.CameraInfo();
            for(int i=0;i<Camera.getNumberOfCameras();i++){Camera.getCameraInfo(i,info);id=i;if(info.facing==Camera.CameraInfo.CAMERA_FACING_BACK)break;}
            camera=Camera.open(id);Camera.Parameters p=camera.getParameters();
            Camera.Size size=Collections.min(p.getSupportedPreviewSizes(),Comparator.comparingInt(s->Math.abs(s.width-1280)+Math.abs(s.height-720)));
            p.setPreviewSize(size.width,size.height);p.setPreviewFormat(ImageFormat.NV21);
            if(p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            camera.setParameters(p);int angle=a.getWindowManager().getDefaultDisplay().getRotation()*90;
            int rotation=info.facing==Camera.CameraInfo.CAMERA_FACING_FRONT?(360-(info.orientation+angle)%360)%360:(info.orientation-angle+360)%360;
            camera.setDisplayOrientation(rotation);float ratio=(rotation%180==0?(float)size.width/size.height:(float)size.height/size.width);
            Matrix fit=new Matrix();float stretch=ratio*h/w;fit.setScale(Math.max(1,stretch),Math.max(1,1/stretch),w/2f,h/2f);view.setTransform(fit);
            camera.setPreviewTexture(surface);camera.startPreview();next();
        }catch(Exception e){close();a.scanError();}
    }
    private void next(){
        if(closed||camera==null)return;
        camera.setOneShotPreviewCallback((pixels,cam)->{
            if(closed||cam!=camera)return;
            Camera.Size s=cam.getParameters().getPreviewSize();
            a.io.execute(()->{
                try{
                    String value=decode(new PlanarYUVLuminanceSource(pixels,s.width,s.height,0,0,s.width,s.height,false));
                    a.ui.post(()->{if(!closed){close();a.scanned(value);}});
                }catch(NotFoundException|ChecksumException|FormatException unreadable){a.ui.postDelayed(this::next,100);}
                catch(Exception wrong){a.ui.post(()->{if(!closed){a.toast("不是有效的拾光换机码");a.ui.postDelayed(this::next,1200);}});}
            });
        });
    }
    void close(){
        closed=true;
        if(camera!=null){try{camera.setOneShotPreviewCallback(null);camera.stopPreview();}catch(RuntimeException ignored){}camera.release();camera=null;}
    }
    public boolean onSurfaceTextureDestroyed(SurfaceTexture surface){close();return true;}
    public void onSurfaceTextureSizeChanged(SurfaceTexture surface,int w,int h){}
    public void onSurfaceTextureUpdated(SurfaceTexture surface){}
}
