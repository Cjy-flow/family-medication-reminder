package com.example.medremind.config;

import com.example.medremind.domain.Role;
import com.example.medremind.repository.RoleRepository;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.*;
import java.util.List;

@Configuration
public class BootstrapDataConfiguration {
    /**
     * 三种角色：普通用户、家属（照护授权）、管理员。
     *
     * 家属不是独立账号类型：它由「普通账号 + 细粒度照护授权」构成，
     * GUARDIAN 这个代码用于在角色列表里标明身份，真正的数据边界仍由
     * family_relations 的授权项决定。
     */
    @Bean CommandLineRunner initializeRoles(RoleRepository roles) {
        return args -> List.of(
                new Role("USER", "普通用户"),
                new Role("GUARDIAN", "家属"),
                new Role("ADMIN", "管理员"))
            .forEach(role -> { if (!roles.existsById(role.getCode())) roles.save(role); });
    }
}
