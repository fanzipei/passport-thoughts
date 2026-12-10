package io.github.passportlink.test;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;

final class MyLlmModel {
    private static final String ENDPOINT = "https://myllm.cpolar.top/v1/chat/completions";
    private static final String TEXT = "qwen3.8-27b";
    private static final String SPEECH = "firered2-aed-int8";
    private static final int SAMPLE_RATE = 8_000;
    private final String key;

    MyLlmModel(String key) throws IOException {
        if (key == null || key.trim().isEmpty()) throw missingKey();
        this.key = key.trim();
    }

    static MyLlmModel from(Context context) throws IOException {
        File file = new File(context.getFilesDir(), "myllm-key");
        if (!file.isFile()) throw missingKey();
        try (FileInputStream input = new FileInputStream(file)) {
            return new MyLlmModel(new String(ThoughtClient.read(input, 4096), StandardCharsets.UTF_8));
        }
    }

    private static IOException missingKey() {
        return new IOException("手机尚未配置 MyLLM 访问密钥。");
    }

    JSONObject complete(String instruction, JSONObject input, int maxTokens) throws Exception {
        return complete(instruction, input, maxTokens, 300_000);
    }

    JSONObject complete(String instruction, JSONObject input, int maxTokens, int timeout) throws Exception {
        return new JSONObject(completion(TEXT, instruction, input.toString(), maxTokens, true, timeout));
    }

    String transcribe(byte[] audio) throws Exception {
        JSONObject wav = new JSONObject().put("data", Base64.getEncoder().encodeToString(wav(audio))).put("format", "wav");
        JSONArray content = new JSONArray()
                .put(new JSONObject().put("type", "input_audio").put("input_audio", wav));
        return completion(SPEECH, "", content, 0, false, 150_000);
    }

    private String completion(String model, String instruction, Object content, int maxTokens, boolean structured, int timeout)
            throws Exception {
        JSONArray messages = new JSONArray();
        if (!instruction.isEmpty()) messages.put(new JSONObject().put("role", "system").put("content", instruction));
        messages.put(new JSONObject().put("role", "user").put("content", content));
        JSONObject request = new JSONObject().put("model", model).put("messages", messages)
                .put("stream", false);
        if (structured) {
            request.put("max_tokens", maxTokens);
            request.put("temperature", 0);
            request.put("response_format", new JSONObject().put("type", "json_object"));
            request.put("chat_template_kwargs", new JSONObject().put("enable_thinking", false));
        }
        byte[] payload = request.toString().getBytes(StandardCharsets.UTF_8);
        java.util.Map<String, String> headers = Collections.singletonMap("Authorization", "Bearer " + key);
        long start = android.os.SystemClock.elapsedRealtime();
        JSONObject result;
        try { result = ThoughtClient.request(ENDPOINT, headers, payload, timeout); }
        catch (java.net.SocketException | java.net.UnknownHostException first) {
            if (Thread.currentThread().isInterrupted() || android.os.SystemClock.elapsedRealtime() - start > 12_000)
                throw first;
            result = ThoughtClient.request(ENDPOINT, headers, payload,
                    timeout - (int)(android.os.SystemClock.elapsedRealtime() - start));
        }
        JSONObject choice = result.getJSONArray("choices").getJSONObject(0);
        if (!model.equals(result.optString("model")) || !"stop".equals(choice.optString("finish_reason")))
            throw new IOException("MyLLM 没有返回完整结果。");
        Object contentValue = choice.getJSONObject("message").opt("content");
        if (!(contentValue instanceof String)) throw new IOException("MyLLM 返回的文本格式无效。");
        String answer = ((String) contentValue).trim();
        if (structured && answer.isEmpty()) throw new IOException("MyLLM 没有返回文本。");
        return answer;
    }

    static byte[] wav(byte[] audio) {
        int size = audio.length * Short.BYTES;
        int rate = SAMPLE_RATE;
        ByteBuffer out = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN);
        out.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + size)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(rate).putInt(rate * 2)
                .putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(size);
        for (byte sample : audio) {
            int value = (~sample) & 255;
            int amplitude = (((value & 15) << 3) + 132) << ((value >> 4) & 7);
            out.putShort((short) ((value & 128) != 0 ? 132 - amplitude : amplitude - 132));
        }
        return out.array();
    }
}
