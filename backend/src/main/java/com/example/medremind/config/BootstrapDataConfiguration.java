package com.example.medremind.config;

import com.example.medremind.domain.Role;
import com.example.medremind.repository.RoleRepository;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.*;
import java.util.List;

@Configuration
public class BootstrapDataConfiguration {
    @Bean CommandLineRunner initializeRoles(RoleRepository roles) {
        return args -> List.of(new Role("USER", "普通用户"), new Role("DOCTOR", "医生"), new Role("ADMIN", "管理员"))
            .forEach(role -> { if (!roles.existsById(role.getCode())) roles.save(role); });
    }
}
