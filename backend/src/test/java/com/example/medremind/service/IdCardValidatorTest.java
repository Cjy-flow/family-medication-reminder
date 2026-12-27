package com.example.medremind.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 身份证号本地校验的纯算法测试。
 *
 * 这几个用例覆盖了演示时最容易出问题的几类输入：
 * 校验位错误、出生日期非法、X 大小写、未满 16 周岁。
 */
class IdCardValidatorTest {

    private static final String VALID_CHECK_X = "11010519491231002X";
    private static final String VALID_ADULT = "110101199003077758";
    private static final String VALID_MINOR = "110101201501010011";

    @Test
    void acceptsValidIdWithXCheckCode() {
        IdCardValidator.Result result = IdCardValidator.validate(VALID_CHECK_X);

        assertThat(result.valid()).isTrue();
        assertThat(result.normalized()).isEqualTo(VALID_CHECK_X);
        assertThat(result.birthDate()).hasToString("1949-12-31");
        assertThat(result.age()).isGreaterThanOrEqualTo(16);
    }

    @Test
    void acceptsLowercaseXAndWhitespace() {
        IdCardValidator.Result result = IdCardValidator.validate(" 11010519491231002x ");

        assertThat(result.valid()).isTrue();
        assertThat(result.normalized()).isEqualTo(VALID_CHECK_X);
    }

    @Test
    void rejectsWrongCheckDigit() {
        IdCardValidator.Result result = IdCardValidator.validate("110105194912310021");

        assertThat(result.valid()).isFalse();
        assertThat(result.reason()).contains("校验位");
    }

    @Test
    void rejectsWrongLength() {
        IdCardValidator.Result result = IdCardValidator.validate("11010519491231002");

        assertThat(result.valid()).isFalse();
        assertThat(result.reason()).contains("18 位");
    }

    @Test
    void rejectsImpossibleBirthDate() {
        // 月份 13：校验位本身不重要，出生日期解析会先失败
        IdCardValidator.Result result = IdCardValidator.validate("11010519491331002X");

        assertThat(result.valid()).isFalse();
        assertThat(result.reason()).contains("出生日期");
    }

    @Test
    void reportsMinorAgeButStillValidFormat() {
        IdCardValidator.Result result = IdCardValidator.validate(VALID_MINOR);

        assertThat(result.valid()).isTrue();
        assertThat(result.age()).isLessThan(16);
    }

    @Test
    void adultIdParsesAge() {
        IdCardValidator.Result result = IdCardValidator.validate(VALID_ADULT);

        assertThat(result.valid()).isTrue();
        assertThat(result.birthDate()).hasToString("1990-03-07");
    }
}
