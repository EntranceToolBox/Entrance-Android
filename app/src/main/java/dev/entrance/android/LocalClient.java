package dev.entrance.android;

import android.net.Uri;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;

final class LocalClient {
    final String origin;
    final String token;

    LocalClient(String origin, String token) {
        Uri address = Uri.parse(origin);
        if (!origin.matches("http://127\\.0\\.0\\.1:[0-9]{1,5}")
                || address.getPort() < 1 || address.getPort() > 65535
                || token == null || token.isEmpty()) {
            throw new IllegalArgumentException("Invalid local service address");
        }
        this.origin = origin;
        this.token = token;
    }

    JSONObject request(String method, String path, JSONObject body)
            throws IOException, JSONException {
        HttpURLConnection connection = open(method, path);
        try {
            if (body != null) {
                byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setFixedLengthStreamingMode(payload.length);
                connection.setDoOutput(true);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(payload);
                }
            }
            requireSuccess(connection);
            try (InputStream input = connection.getInputStream()) {
                String content = readText(input, 16 * 1024 * 1024);
                return content.isEmpty() ? new JSONObject() : new JSONObject(content);
            }
        } finally {
            connection.disconnect();
        }
    }

    void upload(String path, InputStream input) throws IOException, JSONException {
        HttpURLConnection connection = open("PUT", path);
        try {
            connection.setRequestProperty("Content-Type", "application/octet-stream");
            connection.setChunkedStreamingMode(65_536);
            connection.setDoOutput(true);
            try (OutputStream output = connection.getOutputStream()) {
                copy(input, output);
            }
            requireSuccess(connection);
        } finally {
            connection.disconnect();
        }
    }

    void download(String path, OutputStream output) throws IOException, JSONException {
        HttpURLConnection connection = open("GET", path);
        try {
            requireSuccess(connection);
            try (InputStream input = connection.getInputStream()) {
                copy(input, output);
            }
        } finally {
            connection.disconnect();
        }
    }

    private HttpURLConnection open(String method, String path) throws IOException {
        HttpURLConnection connection = (HttpURLConnection)
                new URL(origin + path).openConnection(Proxy.NO_PROXY);
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(5_000);
        connection.setReadTimeout(45_000);
        connection.setRequestMethod(method);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        return connection;
    }

    private static void requireSuccess(HttpURLConnection connection)
            throws IOException, JSONException {
        int status = connection.getResponseCode();
        if (status >= 200 && status < 300) return;
        InputStream input = connection.getErrorStream();
        if (input == null) throw new ApiError("Connection request failed", "", "");
        try (InputStream error = input) {
            JSONObject response = new JSONObject(readText(error, 65_536));
            throw new ApiError(response.optString("error", "Connection request failed"),
                    response.optString("code"), response.optString("fingerprint"));
        }
    }

    static String readText(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] bytes = new byte[4096];
        int count;
        while ((count = input.read(bytes)) != -1) {
            if (output.size() + count > limit) throw new IOException("Input is too large");
            output.write(bytes, 0, count);
        }
        return output.toString(StandardCharsets.UTF_8.name());
    }

    private static void copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[65_536];
        int count;
        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
    }

    static final class ApiError extends IOException {
        private static final long serialVersionUID = 1L;
        final String code;
        final String fingerprint;

        ApiError(String message, String code, String fingerprint) {
            super(message);
            this.code = code;
            this.fingerprint = fingerprint;
        }
    }
}
