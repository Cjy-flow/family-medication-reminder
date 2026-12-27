package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.sql.Timestamp;
import java.security.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
public class ReminderChannelService {
    private final JdbcTemplate jdbc;
    private final SmsGateway sms;
    private final MedicationProfileService profiles;
    private final CryptoService crypto;
    private final ReminderDispatch dispatch;
    private final ReminderPreferenceService prefs;
    public ReminderChannelService(JdbcTemplate jdbc,SmsGateway sms,MedicationProfileService profiles,CryptoService crypto,ReminderDispatch dispatch,ReminderPreferenceService prefs) {this.dispatch=dispatch;this.prefs=prefs;this.jdbc=jdbc;this.sms=sms;this.profiles=profiles;this.crypto=crypto;}
    private BusinessException invalid(String text) {return new BusinessException("CHANNEL_CONFIGURATION",text,HttpStatus.BAD_REQUEST);}
    private void ensure(User user) { prefs.ensure(user.getId()); }
    public Map<String,Object> settings(User user) {
        ensure(user);var row=jdbc.queryForMap("SELECT phone,phone_verified,sms_enabled FROM user_reminder_channels WHERE user_id=?",user.getId());
        Map<String,Object> result=new LinkedHashMap<>();
        String phone=crypto.decrypt(Objects.toString(row.get("phone"),""));
        result.put("phoneMasked",phone.length()>7?phone.substring(0,3)+"****"+phone.substring(phone.length()-4):"");
        result.put("phoneVerified",Boolean.TRUE.equals(row.get("phone_verified")));result.put("smsEnabled",Boolean.TRUE.equals(row.get("sms_enabled")));result.put("smsConfigured",sms.configured());
        dispatch.describe(user,result);
        return result;
    }
    public void requestCode(User user,String phone) {
        ensure(user);
        if(!sms.configured()) throw invalid("短信服务尚未配置，请联系管理员设置SMS_GATEWAY_URL");
        if(phone==null || !phone.matches("\\+?[0-9]{8,15}")) throw invalid("请填写有效手机号，国际号码请带国家区号");
        var row=jdbc.queryForMap("SELECT verification_sent_at FROM user_reminder_channels WHERE user_id=?",user.getId());
        if(row.get("verification_sent_at") instanceof Timestamp t && t.toLocalDateTime().isAfter(LocalDateTime.now().minusSeconds(60))) throw invalid("请间隔60秒再获取验证码");
        Integer count=jdbc.queryForObject("SELECT COUNT(*) FROM phone_verification_events WHERE user_id=? AND created_at>?",Integer.class,user.getId(),Timestamp.valueOf(LocalDateTime.now().minusHours(1)));
        if(count!=null && count>=5) throw invalid("本小时验证码发送次数已达上限");
        String code=String.format("%06d",new SecureRandom().nextInt(1000000));
        // Claim the cooldown before the provider call. Only the owner can confirm the code.
        int claimed=jdbc.update("UPDATE user_reminder_channels SET phone=?,phone_verified=FALSE,sms_enabled=FALSE,verification_hash=?,verification_until=?,verification_sent_at=CURRENT_TIMESTAMP,verification_attempts=0 WHERE user_id=? AND (verification_sent_at IS NULL OR verification_sent_at<=?)",crypto.encrypt(phone),hash(user.getId()+":"+code),Timestamp.valueOf(LocalDateTime.now().plusMinutes(5)),user.getId(),Timestamp.valueOf(LocalDateTime.now().minusSeconds(60)));
        if(claimed==0) throw invalid("请间隔60秒再获取验证码");
        jdbc.update("INSERT INTO phone_verification_events(id,user_id) VALUES(?,?)",UUID.randomUUID().toString(),user.getId());
        try { sms.send(phone,"PHONE_VERIFY",Map.of("code",code),UUID.randomUUID().toString()); }
        catch(Exception e) {throw new BusinessException("SMS_SEND_FAILED","短信网关请求失败，请检查服务配置或稍后重试；未确认送达",HttpStatus.BAD_GATEWAY);}
    }
    public void verify(User user,String code) {
        ensure(user);var row=jdbc.queryForMap("SELECT verification_hash,verification_until,verification_attempts FROM user_reminder_channels WHERE user_id=?",user.getId());
        if(row.get("verification_hash")==null || row.get("verification_until")==null || ((Timestamp)row.get("verification_until")).toLocalDateTime().isBefore(LocalDateTime.now()) || ((Number)row.get("verification_attempts")).intValue()>=5) throw invalid("验证码已失效或尝试次数过多，请重新获取");
        int attempt=jdbc.update("UPDATE user_reminder_channels SET verification_attempts=verification_attempts+1 WHERE user_id=? AND verification_attempts<5 AND verification_hash=? AND verification_until>=CURRENT_TIMESTAMP",user.getId(),row.get("verification_hash"));
        if(attempt==0) throw invalid("验证码已失效，请重新获取");
        if(code==null || !MessageDigest.isEqual(hash(user.getId()+":"+code).getBytes(StandardCharsets.US_ASCII),row.get("verification_hash").toString().getBytes(StandardCharsets.US_ASCII))) throw invalid("验证码不正确");
        int verified=jdbc.update("UPDATE user_reminder_channels SET phone_verified=TRUE,verification_hash=NULL WHERE user_id=? AND verification_hash=?",user.getId(),row.get("verification_hash"));
        if(verified==0) throw invalid("验证码已更新，请使用最新验证码");
    }
    public void setSms(User user,boolean enabled) {
        ensure(user);var row=jdbc.queryForMap("SELECT phone_verified FROM user_reminder_channels WHERE user_id=?",user.getId());
        if(enabled && (!sms.configured() || !Boolean.TRUE.equals(row.get("phone_verified")))) throw invalid("请先配置短信服务并验证关联手机号");
        jdbc.update("UPDATE user_reminder_channels SET sms_enabled=? WHERE user_id=?",enabled,user.getId());
    }
    public List<Map<String,Object>> deliveries(User user) {
        return jdbc.queryForList("SELECT channel,status,attempts,note,created_at AS `createdAt` FROM reminder_deliveries WHERE user_id=? ORDER BY created_at DESC LIMIT 100",user.getId()).stream()
            .map(row->{Map<String,Object> result=new LinkedHashMap<>(); for(String key:List.of("channel","status","attempts","note","createdAt"))result.put(key,row.get(key));return result;}).toList();
    }
    private String hash(String value) {try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}

