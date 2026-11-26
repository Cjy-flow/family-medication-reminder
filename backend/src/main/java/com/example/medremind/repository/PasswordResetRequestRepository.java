package com.example.medremind.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 忘记密码申请的存取。
 *
 * 用 JdbcTemplate 而不是 JPA：这里既被匿名登录页调用（AuthService），
 * 也被管理端调用（AdminService），两个模块本来就走不同的持久化方式；
 * 抽一个薄仓库，好过为一张小表再造一个实体与映射。
 *
 * 并发上的取舍：写入用 "INSERT ... WHERE NOT EXISTS" 一条语句完成，
 * 而不是先查后插。两个标签页同时点"发送申请"时，先查后插会各插一条，
 * 管理端就会看到同一个人的两条相同请求。
 */
@Repository
public class PasswordResetRequestRepository {

    private final JdbcTemplate jdbc;

    public PasswordResetRequestRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 若该账号没有待处理申请，就新建一条；已有则什么都不做。
     *
     * @return 是否真的新建了一条（调用方不需要据此改变对外的说法，见 AuthService）
     */
    public boolean createPending(String userId, String note) {
        int inserted = jdbc.update("""
            INSERT INTO password_reset_requests (id, user_id, note, status, requested_at)
            SELECT ?, ?, ?, 'PENDING', NOW() FROM DUAL
            WHERE NOT EXISTS (
                SELECT 1 FROM password_reset_requests WHERE user_id = ? AND status = 'PENDING'
            )
            """, UUID.randomUUID().toString(), userId, note, userId);
        return inserted > 0;
    }

    /** 一次性取出所有"有申请"的账号 id，管理页据此打标记，避免逐行查询 */
    public Set<String> findPendingUserIds() {
        return new HashSet<>(jdbc.queryForList(
            "SELECT user_id FROM password_reset_requests WHERE status = 'PENDING'", String.class));
    }

    /**
     * 关掉某个账号名下所有待处理申请。
     *
     * 两个时机都会调用：管理员重置了密码；或者用户自己想起密码、改了密码。
     * 两种情况下这条申请要表达的需求都已经满足，留着只会让管理员白跑一趟。
     */
    public int resolvePending(String userId, String handledBy) {
        return jdbc.update("""
            UPDATE password_reset_requests
            SET status = 'HANDLED', handled_by = ?, handled_at = NOW()
            WHERE user_id = ? AND status = 'PENDING'
            """, handledBy, userId);
    }

    /** 按账号忽略，而不是按申请 id：管理页只看得到"这个人有申请"，拿不到申请单号 */
    public int dismissPending(String userId, String handledBy) {
        return jdbc.update("""
            UPDATE password_reset_requests
            SET status = 'DISMISSED', handled_by = ?, handled_at = NOW()
            WHERE user_id = ? AND status = 'PENDING'
            """, handledBy, userId);
    }
}
