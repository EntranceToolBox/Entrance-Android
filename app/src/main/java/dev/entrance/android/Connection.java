package dev.entrance.android;

import org.json.JSONException;
import org.json.JSONObject;

final class Connection {
    enum Mode {
        SSH("SSH", "Remote terminal", 22, "›_"),
        SFTP("SFTP", "Browse and transfer files", 22, "⇅"),
        VNC("VNC", "Remote desktop", 5900, "▣");

        final String title;
        final String subtitle;
        final int defaultPort;
        final String glyph;

        Mode(String title, String subtitle, int defaultPort, String glyph) {
            this.title = title;
            this.subtitle = subtitle;
            this.defaultPort = defaultPort;
            this.glyph = glyph;
        }
    }

    final Mode mode;
    String host = "";
    String port;
    String username = "";
    String password = "";
    String privateKey = "";
    String passphrase = "";
    String hostFingerprint = "";

    Connection(Mode mode) {
        this.mode = mode;
        port = Integer.toString(mode.defaultPort);
    }

    String summary() {
        return host + ":" + port;
    }

    boolean hasKey() {
        return !privateKey.trim().isEmpty();
    }

    void clearSecrets() {
        password = "";
        privateKey = "";
        passphrase = "";
        hostFingerprint = "";
    }

    JSONObject payload() throws JSONException {
        return new JSONObject()
                .put("host", host.trim())
                .put("port", Integer.parseInt(port))
                .put("username", username.trim())
                .put("password", hasKey() ? "" : password)
                .put("privateKey", privateKey.trim())
                .put("passphrase", hasKey() ? passphrase : "")
                .put("hostFingerprint", hostFingerprint);
    }
}
