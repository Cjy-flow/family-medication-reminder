package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 消息中心管理：批量标为已读/未读只影响当前账号自己的消息，
 * 重复 id、空白 id 与别人的消息 id 都不能改变其他账号的数据。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:notificationmanage;MODE=MySQL",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class NotificationManageTests {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired JwtService jwt;

    User owner;
    User other;

    @BeforeEach
    void prepare() {
        Role role = roles.findById("USER").orElseGet(() -> roles.save(new Role("USER", "用户")));
        owner = new User(UUID.randomUUID().toString(), "owner_" + System.nanoTime(), "hash", "本人");
        owner.addRole(role);
        users.save(owner);
        other = new User(UUID.randomUUID().toString(), "other_" + System.nanoTime(), "hash", "他人");
        other.addRole(role);
        users.save(other);
        jdbc.update("DELETE FROM user_notifications");
        insert("n1", owner.getId(), null);
        insert("n2", owner.getId(), null);
        insert("n3", other.getId(), null);
    }

    private void insert(String id, String userId, String readAt) {
        jdbc.update("""
            INSERT INTO user_notifications (id, user_id, category, title, body, link, read_at)
            VALUES (?,?,'SYSTEM','标题','正文',NULL,?)
            """, id, userId, readAt);
    }

    private String bearer(User user) {
        return "Bearer " + jwt.create(user);
    }

    private boolean isUnread(String id) {
        return jdbc.queryForObject(
            "SELECT read_at IS NULL FROM user_notifications WHERE id = ?", Boolean.class, id);
    }

    @Test
    void batchMarkReadOnlyTouchesOwnUnreadMessages() throws Exception {
        mvc.perform(post("/api/v1/notifications/read")
                .header("Authorization", bearer(owner))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"ids":["n1","n3","n1"," ",""]}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.unreadCount").value(1));

        assertThat(isUnread("n1")).isFalse();
        assertThat(isUnread("n2")).isTrue();
        assertThat(isUnread("n3")).isTrue();
    }

    @Test
    void batchMarkUnreadCanRestoreReadMessageAndKeepsOthersUntouched() throws Exception {
        insert("owner-read", owner.getId(), "2026-12-28 10:00:00");
        insert("other-read", other.getId(), "2026-12-28 10:00:00");

        mvc.perform(post("/api/v1/notifications/unread")
                .header("Authorization", bearer(owner))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"ids":["owner-read","other-read"]}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.unreadCount").value(3));

        assertThat(isUnread("owner-read")).isTrue();
        assertThat(isUnread("other-read")).isFalse();
        assertThat(isUnread("n1")).isTrue();
    }

    @Test
    void emptyOrMissingIdsLeaveUnreadCountUnchanged() throws Exception {
        insert("owner-read", owner.getId(), "2026-12-28 10:00:00");
        mvc.perform(post("/api/v1/notifications/unread")
                .header("Authorization", bearer(owner))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"ids":[]}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.unreadCount").value(2));
    }

    @Test void deletionPersistsAcrossSessionsAndNeverTouchesOtherRecipients() throws Exception {
        String path = "/api/v1/notifications";
        String payload = "{\"ids\":[\"n1\",\"n3\",\"n1\"]}";
        mvc.perform(post(path + "/delete").contentType(MediaType.APPLICATION_JSON).content(payload))
            .andExpect(status().isUnauthorized());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post(path + "/delete").header("Authorization", bearer(owner))
                    .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unreadCount").value(1));
        }
        mvc.perform(post(path + "/read-all").header("Authorization", bearer(owner)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.unreadCount").value(0));
        mvc.perform(post(path + "/n1/read").header("Authorization", bearer(owner)))
            .andExpect(status().isOk());
        assertThat(isUnread("n1")).isTrue();
        assertThat(isUnread("n2")).isFalse();
        assertThat(isUnread("n3")).isTrue();
        mvc.perform(post(path + "/unread").header("Authorization", bearer(owner))
                .contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[\"n1\",\"n2\"]}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.unreadCount").value(1));
        for (User u : new User[]{owner, other}) {
            mvc.perform(get(path).header("Authorization", bearer(users.findById(u.getId()).orElseThrow())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(u == owner ? "n2" : "n3"))
                .andExpect(jsonPath("$.unreadCount").value(1));
        }
        assertThat(jdbc.queryForList("SELECT id FROM user_notifications WHERE deleted_at IS NOT NULL", String.class))
            .containsExactly("n1");
    }

    @Test void readAllIncludesOlderRowsBeyondTheVisiblePage() throws Exception {
        for (int i=0; i<201; i++) insert("older-" + i, owner.getId(), null);
        mvc.perform(post("/api/v1/notifications/read-all").header("Authorization", bearer(owner)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.unreadCount").value(0));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_notifications WHERE read_at IS NULL", Integer.class))
            .isEqualTo(1);
        assertThat(isUnread("n3")).isTrue();
    }
}
