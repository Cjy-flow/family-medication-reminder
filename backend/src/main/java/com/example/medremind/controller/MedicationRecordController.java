package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.dto.ReminderDtos;
import com.example.medremind.service.ReminderService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 服药记录。
 *
 * 单独一个 controller 而不是挂在 /reminders 下：它对外的路径是 /medication-records
 * （见 frontend/src/api/reminders.js），而一个类只能有一个 @RequestMapping 前缀。
 * 为迁就路径层次把它塞进提醒 controller，会让"这个类负责什么"变得含糊。
 *
 * 这张表是追加式事实记录（只 INSERT，不 UPDATE/DELETE，见 V1 表注释），
 * 因此这里只提供读取。
 */
@RestController
@RequestMapping("/api/v1/medication-records")
public class MedicationRecordController {

    private final ReminderService reminders;

    public MedicationRecordController(ReminderService reminders) {
        this.reminders = reminders;
    }

    /** @param profileId 可选，缺省取当前档案 */
    @GetMapping
    public List<ReminderDtos.MedicationRecordView> list(@AuthenticationPrincipal User user,
                                                       @RequestParam(required = false) String profileId) {
        return reminders.listRecords(user, profileId);
    }
}
