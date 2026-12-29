package com.example.medremind.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 站内消息的数据结构。
 *
 * 只下发"给本人看"的字段：没有触发人 id、没有内部资源 id。
 * 消息正文已经把该说的说清楚了，多给 id 只会让前端有机会拼出别的页面链接。
 */
public final class NotificationDtos {
    private NotificationDtos() { }

    /**
     * 一条消息。
     *
     * read 而不是 isRead：record 的布尔成员若以 is 开头，Jackson 推断出的
     * 属性名可能是 read 之外的写法，前端拿到 undefined 不会报错，只会让未读点一直亮着。
     */
    public record Item(
        String id,
        String category,
        String title,
        @JsonInclude(JsonInclude.Include.NON_NULL) String body,
        @JsonInclude(JsonInclude.Include.NON_NULL) String link,
        boolean read,
        String createdAt) { }

    /** 列表与未读数一次返回：角标和列表必须来自同一份快照，否则会出现"点进去还有未读" */
    public record Page(List<Item> items, int unreadCount) { }

    /** 批量已读/未读：只认 id 列表，归属关系由服务端按当前账号校验 */
    public record IdsRequest(List<String> ids) { }

    public record ReadResult(int unreadCount) { }
}
