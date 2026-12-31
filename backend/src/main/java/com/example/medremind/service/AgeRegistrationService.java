package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.*;
import java.util.*;

@Service
public class AgeRegistrationService {
    public static final String UNDER_EIGHT = "您尚未满8周岁，请由父母或其他监护人为您建立用药档案并协助管理。";
    private static final String SCOPE = "MINOR_REGISTRATION_V1";
    private static final SecureRandom RNG = new SecureRandom();
    private final JdbcTemplate db;
    private final UserRepository users;
    private final CryptoService crypto;
    private final PhoneAccountService accounts;
    private final RealNameProvider identity;
    private final RealNameService names;
    private final NotificationService notifications;
    private final Optional<RegistrationTrust> trust;
    private final boolean demo;
    private final int senior;

    public AgeRegistrationService(JdbcTemplate db, UserRepository users, CryptoService crypto,
        PhoneAccountService accounts, RealNameProvider identity, RealNameService names,
        NotificationService notifications, DemoModeGuard guard, Optional<RegistrationTrust> trust,
        @Value("${app.env:dev}") String env, @Value("${app.registration.senior-age:80}") int senior) {
        this.db=db;
        this.users=users;
        this.crypto=crypto;
        this.accounts=accounts;
        this.identity=identity;
        this.names=names;
        this.notifications=notifications;
        this.trust=trust;
        this.demo=!guard.isProduction() && identity.mock() && Set.of("dev","test","demo").contains(env);
        if (senior<18 || senior>150) throw new IllegalArgumentException("高龄提示年龄需在 18 至 150 之间");
        this.senior=senior;
    }

    // 不接受客户端提供的年龄、身份核验结果、同意状态或监护人 ID。
    public record Input(String ticket, String birthDate, String guardianPhone, String realName,
                        String idCardNo, boolean identityConsent, boolean withdraw) {
        @Override public String toString() { return "RegistrationInput[redacted]"; }
    }
    public record Step(String state, boolean demo, String ticket, String message, boolean verificationReady) {
        @Override public String toString() { return "RegistrationStep[" + state + "]"; }
    }
    public record Guidance(String kind, boolean demo, String prompt, String state, int threshold, boolean verificationReady) {}
    public record Application(String id,String childMask,int age,String state,LocalDateTime expiresAt,
                              String scope,boolean demo) {}
    public record Decision(String action, boolean relationshipConfirmed, boolean noticeAccepted) {}
    private record Ticket(String key,String phone,String name,String birth,String identityHash,String basis) {}
    private record Consent(String id,String key,String child,String mask,String birth,String guardianHash,
                           String guardian,String state,String basis,LocalDateTime expires) {}
    private String basis() { return demo ? "DEMO" : "VERIFIED"; }
    private BusinessException invalid(String msg) { return new BusinessException("AGE_REGISTRATION",msg,HttpStatus.BAD_REQUEST); }
    private BusinessException denied(String msg) { return new BusinessException("AGE_PROTECTION",msg,HttpStatus.FORBIDDEN); }
    private BusinessException unavailable() {
        return new BusinessException("VERIFICATION_REQUIRED","当前缺少可靠的身份或监护资格核验，请联系管理员人工核验。",HttpStatus.SERVICE_UNAVAILABLE);
    }

    public static int years(LocalDate date,LocalDate today) {
        return Period.between(date,today).getYears();
    }
    private LocalDate date(String value) {
        try {
            LocalDate d=LocalDate.parse(value);
            if (!d.isAfter(LocalDate.now()) && d.getYear()>=1900) return d;
        } catch (RuntimeException ignored) { }
        throw invalid("请填写本人真实、完整且不晚于今天的出生日期");
    }
    public LocalDate birth(User u) {
        // 不将演示账号已有的模拟实名状态带入正式核验。
        if (!demo && "DEMO".equals(u.getBirthBasis())) return null;
        if ("VERIFIED".equals(u.getRealNameStatus()) && !identity.mock()) {
            var card=IdCardValidator.validate(crypto.decrypt(u.getIdCardNo()));
            if (card.valid()) return card.birthDate();
        }
        if (u.getAccountBirth()!=null && basis().equals(u.getBirthBasis())) {
            try { return date(crypto.decrypt(u.getAccountBirth())); }
            catch (BusinessException ignored) { return null; }
        }
        if (demo && "VERIFIED".equals(u.getRealNameStatus())) {
            var card=IdCardValidator.validate(crypto.decrypt(u.getIdCardNo()));
            if (card.valid()) return card.birthDate();
        }
        return null;
    }
    public int age(User u) {
        var d=birth(u);
        return d==null ? -1 : years(d, LocalDate.now());
    }
    private boolean adult(User u) {
        return u!=null && u.getPhoneHash()!=null && "ACTIVE".equals(u.getStatus()) &&
            u.getClosedAt()==null && u.getRoles().stream().anyMatch(r -> "USER".equals(r.getCode())) && age(u)>=18;
    }
    private void lock(String id) {
        if (db.queryForList("SELECT id FROM users WHERE id=? FOR UPDATE",id).isEmpty())
            throw denied("账号不可用，请重新登录");
    }
    private boolean verificationReady() { return demo || (!identity.mock() && trust.isPresent()); }
    private Step step(String state,String msg) { return new Step(state,demo,null,msg,verificationReady()); }

