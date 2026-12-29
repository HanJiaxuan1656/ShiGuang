package cn.shiguang.gallery;

import android.content.Context;
import android.net.*;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.*;
import java.net.*;
import java.security.*;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.*;
import javax.net.ssl.*;

/** 只在用户打开的换机页面内监听。二维码绑定本次 TLS 证书和一次性邀请，不做网络发现。 */
final class MoveLink implements Closeable {
    private static final String ALIAS="shiguang.transfer.once";
    private static final SecureRandom RANDOM=new SecureRandom();
    private static final int TTL=5*60*1000, IDLE=10*60*1000;
    private volatile ServerSocket listener;
    private volatile Socket connection;
    private volatile boolean stopped;
    interface Invite {void ready(String text);}
    static final class Ticket {
        final InetAddress host;final int port;final String pin,secret;
        Ticket(String text)throws Exception{
            if(text==null||text.length()>200)throw invalid();String[] fields=text.split("\\|",-1);
            if(fields.length!=5||!fields[0].equals("SGMOVE1")||!fields[1].matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")||
                    !fields[2].matches("[0-9]{1,5}")||!fields[3].matches("[a-zA-Z0-9+/]{43}=")||!fields[4].matches("[a-zA-Z0-9+/]{43}="))throw invalid();
            byte[] address=new byte[4];int i=0;for(String part:fields[1].split("\\.")){
                int v=Integer.parseInt(part);if(v>255)throw invalid();address[i++]=(byte)v;
            }
            host=InetAddress.getByAddress(address);port=Integer.parseInt(fields[2]);pin=fields[3];secret=fields[4];
            if(!host.isSiteLocalAddress()||!host.getHostAddress().equals(fields[1])||port<1024||port>65535)throw invalid();
        }
        private static IOException invalid(){return new IOException("请扫描旧手机拾光显示的本次换机码");}
    }
    static String invite(InetAddress address,int port,X509Certificate cert)throws Exception{
        byte[] random=new byte[32];RANDOM.nextBytes(random);
        return "SGMOVE1|"+address.getHostAddress()+"|"+port+"|"+MoveTransfer.digest(cert.getEncoded())+"|"+Base64.encodeToString(random,Base64.NO_WRAP);
    }
    private static final class Route {
        InetAddress address;Network network;
        Route(InetAddress ip,Network net){address=ip;network=net;}
    }
    // IpPrefix(InetAddress,int) 直到 API 33 才是公开接口，Android 10–12 也要能扫码接收。
    static boolean sameSubnet(InetAddress local,int prefix,InetAddress peer){
        if(!(local instanceof Inet4Address)||!(peer instanceof Inet4Address)||prefix<=0||prefix>32)return false;
        byte[] a=local.getAddress(),b=peer.getAddress();
        for(int i=0;i<prefix;i++)if(((a[i/8]^b[i/8])&(128>>(i%8)))!=0)return false;
        return true;
    }
    private static Route route(Context c,InetAddress peer)throws IOException{
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
        for(Network n:cm.getAllNetworks()){
            NetworkCapabilities caps=cm.getNetworkCapabilities(n);LinkProperties props=cm.getLinkProperties(n);
            if(caps==null||props==null||!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)&&!caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))continue;
            for(LinkAddress a:props.getLinkAddresses()){
                InetAddress local=a.getAddress();if(!(local instanceof Inet4Address)||!local.isSiteLocalAddress())continue;
                if(peer==null||sameSubnet(local,a.getPrefixLength(),peer))return new Route(local,n);
            }
        }
        // 热点宿主机通常没有对应的上行 Wi-Fi Network，只使用它自己的局域网网卡。
        Enumeration<NetworkInterface> interfaces=NetworkInterface.getNetworkInterfaces();
        if(interfaces!=null)for(NetworkInterface ni:Collections.list(interfaces)){
            if(!ni.isUp()||!ni.getName().matches("(wlan|ap|swlan|softap|eth|wifi|p2p).*"))continue;
            for(InterfaceAddress a:ni.getInterfaceAddresses()){
                InetAddress local=a.getAddress();if(!(local instanceof Inet4Address)||!local.isSiteLocalAddress())continue;
                if(peer==null||sameSubnet(local,a.getNetworkPrefixLength(),peer))return new Route(local,null);
            }
        }
        throw new IOException("请将两台手机连到同一 Wi-Fi 或手机热点，确认局域网访问未被隔离");
    }
    private static KeyStore keys()throws Exception{
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);return ks;
    }
    private static KeyStore generate()throws Exception{
        KeyPairGenerator gen=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore");
        gen.initialize(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN|KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_NONE).build());
        gen.generateKeyPair();return keys();
    }
    static SSLContext serverContext(PrivateKey privateKey,X509Certificate certificate)throws Exception{
        X509ExtendedKeyManager manager=new X509ExtendedKeyManager(){
            public String[] getClientAliases(String key,Principal[] issuers){return null;}
            public String chooseClientAlias(String[] keys,Principal[] issuers,Socket socket){return null;}
            public String[] getServerAliases(String key,Principal[] issuers){return "EC".equals(key)?new String[]{ALIAS}:null;}
            public String chooseServerAlias(String key,Principal[] issuers,Socket socket){return "EC".equals(key)?ALIAS:null;}
            public String chooseEngineServerAlias(String key,Principal[] issuers,SSLEngine engine){return chooseServerAlias(key,issuers,null);}
            public X509Certificate[] getCertificateChain(String alias){return new X509Certificate[]{certificate};}
            public PrivateKey getPrivateKey(String alias){return privateKey;}
        };
        SSLContext tls=SSLContext.getInstance("TLS");tls.init(new KeyManager[]{manager},null,null);return tls;
    }
    static SSLContext clientContext(String pin)throws Exception{
        X509TrustManager trust=new X509TrustManager(){
            public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
            public void checkClientTrusted(X509Certificate[] chain,String auth)throws CertificateException{throw new CertificateException();}
            public void checkServerTrusted(X509Certificate[] chain,String auth)throws CertificateException{
                try{
                    if(chain!=null&&chain.length==1&&pin.equals(MoveTransfer.digest(chain[0].getEncoded())))return;
                }catch(Exception e){throw new CertificateException(e);}
                throw new CertificateException("换机码与对方设备不匹配");
            }
        };
        SSLContext tls=SSLContext.getInstance("TLS");tls.init(null,new TrustManager[]{trust},null);return tls;
    }
    static DataInputStream input(InputStream in){return new DataInputStream(new BufferedInputStream(in,128*1024));}
    static DataOutputStream output(OutputStream out){return new DataOutputStream(new BufferedOutputStream(out,128*1024));}
    private void checkOpen()throws InterruptedIOException{if(stopped||Thread.currentThread().isInterrupted())throw new InterruptedIOException("已取消");}
    String host(MoveTransfer job,boolean ai,Invite qr,MoveTransfer.Confirm confirm)throws Exception{
        job.ready();Route local=route(job.c,null);
        try{
            KeyStore ks=generate();X509Certificate cert=(X509Certificate)ks.getCertificate(ALIAS);
            SSLContext ctx=serverContext((PrivateKey)ks.getKey(ALIAS,null),cert);
            try(SSLServerSocket server=(SSLServerSocket)ctx.getServerSocketFactory().createServerSocket(0,4,local.address)){
                listener=server;checkOpen();
                long deadline=System.currentTimeMillis()+TTL;
                int attempts=0;
                String text=invite(local.address,server.getLocalPort(),cert);Ticket ticket=new Ticket(text);
                qr.ready(text);
                while(true){
                    long left=deadline-System.currentTimeMillis();
                    if(left<=0)throw new SocketTimeoutException("配对超时，请重新生成换机码");
                    server.setSoTimeout((int)Math.min(left,TTL));
                    SSLSocket s=(SSLSocket)server.accept();
                    checkOpen();
                    DataInputStream in;DataOutputStream out;
                    try{
                        s.setKeepAlive(true);s.setSoTimeout(15000);s.startHandshake();
                        in=input(s.getInputStream());out=output(s.getOutputStream());
                        byte[] sent;
                        try{sent=Base64.decode(in.readUTF(),2);}catch(IllegalArgumentException bad){sent=new byte[0];}
                        if(!MessageDigest.isEqual(Base64.decode(ticket.secret,2),sent)){
                            try{s.close();}catch(IOException ignored){}
                            if(++attempts>=16)throw new IOException("多次配对失败，请重新生成换机码");
                            continue;
                        }
                        connection=s;server.close();
                    }catch(IOException unauthenticated){
                        try{s.close();}catch(IOException ignored){}
                        if(++attempts>=16)throw unauthenticated;
                        continue;
                    }
                    try{return sendAuthenticated(s,in,out,job,ai,confirm);}finally{try{s.close();}catch(IOException ignored){}}
                }
            }
        }finally{try{keys().deleteEntry(ALIAS);}catch(Exception ignored){}close();}
    }
    static String send(SSLSocket socket,Ticket ticket,MoveTransfer job,boolean ai,MoveTransfer.Confirm confirm)throws Exception{
        DataInputStream in=input(socket.getInputStream());DataOutputStream out=output(socket.getOutputStream());
        byte[] sent;
        try{sent=Base64.decode(in.readUTF(),2);}catch(IllegalArgumentException bad){throw new IOException("配对不匹配，请重新扫码",bad);}
        if(!MessageDigest.isEqual(Base64.decode(ticket.secret,2),sent))throw new IOException("配对不匹配，请重新扫码");
        return sendAuthenticated(socket,in,out,job,ai,confirm);
    }
    private static String sendAuthenticated(SSLSocket socket,DataInputStream in,DataOutputStream out,MoveTransfer job,boolean ai,MoveTransfer.Confirm confirm)throws Exception{
        String code=String.format(Locale.ROOT,"%06d",RANDOM.nextInt(1000000));out.writeUTF(code);out.flush();
        confirm.ask("核对新手机上显示的数字\n\n"+code+"\n\n只有两边一致才允许发送全部原件、个人信息及搜索记录。请勿向陌生人确认。");
        socket.setSoTimeout(IDLE);out.writeBoolean(true);out.flush();job.send(out,in,ai);
        job.status.show("等待新机复核并保存整理记录…",0,0);
        return in.readUTF();
    }
    MoveBook.Result join(String text,MoveTransfer job,MoveTransfer.Confirm confirm)throws Exception{
        Ticket t=new Ticket(text);Route local=route(job.c,t.host);job.ready();
        try(Socket raw=new Socket()){
            connection=raw;checkOpen();raw.setKeepAlive(true);if(local.network!=null)local.network.bindSocket(raw);
            raw.bind(new InetSocketAddress(local.address,0));raw.connect(new InetSocketAddress(t.host,t.port),15000);
            try(SSLSocket socket=(SSLSocket)clientContext(t.pin).getSocketFactory().createSocket(raw,t.host.getHostAddress(),t.port,true)){
                socket.setSoTimeout(15000);socket.startHandshake();return receive(socket,t,job,confirm);
            }
        }finally{close();}
    }
    static MoveBook.Result receive(SSLSocket socket,Ticket t,MoveTransfer job,MoveTransfer.Confirm confirm)throws Exception{
        DataOutputStream out=output(socket.getOutputStream());DataInputStream in=input(socket.getInputStream());
        out.writeUTF(t.secret);out.flush();String code=in.readUTF();if(!code.matches("[0-9]{6}"))throw new IOException("配对中断");
        job.status.show("核对码  "+code+"\n请在旧手机上核对后确认发送",0,0);socket.setSoTimeout(TTL);
        if(!in.readBoolean())throw new IOException("对方取消了迁移");socket.setSoTimeout(IDLE);
        job.status.show("旧手机正在核对图库，请保持两台手机亮屏并停留在本页…",0,0);
        // 生成清单、等待确认和逐项回读可能较慢；只有正在收取正文时才收紧网络空闲超时。
        job.deadline=streaming->socket.setSoTimeout(streaming?90000:IDLE);
        MoveBook.Result result=job.receive(in,out,confirm);
        try{
            String receipt=(result.complete()?"新机已完成核对。":"新机有未处理项，请查看新机结果。")+"\n"+result.message();
            if(receipt.length()>10000){
                int cut=Character.isHighSurrogate(receipt.charAt(9999))?9999:10000;
                receipt=receipt.substring(0,cut)+"…请查看新手机";
            }
            out.writeUTF(receipt);out.flush();
        }
        catch(IOException lost){/* 本机已落盘，对端未收到回执时会提示核对。 */}
        return result;
    }
    public void close(){
        stopped=true;
        try{if(listener!=null)listener.close();}catch(IOException ignored){}
        try{if(connection!=null)connection.close();}catch(IOException ignored){}
    }
}
