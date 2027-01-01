package dev.codexlan.remote;

import org.json.JSONObject;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

final class RemoteApi {
    static final class ApiException extends Exception {
        final int status;
        final boolean notDelivered;
        ApiException(int status,String message){this(status,message,false);}
        ApiException(int status,String message,boolean notDelivered){super(message);this.status=status;this.notDelivered=notDelivered;}
    }
    final String address;
    final String fingerprint;
    volatile String token;
    private final boolean easytier;
    volatile Object forwardGeneration;
    private final SSLContext ssl;
    private final javax.net.ssl.SSLSocketFactory socketFactory;
    private final javax.net.ssl.HostnameVerifier verifier;
    private volatile boolean retired;
    private final Set<HttpsURLConnection> connections = ConcurrentHashMap.newKeySet();
    RemoteApi(String address, String fingerprint, String token) throws Exception {
        this(address,fingerprint,token,false);
    }
    RemoteApi(String address, String fingerprint, String token,boolean easytier) throws Exception {
        this.easytier=easytier;
        URI uri = new URI(address.trim());
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null || !(uri.getPath().isEmpty() || uri.getPath().equals("/"))) throw new Exception("请输入 https://电脑IP:端口");
        this.address = address.trim().replaceAll("/+$", "");
        this.fingerprint = fingerprint.replace(":", "").replaceAll("\\s", "").toLowerCase(java.util.Locale.ROOT);
        if (!this.fingerprint.matches("[a-f0-9]{64}")) throw new Exception("证书指纹应为 64 位十六进制字符");
        this.token = token;
        ssl = SSLContext.getInstance("TLS");
        ssl.init(null, new TrustManager[] { new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            public void checkClientTrusted(X509Certificate[] chain, String auth) throws java.security.cert.CertificateException { throw new java.security.cert.CertificateException("仅支持服务端证书"); }
            public void checkServerTrusted(X509Certificate[] chain, String auth) throws java.security.cert.CertificateException {
                try {
                    if (chain == null || chain.length == 0) throw new Exception();
                    chain[0].checkValidity();
                    if (!matches(chain[0])) throw new Exception();
                } catch (Exception error) { throw new java.security.cert.CertificateException("电脑证书与配对指纹不符或已过期"); }
            }
        } }, new java.security.SecureRandom());
        socketFactory=ssl.getSocketFactory();
        verifier=(host,session)->{try{return matches(session.getPeerCertificates()[0]);}catch(Exception e){return false;}};
    }
    private RemoteApi(RemoteApi owner){easytier=owner.easytier;address=owner.address;fingerprint=owner.fingerprint;token=owner.token;ssl=owner.ssl;socketFactory=owner.socketFactory;verifier=owner.verifier;}
    // Share TLS sessions and connection-pool identity, with independent cancellation.
    RemoteApi readChannel(){return new RemoteApi(this);}
    void prepareAddress() throws java.io.IOException {
        if(easytier)EasyTierService.channel(fingerprint,address,true);
    }
    private HttpsURLConnection connect(String path)throws Exception {
        // A loopback forward carries end-to-end TLS. Credentials are usable only
        // after the same pinned gateway certificate passes the existing checks.
        boolean pairing=token==null && ("/v1/info".equals(path) || "/v1/pair".equals(path));
        EasyTierLinks links=easytier?EasyTierService.channel(fingerprint,address,pairing):null;
        forwardGeneration=links==null?null:links.generation;
        HttpsURLConnection c;
        if(links!=null){
            String target=EasyTierLinks.target(links.profile,address);
            int local=links.port(fingerprint,target);
            if(local==0)throw new java.io.IOException("应用内连接已更新，请重试");
            c=(HttpsURLConnection)new URL("https","127.0.0.1",local,path)
                    .openConnection(java.net.Proxy.NO_PROXY);
        }else c=(HttpsURLConnection)new URL(address+path).openConnection();
        c.setSSLSocketFactory(socketFactory);
        c.setHostnameVerifier(verifier);
        c.setInstanceFollowRedirects(false);
        connections.add(c);
        if (retired) {
            connections.remove(c);
            c.disconnect();
            throw new java.io.InterruptedIOException("读取已取消");
        }
        return c;
    }

    private boolean matches(java.security.cert.Certificate cert) throws Exception {
        byte[] expected = new byte[32];
        for (int i = 0; i < 32; i++) expected[i] = (byte) Integer.parseInt(fingerprint.substring(i * 2, i * 2 + 2), 16);
        return MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()));
    }
    JSONObject call(String method, String path, JSONObject body, String operationId) throws Exception {
        return call(method,path,body,operationId,8000,30000);
    }
    JSONObject call(String method, String path, JSONObject body, String operationId,int connectTimeout,int readTimeout) throws Exception {
        HttpsURLConnection connection=connect(path);
        try {
            connection.setConnectTimeout(connectTimeout); connection.setReadTimeout(readTimeout);
            connection.setRequestMethod(method); connection.setRequestProperty("Accept", "application/json");
            if (token != null && !token.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + token);
            if (operationId != null) connection.setRequestProperty("Idempotency-Key", operationId);
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true); connection.setRequestProperty("Content-Type", "application/json"); connection.setFixedLengthStreamingMode(bytes.length);
                try (java.io.OutputStream out = connection.getOutputStream()) { out.write(bytes); }
            }
            return response(connection);
        } finally { connections.remove(connection); connection.disconnect(); }
    }
    private JSONObject response(HttpsURLConnection connection)throws Exception {
        int status = connection.getResponseCode();
        InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        if (input == null) throw new Exception("电脑未返回数据（" + status + "）");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (input) {
            byte[] buffer = new byte[8192]; int read;
            while ((read = input.read(buffer)) != -1) { if (bytes.size() + read > 8 * 1024 * 1024) throw new Exception("返回内容过大"); bytes.write(buffer, 0, read); }
        }
        JSONObject result = new JSONObject(bytes.toString("UTF-8"));
        if (status != 200) throw new ApiException(status,result.optString("error", "请求失败（" + status + "）"),Boolean.TRUE.equals(result.opt("notDelivered")));
        return result;
    }
    private static String attachmentPath(String threadId)throws Exception {
        return "/v1/attachments?threadId="+java.net.URLEncoder.encode(threadId,"UTF-8");
    }
    String upload(String threadId, ComposerDraft.File file,InputStream input,long budget,java.util.function.LongConsumer progress)throws Exception{
        String path=attachmentPath(threadId)+"&name="+java.net.URLEncoder.encode(file.name,"UTF-8");
        HttpsURLConnection connection=connect(path);
        try{
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(60000);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Authorization","Bearer "+token);
            connection.setRequestProperty("Content-Type","application/octet-stream");
            connection.setRequestProperty("Accept","application/json");
            connection.setDoOutput(true);
            if(file.size>0)connection.setFixedLengthStreamingMode(file.size);
            else connection.setChunkedStreamingMode(32768);
            long sent;
            try(java.io.OutputStream output=connection.getOutputStream()){
                sent=ComposerDraft.stream(input,output,file.size,budget,progress);
            }
            JSONObject result=response(connection);
            String id=result.getString("id");
            if(id.isEmpty()||result.optLong("size",-1)!=sent)throw new Exception("上传回执与附件不一致");
            return id;
        }finally{connections.remove(connection);connection.disconnect();}
    }
    void dropUpload(String threadId,String id){
        try{call("DELETE",attachmentPath(threadId)+"&id="+java.net.URLEncoder.encode(id,"UTF-8"),null,null,2000,2000);}
        catch(Exception ignored){/* The gateway also expires unclaimed uploads. */}
    }
    byte[] file(String threadId,String id) throws Exception {
        String path="/v1/file?threadId="+java.net.URLEncoder.encode(threadId,"UTF-8")+"&id="+java.net.URLEncoder.encode(id,"UTF-8");
        HttpsURLConnection connection=connect(path);
        try{
            connection.setConnectTimeout(8000);connection.setReadTimeout(60000);connection.setRequestProperty("Authorization","Bearer "+token);
            int status=connection.getResponseCode();
            if(status!=200){try(InputStream input=connection.getErrorStream()){ByteArrayOutputStream bytes=new ByteArrayOutputStream();if(input!=null){byte[] block=new byte[1024];int count;while(bytes.size()<4096&&(count=input.read(block,0,Math.min(block.length,4096-bytes.size())))!=-1)bytes.write(block,0,count);}throw new Exception(new JSONObject(bytes.toString("UTF-8")).optString("error","文件读取失败"));}}
            if(connection.getContentLengthLong()>32*1024*1024)throw new Exception("文件超过 32 MB");
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();try(InputStream input=connection.getInputStream()){byte[] block=new byte[16384];int count;while((count=input.read(block))!=-1){if(bytes.size()+count>32*1024*1024)throw new Exception("文件超过 32 MB");bytes.write(block,0,count);}}return bytes.toByteArray();
        }finally{connections.remove(connection);connection.disconnect();}
    }
    // A retired poll channel is never reused. This also closes the race where
    // the selection changed before connect() registered the socket.
    void retireRead() { retired = true; cancel(); }
    boolean retired() { return retired; }
    void cancel() { for (HttpsURLConnection connection : connections) connection.disconnect(); }
}