    @Transactional
    public Step begin(String phone,String name) {
        String key=crypto.lookupHash(phone);
        byte[] random=new byte[32];
        RNG.nextBytes(random);
        String ticket=Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        db.update("""
            INSERT INTO registration_sessions(phone_hash,ticket_hash,expires_at,phone_cipher,name_cipher)
            VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE ticket_hash=VALUES(ticket_hash),
              expires_at=VALUES(expires_at),phone_cipher=VALUES(phone_cipher),name_cipher=VALUES(name_cipher)
            """,key,crypto.lookupHash(ticket),LocalDateTime.now().plusMinutes(10),crypto.encrypt(phone),crypto.encrypt(name));
        return new Step("NEED_BIRTH",demo,ticket,"请在 10 分钟内完善注册信息",verificationReady());
    }

    private Ticket ticket(String raw) {
        if (raw==null || raw.length()!=43) throw invalid("请重新验证手机号");
        var rows=db.query("""
            SELECT phone_hash,phone_cipher,name_cipher,birth_cipher,identity_hash,basis FROM registration_sessions
            WHERE ticket_hash=? AND expires_at>CURRENT_TIMESTAMP FOR UPDATE
            """,(rs,i)->new Ticket(rs.getString(1),crypto.decrypt(rs.getString(2)),crypto.decrypt(rs.getString(3)),
                crypto.decrypt(rs.getString(4)),rs.getString(5),rs.getString(6)),crypto.lookupHash(raw));
        if (rows.size()!=1) throw invalid("注册凭证已过期或已使用，请重新验证手机号");
        return rows.get(0);
    }

    // 姓名和证件匹配并不能证明号码本人或法定监护资格。正式环境要求可信服务独立确认。
    private IdCardValidator.Result verify(Input input, LocalDate d, String phoneHash) {
        if (demo) return null;
        if (identity.mock() || trust.isEmpty()) throw unavailable();
        if (!input.identityConsent()) throw invalid("请先确认实名核验说明");
        var card=IdCardValidator.validate(input.idCardNo());
        String name=input.realName()==null?"":input.realName().trim();
        if (name.isBlank() || name.length()>50 || !card.valid() || !d.equals(card.birthDate()))
            throw invalid("身份信息与出生日期不匹配");
        String hash=crypto.lookupHash(card.normalized());
        if (users.findByIdCardHash(hash).isPresent() || !trust.get().verifiedApplicant(phoneHash,hash)
                || identity.verify(name,card).status()!=RealNameProvider.Status.PASS)
            throw denied("本人身份核验未通过，请联系管理员复核");
        return card;
    }

    @Transactional
    public Object advance(Input input) {
        Ticket t=ticket(input.ticket());
        if (users.existsByPhoneHash(t.key())) throw invalid("该号码已注册，请重新登录");
        LocalDate d=date(input.birthDate());
        if (t.birth()!=null && (!t.birth().equals(d.toString()) || !basis().equals(t.basis())))
            throw denied("与首次核验的生日不一致，请联系管理员复核");
        var card=verify(input,d,t.key());
        String identityHash=demo ? null : crypto.lookupHash(card.normalized());
        if (t.birth()!=null && !Objects.equals(t.identityHash(),identityHash)) throw denied("请使用原身份核验");
        if (t.birth()==null) db.update("UPDATE registration_sessions SET birth_cipher=?,identity_hash=?,basis=? WHERE phone_hash=?",
            crypto.encrypt(d.toString()),identityHash,basis(),t.key());
        int years=years(d,LocalDate.now());
        if (years<8) return step("UNDER_8",UNDER_EIGHT);
        Consent c=active(t.key(),true);
        if (years<14) {
            Step pending=request(input,d,t.key(),PhoneNumbers.mask(t.phone()),null,c);
            if (pending!=null) return pending;
        } else if (c!=null) terminate(c,"EXPIRED");
        User u=accounts.provision(t.phone(),t.name(),crypto.encrypt(d.toString()),basis());
        if (!demo) names.persistVerified(u,input.realName().trim(),card,identityHash,1,LocalDateTime.now());
        if (years<14) activate(c,u);
        db.update("DELETE FROM registration_sessions WHERE phone_hash=?",t.key());
        attachPending(u);
        return u;
    }

