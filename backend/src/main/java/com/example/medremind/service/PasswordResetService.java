package com.example.medremind.service;

import com.example.medremind.repository.PasswordResetRequestRepository;
import com.example.medremind.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;

/**
 * 忘记密码申请：登录页提交 → 管理端处理。
 *
 * 单独一个服务，而不是塞进 AuthService：提交申请的是**没有登录**的人，
 * 这条路径既不需要密码校验，也不能顺手把用户"登进去"，
 * 放在认证流程里容易被后来的人当成"登录的一种"来改。
 */
@Service
public class PasswordResetService {

    private final UserRepository users;
    private final PasswordResetRequestRepository requests;

    public PasswordResetService(UserRepository users, PasswordResetRequestRepository requests) {
        this.users = users;
        this.requests = requests;
    }

    /**
     * 提交一条重置申请。
     *
     * 关键点：返回值与"账号是否存在"无关，对外永远说同样的话。
     * 如果这里按"账号不存在"给出不同回应，这个不需要登录的接口就成了
     * 一个用户名探测器——试一遍就知道哪些账号真的存在。
     * 所以不存在、被停用、重复提交，一律安静地什么都不做。
     *
     * @return 是否真的新建了一条（只用于日志，不改变对外说法）
     */
    @Transactional
    public boolean submit(String username, String note) {
        if (username == null || username.isBlank()) return false;

        return users.findByUsername(username.trim())
            .filter(user -> "ACTIVE".equals(user.getStatus()))
            .map(user -> requests.createPending(user.getId(), normalize(note)))
            .orElse(false);
    }

    /** 当前有申请的账号 id 集合，管理页用来打「已申请」标记 */
    public Set<String> pendingUserIds() {
        return requests.findPendingUserIds();
    }

    /**
     * 关掉某账号名下的待处理申请。
     *
     * 管理员重置密码后调用；用户自己改好密码后也调用（此时需求已满足）。
     */
    @Transactional
    public int resolve(String userId, String handledBy) {
        return requests.resolvePending(userId, handledBy);
    }

    @Transactional
    public int dismiss(String userId, String handledBy) {
        return requests.dismissPending(userId, handledBy);
    }

    /**
     * 说明字段只做长度收敛，不做内容校验：
     * 这是用户写给管理员看的自由文本，可能包含"手机号换了"之类的情况，
     * 过度的格式限制只会让人写不清楚问题。
     */
    private String normalize(String note) {
        if (note == null) return null;
        String trimmed = note.trim();
        if (trimmed.isEmpty()) return null;
        return trimmed.length() > 200 ? trimmed.substring(0, 200) : trimmed;
    }
}
