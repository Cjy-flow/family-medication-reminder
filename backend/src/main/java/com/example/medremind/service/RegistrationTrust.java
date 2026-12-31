package com.example.medremind.service;

/**
 * 正式部署的可信凭据适配点。无实现时年龄注册拒绝放行。
 * 必须核验本人、号码和证件的绑定，以及本次申请双方的法定监护证明。
 * 不接受客户端的布尔标记作为证明。
 */
public interface RegistrationTrust {
    boolean verifiedApplicant(String phoneHash, String identityHash);
    boolean verifiedGuardian(String applicationId, String guardianUserId);
}
