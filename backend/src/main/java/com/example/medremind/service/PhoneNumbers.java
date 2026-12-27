package com.example.medremind.service;

import com.example.medremind.exception.BusinessException;
import org.springframework.http.HttpStatus;

/**
 * 手机号规范化与脱敏。
 *
 * 只接受中国大陆 11 位手机号：本系统是家庭用药场景，登录短信走国内通道，
 * 放开国际号码只会让"号码到底能不能收短信"变得无法判断。
 * 用户输入里的空格、短横线以及 +86 / 0086 前缀会被统一剥掉，
 * 保证同一号码在库里只对应一条记录（查找列也基于规范化后的值计算）。
 */
public final class PhoneNumbers {
    private PhoneNumbers() { }

    public static String normalize(String raw) {
        String value = raw == null ? "" : raw.replaceAll("[\\s\\-()]", "");
        if (value.startsWith("+86")) value = value.substring(3);
        else if (value.startsWith("0086")) value = value.substring(4);
        if (!value.matches("^1[3-9]\\d{9}$")) {
            throw new BusinessException("INVALID_PHONE", "请输入有效的 11 位手机号", HttpStatus.BAD_REQUEST);
        }
        return value;
    }

    /** 138****8000；长度不足时退化为全星号，绝不把原号直接回传 */
    public static String mask(String phone) {
        if (phone == null || phone.length() < 7) return "***";
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
