package com.example.medremind.service;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/** 年龄与监护校验后，在同一事务内创建用户并消费注册凭证。 */
@Service
public class PhoneAccountService {
    private final UserRepository users;
    private final RoleRepository roles;
    private final PasswordEncoder encoder;
    private final CryptoService crypto;

    public PhoneAccountService(UserRepository users, RoleRepository roles,
                               PasswordEncoder encoder, CryptoService crypto) {
        this.users = users;
        this.roles = roles;
        this.encoder = encoder;
        this.crypto = crypto;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    User provision(String phone, String displayName, String birth, String basis) {
        Role userRole = roles.findById("USER")
            .orElseThrow(() -> new IllegalStateException("基础角色 USER 未初始化"));
        String name = displayName == null || displayName.isBlank()
            ? "家庭用户" + phone.substring(phone.length() - 4)
            : displayName.trim();

        User user = new User(UUID.randomUUID().toString(), uniqueUsername(),
            // 手机号账号开户时不设密码：写入一段随机值的 BCrypt，
            // 让密码登录必然匹配不上。passwordSet=false 才是对外的真实语义，
            // 用户可在「我的 → 账号与安全」用短信验证码首次设置密码。
            encoder.encode(UUID.randomUUID().toString()), name);
        user.setPasswordSet(false);
        user.addRole(userRole);
        user.setPhone(crypto.encrypt(phone));
        user.setPhoneHash(crypto.lookupHash(phone));
        user.setPhoneMasked(PhoneNumbers.mask(phone));
        user.recordBirth(birth,basis);
        user.setRealNameStatus("UNVERIFIED");
        return users.saveAndFlush(user);
    }

    /**
     * 手机号账号的用户名只用于展示与审计，不参与登录。
     * 用固定前缀 + 随机串而不是手机号，避免用户名列表泄露手机号。
     */
    private String uniqueUsername() {
        for (int i = 0; i < 10; i++) {
            String candidate = "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
            if (!users.existsByUsername(candidate)) return candidate;
        }
        throw new IllegalStateException("无法生成唯一用户名");
    }
}