    public String calendar(User user,String profileId) {
        if (!profiles.isPersonalProfile(user, profileId) && !profiles.isMaintainedDependent(user, profileId)) {
            throw new BusinessException("PROFILE_NOT_FOUND", "只能导出本人或自己负责提醒的照护档案日历", HttpStatus.NOT_FOUND);
        }
        var rows=jdbc.queryForList("""
            SELECT t.id,t.scheduled_at,m.display_name,p.dosage_text FROM reminder_tasks t
            JOIN medication_plans p ON p.id=t.plan_id JOIN medicines m ON m.id=p.medicine_id
            WHERE p.profile_id=? AND p.deleted_at IS NULL AND p.status='ACTIVE' AND p.care_pending=0 AND t.status='PENDING'
              AND p.reminder_enabled=1 AND p.paused_at IS NULL
              AND t.scheduled_at>=? AND t.scheduled_at<? ORDER BY t.scheduled_at LIMIT 1000
            """,profileId,Timestamp.valueOf(LocalDateTime.now()),Timestamp.valueOf(LocalDateTime.now().plusDays(31)));
        StringBuilder s=new StringBuilder("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Medremind//Medication Schedule//ZH\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\n");
        var format=java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");
        String stamp=LocalDateTime.now(ZoneOffset.UTC).format(format);
        for(var row:rows) {
            LocalDateTime local=((Timestamp)row.get("scheduled_at")).toLocalDateTime();
            String start=local.atZone(ZoneId.of("Asia/Shanghai")).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime().format(format);
            String end=local.plusMinutes(5).atZone(ZoneId.of("Asia/Shanghai")).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime().format(format);
            s.append("BEGIN:VEVENT\r\nUID:").append(row.get("id")).append("@medremind\r\nDTSTAMP:").append(stamp).append("\r\nDTSTART:").append(start).append("\r\nDTEND:").append(end).append("\r\n");
            s.append(fold("SUMMARY:用药提醒："+escape(row.get("display_name")))).append("\r\n");
            s.append(fold("DESCRIPTION:"+escape(crypto.decrypt(Objects.toString(row.get("dosage_text"), "")))+"\\n请以系统内最新计划为准，导出后若调整计划需要重新同步日历。")).append("\r\nBEGIN:VALARM\r\nTRIGGER:PT0M\r\nACTION:DISPLAY\r\nDESCRIPTION:用药提醒\r\nEND:VALARM\r\nEND:VEVENT\r\n");
        }
        return s.append("END:VCALENDAR\r\n").toString();
    }
    private String escape(Object value) {return Objects.toString(value,"").replace("\\","\\\\").replace("\r","").replace("\n","\\n").replace(",","\\,").replace(";","\\;");}
    private String fold(String text) {StringBuilder s=new StringBuilder();int bytes=0;for(int c:text.codePoints().toArray()){String part=new String(Character.toChars(c));int width=part.getBytes(StandardCharsets.UTF_8).length;if(bytes+width>73){s.append("\r\n ");bytes=1;}s.append(part);bytes+=width;}return s.toString();}
}
