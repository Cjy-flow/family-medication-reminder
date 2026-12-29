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

    public record Notice(String id, String title, String content, LocalDateTime publishedAt) { }

    @GetMapping("/api/v1/announcements")
    public List<Notice> announcements() {
        return jdbc.query("""
            SELECT id,title,content,published_at FROM announcements
            WHERE status='PUBLISHED' ORDER BY published_at DESC,id DESC
            """, (rs, i) -> new Notice(rs.getString("id"), rs.getString("title"),
                rs.getString("content"), rs.getObject("published_at", LocalDateTime.class)));
    }
}
