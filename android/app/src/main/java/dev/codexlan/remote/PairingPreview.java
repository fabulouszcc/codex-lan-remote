package dev.codexlan.remote;

import org.json.JSONObject;

/** Only these fields belong in a pairing summary. Never display the code or network secret. */
final class PairingPreview {
    static String describe(PairingInfo info) {
        String host = info.address.replace("https://", "");
        JSONObject et = info.easytier;
        if (et == null) {
            if ("lan".equals(info.networkMode)) return "局域网直连 · " + host;
            return "仅配对 · " + host + "\n此码不含组网配置。已入网可直接配对，需要导入时请在电脑端选择「入网并配对」。";
        }
        int count = 0;
        for (String peer : et.optString("peers").split("\n")) if (!peer.trim().isEmpty()) count++;
        String assignment = et.optBoolean("dhcp") ? "自动分配（DHCP）" : "静态地址 " + et.optString("cidr");
        return "已读取 " + et.optString("name") + " · " + count + " 个节点\n电脑 " + host + "\n手机 " + assignment;
    }

    static void checkTarget(PairingInfo info, String target) throws Exception {
        if (info.easytier == null) throw new Exception("该二维码不含组网配置，请在电脑端选择「入网并配对」。");
        if (!target.isEmpty() && !info.fingerprint.equals(target))
            throw new Exception("二维码属于另一台电脑，请切换电脑或使用「扫码添加电脑」。");
    }
}
