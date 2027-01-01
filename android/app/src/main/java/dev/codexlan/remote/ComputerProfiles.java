package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Iterator;
import java.util.Locale;

/** One encrypted document, keyed by the certificate pin rather than a changing IP. */
final class ComputerProfiles {
    private final JSONObject document;
    private final JSONObject computers;
    private final JSONObject savedNetworks;

    ComputerProfiles(JSONObject document) throws Exception {
        if (document.optInt("version") != 2) throw new Exception("无法读取此版本的电脑列表");
        this.document = document;
        computers = document.getJSONObject("computers");
        savedNetworks = document.getJSONObject("savedNetworks");
        if (computers.length() > 0) require(document.getString("active"));
    }

    static ComputerProfiles migrate(JSONObject legacy, JSONObject et, String preferredMode) throws Exception {
        ComputerProfiles profiles = new ComputerProfiles(new JSONObject().put("version", 2)
            .put("computers", new JSONObject()).put("savedNetworks", new JSONObject()));
        if (legacy == null) {
            if (et != null) profiles.saveEt("", et);
            return profiles;
        }
        JSONObject row = copy(legacy);
        String id = pin(row);
        String label = name(row);
        row.put("name", label.isEmpty() ? "原有电脑" : label);
        String mode = "easytier".equals(preferredMode) ? "easytier" : "lan";
        String address = row.getString("address");
        JSONObject addresses = row.optJSONObject("addresses");
        // Older versions could change the radio preference when starting the VPN
        // even if the active connection was still using the LAN address.
        if (addresses != null) {
            String other = mode.equals("lan") ? "easytier" : "lan";
            if (address.equals(addresses.optString(other)) && !address.equals(addresses.optString(mode))) mode = other;
        }
        row.put("fingerprint", id);
        setAddress(row, address, mode);
        if (et != null) row.put("easytier", copy(et));
        profiles.computers.put(id, row);
        profiles.document.put("active", id);
        return profiles;
    }

    JSONObject json() { return document; }

    private static JSONObject copy(JSONObject value) throws Exception {
        return value == null ? null : new JSONObject(value.toString());
    }

    private static String pin(JSONObject connection) throws Exception {
        String id = connection.getString("fingerprint").replace(":", "").replaceAll("\\s", "").toLowerCase(Locale.ROOT);
        if (!id.matches("[0-9a-f]{64}") || !(connection.opt("token") instanceof String)
                || connection.optString("token").trim().isEmpty()) throw new Exception("电脑配对信息不完整");
        return id;
    }

    private static String name(JSONObject connection) {
        String key = connection.opt("name") instanceof String ? "name" : "deviceName";
        if (!(connection.opt(key) instanceof String)) return "";
        String text = connection.optString(key).trim();
        return text.substring(0, Math.min(60, text.length()));
    }

    private JSONObject require(String id) throws Exception {
        JSONObject row = computers.optJSONObject(id);
        if (row == null) throw new Exception("电脑已移除，请重新选择");
        return row;
    }

    private JSONObject active() { return computers.optJSONObject(document.optString("active")); }
    JSONObject load() throws Exception { return copy(active()); }

    // Attach the previous session only to a request for that exact pinned
    // computer. Never put the credential into a QR, draft or pending request.
    JSONObject pairingBody(String fingerprint, String code, String model) throws Exception {
        JSONObject body = new JSONObject().put("code", code).put("name", model);
        JSONObject prior = computers.optJSONObject(fingerprint);
        if (prior != null && fingerprint.equals(pin(prior))) {
            String token = prior.getString("token");
            if (token.matches("[a-f0-9]{64}")) body.put("replaceToken", token);
        }
        return body;
    }

    // Only explicit ET destinations are eligible, including when LAN is selected.
    // Do not share the profile document, network credentials or tokens with the router.
    java.util.Map<String,String> etTargets() {
        java.util.Map<String,String> result = new java.util.LinkedHashMap<>();
        for (Iterator<String> keys = computers.keys(); keys.hasNext();) {
            String id=keys.next();
            JSONObject row=computers.optJSONObject(id);
            if (row==null || !id.equals(row.optString("fingerprint"))) continue;
            JSONObject addresses=row.optJSONObject("addresses");
            String endpoint=addresses==null?"":addresses.optString("easytier");
            if ("easytier".equals(row.optString("networkMode"))) endpoint=row.optString("address",endpoint);
            if (!endpoint.isEmpty()) result.put(id,endpoint);
        }
        return result;
    }

    JSONArray list() throws Exception {
        JSONArray rows = new JSONArray();
        for (Iterator<String> keys = computers.keys(); keys.hasNext();) {
            JSONObject row = require(keys.next());
            JSONObject summary = new JSONObject();
            for (String field : new String[]{"fingerprint", "name", "networkMode", "address"}) {
                summary.put(field, row.getString(field));
            }
            rows.put(summary);
        }
        return rows;
    }

    void pair(JSONObject connection, String mode, JSONObject et) throws Exception {
        String id = pin(connection);
        JSONObject row = copy(computers.optJSONObject(id));
        if (row == null) {
            String label = name(connection);
            row = new JSONObject().put("fingerprint", id).put("name", label.isEmpty() ? "Codex 电脑" : label);
            if (savedNetworks.has(id)) row.put("easytier", savedNetworks.getJSONObject(id));
        }
        row.put("token", connection.getString("token"));
        setAddress(row, connection.getString("address"), mode);
        // Only the successful pairing operation can transfer an explicit network.
        // Consume the submitted draft but leave a newer edit intact.
        if (et != null) {
            row.put("easytier", copy(et));
            JSONObject draft = document.optJSONObject("draft");
            if (draft != null && draft.toString().equals(et.toString())) document.remove("draft");
        }
        computers.put(id, row);
        savedNetworks.remove(id);
        document.put("active", id);
    }

