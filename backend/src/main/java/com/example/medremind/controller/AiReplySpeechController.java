package com.example.medremind.controller;

import com.example.medremind.service.LocalReplySpeech;
import com.example.medremind.service.ReplyMp3Service;
import com.example.medremind.domain.User;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/ai/reply-speech")
public class AiReplySpeechController {
    private final LocalReplySpeech speech;

    private final ReplyMp3Service mp3;

    public AiReplySpeechController(LocalReplySpeech speech, ReplyMp3Service mp3) {
        this.speech = speech;
        this.mp3 = mp3;
    }

    @PostMapping("/mp3")
    public ResponseEntity<Map<String,String>> create(@AuthenticationPrincipal User user, @Valid @RequestBody Reply reply) {
        String id = mp3.create(user.getId(),reply.text());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Map.of("url","/ai/reply-speech/"+id+".mp3"));
    }

    @GetMapping("/{id}.mp3")
    public ResponseEntity<byte[]> download(@AuthenticationPrincipal User user, @PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("audio/mpeg"))
            .body(mp3.take(user.getId(),id));
    }

    public record Reply(@NotBlank @Size(max = 4500) String text) { }

    @PostMapping
    public ResponseEntity<byte[]> synthesize(@Valid @RequestBody Reply reply) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .contentType(MediaType.parseMediaType("audio/wav")).body(speech.synthesize(reply.text()));
    }
}
