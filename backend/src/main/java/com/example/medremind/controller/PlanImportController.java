package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.dto.PlanImportDtos.*;
import com.example.medremind.service.PlanImportService;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.*;

@RestController
@RequestMapping("/api/v1")
public class PlanImportController {
    private final PlanImportService service;
    public PlanImportController(PlanImportService service) { this.service=service; }
    @PostMapping(value="/plan-imports/extract",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public Draft extract(@AuthenticationPrincipal User user,@RequestParam(required=false) String profileId,
                         @RequestParam(defaultValue="false") boolean doctorMode,@RequestParam(defaultValue="false") boolean familyMode,@RequestParam String sourceType,
                         @RequestParam(defaultValue="") String text,@RequestParam(defaultValue="false") boolean consent,
                         @RequestPart(required=false) MultipartFile file) {
        return service.extract(user,profileId,doctorMode,familyMode,sourceType,text,file,consent);
    }
    @PostMapping("/plan-imports/manual")
    public Draft manual(@AuthenticationPrincipal User user,@Valid @RequestBody ManualRequest req) { return service.manual(user,req); }
    @PostMapping("/plan-imports/{id}/confirm")
    public ConfirmResult confirm(@AuthenticationPrincipal User user,@PathVariable String id,@Valid @RequestBody ConfirmRequest req) { return service.confirm(user,id,req); }
    @GetMapping("/plan-sources/{id}/image")
    public ResponseEntity<byte[]> image(@AuthenticationPrincipal User user,@PathVariable String id) {
        var value=service.image(user,id);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(value.mime())).cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff").body(value.bytes());
    }
    @PostMapping(value="/doctor/materials",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String,String> material(@AuthenticationPrincipal User user,@RequestPart MultipartFile file) { return service.uploadCredential(user,file); }
    @GetMapping("/doctor/plan-invitations")
    public List<Map<String,Object>> invitations(@AuthenticationPrincipal User user) { return service.doctorInvitations(user); }
    @GetMapping("/plan-codes")
    public List<Map<String,Object>> planCodes(@AuthenticationPrincipal User user) { return service.planCodes(user); }
    @GetMapping("/doctor/plans/{id}")
    public Map<String,Object> doctorPlan(@AuthenticationPrincipal User user,@PathVariable String id) { return service.doctorPlan(user,id); }
    @GetMapping("/plan-invitations/{code}")
    public Map<String,Object> preview(@AuthenticationPrincipal User user,@PathVariable String code) { return service.preview(user,code); }
    @PostMapping("/plan-invitations/{code}/accept")
    public ConfirmResult accept(@AuthenticationPrincipal User user,@PathVariable String code,@Valid @RequestBody AcceptRequest req) { return service.accept(user,code,req); }
    @GetMapping("/plans/{id}/origin")
    public Map<String,Object> origin(@AuthenticationPrincipal User user,@PathVariable String id) { return service.origin(user,id); }
    @GetMapping("/admin/doctor-reviews/{id}/material")
    public ResponseEntity<byte[]> materialImage(@AuthenticationPrincipal User user,@PathVariable String id) {
        var value=service.credentialMaterial(user,id);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(value.mime())).cacheControl(CacheControl.noStore()).body(value.bytes());
    }
}
