package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.PlanHistoryRepository;
import com.example.medremind.service.MedicationProfileService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/reminders/plan-history")
public class PlanHistoryController {
    private final PlanHistoryRepository history;
    private final MedicationProfileService profiles;
    public PlanHistoryController(PlanHistoryRepository history,MedicationProfileService profiles){this.history=history;this.profiles=profiles;}
    @GetMapping
    public Map<String,Object> list(@AuthenticationPrincipal User user,@RequestParam String profileId,@RequestParam(defaultValue="ALL") String status,@RequestParam(defaultValue="") String keyword,@RequestParam(defaultValue="1") int page){
        profiles.requirePermission(user,profileId,"VIEW_REMINDERS");
        if(!Set.of("ALL","PLANS","ACTIVE","DISABLED","ENDED","PAUSED","STOPPED","WITHDRAWN","DELETED").contains(status)||page<1||page>10000||keyword.length()>160)throw new BusinessException("INVALID_HISTORY_QUERY","历史计划查询条件有误",HttpStatus.BAD_REQUEST);
        return history.list(profileId,status,keyword.trim(),page,user.getId(),
            profiles.hasPermission(user,profileId,"EDIT_PLAN_MEDICINE"),
            profiles.hasPermission(user,profileId,"EDIT_PLAN_SCHEDULE"),
            profiles.hasPermission(user,profileId,"DELETE_OWN_REMINDER"),
            profiles.hasPermission(user,profileId,"MANAGE_REMINDER_SETTINGS"),
            profiles.canControlReminders(user,profileId));
    }
    @GetMapping("/{id}")
    public Map<String,Object> detail(@AuthenticationPrincipal User user,@PathVariable String id,@RequestParam(defaultValue="1") int recordPage){
        String profile=history.profileOf(id);if(profile==null)throw new BusinessException("PLAN_NOT_FOUND","计划不存在或无权访问",HttpStatus.NOT_FOUND);
        profiles.requirePermission(user,profile,"VIEW_REMINDERS");
        if(recordPage<1||recordPage>10000)throw new BusinessException("INVALID_HISTORY_QUERY","记录页码有误",HttpStatus.BAD_REQUEST);
        var result=history.detail(profile,id,user.getId(),
            profiles.hasPermission(user,profile,"EDIT_PLAN_MEDICINE"),
            profiles.hasPermission(user,profile,"EDIT_PLAN_SCHEDULE"),
            profiles.hasPermission(user,profile,"DELETE_OWN_REMINDER"),
            profiles.hasPermission(user,profile,"MANAGE_REMINDER_SETTINGS"),
            profiles.canControlReminders(user,profile));
        if(result==null) throw new BusinessException("PLAN_NOT_FOUND","计划不存在或无权访问",HttpStatus.NOT_FOUND);
        boolean allowed=profiles.hasPermission(user,profile,"VIEW_MEDICATION_RECORDS");
        result.put("canViewRecords",allowed);if(allowed)result.put("records",history.records(id,recordPage));return result;
    }
}
