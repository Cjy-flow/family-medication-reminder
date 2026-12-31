package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.dto.NotificationDtos;
import com.example.medremind.repository.NotificationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

/**
 * 站内消息。
 *
 * 两条边界写在这里：
 * 1. 只有服务端能写（notify 由业务动作调用），没有对外的"发消息"接口——
 *    否则任何人拿到别人的 id 就能往对方消息列表里塞内容；
 * 2. 读与标记已读永远带当前账号 id，不信任前端传来的归属关系。
 */
@Service
public class NotificationService {

    private final NotificationRepository repository;

    public NotificationService(NotificationRepository repository) {
        this.repository = repository;
    }

    /**
     * 写入一条消息。
     *
     * 由调用方的业务事务包住：审批/复核回滚时消息也一并回滚，
     * 不会出现"消息说通过了，资质还是待审"这种对不上的状态。
     *
     * userId 为空时直接跳过：老数据的申请人可能没有关联账号，
     * 这种情况不值得让整个审批失败，也没有人能收到这条消息。
     */
    @Transactional
    public void notify(String userId, String category, String title, String body, String link) {
        if (userId == null || userId.isBlank()) return;
        repository.insert(userId, category, title, body, link);
    }

    @Transactional(readOnly = true)
    public NotificationDtos.Page list(User user) {
        List<NotificationDtos.Item> items = repository.findByUser(user.getId()).stream()
            .map(row -> new NotificationDtos.Item(row.id(), row.category(), row.title(), row.body(),
                row.link(), row.read(), row.createdAt()))
            .toList();
        return new NotificationDtos.Page(items, repository.unreadCount(user.getId()));
    }

    /**
     * 标记单条已读。
     *
     * 重复点、并发点都返回成功而不是 409：已读是幂等状态，不是需要用户处理的冲突。
     * 更新条件里带 user_id，别人的消息 id 改不动任何行。
     */
    @Transactional
    public NotificationDtos.ReadResult markRead(User user, String id) {
        repository.markRead(user.getId(), id);
        return new NotificationDtos.ReadResult(repository.unreadCount(user.getId()));
    }

    @Transactional
    public NotificationDtos.ReadResult markAllRead(User user) {
        repository.markAllRead(user.getId());
        return new NotificationDtos.ReadResult(repository.unreadCount(user.getId()));
    }

    /**
     * 批量标为已读/未读，供消息中心的多选管理使用。
     *
     * 最多处理 200 个 id，重复与空白 id 直接丢弃；SQL 始终带 user_id，
     * 所以即使传入别人的消息 id 也改不动任何行。结果以数据库当前未读数为准。
     */
    @Transactional
    public NotificationDtos.ReadResult markReadBatch(User user, List<String> ids) {
        List<String> clean = cleanIds(ids);
        if (!clean.isEmpty()) repository.markReadBatch(user.getId(), clean);
        return new NotificationDtos.ReadResult(repository.unreadCount(user.getId()));
    }

    @Transactional
    public NotificationDtos.ReadResult markUnreadBatch(User user, List<String> ids) {
        List<String> clean = cleanIds(ids);
        if (!clean.isEmpty()) repository.markUnreadBatch(user.getId(), clean);
        return new NotificationDtos.ReadResult(repository.unreadCount(user.getId()));
    }

    @Transactional
    public NotificationDtos.ReadResult deleteBatch(User user, List<String> ids) {
        repository.hideBatch(user.getId(), cleanIds(ids));
        return new NotificationDtos.ReadResult(repository.unreadCount(user.getId()));
    }

    private static List<String> cleanIds(List<String> ids) {
        if (ids == null) return List.of();
        return ids.stream()
            .filter(Objects::nonNull)
            .map(String::trim)
            .filter(id -> !id.isEmpty())
            .distinct()
            .limit(200)
            .toList();
    }
}
