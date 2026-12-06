package dev.entrance.android;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.json.JSONException;
import org.json.JSONObject;

public final class NodeService extends Service {
    static final int REGISTER = 1;
    static final int SET_ACTIVE = 2;
    static final int READY = 3;
    static final int ERROR = 4;
    static final String ACTIVE = "active";
    static final String ORIGIN = "origin";
    static final String TOKEN = "token";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Messenger commands = new Messenger(new Handler(
            Looper.getMainLooper(), this::handleCommand));
    private Messenger client;
    private Path controlFile;
    private Path readyFile;
    private Bundle endpoint;
    private boolean active;
    private boolean failed;
    private long endpointDeadline;
    private final Runnable endpointPoll = this::waitForEndpoint;

    private static native int runNode(String[] argv);

    @Override
    public IBinder onBind(Intent intent) {
        return commands.getBinder();
    }

    private boolean handleCommand(Message message) {
        if (message.what == REGISTER) {
            client = message.replyTo;
            updateControl(message.getData().getBoolean(ACTIVE));
            if (failed) send(ERROR, null);
            else if (endpoint != null) send(READY, endpoint);
            else if (readyFile == null) initialize();
            return true;
        }
        if (message.what == SET_ACTIVE) {
            updateControl(message.getData().getBoolean(ACTIVE));
            return true;
        }
        return false;
    }

    private void initialize() {
        Path state = getNoBackupFilesDir().toPath().resolve("node-state");
        try {
            Files.createDirectories(state);
            readyFile = state.resolve("ready.json");
            controlFile = state.resolve("lifecycle");
            Files.deleteIfExists(readyFile);
            writeControl();
        } catch (IOException error) {
            reportFailure();
            return;
        }

        new Thread(() -> {
            try {
                Path nodeDir = unpackNode();
                Os.setenv("TMPDIR", getCacheDir().getAbsolutePath(), true);
                System.loadLibrary("entrance_node");
                runNode(new String[] {
                    "node", nodeDir.resolve("server.js").toString(),
                    readyFile.toString(), controlFile.toString()
                });
            } catch (IOException | ErrnoException | LinkageError error) {
                // Report one generic error without logging runtime inputs.
            }
            mainHandler.post(this::reportFailure);
        }, "entrance-node").start();

        if (active) startEndpointPoll();
    }

    private Path unpackNode() throws IOException {
        Path nodeDir = getCacheDir().toPath().resolve("entrance-node");
        if (Files.exists(nodeDir)) {
            try (Stream<Path> files = Files.walk(nodeDir)) {
                for (Path file : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) {
                    Files.delete(file);
                }
            }
        }
        Files.createDirectories(nodeDir);
        byte[] buffer = new byte[16_384];
        try (ZipInputStream zip = new ZipInputStream(getAssets().open("node.zip"))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                Path destination = nodeDir.resolve(entry.getName()).normalize();
                if (!destination.startsWith(nodeDir)) throw new IOException("Invalid asset path");
                if (entry.isDirectory()) {
                    Files.createDirectories(destination);
                    continue;
                }
                Files.createDirectories(destination.getParent());
                try (OutputStream output = Files.newOutputStream(destination)) {
                    int count;
                    while ((count = zip.read(buffer)) != -1) output.write(buffer, 0, count);
                }
            }
        }
        return nodeDir;
    }

    private void startEndpointPoll() {
        endpointDeadline = SystemClock.uptimeMillis() + 20_000;
        mainHandler.removeCallbacks(endpointPoll);
        mainHandler.post(endpointPoll);
    }

    private void waitForEndpoint() {
        if (failed || !active) return;
        if (Files.isRegularFile(readyFile)) {
            try {
                byte[] bytes = Files.readAllBytes(readyFile);
                JSONObject state = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                String origin = state.getString(ORIGIN);
                String token = state.getString(TOKEN);
                if (endpoint == null || !origin.equals(endpoint.getString(ORIGIN))
                        || !token.equals(endpoint.getString(TOKEN))) {
                    endpoint = new Bundle();
                    endpoint.putString(ORIGIN, origin);
                    endpoint.putString(TOKEN, token);
                    send(READY, endpoint);
                }
                endpointDeadline = SystemClock.uptimeMillis() + 20_000;
            } catch (IOException | JSONException error) {
                // Retry if startup is still publishing the endpoint.
            }
        }
        if (SystemClock.uptimeMillis() >= endpointDeadline) reportFailure();
        else mainHandler.postDelayed(endpointPoll, 250);
    }

    private void updateControl(boolean nextActive) {
        if (active == nextActive) return;
        active = nextActive;
        if (controlFile == null || failed) return;
        try {
            writeControl();
            endpoint = null;
            if (active) startEndpointPoll();
            else mainHandler.removeCallbacks(endpointPoll);
        } catch (IOException error) {
            reportFailure();
        }
    }

    private void writeControl() throws IOException {
        Path temporary = controlFile.resolveSibling("lifecycle.tmp");
        byte[] content = (active ? "active" : "suspended").getBytes(StandardCharsets.UTF_8);
        Files.write(temporary, content);
        Files.move(temporary, controlFile, StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    private void reportFailure() {
        if (failed) return;
        failed = true;
        send(ERROR, null);
    }

    private void send(int kind, Bundle data) {
        if (client == null) return;
        Message response = Message.obtain(null, kind);
        if (data != null) response.setData(data);
        try {
            client.send(response);
        } catch (RemoteException error) {
            client = null;
        }
    }

    @Override
    public void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
        android.os.Process.killProcess(android.os.Process.myPid());
    }
}
