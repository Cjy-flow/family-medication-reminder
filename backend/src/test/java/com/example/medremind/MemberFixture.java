package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.security.JwtService;
import com.example.medremind.service.CryptoService;
import com.example.medremind.service.PhoneNumbers;
import org.springframework.context.ApplicationContext;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

final class MemberFixture {
    private static final AtomicInteger NEXT_PHONE = new AtomicInteger();
    private MemberFixture() { }

    static User adult(User user) {
        user.recordBirth(new CryptoService("").encrypt("1990-01-01"),"DEMO");
        return user;
    }

    static String phone() {
        return String.format(Locale.ROOT, "199%08d", NEXT_PHONE.incrementAndGet());
    }

    static User bindPhone(ApplicationContext context, User user, String phone) {
        CryptoService crypto = context.getBean(CryptoService.class);
        user.setPhone(crypto.encrypt(phone));
        user.setPhoneHash(crypto.lookupHash(phone));
        user.setPhoneMasked(PhoneNumbers.mask(phone));
        return context.getBean(UserRepository.class).saveAndFlush(user);
    }

    static String create(ApplicationContext context, String username, String password, String displayName, String phone) {
        Role role = context.getBean(RoleRepository.class).findById("USER").orElseThrow();
        String hash = context.getBean(PasswordEncoder.class).encode(password);
        User user = MemberFixture.adult(new User(UUID.randomUUID().toString(), username, hash, displayName));
        user.addRole(role);
        return context.getBean(JwtService.class).create(bindPhone(context, user, phone));
    }
}
