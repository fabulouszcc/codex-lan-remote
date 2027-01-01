package dev.codexlan.remote;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;

/** Serializes read-modify-write across the activity, pairing worker and sync service. */
final class ComputerStore {
    private static final Object LOCK = new Object();
    // Writes are serialized under LOCK. Readers can cheaply detect unchanged
    // profiles without touching the Android keystore on each UI update.
    private static volatile long revision;
    static long revision() { return revision; }
    private final Context context;
    private final SecureSession storage;

    ComputerStore(Context context) {
        this.context = context.getApplicationContext();
        storage = new SecureSession(this.context, "computers-v2");
    }

    // Always called under LOCK. An empty v2 document also marks migration complete,
    // so removing the last computer cannot resurrect the old single-computer token.
    private ComputerProfiles read() throws Exception {
        JSONObject document = storage.load();
        if (document != null) return new ComputerProfiles(document);
        JSONObject old = new SecureSession(context).load();
        JSONObject network = new SecureSession(context, "easytier").load();
        String mode = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).getString("networkMode", "lan");
        ComputerProfiles profiles = ComputerProfiles.migrate(old, network, mode);
        storage.save(profiles.json());
        return profiles;
    }

    private interface Change { boolean apply(ComputerProfiles profiles) throws Exception; }
    private boolean update(Change change) throws Exception {
        synchronized (LOCK) {
            ComputerProfiles profiles = read();
            java.util.Map<String,String> before=profiles.etTargets();
            if (!change.apply(profiles)) return false;
            storage.save(profiles.json());
            revision++;
            if(!before.equals(profiles.etTargets()))EasyTierService.refreshTargets();
            return true;
        }
    }

    JSONObject load() throws Exception {
        synchronized (LOCK) { return read().load(); }
    }

    JSONObject pairingBody(String fingerprint, String code) throws Exception {
        synchronized (LOCK) { return read().pairingBody(fingerprint, code, android.os.Build.MODEL); }
    }

    java.util.Map<String,String> etTargets() throws Exception {
        synchronized (LOCK) { return read().etTargets(); }
    }

    JSONArray list() throws Exception {
        synchronized (LOCK) { return read().list(); }
    }

    JSONObject et(String fingerprint) throws Exception {
        synchronized (LOCK) { return read().et(fingerprint); }
    }

    void saveEt(String fingerprint, JSONObject et) throws Exception {
        update(profiles -> { profiles.saveEt(fingerprint, et); return true; });
    }

    void saveImportedEt(String id, PairingInfo source, JSONObject et) throws Exception {
        update(profiles -> { profiles.saveImportedEt(id, source, et); return true; });
    }

    void pair(JSONObject connection, String mode, JSONObject et) throws Exception {
        update(profiles -> { profiles.pair(connection, mode, et); return true; });
    }

    void select(String fingerprint) throws Exception {
        update(profiles -> { profiles.select(fingerprint); return true; });
    }

    void rename(String fingerprint, String name) throws Exception {
        update(profiles -> { profiles.rename(fingerprint, name); return true; });
    }

    void remove(String fingerprint) throws Exception {
        update(profiles -> { profiles.remove(fingerprint); return true; });
    }

    boolean acceptVerifiedRoute(String fingerprint, String token, String expectedAddress, boolean wasAutomatic,
                                String newAddress, String mode, boolean automatic) throws Exception {
        return update(profiles -> profiles.acceptVerifiedRoute(fingerprint, token, expectedAddress, wasAutomatic,
                newAddress, mode, automatic));
    }

    boolean acceptProbe(JSONObject previous, String address, String mode) throws Exception {
        return update(profiles -> profiles.acceptProbe(previous, address, mode));
    }

    boolean rememberLan(String fingerprint, String address) throws Exception {
        return update(profiles -> profiles.rememberLan(fingerprint, address));
    }
}
