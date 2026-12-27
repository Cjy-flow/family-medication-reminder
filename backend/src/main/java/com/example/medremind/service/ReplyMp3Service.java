package com.example.medremind.service;

import com.example.medremind.exception.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** 服务端本地编码，短时、一次性、按登录用户隔离。URL 不包含文字或登录令牌。 */
@Service
public class ReplyMp3Service {
    private static final int TTL_SECONDS = 120;
    private static final int MAX_FILES = 24;
    private record Clip(String owner, long until, byte[] bytes) {}
    private final LinkedHashMap<String,Clip> clips = new LinkedHashMap<>();
    private final LocalReplySpeech speech;
    private final String encoder;
    private final Semaphore slots = new Semaphore(2);

    public ReplyMp3Service(LocalReplySpeech speech, @Value("${app.ai.local-mp3-executable:ffmpeg}") String encoder) {
        this.speech = speech;
        this.encoder = encoder;
    }

    public String create(String owner, String text) {
        if (!slots.tryAcquire()) throw new BusinessException("TTS_BUSY","语音合成繁忙，请重试",HttpStatus.TOO_MANY_REQUESTS);
        try {
            byte[] content = encode(speech.synthesize(text));
            String id = UUID.randomUUID().toString();
            synchronized (clips) {
                if (clips.size()>=MAX_FILES) clips.remove(clips.keySet().iterator().next());
                clips.put(id, new Clip(owner, System.currentTimeMillis()+TTL_SECONDS*1000L, content));
            }
            CompletableFuture.delayedExecutor(TTL_SECONDS,TimeUnit.SECONDS).execute(() -> {
                synchronized (clips) { clips.remove(id); }
            });
            return id;
        } finally { slots.release(); }
    }

    public byte[] take(String owner, String id) {
        synchronized (clips) {
            Clip clip = clips.get(id);
            if (clip==null || !clip.owner().equals(owner) || clip.until()<=System.currentTimeMillis()) {
                throw new BusinessException("SPEECH_GONE","音频已失效",HttpStatus.GONE);
            }
            return clips.remove(id).bytes();
        }
    }

    private byte[] encode(byte[] wav) {
        Path output = null;
        Process process = null;
        try {
            output = Files.createTempFile("medremind-", ".mp3");
            process = new ProcessBuilder(encoder,"-nostdin","-loglevel","error","-y","-f","wav","-i","pipe:0",
                "-ac","1","-ar","24000","-codec:a","libmp3lame","-b:a","64k",output.toString())
                .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            Process worker = process;
            var sent = CompletableFuture.runAsync(() -> {
                try (var in = worker.getOutputStream()) { in.write(wav); }
                catch (IOException e) { throw unavailable(); }
            });
            if (!process.waitFor(10,TimeUnit.SECONDS) || process.exitValue()!=0 || sent.isCompletedExceptionally()
                || Files.size(output)<128 || Files.size(output)>4_000_000) throw unavailable();
            return Files.readAllBytes(output);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException e) {
            throw unavailable();
        } finally {
            if (process!=null && process.isAlive()) process.destroyForcibly();
            if (output!=null) try { Files.deleteIfExists(output); } catch (IOException ignored) {}
        }
    }

    private BusinessException unavailable() {
        return new BusinessException("MP3_UNAVAILABLE","本机音频编码器不可用", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
