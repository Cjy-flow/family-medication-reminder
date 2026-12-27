package com.example.medremind.repository;

import com.example.medremind.domain.SmsVerificationCode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;

public interface SmsVerificationCodeRepository extends JpaRepository<SmsVerificationCode, String> {

    Optional<SmsVerificationCode> findFirstByPhoneHashAndSceneOrderByCreatedAtDesc(String phoneHash, String scene);

    Optional<SmsVerificationCode> findFirstByPhoneHashAndSceneAndConsumedAtIsNullOrderByCreatedAtDesc(
        String phoneHash, String scene);

    long countByPhoneHashAndCreatedAtAfter(String phoneHash, LocalDateTime after);

    /**
     * 作废旧验证码：重新发送时把该手机号该场景下还没用的码一次性标记为已消费。
     * 不这么做的话，用户连点两次"获取验证码"会同时存在两个有效码，
     * 测试时看起来能用，实际上等于把爆破空间翻倍。
     */
    @Modifying
    @Query("update SmsVerificationCode c set c.consumedAt = :now "
        + "where c.phoneHash = :phoneHash and c.scene = :scene and c.consumedAt is null")
    int invalidateActive(@Param("phoneHash") String phoneHash, @Param("scene") String scene,
                         @Param("now") LocalDateTime now);

    /**
     * 原子消费：只有 consumed_at 仍为空的那一行会更新成功。
     * 两个请求同时提交同一个验证码时，只有一个能拿到 1，另一个拿到 0 后必须报"已被使用"。
     */
    @Modifying
    @Query("update SmsVerificationCode c set c.consumedAt = :now "
        + "where c.id = :id and c.consumedAt is null")
    int consume(@Param("id") String id, @Param("now") LocalDateTime now);

    @Modifying
    @Query("update SmsVerificationCode c set c.attempts = c.attempts + 1 where c.id = :id")
    int incrementAttempts(@Param("id") String id);

    @Modifying
    @Query("delete from SmsVerificationCode c where c.userId = :userId")
    int deleteByUserId(@Param("userId") String userId);
}
