package com.asistan.cip;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

final class AttachmentUploadClient {
    enum State {
        PREPARING,
        CONFIRMATION_REQUIRED,
        UPLOADING,
        SUCCEEDED,
        CANCELLED,
        FAILED
    }

    static final class Failure {
        final String code;
        final int httpStatus;
        final String safeMessage;

        Failure(String code, int httpStatus, String safeMessage) {
            this.code = code;
            this.httpStatus = httpStatus;
            this.safeMessage = safeMessage;
        }
    }

    interface PrepareCallback {
        void onState(State state, long bytesDone, long bytesTotal);
        void onPrepared(PreparedAttachment attachment);
        void onFailure(Failure failure);
        void onCancelled();
    }

    interface UploadCallback {
        void onState(State state, long bytesSent, long totalBytes);
        void onSuccess(String answer);
        void onFailure(Failure failure);
        void onCancelled();
    }

    interface CancellationHandle {
        void cancel();
        boolean isCancelled();
    }

    static final class PreparedAttachment {
        final Uri uri;
        final String mimeType;
        final String displayName;
        final long size;
        final File localTemp;

        PreparedAttachment(Uri uri, String mimeType, String displayName, long size, File localTemp) {
            this.uri = uri;
            this.mimeType = mimeType;
            this.displayName = displayName;
            this.size = size;
            this.localTemp = localTemp;
        }

        void cleanup() {
            if (localTemp != null && localTemp.exists() && !localTemp.delete()) {
                localTemp.deleteOnExit();
            }
        }
    }

    private static final long MAX_IMAGE_BYTES = 10L * 1024L * 1024L;
    private static final long MAX_DOCUMENT_BYTES = 10L * 1024L * 1024L;
    private static final long MAX_TEXT_BYTES = 2L * 1024L * 1024L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private final Context context;
    private final String serverUrl;
    private final String apiKey;

    AttachmentUploadClient(Context context, String serverUrl, String apiKey) {
        this.context = Objects.requireNonNull(context, "context").getApplicationContext();
        this.serverUrl = trimTrailingSlash(serverUrl);
        this.apiKey = apiKey;
    }

    static boolean isSupportedMimeType(String mimeType) {
        return "image/jpeg".equals(mimeType)
                || "image/png".equals(mimeType)
                || "application/pdf".equals(mimeType)
                || "text/plain".equals(mimeType);
    }

    static long maxBytesForMimeType(String mimeType) {
        if ("text/plain".equals(mimeType)) {
            return MAX_TEXT_BYTES;
        }
        if ("image/jpeg".equals(mimeType) || "image/png".equals(mimeType)
                || "application/pdf".equals(mimeType)) {
            return MAX_DOCUMENT_BYTES;
        }
        return 0;
    }

