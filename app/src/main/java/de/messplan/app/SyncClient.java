package de.messplan.app;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Talks to server/edith_sync.py. Every call blocks, so call it off the main thread. */
final class SyncClient {
    private static final int TIMEOUT_MILLIS = 20_000;
    private static final int MAX_RESPONSE_BYTES = 3_000_000;

    private final SyncSettings settings;

    SyncClient(SyncSettings settings) {
        this.settings = settings;
    }

    /** Returns the latest plan, or null if nobody has uploaded one yet. */
    RemotePlan download() throws IOException {
        Response response = send("GET", null);
        if (response.status == 404 && "no_plan".equals(response.body.optString("error"))) {
            return null;
        }
        requireSuccess(response);
        return new RemotePlan(response.body, true);
    }

    /**
     * Uploads a plan based on the given server version.
     *
     * @throws ConflictException if somebody else has uploaded since that version
     */
    RemotePlan upload(String plan, int baseVersion) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("plan", plan);
            body.put("device", settings.deviceLabel());
            body.put("base_version", baseVersion);
        } catch (JSONException exception) {
            throw new IOException(exception);
        }
        Response response = send("PUT", body);
        if (response.status == 409) {
            throw new ConflictException(new RemotePlan(response.body, false));
        }
        requireSuccess(response);
        return new RemotePlan(response.body, false);
    }

    private Response send(String method, JSONObject body) throws IOException {
        HttpURLConnection connection =
                (HttpURLConnection) new URL(settings.server + "/v1/plan").openConnection();
        try {
            connection.setConnectTimeout(TIMEOUT_MILLIS);
            connection.setReadTimeout(TIMEOUT_MILLIS);
            connection.setUseCaches(false);
            // A redirect would hand the access code to another address.
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod(method);
            connection.setRequestProperty("X-EDiTH-Code", settings.code);
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(bytes.length);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            InputStream stream = status >= 400
                    ? connection.getErrorStream()
                    : connection.getInputStream();
            JSONObject json;
            try {
                json = new JSONObject(readText(stream));
            } catch (JSONException exception) {
                json = new JSONObject(); // Not our server, or an error page in front of it.
            }
            return new Response(status, json);
        } finally {
            connection.disconnect();
        }
    }

    private static void requireSuccess(Response response) throws IOException {
        if (response.status == 401 && "unknown_code".equals(response.body.optString("error"))) {
            throw new UnknownCodeException();
        }
        if (response.status != 200) {
            throw new UnexpectedAnswerException();
        }
    }

    private static String readText(InputStream stream) throws IOException {
        if (stream == null) {
            return "";
        }
        try (InputStream input = stream) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8_192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
                if (output.size() > MAX_RESPONSE_BYTES) {
                    throw new UnexpectedAnswerException();
                }
            }
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static final class Response {
        final int status;
        final JSONObject body;

        Response(int status, JSONObject body) {
            this.status = status;
            this.body = body;
        }
    }

    static final class RemotePlan {
        final int version;
        final long uploadedAt;
        final String device;
        /** The plan in the .edith file format, or null in answers to an upload. */
        final String plan;

        private RemotePlan(JSONObject json, boolean withPlan) throws UnexpectedAnswerException {
            try {
                version = json.getInt("version");
                uploadedAt = json.getLong("uploaded_at");
                device = json.getString("device");
                plan = withPlan ? json.getString("plan") : null;
            } catch (JSONException exception) {
                throw new UnexpectedAnswerException();
            }
        }
    }

    static final class ConflictException extends IOException {
        final RemotePlan current;

        ConflictException(RemotePlan current) {
            super("Somebody else has uploaded a plan");
            this.current = current;
        }
    }

    static final class UnknownCodeException extends IOException {
        UnknownCodeException() {
            super("Unknown access code");
        }
    }

    static final class UnexpectedAnswerException extends IOException {
        UnexpectedAnswerException() {
            super("The address did not answer like an EDiTH sync server");
        }
    }

    static int errorMessage(IOException exception) {
        if (exception instanceof UnknownCodeException) {
            return R.string.sync_unknown_code;
        }
        if (exception instanceof UnexpectedAnswerException) {
            return R.string.sync_unexpected_answer;
        }
        return R.string.sync_unreachable;
    }
}
