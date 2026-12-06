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
    String remark = "";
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

    String homeAddress() {
        String[] octets = host.split("\\.", -1);
        if (octets.length == 4) {
            for (String octet : octets) {
                if (!octet.matches("[0-9]{1,3}") || Integer.parseInt(octet) > 255) return host;
            }
            return octets[0] + "." + octets[1] + ".***.***";
        }
        return host;
    }

    boolean sameServer(Connection other) {
        return mode == other.mode && host.equalsIgnoreCase(other.host)
                && port.equals(other.port) && username.equals(other.username);
    }

    JSONObject savedProfile() throws JSONException {
        JSONObject profile = payload().put("mode", mode.name()).put("remark", remark);
        profile.remove("hostFingerprint");
        return profile;
    }

    static Connection fromSavedProfile(JSONObject profile) throws JSONException {
        Connection connection = new Connection(Mode.valueOf(profile.getString("mode")));
        connection.remark = profile.getString("remark");
        connection.host = profile.getString("host");
        connection.port = Integer.toString(profile.getInt("port"));
        connection.username = profile.getString("username");
        connection.password = profile.getString("password");
        connection.privateKey = profile.getString("privateKey");
        connection.passphrase = profile.getString("passphrase");
        return connection;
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
