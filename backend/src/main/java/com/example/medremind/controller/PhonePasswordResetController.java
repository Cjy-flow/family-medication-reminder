package com.example.medremind.controller;

import com.example.medremind.dto.AuthDtos.*;
import com.example.medremind.service.PhonePasswordResetService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth/password-reset")
public class PhonePasswordResetController {
    private final PhonePasswordResetService reset;

    public PhonePasswordResetController(PhonePasswordResetService reset) {
        this.reset = reset;
    }

    @PostMapping("/code")
    public ResponseEntity<SmsSendResponse> send(@Valid @RequestBody PasswordResetCodeRequest req) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reset.sendCode(req.phone()));
    }

    @PostMapping("/verify")
    public ResponseEntity<PasswordResetTicket> verify(@Valid @RequestBody PasswordResetVerifyRequest req) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reset.verify(req.phone(), req.code()));
    }

    @PostMapping("/complete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void complete(@Valid @RequestBody PasswordResetCompleteRequest req) {
        reset.complete(req);
    }
}
