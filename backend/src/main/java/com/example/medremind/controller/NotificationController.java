package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.dto.NotificationDtos;
import com.example.medremind.service.NotificationService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * 当前登录账号的站内消息接口。
 *
 * 没有 POST /notifications：消息由业务动作在服务端写入（资质审批、证明复核、家庭邀请），
 * 不对客户端开放"发消息"的入口。
 */
@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController {

    private final NotificationService notifications;

    public NotificationController(NotificationService notifications) {
        this.notifications = notifications;
    }

    /** 列表与未读数一起返回：底部角标和列表页读的是同一份快照 */
    @GetMapping
    public NotificationDtos.Page list(@AuthenticationPrincipal User user) {
        return notifications.list(user);
    }

    @PostMapping("/{id}/read")
    public NotificationDtos.ReadResult markRead(@AuthenticationPrincipal User user, @PathVariable String id) {
        return notifications.markRead(user, id);
    }

    /** 消息管理：勾选多条后统一标为已读或未读 */
    @PostMapping("/read")
    public NotificationDtos.ReadResult markReadBatch(@AuthenticationPrincipal User user,
                                                     @RequestBody(required = false) NotificationDtos.IdsRequest body) {
        return notifications.markReadBatch(user, body == null ? null : body.ids());
    }

    @PostMapping("/unread")
    public NotificationDtos.ReadResult markUnreadBatch(@AuthenticationPrincipal User user,
                                                       @RequestBody(required = false) NotificationDtos.IdsRequest body) {
        return notifications.markUnreadBatch(user, body == null ? null : body.ids());
    }

    @PostMapping("/delete")
    public NotificationDtos.ReadResult deleteBatch(@AuthenticationPrincipal User user,
                                                   @RequestBody NotificationDtos.IdsRequest body) {
        return notifications.deleteBatch(user, body.ids());
    }

    @PostMapping("/read-all")
    public NotificationDtos.ReadResult markAllRead(@AuthenticationPrincipal User user) {
        return notifications.markAllRead(user);
    }
}
