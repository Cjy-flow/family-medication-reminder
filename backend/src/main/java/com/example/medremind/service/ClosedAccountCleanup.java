package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 启动时清理旧版"注销"留下的残留账号。
 *
 * 旧逻辑注销只把 status 改成 DISABLED 并写 closed_at，账号仍然留在库里：
 * 用户名被永久占用，本人想用原名重新注册会被告知"已存在"，而后台还挂着一条"已停用"。
 * 现在的注销是物理删除，但已经产生的残留行不会自己消失，所以在这里补一次清理。
 *
 * 清理走 AccountDeletionService（按外键依赖顺序删），每个账号一个独立事务：
 * 某个账号因为经手公共数据删不掉时，只跳过它并记日志，绝不能让启动失败——
 * 一个删不掉的账号不该把整个服务拖住。
 */
@Component
public class ClosedAccountCleanup implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ClosedAccountCleanup.class);

    private final UserRepository users;
    private final AccountDeletionService accountDeletion;

    public ClosedAccountCleanup(UserRepository users, AccountDeletionService accountDeletion) {
        this.users = users;
        this.accountDeletion = accountDeletion;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<User> legacy = users.findClosedAccounts();
        if (legacy.isEmpty()) return;

        int deleted = 0;
        for (User user : legacy) {
            try {
                accountDeletion.deleteAccount(user);
                deleted++;
                log.info("已清理历史注销账号 username={} id={}", user.getUsername(), user.getId());
            } catch (Exception exception) {
                log.warn("历史注销账号清理失败，保留停用状态 username={} id={} reason={}",
                    user.getUsername(), user.getId(), exception.getMessage());
            }
        }
        log.info("历史注销账号清理完成：共 {} 个，删除 {} 个，跳过 {} 个",
            legacy.size(), deleted, legacy.size() - deleted);
    }
}
