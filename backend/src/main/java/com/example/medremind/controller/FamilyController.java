package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.dto.FamilyDtos;
import com.example.medremind.service.FamilyService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 家庭与照护授权接口。路径与 frontend/src/api/family.js 保持一致。
 *
 * 列表返回裸数组（前端按数组处理，与提醒、档案一致）。
 * 拒绝邀请与接受邀请共用 /accept：拒绝不是另一种资源，只是这个邀请被处理成了另一个结果。
 */
@RestController
@RequestMapping("/api/v1/family")
public class FamilyController {

    private final FamilyService family;

    public FamilyController(FamilyService family) {
        this.family = family;
    }

    /** @param profileId 可选，带上时同样会做可见性校验 */
    @GetMapping("/relations")
    public List<FamilyDtos.RelationView> relations(@AuthenticationPrincipal User user,
                                                  @RequestParam(required = false) String profileId) {
        return family.relations(user, profileId);
    }

    @GetMapping("/invitations")
    public List<FamilyDtos.InvitationView> invitations(@AuthenticationPrincipal User user,
                                                      @RequestParam(required = false) String status,
                                                      @RequestParam(required = false) String profileId) {
        return family.invitations(user, status, profileId);
    }

    /** 邀请：被邀请人只填称呼，接受时才落到具体账号 */
    @PostMapping("/invitations")
    public FamilyDtos.InvitationView createInvitation(@AuthenticationPrincipal User user,
                                                     @Valid @RequestBody FamilyDtos.CreateInvitationRequest req) {
        return family.createInvitation(user, req);
    }

    /**
     * 凭邀请码认领邀请：被邀请人唯一的入口。
     *
     * 用码而不是用"称呼 == 显示名"来认人：显示名不是唯一键，
     * 谁把名字改成邀请人填的称呼谁就能领走这条邀请。
     * 认领只把邀请挂到当前账号名下（状态仍是 PENDING），接不接受由他随后决定。
     */
    @PostMapping("/invitations/claim")
    public FamilyDtos.InvitationView claimInvitation(@AuthenticationPrincipal User user,
                                                    @Valid @RequestBody FamilyDtos.ClaimInvitationRequest req) {
        return family.claimInvitation(user, req);
    }

    /** decision='REJECTED' 表示拒绝，其它值（含缺省）视为接受 */
    @PostMapping("/invitations/{id}/accept")
    public FamilyDtos.InvitationView respond(@AuthenticationPrincipal User user, @PathVariable String id,
                                             @RequestBody(required = false) FamilyDtos.RespondInvitationRequest req) {
        return family.respond(user, id, req);
    }

    /**
     * 撤销邀请：发起人收回自己发出的邀请。
     *
     * 和 /accept 分开而不是复用：两者是**不同的人**在做不同的决定——
     * 接受/拒绝是被邀请人的处置，撤销是发起人的收回。混在一个端点里，
     * 服务端就必须靠请求体去猜调用者的身份，正是权限判断最容易出错的地方。
     */
    @DeleteMapping("/invitations/{id}")
    public FamilyDtos.InvitationView revokeInvitation(@AuthenticationPrincipal User user, @PathVariable String id) {
        return family.revokeInvitation(user, id);
    }

    /** 整体替换授权：提交什么就是什么，未提交的会被撤销（写 revoked_at，不删行） */
    @PutMapping("/relations/{relationId}/plan-permissions/{code}")
    public FamilyDtos.RelationView planGrant(@AuthenticationPrincipal User user,@PathVariable String relationId,
                                              @PathVariable String code,@RequestParam boolean enabled) {
        return family.planGrant(user,relationId,code,enabled);
    }

    /** 照护人逐项设置「允许被照护人自行修改」的例外授权 */
    @PutMapping("/relations/{relationId}/self-edit-permissions/{code}")
    public FamilyDtos.RelationView selfEditPermission(@AuthenticationPrincipal User user, @PathVariable String relationId,
                                                      @PathVariable String code, @RequestParam boolean enabled) {
        return family.selfEditPermission(user, relationId, code, enabled);
    }

