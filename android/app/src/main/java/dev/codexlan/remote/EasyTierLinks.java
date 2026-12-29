package dev.codexlan.remote;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** One immutable set of local TCP forwards per native instance. There is no
 * SOCKS listener. Every port has one fixed gateway as its only destination. */
final class EasyTierLinks {
    private final Map<String,Integer> ports = new LinkedHashMap<>();
    private final Set<String> bindings = new HashSet<>();
    // A completed request can identify this instance without retaining its credentials.
    final Object generation = new Object();
    final EasyTierProfile profile;

    static String target(EasyTierProfile profile, String address) {
        try {
            URI u = new URI(address);
            String host = u.getHost();
            int port = u.getPort() < 0 ? 443 : u.getPort();
            if (!"https".equals(u.getScheme()) || host == null || !profile.usableHost(host)
                    || u.getRawUserInfo() != null || u.getRawQuery() != null || u.getRawFragment() != null
                    || (!u.getRawPath().isEmpty() && !"/".equals(u.getRawPath()))
                    || port < 1 || port > 65535 || u.getRawAuthority().endsWith(":")) return null;
            return host + ":" + port;
        } catch (Exception invalid) { return null; }
    }
    static String host(String target) { return target.substring(0,target.indexOf(':')); }

    EasyTierLinks(EasyTierProfile profile, Map<String,String> saved,
                  String extraPin, String extraAddress) throws IOException {
        this.profile = profile;
        if (extraPin != null) add(extraPin,extraAddress);
        for (Map.Entry<String,String> e : saved.entrySet()) add(e.getKey(),e.getValue());
        // Reserve all ports together to prevent reuse between mappings.
        ArrayList<ServerSocket> reservations = new ArrayList<>();
        try {
            InetAddress loopback=InetAddress.getByName("127.0.0.1");
            for (Map.Entry<String,Integer> e : ports.entrySet()) {
                ServerSocket s = new ServerSocket(0,1,loopback);
                reservations.add(s);
                e.setValue(s.getLocalPort());
            }
        } finally {
            for (ServerSocket s : reservations) try { s.close(); } catch (IOException ignored) {}
        }
    }

    private void add(String pin, String address) {
        if (pin == null || !pin.matches("[a-f0-9]{64}")) return;
        String target = target(profile,address);
        if (target == null) return;
        ports.putIfAbsent(target,0);
        bindings.add(pin + "/" + target);
    }

    int port(String pin,String target) {
        return bindings.contains(pin + "/" + target) ? ports.get(target) : 0;
    }

    boolean matches(Map<String,String> saved) {
        int count=0;
        for(Map.Entry<String,String> e:saved.entrySet()){
            String dest=target(profile,e.getValue());
            if(dest==null || !e.getKey().matches("[a-f0-9]{64}"))continue;
            if(port(e.getKey(),dest)==0)return false;
            count++;
        }
        return count==bindings.size();
    }

    void appendTo(StringBuilder out) {
        for (Map.Entry<String,Integer> e : ports.entrySet()) {
            out.append("[[port_forward]]\nbind_addr = \"127.0.0.1:").append(e.getValue())
               .append("\"\ndst_addr = \"").append(e.getKey()).append("\"\nproto = \"tcp\"\n");
        }
    }

    // Store only reachable virtual IPv4s. Never retain or log raw native status.
    static Set<String> peers(EasyTierProfile assigned, JSONArray routes) {
        Set<String> ips = new HashSet<>();
        for(int i=0; routes!=null && i<routes.length(); i++) {
            JSONObject r=routes.optJSONObject(i);
            JSONObject ip=r==null?null:r.optJSONObject("ipv4_addr");
            JSONObject a=ip==null?null:ip.optJSONObject("address");
            if(a==null || !(a.opt("addr") instanceof Number)) continue;
            long n=a.optLong("addr",-1);
            if(n<0 || n>0xffffffffL || a.optDouble("addr")!=n)continue;
            String h=(n>>>24)+"."+((n>>>16)&255)+"."+((n>>>8)&255)+"."+(n&255);
            if(assigned.usableHost(h))ips.add(h);
        }
        return ips;
    }
}