    private List<Consent> rows(String suffix,Object...args) {
        return db.query("""
            SELECT id,subject_hash,child_id,child_mask,birth_cipher,guardian_hash,guardian_id,state,basis,expires_at
              FROM guardian_consents
            """+suffix,(rs,i)->new Consent(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
            crypto.decrypt(rs.getString(5)),rs.getString(6),rs.getString(7),rs.getString(8),rs.getString(9),
            rs.getObject(10,LocalDateTime.class)),args);
    }
    private Consent active(String key,boolean locking) {
        if (key==null) return null;
        var c=rows("WHERE active_key=?"+(locking?" FOR UPDATE":""),key).stream().findFirst().orElse(null);
        if (c!=null && expired(c)) {
            if (locking) terminate(c,"EXPIRED");
            return null;
        }
        return c;
    }
    private boolean expired(Consent c) {
        return !"ACTIVE".equals(c.state()) && !c.expires().isAfter(LocalDateTime.now());
    }
    private void terminate(Consent c,String state) {
        db.update("""
            UPDATE guardian_consents SET active_key=NULL,state=?,
            withdrawn_at=CASE WHEN ?='WITHDRAWN' THEN CURRENT_TIMESTAMP ELSE withdrawn_at END WHERE id=?
            """,state,state,c.id());
    }
    private boolean eligible(Consent c) {
        if (c==null || !basis().equals(c.basis()) || c.guardian()==null || c.key().equals(c.guardianHash())) return false;
        User g=users.findById(c.guardian()).orElse(null);
        return adult(g) && c.guardianHash().equals(g.getPhoneHash()) &&
            (demo || trust.filter(v -> v.verifiedGuardian(c.id(),g.getId())).isPresent());
    }

    // 只在早已同意、对象与生日一致且再次核验通过时返回 null 允许开户。
    private Step request(Input input,LocalDate d,String key,String mask,String child,Consent c) {
        if (c!=null) {
            if (!Objects.equals(child,c.child()) || !basis().equals(c.basis()) || !d.toString().equals(c.birth()))
                throw denied("申请信息已变化，请联系管理员");
            if ("ACTIVE".equals(c.state()) && eligible(c)) return step("ACTIVE","已完成监护同意");
            if (input.withdraw()) {
                terminate(c,"WITHDRAWN");
                return step("WITHDRAWN","申请已撤回，可以重新申请");
            }
            if ("APPROVED".equals(c.state()) && eligible(c)) return null;
            if ("PENDING".equals(c.state())) return step("PENDING","已提交申请，请等待监护人处理");
            terminate(c,"EXPIRED");
            return step("EXPIRED","监护同意已失效，请重新申请");
        }
        if (input.withdraw()) return step("WITHDRAWN","申请已结束");
        if (input.guardianPhone()==null || input.guardianPhone().isBlank()) {
            var last=rows("WHERE subject_hash=? ORDER BY requested_at DESC LIMIT 1",key);
            if (!last.isEmpty()) {
                String state=expired(last.get(0))?"EXPIRED":last.get(0).state();
                return step(state,switch(state){
                    case "REFUSED" -> "监护人已拒绝，可重新申请";
                    case "WITHDRAWN" -> "申请已撤回，可重新申请";
                    default -> "原申请已失效，请重新申请";
                });
            }
            return step("GUARDIAN_REQUIRED","需要监护人单独同意注册");
        }
        String gh=crypto.lookupHash(PhoneNumbers.normalize(input.guardianPhone()));
        if (gh.equals(key)) throw denied("请填写监护人本人的手机号，不能自行确认");
        User guardian=users.findByPhoneHash(gh).orElse(null);
        if (guardian!=null && (guardian.getId().equals(child) || (age(guardian)>=0 && !adult(guardian))))
            throw denied("监护人身份不符合条件，请重新核对");
        int attempts=db.queryForObject("SELECT COUNT(*) FROM guardian_consents WHERE subject_hash=? AND requested_at>?",
            Integer.class,key,LocalDateTime.now().minusHours(24));
        if (attempts>=6) throw new BusinessException("GUARDIAN_RATE_LIMIT","申请频繁，请稍后再试",HttpStatus.TOO_MANY_REQUESTS);
        String id=UUID.randomUUID().toString();
        db.update("""
            INSERT INTO guardian_consents(id,subject_hash,active_key,child_id,child_mask,birth_cipher,guardian_hash,
             guardian_id,basis,consent_scope,state,requested_at,expires_at)
             VALUES (?,?,?,?,?,?,?,?,?,?,'PENDING',CURRENT_TIMESTAMP,?)
            """,id,key,key,child,mask,crypto.encrypt(d.toString()),gh,guardian==null?null:guardian.getId(),
            basis(),SCOPE,LocalDateTime.now().plusHours(48));
        if (guardian!=null) notifyGuardian(guardian);
        return step("PENDING","申请已提交，48 小时内由监护人登录自己的账号处理。未注册的监护人可先注册。");
    }

