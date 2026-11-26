package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.dto.NotificationDtos;
import com.example.medremind.service.NotificationService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * 站内消息接口。路径与 frontend/src/api/notifications.js 一致。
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

    @PostMapping("/read-all")
    public NotificationDtos.ReadResult markAllRead(@AuthenticationPrincipal User user) {
        return notifications.markAllRead(user);
    }
}
