package com.example.medremind.controller;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;

@RestController
public class AnnouncementController {
    private final JdbcTemplate jdbc;

    public AnnouncementController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Notice(String id, String title, String content, String salutation, String signature, String signDate,
                         LocalDateTime publishedAt) { }

    @GetMapping("/api/v1/announcements")
    public List<Notice> announcements() {
        return jdbc.query("""
            SELECT id,title,content,salutation,signature,sign_date,published_at FROM announcements
            WHERE status='PUBLISHED' AND published_at <= CURRENT_TIMESTAMP
            ORDER BY published_at DESC,id DESC
            """, (rs, i) -> new Notice(rs.getString("id"), rs.getString("title"),
                rs.getString("content"), rs.getString("salutation"), rs.getString("signature"),
                rs.getString("sign_date"),
                rs.getObject("published_at", LocalDateTime.class)));
    }
}