    @PutMapping("/relations/{relationId}/authorizations")
    public FamilyDtos.RelationView updateAuthorizations(@AuthenticationPrincipal User user,
                                                       @PathVariable String relationId,
                                                       @RequestBody FamilyDtos.UpdateAuthorizationsRequest req) {
        return family.updateAuthorizations(user, relationId, req);
    }

    /** 解除照护关系：一并作废授权；已生成的提醒不做级联改动 */
    @DeleteMapping("/relations/{relationId}")
    public FamilyDtos.RelationView revoke(@AuthenticationPrincipal User user, @PathVariable String relationId) {
        return family.revoke(user, relationId);
    }

    /* ------------------------------ 家属发起的照护申请 ------------------------------ */

    /**
     * 照护申请列表：发给我的（待我处理）+ 我发起的（等对方处理）。
     *
     * 与邀请列表并存而不是合并：两者方向相反，处置动作也不同，
     * 混在一个数组里会让前端靠字段猜"这条该显示接受还是审批"。
     */
    @GetMapping("/care-requests")
    public List<FamilyDtos.CareRequestView> careRequests(@AuthenticationPrincipal User user,
                                                        @RequestParam(required = false) String status) {
        return family.careRequests(user, status);
    }

    /** 当前账号能否发起新的照护申请：被照护且处于用药计划执行阶段时返回 allowed=false */
    @GetMapping("/care-requests/eligibility")
    public FamilyDtos.CareEligibilityView careRequestEligibility(@AuthenticationPrincipal User user) {
        return family.careRequestEligibility(user);
    }

    /** 家属发起申请：只知道对方的登录用户名；码由服务端生成并投递到对方消息中心 */
    @PostMapping("/care-requests")
    public FamilyDtos.CareRequestView createCareRequest(@AuthenticationPrincipal User user,
                                                       @Valid @RequestBody FamilyDtos.CreateCareRequestRequest req) {
        return family.createCareRequest(user, req);
    }

    @GetMapping("/transferable-plans")
    public List<FamilyDtos.TransferPlan> transferable(@AuthenticationPrincipal User user, @RequestParam String profileId) {
        return family.transferable(user, profileId);
    }

    @PostMapping("/care-requests/{id}/plans")
    public FamilyDtos.CareRequestView sendPlans(@AuthenticationPrincipal User user, @PathVariable String id,
                                               @RequestBody FamilyDtos.SendPlansRequest req) {
        return family.sendPlans(user, id, req);
    }

    /** 凭申请码查看：只有被申请（档案主人）本人能读 */
    @GetMapping("/care-requests/by-code/{code}")
    public FamilyDtos.CareRequestView careRequestByCode(@AuthenticationPrincipal User user,
                                                       @PathVariable String code) {
        return family.careRequestByCode(user, code);
    }

    /** 审批通过：选择共享哪份档案，并决定是否授予「代为建立用药计划」 */
    @PostMapping("/care-requests/{id}/approve")
    public FamilyDtos.CareRequestView approveCareRequest(@AuthenticationPrincipal User user,
                                                        @PathVariable String id,
                                                        @Valid @RequestBody FamilyDtos.ApproveCareRequestRequest req) {
        return family.approveCareRequest(user, id, req);
    }

    @PostMapping("/care-requests/{id}/reject")
    public FamilyDtos.CareRequestView rejectCareRequest(@AuthenticationPrincipal User user,
                                                       @PathVariable String id) {
        return family.rejectCareRequest(user, id);
    }

    /** 申请人撤回尚未被处理的申请 */
    @DeleteMapping("/care-requests/{id}")
    public FamilyDtos.CareRequestView revokeCareRequest(@AuthenticationPrincipal User user,
                                                       @PathVariable String id) {
        return family.revokeCareRequest(user, id);
    }
}
