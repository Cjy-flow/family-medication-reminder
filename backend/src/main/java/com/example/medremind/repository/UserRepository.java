package com.example.medremind.repository;

import com.example.medremind.domain.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, String> {
    Optional<User> findByUsername(String username);
    boolean existsByUsername(String username);

    /**
     * 只查询明确写入 closed_at 的注销账号；封禁（SUSPENDED）不属于注销，不得被清理。
     *
     * 新逻辑注销即物理删除（见 AccountDeletionService），不会再产生这类行；
     * 这个方法只服务于两件事——启动时清理历史残留、管理员手动批量清理。
     */
    @Query("select u from User u where u.closedAt is not null")
    List<User> findClosedAccounts();

    /**
     * 写入账号的当前用药档案。
     *
     * 用 JPQL 定点更新而不是 save(user)：save 会把内存里整份 users 快照回写，
     * 并发请求下可能顺手覆盖掉同一行上的其它字段。切换档案只需要动一列，就不该动整行。
     */
    @Modifying
    @Query("update User u set u.currentProfileId = :profileId where u.id = :userId")
    int updateCurrentProfile(@Param("userId") String userId, @Param("profileId") String profileId);

    /**
     * 更新个人资料。
     *
     * 同样是定点更新而不是 save(user)：这里只该动资料这几列，
     * 不该顺手把内存快照里的 currentProfileId、status 回写一遍。
     */
    @Modifying
    @Query("update User u set u.displayName = :displayName, u.username = :username, "
        + "u.avatar = :avatar, u.gender = :gender where u.id = :userId")
    int updateProfile(@Param("userId") String userId, @Param("displayName") String displayName,
                      @Param("username") String username, @Param("avatar") String avatar,
                      @Param("gender") String gender);

    /**
     * 只换头像这一列。
     *
     * 上传头像时前端只传了文件，昵称、用户名、性别都留在原处；
     * 若复用 updateProfile，就得先把旧值读出来再原样写回去——
     * 这中间的并发改名会被无声覆盖。定点更新一个字段没有这个问题。
     */
    @Modifying
    @Query("update User u set u.avatar = :avatar where u.id = :userId")
    int updateAvatar(@Param("userId") String userId, @Param("avatar") String avatar);

    /**
     * 用户自己改密：换哈希，并清掉"必须改密"标记。
     *
     * 两列放在同一条 UPDATE 里，是因为它们描述的是同一件事——"这份密码是本人设的"。
     * 分开写，中间那一刻的状态是"密码已换、标记还在"，用户会被自己的改密页再拦一次。
     */
    @Modifying
    @Query("update User u set u.passwordHash = :passwordHash, u.mustChangePassword = false, u.sessionVersion = u.sessionVersion + 1 where u.id = :userId")
    int updatePassword(@Param("userId") String userId, @Param("passwordHash") String passwordHash);

    /**
     * 管理员重置密码：换成初始密码，并要求本人下次登录先改密。
     *
     * 与 updatePassword 分成两个方法而不是加一个布尔参数：
     * 谁会清标记、谁会置标记应该是写在调用处的确定事实，
     * 而不是一个可以传错的开关——传反了就是"重置后不用改密"，且没有任何报错。
     */
    @Modifying
    @Query("update User u set u.passwordHash = :passwordHash, u.mustChangePassword = true, u.sessionVersion = u.sessionVersion + 1 where u.id = :userId")
    int resetPassword(@Param("userId") String userId, @Param("passwordHash") String passwordHash);
}