    private void notifyGuardian(User guardian) {
        notifications.notify(guardian.getId(),"SYSTEM","有待处理的监护同意申请",
            "请核对申请人及监护关系。注册同意不包含家庭照护授权。","/guardian-consents");
    }
    private void attachPending(User u) {
        if (adult(u) && db.update("""
            UPDATE guardian_consents SET guardian_id=? WHERE guardian_hash=? AND guardian_id IS NULL
             AND state='PENDING' AND expires_at>CURRENT_TIMESTAMP AND basis=?
            """,u.getId(),u.getPhoneHash(),basis())>0) notifyGuardian(u);
    }
    private void activate(Consent c,User child) {
        int changed=db.update("""
            UPDATE guardian_consents SET child_id=?,state='ACTIVE',activated_at=CURRENT_TIMESTAMP
             WHERE id=? AND state='APPROVED' AND expires_at>CURRENT_TIMESTAMP
            """,child.getId(),c.id());
        if (changed!=1) throw denied("同意已过期，请重新申请");
        notifications.notify(c.guardian(),"FAMILY","监护同意已生效","请另行发起家庭照护申请，由对方确认档案和授权。","/family");
        notifications.notify(child.getId(),"FAMILY","请核对家庭照护申请","注册同意不会自动授权，请在家庭照护中确认监护人发送的档案。","/family");
    }

    @Transactional
    public List<Application> applications(User g) {
        if (!adult(g)) throw denied("请先完善本人年龄信息，只有符合条件的成年人可处理申请");
        attachPending(g);
        return rows("WHERE guardian_id=? AND guardian_hash=? AND basis=? ORDER BY requested_at DESC",
            g.getId(),g.getPhoneHash(),basis()).stream()
            .map(c -> new Application(c.id(),c.mask(),years(date(c.birth()),LocalDate.now()),
                expired(c) && Set.of("APPROVED","PENDING").contains(c.state())?"EXPIRED":c.state(),
                c.expires(),SCOPE,demo)).toList();
    }

    @Transactional
    public Step decide(User guardian,String id,Decision input) {
        var c=rows("WHERE id=? AND guardian_id=? AND guardian_hash=? AND basis=? FOR UPDATE",id,
            guardian.getId(),guardian.getPhoneHash(),basis()).stream().findFirst()
            .orElseThrow(()->denied("无权处理该申请"));
        if (c.key().equals(guardian.getPhoneHash()) || guardian.getId().equals(c.child())) throw denied("不能自行同意");
        if (expired(c) && Set.of("PENDING","APPROVED").contains(c.state())) {
            terminate(c,"EXPIRED");
            return step("EXPIRED","申请已过期，请由申请人重新申请");
        }
        if ("WITHDRAW".equals(input.action())) {
            if ("WITHDRAWN".equals(c.state())) return step(c.state(),"已撤回");
            if (!Set.of("ACTIVE","APPROVED","PENDING").contains(c.state())) throw invalid("申请已结束");
            terminate(c,"WITHDRAWN");
            if (c.child()!=null && users.existsById(c.child()))
                notifications.notify(c.child(),"SYSTEM","监护同意已撤回","请重新申请或联系管理员复核。","/guardian-consents");
            return step("WITHDRAWN","同意已撤回，已有记录保留");
        }
        if (!adult(guardian)) throw denied("仅符合条件的成年人可以处理");
        boolean approve="APPROVE".equals(input.action());
        if (!approve && !"REFUSE".equals(input.action())) throw invalid("请选择同意或拒绝");
        String target=approve?"APPROVED":"REFUSED";
        if (target.equals(c.state()) || (approve && "ACTIVE".equals(c.state()))) return step(c.state(),"已处理");
        if (!"PENDING".equals(c.state())) throw invalid("申请已结束，请刷新");
        if (approve) {
            if (!input.relationshipConfirmed() || !input.noticeAccepted()) throw invalid("请先核对监护关系并阅读说明");
            if (!eligible(c)) throw unavailable();
            int age=years(date(c.birth()),LocalDate.now());
            if (age<8 || age>=14) throw denied("年龄阶段已变化，请申请人重新核验");
        }
        db.update("UPDATE guardian_consents SET state=?,active_key=?,decided_at=CURRENT_TIMESTAMP WHERE id=?",
            target,approve?c.key():null,id);
        return step(target,approve?"已同意，请申请人重新核验完成注册":"已拒绝申请");
    }

