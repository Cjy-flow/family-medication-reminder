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
                         @RequestParam(defaultValue="false") boolean familyMode,@RequestParam String sourceType,
                         @RequestParam(defaultValue="") String text,@RequestParam(defaultValue="false") boolean consent,
                         @RequestPart(required=false) MultipartFile file) {
        return service.extract(user,profileId,familyMode,sourceType,text,file,consent);
    }
    @PostMapping("/plan-imports/manual")
    public Draft manual(@AuthenticationPrincipal User user,@Valid @RequestBody ManualRequest req) { return service.manual(user,req); }
    /** 纯文本/语音转写后的资料：没有文件，用 JSON；图片仍走上面的 multipart 端点 */
    @PostMapping(value="/plan-imports/extract-text",consumes=MediaType.APPLICATION_JSON_VALUE)
    public Draft extractText(@AuthenticationPrincipal User user,@Valid @RequestBody ExtractTextRequest req) {
        return service.extract(user,req.profileId(),req.familyMode(),req.sourceType(),req.text(),null,req.consent());
    }
    @PostMapping("/plan-imports/{id}/confirm")
    public ConfirmResult confirm(@AuthenticationPrincipal User user,@PathVariable String id,@Valid @RequestBody ConfirmRequest req) { return service.confirm(user,id,req); }
    /** 保存草稿：把核对后的候选内容与收件设置写回 PENDING 草稿，不创建计划 */
    @PutMapping("/plan-imports/{id}")
    public Draft updateDraft(@AuthenticationPrincipal User user,@PathVariable String id,@Valid @RequestBody UpdateDraftRequest req) { return service.updateDraft(user,id,req); }
    /** 我的待核对草稿：离开录入助手后回来继续编辑的入口 */
    @GetMapping("/plan-imports")
    public List<DraftSummary> listDrafts(@AuthenticationPrincipal User user) { return service.listDrafts(user); }
    /** 取回完整草稿（候选内容）用于继续编辑 */
    @GetMapping("/plan-imports/{id}")
    public Draft draft(@AuthenticationPrincipal User user,@PathVariable String id) { return service.draft(user,id); }
    /** 丢弃草稿：内容脱敏留行，审计保留 */
    @DeleteMapping("/plan-imports/{id}")
    public DiscardResult discard(@AuthenticationPrincipal User user,@PathVariable String id) { return service.discard(user,id); }
    @GetMapping("/plan-sources/{id}/image")
    public ResponseEntity<byte[]> image(@AuthenticationPrincipal User user,@PathVariable String id) {
        var value=service.image(user,id);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(value.mime())).cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff").body(value.bytes());
    }
    @PostMapping("/reminders/plans/{id}/revision")
    public Map<String,Object> revise(@AuthenticationPrincipal User user,@PathVariable String id,
                                     @Valid @RequestBody ChangeRequest req) { return service.revise(user,id,req); }
    @PostMapping("/reminders/plans/{id}/stop")
    public Map<String,Object> stop(@AuthenticationPrincipal User user,@PathVariable String id,
                                   @Valid @RequestBody EndRequest req) { return service.end(user,id,req,false); }
    @PostMapping("/reminders/plans/{id}/withdraw")
    public Map<String,Object> withdraw(@AuthenticationPrincipal User user,@PathVariable String id,
                                       @Valid @RequestBody EndRequest req) { return service.end(user,id,req,true); }
    @GetMapping("/plan-codes")
    public List<Map<String,Object>> planCodes(@AuthenticationPrincipal User user) { return service.planCodes(user); }
    @GetMapping("/plan-invitations/pending")
    public List<PlanImportService.PendingInvitation> pending(@AuthenticationPrincipal User user) {
        return service.pendingInvitations(user);
    }

    @GetMapping("/plan-invitations/{code}")
    public Map<String,Object> preview(@AuthenticationPrincipal User user,@PathVariable String code) { return service.preview(user,code); }
    @PostMapping("/plan-invitations/{code}/reject")
    public void reject(@AuthenticationPrincipal User user,@PathVariable String code) { service.closeInvitation(user,code,false); }
    @PostMapping("/plan-invitations/{id}/withdraw")
    public void withdraw(@AuthenticationPrincipal User user,@PathVariable String id) { service.closeInvitation(user,id,true); }
    @PostMapping("/plan-invitations/{code}/accept")
    public ConfirmResult accept(@AuthenticationPrincipal User user,@PathVariable String code,@Valid @RequestBody AcceptRequest req) { return service.accept(user,code,req); }
    @GetMapping("/plans/{id}/origin")
    public Map<String,Object> origin(@AuthenticationPrincipal User user,@PathVariable String id) { return service.origin(user,id); }
}
