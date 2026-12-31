package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.service.AgeRegistrationService;
import com.example.medremind.service.AgeRegistrationService.*;
import com.example.medremind.service.AuthService;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class AgeRegistrationController {
    private final AgeRegistrationService ages;
    private final AuthService auth;

    public AgeRegistrationController(AgeRegistrationService ages,AuthService auth) {
        this.ages=ages;
        this.auth=auth;
    }

    @PostMapping("/auth/registration/complete")
    public Object complete(@RequestBody Input input) { return auth.completeRegistration(input); }

    @GetMapping("/me/age")
    public Guidance guidance(@AuthenticationPrincipal User user) { return ages.guidance(user); }

    @PostMapping("/me/age")
    public Step completeExisting(@AuthenticationPrincipal User user,@RequestBody Input input) {
        return ages.completeExisting(user,input);
    }

    @PostMapping("/me/age/acknowledge")
    public void acknowledge(@AuthenticationPrincipal User user) { ages.acknowledge(user); }

    @GetMapping("/me/guardian-consents")
    public List<Application> list(@AuthenticationPrincipal User user) { return ages.applications(user); }

    @PostMapping("/me/guardian-consents/{id}")
    public Step decide(@AuthenticationPrincipal User user,@PathVariable String id,@RequestBody Decision decision) {
        return ages.decide(user,id,decision);
    }
}
