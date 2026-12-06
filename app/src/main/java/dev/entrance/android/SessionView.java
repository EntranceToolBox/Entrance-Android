package dev.entrance.android;

import android.content.Context;
import android.net.Uri;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.util.Collections;

final class SessionView extends WebView {
    interface Listener {
        void onMessage(JSONObject event);
        void onLoadFailure();
    }

    private WebMessagePort channel;

    @SuppressWarnings("SetJavaScriptEnabled")
    SessionView(Context context, LocalClient client, Connection connection, Palette palette,
            Listener listener) {
        super(context);
        String origin = client.origin;
        setBackgroundColor(palette.background);
        getSettings().setJavaScriptEnabled(true);
        getSettings().setAllowFileAccess(false);
        getSettings().setAllowContentAccess(false);
        getSettings().setSupportMultipleWindows(false);
        getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        getSettings().setDomStorageEnabled(false);

        setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view,
                    WebResourceRequest request) {
                Uri url = request.getUrl();
                String requestOrigin = url.getScheme() + "://" + url.getEncodedAuthority();
                if (origin.equals(requestOrigin)) return null;
                return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
                        Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (channel != null || !url.equals(origin + "/")) return;
                try {
                    JSONObject state = new JSONObject()
                            .put("type", "open")
                            .put("mode", connection.mode.name().toLowerCase(java.util.Locale.ROOT))
                            .put("connection", connection.payload())
                            .put("palette", palette.asJson())
                            .put("token", client.token);
                    WebMessagePort[] ports = createWebMessageChannel();
                    channel = ports[0];
                    channel.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
                        @Override
                        public void onMessage(WebMessagePort port, WebMessage message) {
                            try {
                                listener.onMessage(new JSONObject(message.getData()));
                            } catch (JSONException ignored) {
                                // Only structured events from the local page are accepted.
                            }
                        }
                    });
                    postWebMessage(new WebMessage(state.toString(),
                            new WebMessagePort[] { ports[1] }), Uri.parse(origin));
                } catch (JSONException | IllegalStateException failure) {
                    listener.onLoadFailure();
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                    WebResourceError error) {
                if (request.isForMainFrame()) listener.onLoadFailure();
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                listener.onLoadFailure();
                return true;
            }
        });
        loadUrl(origin + "/");
    }

    void updatePalette(Palette palette) {
        setBackgroundColor(palette.background);
        try {
            post(new JSONObject().put("type", "palette").put("palette", palette.asJson()));
        } catch (JSONException ignored) {
            // Palette values are constant-format strings.
        }
    }

    void command(String action) {
        command(action, "");
    }

    void command(String action, String data) {
        try {
            post(new JSONObject().put("type", action).put("data", data));
        } catch (JSONException ignored) {
            // Command values originate in native buttons.
        }
    }

    private void post(JSONObject payload) {
        if (channel != null) channel.postMessage(new WebMessage(payload.toString()));
    }

    void dispose() {
        if (channel != null) {
            channel.close();
            channel = null;
        }
        stopLoading();
        destroy();
    }
}
