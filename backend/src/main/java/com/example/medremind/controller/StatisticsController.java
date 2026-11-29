package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.dto.ReminderDtos;
import com.example.medremind.service.StatisticsService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

/**
 * 用药统计与报告导出。
 *
 * 所有接口都要登录，并按档案维度重新校验权限——
 * 统计结果包含药名与服药记录，属于个人医疗数据，不能只看 profileId 就返回。
 */
@RestController
@RequestMapping("/api/v1/statistics")
public class StatisticsController {

    private final StatisticsService statistics;

    public StatisticsController(StatisticsService statistics) {
        this.statistics = statistics;
    }

    @GetMapping
    public ReminderDtos.StatisticsResponse summary(@AuthenticationPrincipal User user,
                                                   @RequestParam(required = false) String profileId,
                                                   @RequestParam(required = false) String from,
                                                   @RequestParam(required = false) String to,
                                                   @RequestParam(required = false) Integer missedMinutes) {
        return statistics.statistics(user, profileId, from, to, missedMinutes);
    }

    /** 距有效期不足 N 天（默认 30 天）的在服药品 */
    @GetMapping("/expiring")
    public ReminderDtos.ExpiringResponse expiring(@AuthenticationPrincipal User user,
                                                  @RequestParam(required = false) String profileId,
                                                  @RequestParam(required = false) Integer days) {
        return statistics.expiring(user, profileId, days);
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@AuthenticationPrincipal User user,
                                         @RequestParam(required = false) String profileId,
                                         @RequestParam(required = false) String from,
                                         @RequestParam(required = false) String to,
                                         @RequestParam(required = false) Integer missedMinutes) {
        String csv = statistics.csv(user, profileId, from, to, missedMinutes);
        String filename = "用药统计-" + LocalDate.now() + ".csv";
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build().toString())
            .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
            .body(csv.getBytes(StandardCharsets.UTF_8));
    }
}
