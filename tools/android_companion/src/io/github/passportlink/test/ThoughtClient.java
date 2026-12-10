package io.github.passportlink.test;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;

final class ThoughtClient {
    static final int MODEL_TIMEOUT_MS = 660_000;
    private static final String KIMI_ENDPOINT = "https://api.kimi.com/coding/v1/chat/completions";
    private static final String KIMI_ALTERNATE = "https://api.kimi.ai/coding/v1/chat/completions";
    private final String endpoint, model, key;
    private final boolean kimi;
    final String searchKey;

    static final class InvalidCompletion extends IOException {
        InvalidCompletion() { super("大模型没有返回完整的 JSON 结构。"); }
        InvalidCompletion(JSONException cause) { super("大模型没有返回有效的 JSON 结构。", cause); }
    }

    ThoughtClient(Context context) throws Exception {
        JSONObject settings = null;
        // Read settings written by earlier releases without changing the saved data.
        for (String name : new String[]{"thought-model.json", "thoughtSession-model.json", "study-model.json"}) {
            try (InputStream input = new FileInputStream(new java.io.File(context.getFilesDir(), name))) {
                settings = new JSONObject(new String(read(input, 16_384), StandardCharsets.UTF_8));
                break;
            } catch (java.io.FileNotFoundException ignored) { }
        }
        if (settings == null) throw new IOException("当前安装未配置大模型。");
        String source = settings.optString("API_SOURCE");
        kimi = "KIMI-CODE".equalsIgnoreCase(source);
        key = settings.getString("API_KEY");
        String configured = settings.getString("API_MODEL");
        model = kimi && "K3.1 Pro".equals(configured) ? "k3.1-pro" : configured;
        searchKey = settings.optString("BRAVE_SEARCH_API_KEY");
        if (key.trim().isEmpty() || model.trim().isEmpty()) throw new IOException("当前安装未配置大模型。");
        if (!kimi && !"OPENAI-COMPATIBLE".equalsIgnoreCase(source)) throw new IOException("无法识别大模型提供方。");
        endpoint = kimi ? KIMI_ENDPOINT : settings.getString("API_BASE_URL").replaceAll("/+$", "") + "/chat/completions";
        URI uri = URI.create(endpoint);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null ||
                uri.getQuery() != null || uri.getFragment() != null) throw new IOException("大模型地址需要使用 HTTPS。");
    }

    JSONObject complete(String instruction, String prompt, int maxTokens) throws Exception {
        return complete(instruction, prompt, maxTokens, MODEL_TIMEOUT_MS);
    }

    JSONObject complete(String instruction, String prompt, int maxTokens, int timeout) throws Exception {
        JSONArray messages = new JSONArray()
                .put(new JSONObject().put("role", "system").put("content", instruction))
                .put(new JSONObject().put("role", "user").put("content", prompt));
        JSONObject request = new JSONObject().put("model", model).put("messages", messages)
                .put("response_format", new JSONObject().put("type", "json_object")).put("max_tokens", maxTokens);
        if (kimi) request.put("reasoning_effort", "low").put("stream", true);
        byte[] payload = request.toString().getBytes(StandardCharsets.UTF_8);
        Map<String, String> authorization = java.util.Collections.singletonMap("Authorization", "Bearer " + key);
        long started = android.os.SystemClock.elapsedRealtime();
        if (kimi) {
            try { return stream(KIMI_ENDPOINT, authorization, payload, timeout); }
            catch (SocketException | SocketTimeoutException | UnknownHostException first) {
                long elapsed = android.os.SystemClock.elapsedRealtime() - started;
                if (Thread.currentThread().isInterrupted() || elapsed >= timeout || (timeout != MODEL_TIMEOUT_MS && elapsed > 12_000))
                    throw first;
                try { return stream(KIMI_ALTERNATE, authorization, payload, timeout - (int) elapsed); }
                catch (UnknownHostException second) {
                    throw new IOException("手机暂时无法解析大模型域名，请稍后重试。", second);
                }
                catch (SocketException | SocketTimeoutException second) {
                    throw new IOException("大模型连接超时或中断，请稍后重试。", second);
                }
            }
        }
        JSONObject result;
        try {
            result = request(endpoint, authorization, payload, timeout);
        } catch (SocketException first) {
            long elapsed = android.os.SystemClock.elapsedRealtime() - started;
            if (Thread.currentThread().isInterrupted() || elapsed >= timeout || (timeout != MODEL_TIMEOUT_MS && elapsed > 12_000))
                throw first;
            try { result = request(endpoint, authorization, payload, timeout - (int) elapsed); }
            catch (SocketException second) { throw new IOException("大模型连接中断，请稍后重试。", second); }
        }
        JSONObject choice = result.getJSONArray("choices").getJSONObject(0);
        if (!"stop".equals(choice.optString("finish_reason"))) throw new InvalidCompletion();
        return decodeCompletion(choice.getJSONObject("message").getString("content"));
    }

    private static JSONObject decodeCompletion(String value) throws InvalidCompletion {
        try { return new JSONObject(value); }
        catch (JSONException e) { throw new InvalidCompletion(e); }
    }

    private JSONObject stream(String address, Map<String, String> headers, byte[] payload, int timeout) throws Exception {
        HttpsURLConnection link = connect(address, headers, timeout);
        long deadline = android.os.SystemClock.elapsedRealtime() + timeout;
        try {
            post(link, payload, "text/event-stream");
            int status = link.getResponseCode();
            if (status != 200) throw new IOException("大模型请求失败（HTTP " + status + "）。");
            StringBuilder content = new StringBuilder();
            int remaining = 2_000_000;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(link.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = reader.readLine()) != null;) {
                    remaining -= line.length() + 1;
                    if (remaining < 0 || android.os.SystemClock.elapsedRealtime() > deadline || Thread.currentThread().isInterrupted())
                        throw new IOException("大模型响应超出等待限制。");
                    if (!line.startsWith("data:")) continue;
                    String data = line.substring(5).trim();
                    if ("[DONE]".equals(data)) break;
                    JSONObject event = new JSONObject(data);
                    if (event.has("error")) throw new IOException("大模型返回了生成错误。");
                    String actual = event.optString("model");
                    if (!actual.isEmpty() && !model.equals(actual)) throw new IOException("大模型返回的型号与配置不一致。");
                    JSONArray choices = event.optJSONArray("choices");
                    JSONObject choice = choices == null ? null : choices.optJSONObject(0);
                    if (choice == null) continue;
                    JSONObject delta = choice.optJSONObject("delta");
                    if (delta != null && !delta.isNull("content")) content.append(delta.optString("content"));
                    if ("stop".equals(choice.optString("finish_reason"))) return decodeCompletion(content.toString());
                }
            }
            throw new InvalidCompletion();
        } finally { link.disconnect(); }
    }

    static JSONObject request(String url, Map<String, String> headers, byte[] payload, int timeout) throws Exception {
        return new JSONObject(new String(fetch(url, headers, payload, timeout, 2_000_000), StandardCharsets.UTF_8));
    }

    static byte[] fetch(String url, Map<String, String> headers, byte[] payload, int timeout, int limit) throws IOException {
        return readResponse(connect(url, headers, timeout), payload, limit);
    }

    private static byte[] readResponse(HttpURLConnection link, byte[] payload, int limit) throws IOException {
        try {
            if (payload != null) post(link, payload, "application/json");
            int status = link.getResponseCode();
            if (status != 200) {
                if (payload != null) throw new IOException("大模型请求失败（HTTP " + status + "）。");
                throw new IOException("Source HTTP " + status);
            }
            try (InputStream input = link.getInputStream()) { return read(input, limit); }
        } finally {
            link.disconnect();
        }
    }

    private static HttpsURLConnection connect(String url, Map<String, String> headers, int timeout) throws IOException {
        HttpsURLConnection link = (HttpsURLConnection) new URL(url).openConnection();
        configure(link, headers, timeout);
        return link;
    }

    private static void configure(HttpURLConnection link, Map<String, String> headers, int timeout) {
        link.setInstanceFollowRedirects(false);
        link.setConnectTimeout(8_000);
        link.setReadTimeout(timeout);
        link.setRequestProperty("User-Agent", "Passport-Voice-Companion/1.0");
        for (Map.Entry<String, String> header : headers.entrySet())
            link.setRequestProperty(header.getKey(), header.getValue());
    }

    private static void post(HttpURLConnection link, byte[] payload, String accept) throws IOException {
        link.setRequestProperty("Connection", "close");
        link.setRequestProperty("Accept", accept);
        link.setRequestProperty("Content-Type", "application/json");
        link.setRequestMethod("POST");
        link.setDoOutput(true);
        link.setFixedLengthStreamingMode(payload.length);
        try (OutputStream output = link.getOutputStream()) { output.write(payload); }
    }

    static byte[] read(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int n; (n = input.read(buffer)) != -1;) {
            if (output.size() + n > limit) throw new IOException("Response exceeds limit");
            output.write(buffer, 0, n);
        }
        return output.toByteArray();
    }
}
