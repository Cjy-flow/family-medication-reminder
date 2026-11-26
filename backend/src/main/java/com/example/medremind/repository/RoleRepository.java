package com.example.medremind.repository;
import com.example.medremind.domain.Role;
import org.springframework.data.jpa.repository.JpaRepository;
public interface RoleRepository extends JpaRepository<Role, String> { }
