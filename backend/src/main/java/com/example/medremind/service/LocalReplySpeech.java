package com.example.medremind.service;

import com.example.medremind.exception.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Semaphore;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Service
public class LocalReplySpeech {
    private final String executable;
    private final Semaphore slots = new Semaphore(2);

    public LocalReplySpeech(@Value("${app.ai.local-tts-executable:}") String executable) {
        this.executable = executable;
    }

    public byte[] synthesize(String text) {
        if (executable.isBlank()) throw unavailable();
        if (!slots.tryAcquire()) {
            throw new BusinessException("TTS_BUSY", "语音播报繁忙，请稍后重试", HttpStatus.TOO_MANY_REQUESTS);
        }
        Process process = null;
        Path audio = null;
        try {
            audio = Files.createTempFile("medremind-speech-", ".wav");
            ProcessBuilder command;
            if ("windows-sapi".equals(executable)) {
                // 演示机使用 Windows 自带的普通话音色。文本仅从标准输入读取，不拼入脚本。
                String script = """
                    $ErrorActionPreference='Stop'
                    [Console]::InputEncoding=[Text.UTF8Encoding]::new($false)
                    Add-Type -AssemblyName System.Speech
                    $speaker=New-Object System.Speech.Synthesis.SpeechSynthesizer
                    try {
                      $speaker.SelectVoiceByHints([System.Speech.Synthesis.VoiceGender]::NotSet,
                        [System.Speech.Synthesis.VoiceAge]::NotSet,0,[Globalization.CultureInfo]::GetCultureInfo('zh-CN'))
                      if ($speaker.Voice.Culture.Name -ne 'zh-CN') { throw 'Missing voice' }
                      $speaker.SetOutputToWaveFile($env:REPLY_WAV)
                      $speaker.Speak([Console]::In.ReadToEnd())
                    } finally { $speaker.Dispose() }
                    """;
                command = new ProcessBuilder("powershell.exe","-NoProfile","-NonInteractive","-WindowStyle","Hidden",
                    "-EncodedCommand",java.util.Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE)));
                command.environment().put("REPLY_WAV",audio.toString());
            } else {
                command = new ProcessBuilder(executable, "-b", "1", "-v", "cmn", "-w", audio.toString(), "--stdin");
            }
            process = command.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            Process worker = process;
            var sent = CompletableFuture.runAsync(() -> {
                try (var input = worker.getOutputStream()) {
                    input.write(text.getBytes(StandardCharsets.UTF_8));
                } catch (IOException failure) {
                    throw unavailable();
                }
            });
            if (!process.waitFor(20, TimeUnit.SECONDS) || process.exitValue() != 0 || sent.isCompletedExceptionally()) {
                throw unavailable();
            }
            long size = Files.size(audio);
            if (size <= 44 || size > 8_000_000) throw unavailable();
            byte[] result = Files.readAllBytes(audio);
            if (result[0] != 'R' || result[1] != 'I' || result[2] != 'F' || result[3] != 'F') throw unavailable();
            return result;
        } catch (IOException e) {
            throw unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            if (audio != null) {
                try { Files.deleteIfExists(audio); } catch (IOException ignored) { audio.toFile().deleteOnExit(); }
            }
            slots.release();
        }
    }

    private static BusinessException unavailable() {
        return new BusinessException("LOCAL_TTS_UNAVAILABLE", "本地语音服务未配置或暂不可用", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
