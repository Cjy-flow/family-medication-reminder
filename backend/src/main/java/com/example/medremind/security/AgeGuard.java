package com.example.medremind.security;

import com.example.medremind.domain.User;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.service.AgeRegistrationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 绑定实际处理方法，避免路径别名绕过。原有档案权限仍由各业务服务校验。 */
@Component
public class AgeGuard implements WebMvcConfigurer, HandlerInterceptor {
    private static final Set<String> PROTECTED = Set.of("MedicationProfileController","ProfileMedicineController",
        "FamilyController","ReminderController","PlanImportController","ReminderChannelController",
        "AiController","AiStreamController","PlanConflictController","MedicationRecordController",
        "MedicineController","PlanHistoryController");
    private final AgeRegistrationService ages;
    public AgeGuard(AgeRegistrationService ages) { this.ages=ages; }
    @Override public void addInterceptors(InterceptorRegistry registry) { registry.addInterceptor(this); }

    @Override public boolean preHandle(HttpServletRequest req,HttpServletResponse res,Object handler) {
        if (!(handler instanceof HandlerMethod method) || Set.of("GET","HEAD","OPTIONS").contains(req.getMethod())) return true;
        String controller=method.getMethod().getDeclaringClass().getSimpleName();
        String action=method.getMethod().getName();
        if (!PROTECTED.contains(controller)) return true;
        var auth=SecurityContextHolder.getContext().getAuthentication();
        if (auth==null || !(auth.getPrincipal() instanceof User user)) return true;
        boolean family="FamilyController".equals(controller);
        if (family && Set.of("rejectCareRequest","revoke","revokeInvitation","revokeCareRequest").contains(action)) return true;
        if ("ReminderChannelController".equals(controller) && "cancel".equals(action)) return true;
        boolean daily="ReminderController".equals(controller) && Set.of("act","correctIntake","cancelPostpone").contains(action);
        int age=ages.age(user);
        if (age<0 && !daily) deny("请先在「设置 → 年龄与监护」完善本人信息");
        if (age<0 || age>=18) return true;
        if (age<8) deny(AgeRegistrationService.UNDER_EIGHT);
        if (family && Set.of("createCareRequest","claimInvitation","respond","selfEditPermission").contains(action))
            deny("须由已核验的成年人担任照护人");
        if (age>=14) return true;
        if (ages.guardianId(user)==null) deny("请在「年龄与监护」申请监护人同意，或联系管理员复核");
        if (daily || (family && "approveCareRequest".equals(action))) return true;
        if (family || !ages.cared(user) || ("MedicationProfileController".equals(controller) && !"update".equals(action)))
            deny("请由监护人发起家庭照护并共同管理档案");
        return true;
    }
    private void deny(String reason) { throw new BusinessException("AGE_PROTECTION",reason,HttpStatus.FORBIDDEN); }
}
