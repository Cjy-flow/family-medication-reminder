package com.example.medremind.repository;

import com.example.medremind.domain.RevokedLoginSession;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDateTime;

public interface RevokedSessionRepository extends JpaRepository<RevokedLoginSession, String> {
    void deleteByExpiresAtBefore(LocalDateTime now);
}