    void select(String id) throws Exception {
        require(id);
        document.put("active", id);
    }

    void rename(String id, String name) throws Exception {
        String label = name == null ? "" : name.trim();
        if (label.isEmpty() || label.length() > 60) throw new Exception("电脑名称需要 1 到 60 个字符");
        require(id).put("name", label);
    }

    void remove(String id) throws Exception {
        JSONObject row = require(id);
        if (row.has("easytier")) savedNetworks.put(id, row.getJSONObject("easytier"));
        computers.remove(id);
        if (id.equals(document.optString("active"))) {
            if (computers.length() == 0) document.remove("active");
            else document.put("active", computers.keys().next());
        }
    }

    JSONObject et(String id) throws Exception {
        return copy(id.isEmpty() ? document.optJSONObject("draft") : require(id).optJSONObject("easytier"));
    }

    void saveEt(String id, JSONObject et) throws Exception {
        if (id.isEmpty()) document.put("draft", copy(et));
        else require(id).put("easytier", copy(et));
    }

    // Import a route for an already paired computer. The current connection
    // stays on its verified address until the user explicitly switches it.
    void saveImportedEt(String id, PairingInfo source, JSONObject et) throws Exception {
        if (id == null || id.isEmpty() || !id.equals(document.optString("active")))
            throw new Exception("当前电脑已变更，请重新扫码");
        JSONObject row = copy(require(id));
        if (source == null || source.easytier == null || et == null)
            throw new Exception("二维码缺少 EasyTier 入网参数，请重新扫码");
        if (!id.equals(pin(row)) || !id.equals(source.fingerprint))
            throw new Exception("二维码属于其他电脑，请切换到对应电脑后再扫码");
        // The user may have edited the subnet or changed DHCP after scanning.
        PairingInfo checked = PairingInfo.parseEasyTier(
            source.json().put("easytier", et).toString(), System.currentTimeMillis());
        JSONObject addresses = row.optJSONObject("addresses");
        if (addresses == null) addresses = new JSONObject();
        addresses.put("easytier", checked.address);
        row.put("easytier", checked.easytier).put("addresses", addresses);
        computers.put(id, row);
    }

    private static void setAddress(JSONObject row, String value, String mode) throws Exception {
        if (!"lan".equals(mode) && !"easytier".equals(mode)) throw new Exception("请选择局域网或 EasyTier");
        String address = MobileState.connectionAddress(value);
        JSONObject addresses = row.optJSONObject("addresses");
        if (addresses == null) addresses = new JSONObject();
        ConnectionHistory.remember(row, address, mode);
        addresses.put(mode, address);
        row.put("address", address).put("networkMode", mode).put("addresses", addresses);
    }

    private boolean matches(String id, String address) {
        JSONObject row = active();
        return row != null && row.optString("fingerprint").equals(id) && row.optString("address").equals(address);
    }

    boolean changeAddress(String id, String expectedAddress, String address, String mode) throws Exception {
        return changeAddress(id, expectedAddress, address, mode, false);
    }

    boolean changeAddress(String id, String expectedAddress, String address, String mode, boolean autoRoute) throws Exception {
        if (!matches(id, expectedAddress)) return false;
        JSONObject row = require(id);
        setAddress(row, address, mode);
        row.put("autoRoute", autoRoute);
        return true;
    }

    // A smart probe may already have committed before the editor opened but
    // before its broadcast arrived. A pinned manual verification still wins,
    // provided that the paired session and the preference are unchanged.
    boolean acceptVerifiedRoute(String id, String token, String expectedAddress, boolean wasAutomatic,
                                String address, String mode, boolean automatic) throws Exception {
        JSONObject row = active();
        if (row == null || !id.equals(row.optString("fingerprint")) || !token.equals(row.optString("token"))
                || wasAutomatic != row.optBoolean("autoRoute")) return false;
        String current = row.optString("address");
        if (!current.equals(expectedAddress) && !(wasAutomatic && !automatic)) return false;
        return changeAddress(id, current, address, mode, automatic);
    }

    // A background probe must not revert a manual selection, even if the
    // user kept exactly the same destination but disabled automatic switching.
    boolean acceptProbe(JSONObject previous, String address, String mode) throws Exception {
        if (previous == null || active() == null) return false;
        for (String key : new String[]{"fingerprint", "address", "token", "networkMode"})
            if (!active().optString(key).equals(previous.optString(key))) return false;
        boolean automatic = active().optBoolean("autoRoute");
        if (automatic != previous.optBoolean("autoRoute")) return false;
        if (!automatic && (!"lan".equals(mode) || !"lan".equals(active().optString("networkMode")))) return false;
        return changeAddress(previous.getString("fingerprint"), previous.getString("address"), address, mode, automatic);
    }

    boolean rememberLan(String id, String address) throws Exception {
        if (!matches(id, address) || !"lan".equals(require(id).optString("networkMode"))) return false;
        ConnectionHistory.remember(require(id), address, "lan");
        return true;
    }
}