    @Transactional
    public Step completeExisting(User principal,Input input) {
        lock(principal.getId());
        User user=users.findById(principal.getId()).orElseThrow();
        if (user.getPhoneHash()==null) throw denied("请联系管理员核实账号绑定手机号");
        LocalDate d=birth(user);
        if (d==null) {
            if (user.getAccountBirth()!=null) throw denied("年龄资料需要人工复核，请联系管理员");
            d=date(input.birthDate());
            var card=verify(input,d,user.getPhoneHash());
            user.recordBirth(crypto.encrypt(d.toString()),basis());
            if (card!=null) names.persistVerified(user,input.realName().trim(),card,crypto.lookupHash(card.normalized()),1,LocalDateTime.now());
            users.saveAndFlush(user);
        } else if (input.birthDate()!=null && !input.birthDate().isBlank() && !d.equals(date(input.birthDate()))) {
            throw denied("已核验生日不能自行更改，请联系管理员复核");
        }
        int age=years(d,LocalDate.now());
        if (age<8) return step("UNDER_8",UNDER_EIGHT);
        if (age>=14) {
            attachPending(user);
            return step("ACTIVE","已完善年龄信息");
        }
        var c=active(user.getPhoneHash(),true);
        Step result=request(input,d,user.getPhoneHash(),user.getPhoneMasked(),user.getId(),c);
        if (result!=null) return result;
        activate(c,user);
        return step("ACTIVE","监护同意已生效，请另行确认家庭照护授权");
    }

    public String guardianId(User child) {
        var c=active(child.getPhoneHash(),false);
        if (c==null || !"ACTIVE".equals(c.state()) || !child.getId().equals(c.child())
            || !Objects.equals(c.birth(),String.valueOf(birth(child))) || !eligible(c)) return null;
        return c.guardian();
    }
    public void checkCareSender(User target,String sender) {
        int age=age(target);
        if (age<14 && !sender.equals(guardianId(target))) throw denied("请先核验年龄并由已同意的监护人发起照护");
    }
    public void checkInvitationOwner(String inviter, String caregiver) {
        User owner=users.findById(inviter).orElseThrow(() -> denied("邀请人账号不可用"));
        checkCareSender(owner,caregiver);
    }
    public boolean cared(User user) {
        return db.queryForObject("""
            SELECT COUNT(*) FROM family_relations r JOIN medication_profiles p ON p.id=r.profile_id
            WHERE r.status='ACTIVE' AND p.status='ACTIVE' AND p.owner_user_id=?
            """,Integer.class,user.getId())>0;
    }
    public Guidance guidance(User user) {
        int age=age(user);
        String kind=age<0?"UNKNOWN":age<8?"UNDER_8":age<14?"CHILD":age<18?"TEEN":age>=senior?"SENIOR":"ADULT";
        String state="ACTIVE";
        if (age<8) state=kind;
        if ("CHILD".equals(kind) && guardianId(user)==null) {
            var c=active(user.getPhoneHash(),false);
            state=(c==null || "ACTIVE".equals(c.state()))?"GUARDIAN_REQUIRED":c.state();
        }
        String prompt=null;
        if (!kind.equals(user.getAgePrompt())) {
            if (age<8 || "TEEN".equals(kind) || ("SENIOR".equals(kind) && !cared(user))
                    || ("CHILD".equals(kind) && (!"ACTIVE".equals(state) || !cared(user)))) prompt=kind;
        }
        return new Guidance(kind,demo,prompt,state,senior,verificationReady());
    }
    @Transactional
    public void acknowledge(User user) {
        var g=guidance(user);
        if (g.prompt()!=null) db.update("UPDATE users SET age_prompt=? WHERE id=?",g.prompt(),user.getId());
    }
}
