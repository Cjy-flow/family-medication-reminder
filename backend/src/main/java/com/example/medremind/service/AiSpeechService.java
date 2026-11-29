package com.example.medremind.service;

import com.example.medremind.ai.AiProvider;
import com.example.medremind.ai.AiSpeechClient;
import com.example.medremind.domain.User;
import com.example.medremind.dto.AiDtos;
import com.example.medremind.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 语音输入编排：校验 → 限流 → 转写 → 审计。
 *
 * 边界与图片问答一致：
 * - 只接受 16 位 PCM WAV 或 Ogg Opus，按文件内容判断，不信客户端声明的 Content-Type；
 * - 单文件 ≤ 8 MiB、时长 ≤ 120 秒（与上游 ASR 的限制对齐，提前拒绝比传上去再报错更快）；
 * - 音频只在内存中过一遍，不落盘、不写日志；审计只记字节数、时长与字数，不记正文。
 *
 * 转写结果由用户核对后再决定是否发送，因此这里不会创建对话或消息——
 * 语音只是"把话说进输入框"，和键盘输入是同一语义。
 */
@Service
public class AiSpeechService {

    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final int MAX_SECONDS = 120;
    /** 同一账号两次转写的最小间隔，挡住按住/松开时的重复触发 */
    private static final long MIN_INTERVAL_MS = 1500;

    private final AiSpeechClient client;
    private final AuditService audit;
    /** 进程内的短间隔限流；多实例部署时各实例独立计数，够用于防误触 */
    private final Map<String, Long> lastCallAt = new ConcurrentHashMap<>();

    public AiSpeechService(AiSpeechClient client, AuditService audit) {
        this.client = client;
        this.audit = audit;
    }

    public AiDtos.TranscriptResponse transcribe(User user, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException("SPEECH_REQUIRED", "没有收到录音，请重新录制", HttpStatus.BAD_REQUEST);
        }
        if (file.getSize() > MAX_BYTES) {
            throw new BusinessException("SPEECH_TOO_LARGE", "录音不能超过 8MB，请缩短后重试", HttpStatus.BAD_REQUEST);
        }
        if (!client.available()) {
            throw new BusinessException("SPEECH_NOT_CONFIGURED",
                "语音识别尚未配置，请在服务端设置 AI_API_KEY 后重启", HttpStatus.SERVICE_UNAVAILABLE);
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new BusinessException("SPEECH_READ_FAILED", "录音读取失败，请重试", HttpStatus.BAD_REQUEST);
        }
        AudioFormat format = detect(bytes);
        if (format == null) {
            throw new BusinessException("SPEECH_UNSUPPORTED",
                "仅支持 16 位 PCM WAV 或 Ogg Opus 录音，请重新录制", HttpStatus.BAD_REQUEST);
        }

        // 限流放在格式校验之后：传错文件是用户操作失误，不该占掉下一次正常录音的额度
        long now = System.currentTimeMillis();
        Long previous = lastCallAt.put(user.getId(), now);
        if (previous != null && now - previous < MIN_INTERVAL_MS) {
            throw new BusinessException("SPEECH_TOO_FREQUENT", "说话太快了，请稍等一秒再试", HttpStatus.TOO_MANY_REQUESTS);
        }
        if (lastCallAt.size() > 5000) {
            // 极端情况下避免这个进程内 Map 无限增长；限流本身不承担持久化职责
            lastCallAt.clear();
        }

        AiSpeechClient.Result result;
        try {
            result = client.transcribe(bytes, format.filename(), format.mime());
        } catch (AiProvider.Unavailable e) {
            throw new BusinessException("SPEECH_UNAVAILABLE", e.getMessage(), HttpStatus.SERVICE_UNAVAILABLE);
        }

        audit.record(user, "AI_SPEECH_TRANSCRIBE", "AI_SPEECH", null, "SUCCESS",
            Map.of("bytes", bytes.length, "durationMs", result.durationMs(), "chars", result.text().length()));
        return new AiDtos.TranscriptResponse(result.text(), result.durationMs());
    }

    /**
     * 按文件头识别音频。WAV 还要求 fmt 块是 16 位 PCM，并顺带用 data 块算一下时长。
     * 返回 null 表示不接受。
     */
    private static AudioFormat detect(byte[] bytes) {
        if (bytes == null || bytes.length < 12) return null;

        if (startsWith(bytes, "RIFF") && startsWith(bytes, 8, "WAVE")) {
            int fmt = indexOf(bytes, "fmt ", 12);
            if (fmt < 0 || fmt + 24 > bytes.length) return null;
            int audioFormat = leShort(bytes, fmt + 8);
            int bitsPerSample = leShort(bytes, fmt + 22);
            if (audioFormat != 1 || bitsPerSample != 16) return null;
            int byteRate = leInt(bytes, fmt + 16);
            int data = indexOf(bytes, "data", fmt + 24);
            if (byteRate > 0 && data > 0 && data + 8 <= bytes.length) {
                int dataSize = leInt(bytes, data + 4);
                if (dataSize > 0 && dataSize / byteRate > MAX_SECONDS) return null;
            }
            return new AudioFormat("audio/wav", "voice.wav");
        }

        if (startsWith(bytes, "OggS")) {
            return new AudioFormat("audio/ogg", "voice.ogg");
        }
        return null;
    }

    private static boolean startsWith(byte[] bytes, String token) {
        return startsWith(bytes, 0, token);
    }

    private static boolean startsWith(byte[] bytes, int offset, String token) {
        byte[] expected = token.getBytes(StandardCharsets.US_ASCII);
        if (bytes.length < offset + expected.length) return false;
        for (int i = 0; i < expected.length; i++) {
            if (bytes[offset + i] != expected[i]) return false;
        }
        return true;
    }

    private static int indexOf(byte[] bytes, String token, int from) {
        byte[] expected = token.getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int i = Math.max(0, from); i <= bytes.length - expected.length; i++) {
            for (int j = 0; j < expected.length; j++) {
                if (bytes[i + j] != expected[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static int leShort(byte[] bytes, int offset) {
        if (offset + 2 > bytes.length) return -1;
        return (bytes[offset] & 0xff) | ((bytes[offset + 1] & 0xff) << 8);
    }

    private static int leInt(byte[] bytes, int offset) {
        if (offset + 4 > bytes.length) return -1;
        return (bytes[offset] & 0xff)
            | ((bytes[offset + 1] & 0xff) << 8)
            | ((bytes[offset + 2] & 0xff) << 16)
            | ((bytes[offset + 3] & 0xff) << 24);
    }

    private record AudioFormat(String mime, String filename) { }
}
