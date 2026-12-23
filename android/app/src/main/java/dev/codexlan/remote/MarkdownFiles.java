package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.net.URLDecoder;
import java.util.HashSet;
import java.util.Set;

/** A Markdown destination may select an existing file reference, never create one. */
final class MarkdownFiles {
    private final JSONArray files;
    private final Set<String> shown=new HashSet<>();

    MarkdownFiles(JSONArray files) { this.files=files; }

    JSONObject find(String target) {
        if (files==null || target==null || target.isEmpty() || target.length()>4096) return null;
        try {
            if (target.startsWith("file://")) {
                URI local=new URI(target);
                if (local.getAuthority()!=null) return null;
                target=local.getPath();
                if (target==null) return null;
                if (target.matches("^/[A-Za-z]:/.*")) target=target.substring(1);
            } else if (target.indexOf('%')>=0) {
                target=URLDecoder.decode(target.replace("+","%2B"),"UTF-8");
            }
        } catch (Exception malformed) { return null; }
        target=target.replaceFirst(":[0-9]+(?::[0-9]+)?$","");
        boolean windows=target.matches("^[A-Za-z]:[\\\\/].*");
        if (target.isEmpty() || target.startsWith("//") || target.startsWith("\\\\")
                || (!windows && target.indexOf(':')>=0)) return null;
        target=target.replace('\\','/');
        if (target.startsWith("./")) target=target.substring(2);
        for (int i=0; i<files.length(); i++) {
            JSONObject file=files.optJSONObject(i);
            if (file==null || file.optString("id").isEmpty() || file.optString("path").isEmpty()) continue;
            String path=file.optString("path").replace('\\','/');
            if (windows?target.equalsIgnoreCase(path):target.equals(path)) {
                shown.add(file.optString("id")); return file;
            }
        }
        return null;
    }

    JSONArray remaining() {
        if (files==null || shown.isEmpty()) return files;
        JSONArray result=new JSONArray();
        for (int i=0; i<files.length(); i++) {
            JSONObject file=files.optJSONObject(i);
            if (file!=null && !shown.contains(file.optString("id"))) result.put(file);
        }
        return result;
    }
}
