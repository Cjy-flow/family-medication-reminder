package com.example.medremind.service;

import java.time.LocalDate;
import java.time.Period;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/**
 * 居民身份证号本地校验（GB 11643-1999，ISO 7064:1983 MOD 11-2）。
 *
 * 这是真实实现的算法，不是演示用的假校验：
 * 1. 长度 18 位，前 17 位为数字，末位为数字或 X；
 * 2. 第 7—14 位必须是合法且不晚于今天的出生日期；
 * 3. 末位校验码按加权和 mod 11 查表。
 *
 * 校验通过不等于"这个号真实存在"，只说明格式合法。真实核验由
 * RealNameProvider 负责：演示环境用 Mock，生产环境替换成厂商接口。
 */
public final class IdCardValidator {
    private IdCardValidator() { }

    private static final int[] WEIGHTS = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};
    private static final char[] CHECK_CODES = {'1', '0', 'X', '9', '8', '7', '6', '5', '4', '3', '2'};
    private static final DateTimeFormatter BIRTH_FORMAT = DateTimeFormatter.BASIC_ISO_DATE;

    /**
     * @param valid      格式与校验位是否通过
     * @param normalized 去掉空格并大写 X 后的号码
     * @param birthDate  解析出的出生日期，格式非法时为 null
     * @param age        周岁；birthDate 为 null 时为 -1
     * @param reason     不通过时的用户可读原因
     */
    public record Result(boolean valid, String normalized, LocalDate birthDate, int age, String reason) { }

    public static Result validate(String raw) {
        String value = raw == null ? "" : raw.replaceAll("\\s", "").toUpperCase();
        if (value.isEmpty()) return invalid(value, "请输入身份证号");
        if (value.length() != 18) return invalid(value, "身份证号应为 18 位");
        if (!value.matches("^\\d{17}[0-9X]$")) return invalid(value, "身份证号格式不正确");

        LocalDate birth;
        try {
            birth = LocalDate.parse(value.substring(6, 14), BIRTH_FORMAT);
        } catch (DateTimeParseException e) {
            return invalid(value, "身份证号中的出生日期不合法");
        }
        if (birth.isBefore(LocalDate.of(1900, 1, 1)) || birth.isAfter(LocalDate.now())) {
            return invalid(value, "身份证号中的出生日期不合法");
        }

        int sum = 0;
        for (int i = 0; i < 17; i++) sum += (value.charAt(i) - '0') * WEIGHTS[i];
        char expected = CHECK_CODES[sum % 11];
        if (value.charAt(17) != expected) return invalid(value, "身份证号校验位不正确，请核对后重试");

        int age = Period.between(birth, LocalDate.now()).getYears();
        return new Result(true, value, birth, age, null);
    }

    private static Result invalid(String normalized, String reason) {
        return new Result(false, normalized, null, -1, reason);
    }
}
