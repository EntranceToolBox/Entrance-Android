package dev.entrance.android;

import android.app.AlertDialog;
import android.net.Uri;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;

final class SftpScreen {
    private final MainActivity activity;
    private final LocalClient client;
    private final Connection connection;
    private String sessionId;
    private String path = "";
    private JSONArray entries = new JSONArray();
    private boolean busy = true;
    private boolean detached;

    SftpScreen(MainActivity activity, LocalClient client, Connection connection) {
        this.activity = activity;
        this.client = client;
        this.connection = connection;
    }

    void connect() {
        busy = true;
        render();
        activity.runTask(() -> {
            String id = client.request("POST", "/api/sftp/connect", connection.payload())
                    .getString("sessionId");
            synchronized (this) {
                if (!detached) {
                    sessionId = id;
                    return id;
                }
            }
            client.request("POST", "/api/sftp/disconnect/" + Uri.encode(id), null);
            return null;
        }, id -> {
            if (id == null) return;
            activity.runTask(() -> client.request("GET", endpoint("home"), null).getString("path"),
                    this::list, this::fail);
        }, error -> {
            if (error instanceof LocalClient.ApiError) {
                LocalClient.ApiError response = (LocalClient.ApiError) error;
                if ("HOST_KEY_UNTRUSTED".equals(response.code)) {
                    activity.confirmHostKey(response.fingerprint, this::connect);
                    return;
                }
            }
            activity.showError(error);
            activity.disconnect();
        });
    }

    void render() {
        LinearLayout body = activity.beginScrollPage();
        body.addView(activity.button("Disconnect", false, activity::disconnect));
        activity.title(body, "SFTP", 36);
        activity.subtitle(body, path.isEmpty() ? connection.summary() : path);
        if (busy) {
            activity.subtitle(body, sessionId == null ? "Connecting…" : "Working…");
            return;
        }
        if (sessionId == null) return;

        if (!"/".equals(path) && !path.isEmpty()) {
            activity.addSpaced(body, activity.button("Parent folder", false,
                    () -> list(parent(path))), 12);
        }
        activity.addSpaced(body, activity.button("Upload file", true, activity::pickUpload), 12);
        activity.addSpaced(body, activity.button("New folder", false, this::newFolder), 8);
        activity.addSpaced(body, activity.button("Refresh", false, () -> list(path)), 8);
        if (entries.length() == 0) activity.subtitle(body, "No files");
        for (int index = 0; index < entries.length(); index++) {
            JSONObject entry = entries.optJSONObject(index);
            if (entry == null) continue;
            String name = entry.optString("name");
            if (name.isEmpty() || ".".equals(name) || "..".equals(name) || name.contains("/")) continue;
            boolean directory = "folder".equals(entry.optString("type"));
            String target = join(path, name);
            activity.addSpaced(body, activity.button(
                    directory ? "Folder  ·  " + name : name, false,
                    () -> {
                        if (directory) list(target);
                        else fileActions(name, target);
                    }), 7);
            if (directory) {
                body.getChildAt(body.getChildCount() - 1).setOnLongClickListener(view -> {
                    confirmDelete(name, target, true);
                    return true;
                });
            }
        }
    }

    private void list(String directory) {
        busy = true;
        render();
        activity.runTask(() -> client.request("GET", query("list", directory), null), result -> {
            path = result.optString("path", directory);
            entries = result.optJSONArray("files");
            if (entries == null) entries = new JSONArray();
            busy = false;
            render();
        }, this::fail);
    }

    private void newFolder() {
        EditText name = new EditText(activity);
        name.setHint("Folder name");
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        name.setSingleLine(true);
        new AlertDialog.Builder(activity).setTitle("New folder")
                .setView(name)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Create", (dialog, which) -> {
                    String entered = name.getText().toString().trim();
                    if (entered.isEmpty() || entered.contains("/") || ".".equals(entered)
                            || "..".equals(entered)) {
                        activity.notice("Enter a single folder name");
                        return;
                    }
                    runThenList(() -> client.request("POST", endpoint("mkdir"),
                            new JSONObject().put("path", join(path, entered))));
                }).show();
    }

    private void fileActions(String name, String target) {
        new AlertDialog.Builder(activity).setTitle(name)
                .setItems(new String[] { "Download", "Delete" }, (dialog, which) -> {
                    if (which == 0) activity.pickDownload(name, target);
                    else confirmDelete(name, target, false);
                }).setNegativeButton("Cancel", null).show();
    }

    private void confirmDelete(String name, String target, boolean directory) {
        new AlertDialog.Builder(activity).setTitle("Delete " + name + "?")
                .setMessage(directory ? "The remote folder must be empty." : "Delete the remote file?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (dialog, which) -> runThenList(() ->
                        client.request("DELETE", query("delete", target)
                                + "&type=" + (directory ? "folder" : "file"), null)))
                .show();
    }

    void upload(Uri uri) {
        runThenList(() -> {
            String destination = join(path, activity.documentName(uri));
            try (InputStream source = activity.openInput(uri)) {
                client.upload(query("upload", destination), source);
            }
            return null;
        });
    }

    void download(Uri uri, String target) {
        busy = true;
        render();
        activity.runTask(() -> {
            try (OutputStream output = activity.openOutput(uri)) {
                client.download(query("download", target), output);
            }
            return null;
        }, ignored -> {
            busy = false;
            activity.notice("File saved");
            render();
        }, this::fail);
    }

    private void runThenList(MainActivity.Task<?> task) {
        busy = true;
        render();
        activity.runTask(task, ignored -> list(path), this::fail);
    }

    private void fail(Exception error) {
        busy = false;
        activity.showError(error);
        render();
    }

    void disconnect() {
        String id;
        synchronized (this) {
            detached = true;
            id = sessionId;
            sessionId = null;
        }
        if (id == null) return;
        activity.runTask(() ->
                client.request("POST", "/api/sftp/disconnect/" + Uri.encode(id), null),
                ignored -> { }, error -> { });
    }

    private String endpoint(String operation) {
        return "/api/sftp/" + operation + "/" + Uri.encode(sessionId);
    }

    private String query(String operation, String path) {
        return endpoint(operation) + "?path=" + Uri.encode(path);
    }

    private static String join(String parent, String name) {
        return (parent.endsWith("/") ? parent : parent + "/") + name;
    }

    private static String parent(String path) {
        int separator = path.lastIndexOf('/');
        return separator > 0 ? path.substring(0, separator) : "/";
    }
}