    static CancellationHandle prepare(Context context, Uri uri, PrepareCallback callback) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(callback, "callback");
        AtomicBoolean cancelled = new AtomicBoolean(false);
        CancellationHandle handle = new CancellationHandle() {
            @Override
            public void cancel() {
                if (cancelled.compareAndSet(false, true)) {
                    postPrepare(() -> callback.onCancelled());
                }
            }

            @Override
            public boolean isCancelled() {
                return cancelled.get();
            }
        };
        Thread thread = new Thread(() -> {
            File temp = null;
            try {
                postPrepare(() -> callback.onState(State.PREPARING, 0, 0));
                if (cancelled.get()) {
                    postPrepare(() -> callback.onCancelled());
                    return;
                }
                if (uri == null) {
                    throw new IOException("Dosya seçilmedi.");
                }
                String mimeType = normalizeMime(context.getContentResolver().getType(uri));
                if (!isSupportedMimeType(mimeType)) {
                    throw new IOException("unsupported_mime");
                }
                String displayName = readDisplayName(context, uri);
                if (displayName == null || displayName.trim().isEmpty()) {
                    throw new IOException("missing_name");
                }
                long limit = maxBytesForMimeType(mimeType);
                temp = new File(context.getCacheDir(),
                        "cip-attachment-" + UUID.randomUUID() + ".part");
                long total = 0;
                try (InputStream input = context.getContentResolver().openInputStream(uri);
                     OutputStream output = new FileOutputStream(temp)) {
                    if (input == null) {
                        throw new IOException("read_denied");
                    }
                    byte[] buffer = new byte[8192];
                    int count;
                    while (!cancelled.get() && (count = input.read(buffer)) != -1) {
                        total += count;
                        if (total > limit) {
                            throw new IOException("too_large");
                        }
                        output.write(buffer, 0, count);
                        long done = total;
                        postPrepare(() -> callback.onState(State.PREPARING, done, limit));
                    }
                    output.flush();
                }
                if (cancelled.get()) {
                    temp.delete();
                    postPrepare(() -> callback.onCancelled());
                    return;
                }
                if (total < 1) {
                    throw new IOException("empty");
                }
                if (!magicMatches(temp, mimeType)) {
                    throw new IOException("mime_mismatch");
                }
                PreparedAttachment prepared =
                        new PreparedAttachment(uri, mimeType, displayName, total, temp);
                final long finalTotal = total;
                temp = null;
                postPrepare(() -> {
                    callback.onState(State.CONFIRMATION_REQUIRED, finalTotal, finalTotal);
                    callback.onPrepared(prepared);
                });
            } catch (Exception error) {
                if (temp != null) {
                    temp.delete();
                }
                if (!cancelled.get()) {
                    Failure failure = prepareFailure(error);
                    postPrepare(() -> callback.onFailure(failure));
                }
            }
        }, "cip-attachment-prepare");
        thread.start();
        return handle;
    }

    CancellationHandle upload(PreparedAttachment prepared, String text, String sessionId,
                              String history, UploadCallback callback) {
        Objects.requireNonNull(callback, "callback");
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicReference<HttpURLConnection> connectionRef = new AtomicReference<>();
        CancellationHandle handle = new CancellationHandle() {
            @Override
            public void cancel() {
                if (cancelled.compareAndSet(false, true)) {
                    HttpURLConnection connection = connectionRef.get();
                    if (connection != null) {
                        connection.disconnect();
                    }
                    postPrepare(() -> callback.onCancelled());
                }
            }

            @Override
            public boolean isCancelled() {
                return cancelled.get();
            }
        };
        Thread thread = new Thread(() -> {
            HttpURLConnection connection = null;
            try {
                if (cancelled.get()) {
                    return;
                }
                if (prepared == null || prepared.localTemp == null || !prepared.localTemp.exists()) {
                    throw new IOException("missing_prepared_file");
                }
                if (!isSupportedMimeType(prepared.mimeType)
                        || prepared.size > maxBytesForMimeType(prepared.mimeType)) {
                    throw new IOException("unsupported_attachment");
                }
                if (serverUrl.isEmpty() || apiKey.isEmpty()) {
                    throw new IllegalStateException("missing_configuration");
                }
                URL url = new URL(serverUrl + "/ek/komut");
                if (!"https".equalsIgnoreCase(url.getProtocol())) {
                    throw new IOException("https_required");
                }
                String boundary = "CipAttachment" + UUID.randomUUID().toString().replace("-", "");
                connection = (HttpURLConnection) url.openConnection();
                connectionRef.set(connection);
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(90000);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Authorization", "Bearer " + apiKey);
                connection.setRequestProperty("Accept", "text/plain");
                connection.setRequestProperty("Content-Type",
                        "multipart/form-data; boundary=" + boundary);
                long length = multipartLength(boundary, prepared, text, sessionId, history);
                connection.setFixedLengthStreamingMode(length);
                postPrepare(() -> callback.onState(State.UPLOADING, 0, prepared.size));
                try (OutputStream output = connection.getOutputStream();
                     FileInputStream input = new FileInputStream(prepared.localTemp);
                     BufferedInputStream buffered = new BufferedInputStream(input, 8192)) {
                    writeFormPart(output, boundary, "text", text);
                    writeFormPart(output, boundary, "session", sessionId);
                    writeFormPart(output, boundary, "gecmis", history);
                    output.write(("--" + boundary + "\r\n"
                            + "Content-Disposition: form-data; name=\"attachment\"; filename=\"selected\"\r\n"
                            + "Content-Type: " + prepared.mimeType + "\r\n\r\n")
                            .getBytes(StandardCharsets.UTF_8));
                    byte[] buffer = new byte[8192];
                    long transferred = 0;
                    int count;
                    while (!cancelled.get() && (count = buffered.read(buffer)) != -1) {
                        output.write(buffer, 0, count);
                        transferred += count;
                        long sent = transferred;
                        postPrepare(() ->
                                callback.onState(State.UPLOADING, sent, prepared.size));
                    }
                    if (cancelled.get()) {
                        return;
                    }
                    output.write(("\r\n--" + boundary + "--\r\n")
                            .getBytes(StandardCharsets.UTF_8));
                    output.flush();
                }
                int status = connection.getResponseCode();
                if (cancelled.get()) {
                    return;
                }
                String response = readResponse(connection, status);
                if (status < 200 || status >= 300) {
                    throw new ChatErrorMapper.ServerResponseException(status);
                }
                postPrepare(() -> callback.onSuccess(response));
            } catch (Exception error) {
                if (!cancelled.get()) {
                    Failure failure = uploadFailure(error);
                    postPrepare(() -> callback.onFailure(failure));
                }
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
                prepared.cleanup();
            }
        }, "cip-attachment-upload");
        thread.start();
        return handle;
    }

    private static String readDisplayName(Context context, Uri uri) {
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getString(0);
            }
        } catch (Exception ignored) {
        }
        return uri.getLastPathSegment();
    }

    static boolean magicMatches(File file, String mimeType) throws IOException {
        byte[] header = new byte[8];
        int count;
        try (InputStream input = new FileInputStream(file)) {
            count = input.read(header);
        }
        if ("image/jpeg".equals(mimeType)) {
            return count >= 3 && (header[0] & 0xff) == 0xff
                    && (header[1] & 0xff) == 0xd8
                    && (header[2] & 0xff) == 0xff;
        }
        if ("image/png".equals(mimeType)) {
            return count >= 8 && (header[0] & 0xff) == 0x89
                    && header[1] == 0x50 && header[2] == 0x4e && header[3] == 0x47
                    && header[4] == 0x0d && header[5] == 0x0a
                    && header[6] == 0x1a && header[7] == 0x0a;
        }
        if ("application/pdf".equals(mimeType)) {
            return count >= 5 && header[0] == '%' && header[1] == 'P'
                    && header[2] == 'D' && header[3] == 'F' && header[4] == '-';
        }
        if ("text/plain".equals(mimeType)) {
            for (byte value : header) {
                int unsigned = value & 0xff;
                if (unsigned == 0) {
                    return false;
                }
            }
            return count > 0;
        }
        return false;
    }

    private static Failure prepareFailure(Exception error) {
        String code = error.getMessage();
        if ("too_large".equals(code)) {
            return new Failure("attachment_too_large", 413,
                    "Dosya izin verilen boyutu aştı.");
        }
        if ("unsupported_mime".equals(code) || "mime_mismatch".equals(code)) {
            return new Failure("unsupported_attachment", 415,
                    "Bu dosya türü desteklenmiyor.");
        }
        if ("read_denied".equals(code)) {
            return new Failure("read_denied", 403,
                    "Dosya okunamadı.");
        }
        if ("empty".equals(code)) {
            return new Failure("empty_attachment", 400,
                    "Dosya boş olamaz.");
        }
        return new Failure("prepare_failed", 0,
                "Dosya hazırlanamadı.");
    }

    private static Failure uploadFailure(Exception error) {
        if (error instanceof ChatErrorMapper.ServerResponseException) {
            int status = ((ChatErrorMapper.ServerResponseException) error).statusCode;
            return new Failure("server_rejected", status,
                    ChatErrorMapper.message(error));
        }
        return new Failure("upload_failed", 0,
                "Dosya gönderilemedi.");
    }

    private static String normalizeMime(String mime) {
        if (mime == null) {
            return "";
        }
        String result = mime.toLowerCase(Locale.ROOT).split(";", 2)[0].trim();
        return "image/jpg".equals(result) ? "image/jpeg" : result;
    }

    private static long multipartLength(String boundary, PreparedAttachment prepared,
                                        String text, String sessionId, String history) {
        long length = formPartLength(boundary, "text", text)
                + formPartLength(boundary, "session", sessionId)
                + formPartLength(boundary, "gecmis", history);
        String header = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"attachment\"; filename=\"selected\"\r\n"
                + "Content-Type: " + prepared.mimeType + "\r\n\r\n";
        length += header.getBytes(StandardCharsets.UTF_8).length;
        length += prepared.size;
        length += ("\r\n--" + boundary + "--\r\n")
                .getBytes(StandardCharsets.UTF_8).length;
        return length;
    }

    private static long formPartLength(String boundary, String name, String value) {
        String content = value == null ? "" : value;
        return ("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n"
                + content + "\r\n").getBytes(StandardCharsets.UTF_8).length;
    }

    private static void writeFormPart(OutputStream output, String boundary,
                                      String name, String value) throws IOException {
        String content = value == null ? "" : value;
        output.write(("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n"
                + content + "\r\n").getBytes(StandardCharsets.UTF_8));
    }

    private static String readResponse(HttpURLConnection connection, int status)
            throws IOException {
        InputStream stream = status >= 200 && status < 400
                ? connection.getInputStream() : connection.getErrorStream();
        if (stream == null) {
            return "";
        }
        StringBuilder response = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (response.length() + line.length() > 20000) {
                    throw new IOException("response_too_large");
                }
                response.append(line).append('\n');
            }
        }
        return response.toString().trim();
    }

    private static void postPrepare(Runnable runnable) {
        MAIN.post(runnable);
    }

    private static String trimTrailingSlash(String value) {
        if (value == null) {
            return "";
        }
        String result = value;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
