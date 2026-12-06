package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.service.ReminderChannelService;
import com.example.medremind.service.ReminderPreferenceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/reminder-channels")
public class ReminderChannelController {
    private final ReminderChannelService service;
    private final ReminderPreferenceService prefs;
    public ReminderChannelController(ReminderChannelService service, ReminderPreferenceService prefs) {
        this.service=service;
        this.prefs=prefs;
    }
    public record PhoneRequest(@NotBlank @Size(max=24) String phone) { }
    public record CodeRequest(@NotBlank @Size(max=6) String code) { }
    public record SmsRequest(boolean enabled) { }
    public record PreferencesRequest(Integer warningMinutes, Integer autoMissedMinutes) { }
    @GetMapping public Map<String,Object> settings(@AuthenticationPrincipal User user) {return service.settings(user);}
    @GetMapping("/preferences") public Map<String,Object> preferences(@AuthenticationPrincipal User user) {return prefs.current(user);}
    @PutMapping("/preferences") public void updatePreferences(@AuthenticationPrincipal User user,
                                                              @RequestBody PreferencesRequest req) {
        prefs.update(user, req.warningMinutes() == null ? 0 : req.warningMinutes(),
            req.autoMissedMinutes() == null ? 0 : req.autoMissedMinutes());
    }
    @PostMapping("/phone-code") public void code(@AuthenticationPrincipal User user,@Valid @RequestBody PhoneRequest req) {service.requestCode(user,req.phone());}
    @PostMapping("/verify-phone") public void verify(@AuthenticationPrincipal User user,@Valid @RequestBody CodeRequest req) {service.verify(user,req.code());}
    @PutMapping("/sms") public void sms(@AuthenticationPrincipal User user,@RequestBody SmsRequest req) {service.setSms(user,req.enabled());}
    @GetMapping("/deliveries") public List<Map<String,Object>> history(@AuthenticationPrincipal User user) {return service.deliveries(user);}
    @GetMapping("/calendar") public ResponseEntity<byte[]> calendar(@AuthenticationPrincipal User user,@RequestParam String profileId) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/calendar;charset=UTF-8")).cacheControl(CacheControl.noStore())
            .header("Content-Disposition","attachment; filename=medication-reminders.ics").body(service.calendar(user,profileId).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
