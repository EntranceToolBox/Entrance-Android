package dev.entrance.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.Button;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public final class MainActivity extends Activity {
    private static final int IMPORT_KEY = 10;
    private static final int UPLOAD_FILE = 11;
    private static final int DOWNLOAD_FILE = 12;
    private static final int MAX_KEY_BYTES = 65_536;
    private static final String NODE_SOURCE_URL = "https://github.com/nodejs-mobile/nodejs-mobile";
    private final ExecutorService operations = Executors.newSingleThreadExecutor();
    private final Messenger replies = new Messenger(new Handler(
            Looper.getMainLooper(), this::handleNodeReply));
    private final ServiceConnection nodeBinding = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = new Messenger(binder);
            sendNode(NodeService.REGISTER);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
            backendFailed();
        }

        @Override
        public void onBindingDied(ComponentName name) {
            backendFailed();
        }
    };

    private Messenger service;
    private boolean bound;
    private boolean foreground;
    private boolean sessionSuspended;
    private int documentRequest;
    private int revision;
    private boolean startupFailed;
    private LocalClient client;
    private SavedServerStore serverStore;
    private List<Connection> savedServers = Collections.emptyList();
    private boolean loadingServers = true;
    private boolean savedServersUnavailable;
    private boolean savedSession;
    private Palette palette;
    private LinearLayout root;
    private LinearLayout sessionBar;
    private LinearLayout terminalKeys;
    private Connection connection;
    private SessionView webView;
    private SftpScreen sftp;
    private AlertDialog hostKeyDialog;
    private EditText hostField;
    private EditText remarkField;
    private EditText portField;
    private EditText userField;
    private EditText passwordField;
    private EditText privateKeyField;
    private EditText passphraseField;
    private Button connectButton;
    private Button saveButton;
    private String downloadPath;

    @SuppressWarnings("deprecation")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        palette = new Palette(this);
        serverStore = new SavedServerStore(this);
        showHome();
        updateSavedServers(serverStore::load, null);
        startServiceBinding();
    }

    @Override
    protected void onStart() {
        super.onStart();
        foreground = true;
        sendNode(NodeService.SET_ACTIVE);
        if (sessionSuspended) {
            sessionSuspended = false;
            disconnect();
            notice("Reconnect to resume your session");
        }
        if (webView != null) webView.onResume();
    }

    @Override
    protected void onStop() {
        foreground = false;
        sendNode(NodeService.SET_ACTIVE);
        if (documentRequest == 0) {
            client = null;
            sessionSuspended = webView != null || sftp != null;
            if (connectButton != null) connectButton.setEnabled(false);
        }
        if (webView != null) webView.onPause();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        closeWebView();
        if (connection != null) connection.clearSecrets();
        for (Connection server : savedServers) server.clearSecrets();
        if (bound) unbindService(nodeBinding);
        operations.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        palette = new Palette(this);
        if (webView != null) {
            applyWindowColors();
            root.setBackgroundColor(palette.background);
            sessionBar.removeAllViews();
            populateSessionBar();
            if (terminalKeys != null) {
                terminalKeys.removeAllViews();
                populateTerminalKeys();
            }
            webView.updatePalette(palette);
        } else if (sftp != null) {
            sftp.render();
        } else if (connection != null) {
            readForm();
            renderForm();
        } else {
            showHome();
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (sftp != null || webView != null) disconnect();
        else if (connection != null) showHome();
        else super.onBackPressed();
    }

    private void startServiceBinding() {
        if (bound) unbindService(nodeBinding);
        service = null;
        startupFailed = false;
        bound = bindService(new Intent(this, NodeService.class), nodeBinding, BIND_AUTO_CREATE);
        if (!bound) backendFailed();
    }

    private void sendNode(int type) {
        if (service == null) return;
        Message message = Message.obtain(null, type);
        message.replyTo = replies;
        Bundle state = new Bundle();
        state.putBoolean(NodeService.ACTIVE, foreground || documentRequest != 0);
        message.setData(state);
        try {
            service.send(message);
        } catch (RemoteException error) {
            backendFailed();
        }
    }

    private boolean handleNodeReply(Message message) {
        if (isDestroyed()) return true;
        if (message.what == NodeService.READY) {
            if (!foreground && documentRequest == 0) return true;
            Bundle state = message.getData();
            try {
                client = new LocalClient(state.getString(NodeService.ORIGIN, ""),
                        state.getString(NodeService.TOKEN, ""));
                startupFailed = false;
                if (connection == null) showHome();
                else if (connectButton != null) connectButton.setEnabled(true);
            } catch (IllegalArgumentException invalid) {
                backendFailed();
            }
        } else if (message.what == NodeService.ERROR) {
            backendFailed();
        }
        return true;
    }

    private void backendFailed() {
        client = null;
        startupFailed = true;
        showHome();
    }

    private void showHome() {
        revision++;
        closeHostKeyDialog();
        closeWebView();
        if (connection != null) connection.clearSecrets();
        connection = null;
        savedSession = false;
        sftp = null;
        clearFormReferences();
        setSensitiveScreen(false);
        LinearLayout body = beginScrollPage();
        LinearLayout brand = row(0);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.entrance_logo);
        logo.setBackground(rounded(getColor(R.color.launcher_background), 16));
        LinearLayout.LayoutParams logoSize = new LinearLayout.LayoutParams(dp(60), dp(60));
        logoSize.setMarginEnd(dp(12));
        brand.addView(logo, logoSize);
        TextView name = label("Entrance", 37, palette.text);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        brand.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton about = new ImageButton(this);
        about.setImageResource(android.R.drawable.ic_menu_info_details);
        about.setImageTintList(ColorStateList.valueOf(palette.text));
        about.setBackground(ripple(palette.background, 24));
        about.setPadding(dp(12), dp(12), dp(12), dp(12));
        about.setScaleType(ImageView.ScaleType.FIT_CENTER);
        about.setContentDescription(getString(R.string.about));
        about.setOnClickListener(view -> showAbout());
        brand.addView(about, new LinearLayout.LayoutParams(dp(48), dp(48)));
        body.addView(brand);
        if (startupFailed) {
            subtitle(body, "The local runtime could not start.");
            body.addView(button("Retry", true, () -> {
                startServiceBinding();
                showHome();
            }));
        } else if (client == null) {
            subtitle(body, "Starting local runtime…");
        }

        title(body, "Saved servers", 22);
        if (loadingServers) {
            subtitle(body, "Loading saved servers…");
        } else if (savedServersUnavailable) {
            subtitle(body, "Could not open saved servers.");
            body.addView(button("Retry saved servers", false,
                    () -> updateSavedServers(serverStore::load, null)));
        } else if (savedServers.isEmpty()) {
            subtitle(body, "No saved servers");
        }
        for (Connection server : savedServers) {
            String address = server.homeAddress();
            String heading = server.remark.isEmpty() ? address : server.remark;
            String detail = server.remark.isEmpty() ? "" : address;
            LinearLayout card = connectionCard(server.mode, heading, detail, () -> openSaved(server));
            card.setEnabled(client != null);
            card.setAlpha(client == null ? 0.55f : 1f);
            addSpaced(body, card, 11);
        }

        title(body, "New connection", 22);
        for (Connection.Mode mode : Connection.Mode.values()) {
            LinearLayout card = connectionCard(mode, mode.title, mode.subtitle, () -> {
                revision++;
                connection = new Connection(mode);
                renderForm();
            });
            addSpaced(body, card, 11);
        }
    }

    @SuppressWarnings("deprecation")
    private void showAbout() {
        LinearLayout content = column();
        content.setPadding(dp(24), 0, dp(24), dp(8));
        title(content, getString(R.string.app_name), 25);
        try {
            String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (version != null) subtitle(content, getString(R.string.about_version, version));
        } catch (PackageManager.NameNotFoundException ignored) {
            subtitle(content, getString(R.string.about_version_unavailable));
        }
        title(content, getString(R.string.about_open_source), 20);
        subtitle(content, getString(R.string.about_node_notice));
        addSpaced(content, button(getString(R.string.about_node_source), false, () -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(NODE_SOURCE_URL)));
            } catch (ActivityNotFoundException error) {
                notice(getString(R.string.about_no_browser));
            }
        }), 12);
        addSpaced(content, button(getString(R.string.about_node_license), false,
                this::showNodeLicense), 8);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        new AlertDialog.Builder(this).setTitle(R.string.about).setView(scroll)
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private void showNodeLicense() {
        TextView license = label(getString(R.string.about_loading_license), 14, palette.text);
        license.setPadding(dp(24), dp(12), dp(24), dp(12));
        license.setTypeface(Typeface.MONOSPACE);
        license.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(license);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.about_node_license)
                .setView(scroll).setPositiveButton(android.R.string.ok, null).show();

        operations.execute(() -> {
            String text;
            try {
                text = readNodeLicense();
            } catch (IOException error) {
                text = getString(R.string.about_license_unavailable);
            }
            String result = text;
            runOnUiThread(() -> {
                if (!isDestroyed() && dialog.isShowing()) license.setText(result);
            });
        });
    }

    private String readNodeLicense() throws IOException {
        try (ZipInputStream entries = new ZipInputStream(getAssets().open("node.zip"))) {
            ZipEntry entry;
            while ((entry = entries.getNextEntry()) != null) {
                if ("NODE-LICENSE".equals(entry.getName())) {
                    return LocalClient.readText(entries, 1024 * 1024);
                }
            }
        }
        throw new IOException("Node.js Mobile license is missing");
    }

    private LinearLayout connectionCard(Connection.Mode mode, String heading, String detail,
                                        Runnable action) {
        LinearLayout card = row(12);
        card.setMinimumHeight(dp(76));
        card.setPadding(dp(14), dp(12), dp(16), dp(12));
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(ripple(palette.surface, 22));
        card.setFocusable(true);
        String description = heading.equals(mode.title) ? heading : mode.title + ", " + heading;
        card.setContentDescription(detail.isEmpty() ? description : description + ", " + detail);
        card.setOnClickListener(view -> action.run());
        TextView icon = label(mode.glyph, 24, palette.onSecondary);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(rounded(palette.secondary, 16));
        card.addView(icon, new LinearLayout.LayoutParams(dp(50), dp(50)));
        LinearLayout details = column();
        TextView name = label(heading, 19, palette.text);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        details.addView(name);
        if (!detail.isEmpty()) details.addView(label(detail, 13, palette.subdued));
        LinearLayout.LayoutParams fill = new LinearLayout.LayoutParams(0, -2, 1);
        fill.setMarginStart(dp(14));
        card.addView(details, fill);
        card.addView(label("›", 28, palette.subdued));
        return card;
    }

    private void openSaved(Connection server) {
        if (client == null) return;
        try {
            connection = Connection.fromSavedProfile(server.savedProfile());
            savedSession = true;
            startConnection();
        } catch (JSONException error) {
            notice("Could not open the saved server");
        }
    }

    private void updateSavedServers(Task<List<Connection>> task, Connection savedForm) {
        operations.execute(() -> {
            try {
                List<Connection> servers = task.run();
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    for (Connection server : savedServers) server.clearSecrets();
                    savedServers = servers;
                    loadingServers = false;
                    savedServersUnavailable = false;
                    if (connection == null) showHome();
                    else if (connection == savedForm && saveButton != null) {
                        showHome();
                        notice("Server saved");
                    }
                });
            } catch (IOException | JSONException | RuntimeException error) {
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    loadingServers = false;
                    if (savedForm == null) {
                        savedServersUnavailable = true;
                        if (connection == null) showHome();
                    } else {
                        if (connection == savedForm && saveButton != null) saveButton.setEnabled(true);
                        notice("Could not save the server");
                    }
                });
            }
        });
    }

    private void renderForm() {
        if (connection == null) return;
        setSensitiveScreen(true);
        clearFormReferences();
        LinearLayout body = beginScrollPage();
        body.addView(button("Connections", false, this::showHome));
        title(body, connection.mode.title, 37);
        subtitle(body, connection.mode.subtitle);

        hostField = field(body, "Host", connection.host, InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        remarkField = field(body, "Remark (optional)", connection.remark, InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        portField = field(body, "Port", connection.port, InputType.TYPE_CLASS_NUMBER);
        userField = field(body, connection.mode == Connection.Mode.VNC
                ? "Username (optional)" : "Username", connection.username, InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        passwordField = field(body, "Password", connection.password, InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        disallowKeyboardLearning(passwordField);
        if (connection.mode != Connection.Mode.VNC) {
            privateKeyField = field(body, "Private key (optional)", connection.privateKey,
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                            | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
            privateKeyField.setMinLines(3);
            privateKeyField.setMaxLines(6);
            disallowKeyboardLearning(privateKeyField);
            addSpaced(body, button("Import private key", false, this::pickKey), 8);
            passphraseField = field(body, "Key passphrase (optional)", connection.passphrase,
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            disallowKeyboardLearning(passphraseField);
        }
        connectButton = button("Connect", true, this::connect);
        connectButton.setEnabled(client != null);
        addSpaced(body, connectButton, 22);
        saveButton = button("Save server", false, this::saveServer);
        addSpaced(body, saveButton, 8);
    }

    private void readForm() {
        if (hostField == null || connection == null) return;
        connection.host = value(hostField).trim();
        connection.remark = value(remarkField).trim();
        connection.port = value(portField).trim();
        connection.username = value(userField).trim();
        connection.password = value(passwordField);
        connection.privateKey = value(privateKeyField);
        connection.passphrase = value(passphraseField);
    }

    private void clearFormReferences() {
        hostField = null;
        remarkField = null;
        portField = null;
        userField = null;
        passwordField = null;
        privateKeyField = null;
        passphraseField = null;
        connectButton = null;
        saveButton = null;
    }

    private void connect() {
        if (client == null || !validateForm()) return;
        connection.hostFingerprint = "";
        View focused = getCurrentFocus();
        if (focused != null) getSystemService(InputMethodManager.class)
                .hideSoftInputFromWindow(focused.getWindowToken(), 0);
        startConnection();
    }

    private void saveServer() {
        if (!validateForm()) return;
        try {
            JSONObject profile = connection.savedProfile();
            saveButton.setEnabled(false);
            updateSavedServers(() -> serverStore.save(profile), connection);
        } catch (JSONException error) {
            notice("Could not save the server");
        }
    }

    private boolean validateForm() {
        if (connection == null || hostField == null) return false;
        readForm();
        if (connection.host.isEmpty()) {
            hostField.setError("Enter a host");
            hostField.requestFocus();
            return false;
        }
        if (!validPort(connection.port)) {
            portField.setError("Enter a port from 1 to 65535");
            portField.requestFocus();
            return false;
        }
        if (connection.mode != Connection.Mode.VNC && connection.username.isEmpty()) {
            userField.setError("Enter a username");
            userField.requestFocus();
            return false;
        }
        if (connection.mode != Connection.Mode.VNC && connection.password.isEmpty()
                && !connection.hasKey()) {
            passwordField.setError("Enter a password or import a private key");
            return false;
        }
        if (connection.privateKey.getBytes(StandardCharsets.UTF_8).length > MAX_KEY_BYTES) {
            privateKeyField.setError("Private key is too large");
            return false;
        }
        return true;
    }

    private void startConnection() {
        revision++;
        clearFormReferences();
        setSensitiveScreen(false);
        if (connection.mode == Connection.Mode.SFTP) {
            sftp = new SftpScreen(this, client, connection);
            sftp.connect();
        } else {
            showWebSession();
        }
    }

    private void showWebSession() {
        int sessionRevision = ++revision;
        closeWebView();
        beginPage();
        sessionBar = row(8);
        sessionBar.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(sessionBar);
        populateSessionBar();
        webView = new SessionView(this, client, connection, palette, new SessionView.Listener() {
            @Override
            public void onMessage(JSONObject event) {
                if (revision == sessionRevision && "host-key".equals(event.optString("type"))) {
                    confirmHostKey(event.optString("fingerprint"), MainActivity.this::showWebSession);
                }
            }

            @Override
            public void onLoadFailure() {
                if (revision != sessionRevision) return;
                notice("Could not load the local session");
                disconnect();
            }
        });
        root.addView(webView, new LinearLayout.LayoutParams(-1, 0, 1));
        if (connection.mode == Connection.Mode.SSH) {
            android.widget.HorizontalScrollView keyScroll = new android.widget.HorizontalScrollView(this);
            keyScroll.setHorizontalScrollBarEnabled(false);
            terminalKeys = row(8);
            populateTerminalKeys();
            keyScroll.addView(terminalKeys);
            root.addView(keyScroll);
        }
    }

    private void populateTerminalKeys() {
        addTerminalKey("Esc", "\u001b");
        addTerminalKey("Tab", "\t");
        addTerminalKey("Ctrl+C", "\u0003");
        addTerminalKey("↑", "\u001b[A");
        addTerminalKey("↓", "\u001b[B");
        addTerminalKey("←", "\u001b[D");
        addTerminalKey("→", "\u001b[C");
    }

    private void addTerminalKey(String text, String sequence) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.setMarginEnd(dp(4));
        terminalKeys.addView(button(text, false, () -> webView.command("ssh-input", sequence)), params);
    }

    private void populateSessionBar() {
        sessionBar.addView(button("Disconnect", false, this::disconnect));
        TextView heading = label(connection.mode.title + "\n" + connection.summary(),
                15, palette.text);
        heading.setMaxLines(2);
        LinearLayout.LayoutParams fill = new LinearLayout.LayoutParams(0, -2, 1);
        fill.setMarginStart(dp(12));
        sessionBar.addView(heading, fill);
        if (connection.mode == Connection.Mode.VNC) {
            sessionBar.addView(button("Controls", false, this::showVncControls));
        } else {
            sessionBar.addView(button("Keyboard", false, () -> {
                webView.requestFocus();
                webView.command("focus");
                getSystemService(InputMethodManager.class)
                        .showSoftInput(webView, InputMethodManager.SHOW_IMPLICIT);
            }));
        }
    }

    private void showVncControls() {
        new AlertDialog.Builder(this).setTitle("Remote desktop controls")
                .setItems(new String[] { "Send text", "Ctrl+Alt+Del" }, (dialog, which) -> {
                    if (webView == null) return;
                    if (which == 1) {
                        webView.command("cad");
                        return;
                    }
                    EditText input = new EditText(this);
                    input.setHint("Text for the remote desktop");
                    input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                    new AlertDialog.Builder(this).setTitle("Send text")
                            .setView(input)
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Send", (textDialog, action) -> {
                                if (webView != null) {
                                    webView.command("vnc-text", input.getText().toString());
                                }
                            }).show();
                }).show();
    }

    void confirmHostKey(String fingerprint, Runnable accept) {
        if (fingerprint.isEmpty() || connection == null || isFinishing()
                || hostKeyDialog != null) return;
        hostKeyDialog = new AlertDialog.Builder(this)
                .setTitle("Trust host key?")
                .setMessage(connection.summary() + "\n\n" + fingerprint
                        + "\n\nCompare this fingerprint with the server before trusting it.")
                .setPositiveButton("Trust", (dialog, which) -> {
                    if (connection == null) return;
                    connection.hostFingerprint = fingerprint;
                    accept.run();
                })
                .setNegativeButton("Cancel", (dialog, which) -> disconnect())
                .setOnCancelListener(dialog -> disconnect())
                .create();
        hostKeyDialog.setOnDismissListener(dialog -> hostKeyDialog = null);
        hostKeyDialog.show();
    }

    void disconnect() {
        revision++;
        closeHostKeyDialog();
        closeWebView();
        if (sftp != null) {
            sftp.disconnect();
            sftp = null;
        }
        if (connection == null || savedSession) {
            showHome();
        } else {
            connection.clearSecrets();
            renderForm();
        }
    }

    private void closeWebView() {
        terminalKeys = null;
        if (webView != null) {
            if (webView.getParent() instanceof ViewGroup) {
                ((ViewGroup) webView.getParent()).removeView(webView);
            }
            webView.dispose();
            webView = null;
        }
    }

    private void closeHostKeyDialog() {
        if (hostKeyDialog != null) hostKeyDialog.dismiss();
    }

    private void pickKey() {
        openDocument(IMPORT_KEY, Intent.ACTION_OPEN_DOCUMENT, "*/*", null);
    }

    void pickUpload() {
        openDocument(UPLOAD_FILE, Intent.ACTION_OPEN_DOCUMENT, "*/*", null);
    }

    void pickDownload(String name, String path) {
        downloadPath = path;
        openDocument(DOWNLOAD_FILE, Intent.ACTION_CREATE_DOCUMENT,
                "application/octet-stream", name);
    }

    @SuppressWarnings("deprecation")
    private void openDocument(int request, String action, String type, String name) {
        if (documentRequest != 0) return;
        Intent intent = new Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType(type);
        if (name != null) intent.putExtra(Intent.EXTRA_TITLE, name);
        documentRequest = request;
        try {
            startActivityForResult(intent, request);
        } catch (android.content.ActivityNotFoundException error) {
            documentRequest = 0;
            notice("No system file picker is available");
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != documentRequest) return;
        documentRequest = 0;
        Uri uri = data == null ? null : data.getData();
        if (result != RESULT_OK || uri == null || !"content".equals(uri.getScheme())) return;
        if (request == IMPORT_KEY && privateKeyField != null) {
            runTask(() -> {
                try (InputStream input = openInput(uri)) {
                    String key = LocalClient.readText(input, MAX_KEY_BYTES);
                    if (key.trim().isEmpty()) throw new IOException("Private key file is empty");
                    return key;
                }
            }, key -> {
                if (privateKeyField != null) privateKeyField.setText(key);
                notice("Private key imported");
            }, this::showError);
        } else if (request == UPLOAD_FILE && sftp != null) {
            sftp.upload(uri);
        } else if (request == DOWNLOAD_FILE && sftp != null) {
            sftp.download(uri, downloadPath);
            downloadPath = null;
        }
    }

    InputStream openInput(Uri uri) throws IOException {
        InputStream input = getContentResolver().openInputStream(uri);
        if (input == null) throw new IOException("Unable to open the selected file");
        return input;
    }

    OutputStream openOutput(Uri uri) throws IOException {
        OutputStream output = getContentResolver().openOutputStream(uri, "wt");
        if (output == null) throw new IOException("Unable to open the selected file");
        return output;
    }

    String documentName(Uri uri) throws IOException {
        try (Cursor cursor = getContentResolver().query(uri,
                new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isEmpty() && !name.contains("/")
                        && !".".equals(name) && !"..".equals(name)) return name;
            }
        }
        throw new IOException("The selected file has no usable name");
    }

    interface Task<T> {
        T run() throws IOException, JSONException;
    }

    interface Result<T> {
        void accept(T result);
    }

    <T> void runTask(Task<T> task, Result<T> success, Result<Exception> failure) {
        int startingRevision = revision;
        operations.execute(() -> {
            try {
                T result = task.run();
                runOnUiThread(() -> {
                    if (startingRevision == revision && !isDestroyed()) success.accept(result);
                });
            } catch (IOException | JSONException | RuntimeException error) {
                runOnUiThread(() -> {
                    if (startingRevision == revision && !isDestroyed()) failure.accept(error);
                });
            }
        });
    }

    void showError(Exception error) {
        String message = error instanceof LocalClient.ApiError || error instanceof IOException
                ? error.getMessage() : null;
        notice(message == null || message.trim().isEmpty() ? "Could not complete the request" : message);
    }

    void notice(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    LinearLayout beginScrollPage() {
        beginPage();
        ScrollView scrolling = new ScrollView(this);
        scrolling.setFillViewport(true);
        root.addView(scrolling, new LinearLayout.LayoutParams(-1, -1));
        LinearLayout body = column();
        body.setPadding(dp(20), dp(18), dp(20), dp(28));
        scrolling.addView(body, new ScrollView.LayoutParams(-1, -2));
        return body;
    }

    private void beginPage() {
        applyWindowColors();
        root = column();
        root.setBackgroundColor(palette.background);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                                | WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            }
            return insets;
        });
        setContentView(root);
        root.requestApplyInsets();
    }

    @SuppressWarnings("deprecation")
    private void applyWindowColors() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(palette.dark ? 0 : light, light);
            }
        } else {
            getWindow().setStatusBarColor(palette.background);
            getWindow().setNavigationBarColor(palette.background);
        }
    }

    private void setSensitiveScreen(boolean sensitive) {
        if (sensitive) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    private static void disallowKeyboardLearning(EditText view) {
        view.setImeOptions(view.getImeOptions()
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
    }

    private EditText field(LinearLayout body, String name, String value, int type) {
        TextView label = label(name, 14, palette.subdued);
        addSpaced(body, label, 13);
        EditText edit = new EditText(this);
        edit.setInputType(type);
        edit.setText(value);
        edit.setTextColor(palette.text);
        edit.setTextSize(16);
        edit.setMinHeight(dp(50));
        edit.setPadding(dp(14), dp(10), dp(14), dp(10));
        edit.setBackground(rounded(palette.surface, 12));
        edit.setSaveEnabled(false);
        edit.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        edit.setId(View.generateViewId());
        label.setLabelFor(edit.getId());
        body.addView(edit, new LinearLayout.LayoutParams(-1, -2));
        return edit;
    }

    void title(LinearLayout body, String title, int size) {
        TextView text = label(title, size, palette.text);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        addSpaced(body, text, 14);
    }

    void subtitle(LinearLayout body, String text) {
        addSpaced(body, label(text, 15, palette.subdued), 6);
    }

    Button button(String text, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(text);
        button.setTextColor(primary ? palette.onPrimary : palette.onSecondary);
        button.setAlpha(1f);
        button.setStateListAnimator(null);
        button.setBackground(ripple(primary ? palette.primary : palette.secondary, 24));
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(14), 0, dp(14), 0);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    TextView label(String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private RippleDrawable ripple(int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(palette.dark ? 0x33FFFFFF : 0x22000000),
                rounded(color, radius), null);
    }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    LinearLayout row(int spacing) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        if (spacing > 0) row.setPadding(dp(spacing), dp(4), dp(spacing), dp(4));
        return row;
    }

    void addSpaced(LinearLayout parent, View child, int space) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(space);
        parent.addView(child, params);
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static String value(EditText field) {
        return field == null ? "" : field.getText().toString();
    }

    private static boolean validPort(String value) {
        try {
            int port = Integer.parseInt(value);
            return port > 0 && port <= 65_535;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }
}
