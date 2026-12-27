package com.example.medremind.service;

import com.example.medremind.dto.AuthDtos.SmsSendResponse;
import com.example.medremind.repository.SmsVerificationCodeRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.time.LocalDateTime;
import com.example.medremind.domain.SmsVerificationCode;
import com.example.medremind.exception.BusinessException;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SmsCodeServiceDemoPhoneTest {

    @Test
    void demoStillEnforcesCooldownHourlyLimitAndExpiry() {
        var codes = mock(SmsVerificationCodeRepository.class);
        var provider = mock(SmsProvider.class);
        when(provider.mock()).thenReturn(true);
        var crypto = mock(CryptoService.class);
        when(crypto.lookupHash(anyString())).thenReturn("hash");
        var service = new SmsCodeService(codes, provider, crypto, 300, 60, 10, true);
        var now = LocalDateTime.now();
        String phone = "13000000001";
        var recent = new SmsVerificationCode("a","hash","LOGIN","cipher",null,now.plusSeconds(300),now);
        when(codes.findFirstByPhoneHashAndSceneOrderByCreatedAtDesc("hash","LOGIN"))
            .thenReturn(Optional.of(recent)).thenReturn(Optional.empty());
        assertEquals("SMS_TOO_FREQUENT", assertThrows(BusinessException.class, () -> service.send(phone,"LOGIN")).getCode());
        when(codes.countByPhoneHashAndCreatedAtAfter(anyString(),any())).thenReturn(10L);
        assertEquals("SMS_RATE_LIMITED", assertThrows(BusinessException.class, () -> service.send(phone,"LOGIN")).getCode());
        var expired = new SmsVerificationCode("b","hash","LOGIN","cipher",null,now.minusSeconds(1),now.minusMinutes(6));
        when(codes.findFirstByPhoneHashAndSceneAndConsumedAtIsNullOrderByCreatedAtDesc("hash","LOGIN"))
            .thenReturn(Optional.of(expired));
        assertEquals("SMS_CODE_EXPIRED", assertThrows(BusinessException.class,
            () -> service.verifyAndConsume(phone,"LOGIN","000000")).getCode());
    }

    @Test
    void onlyMockWithExposureEnabledReturnsTheGeneratedCode() {
        SmsVerificationCodeRepository codes = mock(SmsVerificationCodeRepository.class);
        when(codes.findFirstByPhoneHashAndSceneOrderByCreatedAtDesc(anyString(), anyString()))
            .thenReturn(Optional.empty());
        when(codes.countByPhoneHashAndCreatedAtAfter(anyString(), any())).thenReturn(0L);

        SmsProvider provider = mock(SmsProvider.class);
        when(provider.mock()).thenReturn(true);

        CryptoService crypto = mock(CryptoService.class);
        when(crypto.lookupHash(anyString())).thenReturn("hash");
        when(crypto.encrypt(anyString())).thenReturn("cipher");

        SmsCodeService service = new SmsCodeService(codes, provider, crypto,
            300, 60, 10, true);
        String phone = "13000000001";
        SmsSendResponse demo = service.send(phone, "LOGIN");
        assertTrue(demo.demo() && demo.demoCode().matches("[0-9]{6}"));
        verify(crypto).encrypt(demo.demoCode());
        verify(provider).send(phone, "LOGIN", demo.demoCode());

        assertNull(new SmsCodeService(codes, provider, crypto, 300, 60, 10, false)
            .send(phone, "LOGIN").demoCode());
        when(provider.mock()).thenReturn(false);
        assertNull(service.send(phone, "LOGIN").demoCode());
        verify(provider, times(3)).send(anyString(), anyString(), anyString());
    }
}
