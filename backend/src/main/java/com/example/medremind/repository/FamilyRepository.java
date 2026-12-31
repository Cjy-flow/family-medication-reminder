package com.example.medremind.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 家庭关系、邀请与照护授权的数据访问。
 *
 * 授权用"写 revoked_at"表达撤销，而不是删行：谁在什么时候授过什么、什么时候被收回，
 * 是权限边界上最需要追溯的信息，把它删掉等于把审计线索一起删掉。
 */
@Repository
public class FamilyRepository {

    public record RelationRow(String id, String profileId, String relatedUserId, String relatedUserName,
                              String relationType, String status, String confirmedAt, String profileName,
                              String relatedUserPhoneMasked, String profilePersonName, String profileType,
                              String profileDependentRelation, String profileGender) { }

    public record InvitationRow(String id, String inviterId, String inviterName, String inviteeId,
                                String inviteeName, String profileId, String profileName,
                                String proposedRelation, String invitationCode, String status,
                                String expiresAt, String createdAt, String acceptedAt) { }

    private static final String INVITATION_SQL = """
        SELECT i.id, i.inviter_id, inviter.display_name AS inviter_name, i.invitee_id, i.invitee_name,
               i.profile_id, pr.display_name AS profile_name, i.proposed_relation, i.invitation_code,
               i.status, i.expires_at, i.created_at, i.accepted_at
          FROM family_invitations i
          JOIN users inviter ON inviter.id = i.inviter_id
          JOIN medication_profiles pr ON pr.id = i.profile_id
        """;

    private final JdbcTemplate jdbc;

    public FamilyRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static String iso(Timestamp value) {
        return value == null ? null : value.toLocalDateTime().toString();
    }

    /* --------------------------------- 关系 --------------------------------- */

    public List<RelationRow> findRelations(List<String> profileIds) {
        if (profileIds == null || profileIds.isEmpty()) return List.of();
        String marks = String.join(",", profileIds.stream().map(id -> "?").toList());
        return jdbc.query("""
            SELECT r.id, r.profile_id, r.related_user_id, u.display_name AS related_user_name,
                   u.phone_masked AS related_user_phone_masked,
                   r.relation_type, r.status, r.confirmed_at,
                   pr.display_name AS profile_name, pr.person_name AS profile_person_name,
                   pr.profile_type, pr.dependent_relation, pr.gender
              FROM family_relations r
              JOIN users u ON u.id = r.related_user_id
              JOIN medication_profiles pr ON pr.id = r.profile_id
             WHERE r.profile_id IN (""" + marks + ") ORDER BY r.confirmed_at", (rs, index) -> new RelationRow(
            rs.getString("id"), rs.getString("profile_id"), rs.getString("related_user_id"),
            rs.getString("related_user_name"), rs.getString("relation_type"), rs.getString("status"),
            iso(rs.getTimestamp("confirmed_at")), rs.getString("profile_name"),
            rs.getString("related_user_phone_masked"), rs.getString("profile_person_name"),
            rs.getString("profile_type"), rs.getString("dependent_relation"), rs.getString("gender")), profileIds.toArray());
    }

    public RelationRow findRelation(String relationId) {
        return jdbc.query("""
            SELECT r.id, r.profile_id, r.related_user_id, u.display_name AS related_user_name,
                   u.phone_masked AS related_user_phone_masked,
                   r.relation_type, r.status, r.confirmed_at,
                   pr.display_name AS profile_name, pr.person_name AS profile_person_name,
                   pr.profile_type, pr.dependent_relation, pr.gender
              FROM family_relations r
              JOIN users u ON u.id = r.related_user_id
              JOIN medication_profiles pr ON pr.id = r.profile_id
             WHERE r.id = ?
            """, (rs, index) -> new RelationRow(
            rs.getString("id"), rs.getString("profile_id"), rs.getString("related_user_id"),
            rs.getString("related_user_name"), rs.getString("relation_type"), rs.getString("status"),
            iso(rs.getTimestamp("confirmed_at")), rs.getString("profile_name"),
            rs.getString("related_user_phone_masked"), rs.getString("profile_person_name"),
            rs.getString("profile_type"), rs.getString("dependent_relation"), rs.getString("gender")), relationId)
            .stream().findFirst().orElse(null);
    }

    /** 该档案与该用户是否已有关系行（含已撤销的）：唯一键 uk_profile_related_user 不允许第二行 */
    public RelationRow findRelationByProfileAndUser(String profileId, String userId) {
        List<String> ids = jdbc.queryForList(
            "SELECT id FROM family_relations WHERE profile_id = ? AND related_user_id = ?",
            String.class, profileId, userId);
        return ids.isEmpty() ? null : findRelation(ids.get(0));
    }

    public String insertRelation(String profileId, String relatedUserId, String relationType, String confirmedBy) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO family_relations (id, profile_id, related_user_id, relation_type, status, confirmed_by)
            VALUES (?, ?, ?, ?, 'ACTIVE', ?)
            """, id, profileId, relatedUserId, relationType, confirmedBy);
        return id;
    }

    /** 复活一条被撤销过的关系：唯一键决定不能有第二行，只能把原来那行改回 ACTIVE */
    public void reactivateRelation(String relationId, String relationType, String confirmedBy) {
        jdbc.update("""
            UPDATE family_relations SET status = 'ACTIVE', relation_type = ?, confirmed_by = ?,
                   confirmed_at = NOW(), ended_at = NULL
             WHERE id = ?
            """, relationType, confirmedBy, relationId);
    }

    public void revokeRelation(String relationId) {
        jdbc.update("UPDATE family_relations SET status = 'REVOKED', ended_at = NOW() WHERE id = ?", relationId);
    }

    /* -------------------------------- 照护授权 ------------------------------- */

    public boolean lockActiveRelation(String id) {
        return !jdbc.queryForList("SELECT id FROM family_relations WHERE id=? AND status='ACTIVE' FOR UPDATE",id).isEmpty();
    }

    public void setPlanGrant(String id,String code,boolean enabled,String grantor) {
        if (!enabled) {
            jdbc.update("UPDATE care_authorizations SET revoked_at=NOW() WHERE family_relation_id=? AND permission_code=? AND revoked_at IS NULL",id,code);
        } else if (jdbc.queryForList("SELECT id FROM care_authorizations WHERE family_relation_id=? AND permission_code=? FOR UPDATE",id,code).isEmpty()) {
            jdbc.update("INSERT INTO care_authorizations(id,family_relation_id,permission_code,granted_by) VALUES(?,?,?,?)",
                UUID.randomUUID().toString(),id,code,grantor);
        } else {
            jdbc.update("UPDATE care_authorizations SET revoked_at=NULL,expires_at=NULL,granted_at=NOW(),granted_by=? WHERE family_relation_id=? AND permission_code=?",grantor,id,code);
        }
    }

    public List<String> findAuthorizationCodes(String relationId) {
        return jdbc.queryForList("""
            SELECT permission_code FROM care_authorizations
             WHERE family_relation_id = ? AND revoked_at IS NULL
               AND (expires_at IS NULL OR expires_at > NOW())
             ORDER BY permission_code
            """, String.class, relationId);
    }

    /** 按关系批量取授权码，避免在列表里逐条查询（N+1） */
    public List<String[]> findAuthorizationCodesOf(List<String> relationIds) {
        if (relationIds == null || relationIds.isEmpty()) return List.of();
        String marks = String.join(",", relationIds.stream().map(id -> "?").toList());
        String sql = "SELECT family_relation_id, permission_code FROM care_authorizations"
            + " WHERE family_relation_id IN (" + marks + ")"
            + " AND revoked_at IS NULL AND (expires_at IS NULL OR expires_at > NOW())";
        return jdbc.query(sql,
            (rs, index) -> new String[] { rs.getString("family_relation_id"), rs.getString("permission_code") },
            relationIds.toArray());
    }

    /**
     * 把关系上的授权整体替换成给定的权限码集合。
     *
     * 两种写法都不能少：不再需要的写 revoked_at（不是删行），需要的则**先复活已有行再插入**——
     * 唯一键 uk_relation_permission 不排除已撤销的行，直接 INSERT 会在"撤销后又重新授权"时撞键。
     */
    public void replaceAuthorizations(String relationId, List<String> codes, String grantedBy) {
        List<Object> args = new ArrayList<>();
        args.add(relationId);
        StringBuilder revoke = new StringBuilder(
            "UPDATE care_authorizations SET revoked_at = NOW() WHERE family_relation_id = ? AND revoked_at IS NULL");
        if (!codes.isEmpty()) {
            revoke.append(" AND permission_code NOT IN (")
                .append(String.join(",", codes.stream().map(code -> "?").toList())).append(")");
            args.addAll(codes);
        }
        jdbc.update(revoke.toString(), args.toArray());

        for (String code : codes) {
            int revived = jdbc.update("""
                UPDATE care_authorizations SET revoked_at = NULL, expires_at = NULL, granted_by = ?, granted_at = NOW()
                 WHERE family_relation_id = ? AND permission_code = ?
                """, grantedBy, relationId, code);
            if (revived == 0) {
                jdbc.update("""
                    INSERT INTO care_authorizations (id, family_relation_id, permission_code, granted_by)
                    VALUES (?, ?, ?, ?)
                    """, UUID.randomUUID().toString(), relationId, code, grantedBy);
            }
        }
    }

    public void revokeAllAuthorizations(String relationId) {
        jdbc.update("UPDATE care_authorizations SET revoked_at = NOW() WHERE family_relation_id = ? AND revoked_at IS NULL",
            relationId);
        jdbc.update("UPDATE care_permission_grants SET revoked_at = NOW() WHERE family_relation_id = ? AND revoked_at IS NULL",
            relationId);
    }

    /* ------------------------- 细粒度/双向照护授权（V56） ------------------------- */

    /** 为某个被授权账号设置一项独立权限；撤销只写 revoked_at，保留授权历史 */
    public void setPermissionGrant(String relationId, String granteeUserId, String code,
                                   boolean enabled, String grantor) {
        if (!enabled) {
            jdbc.update("""
                UPDATE care_permission_grants SET revoked_at=NOW()
                 WHERE family_relation_id=? AND grantee_user_id=? AND permission_code=? AND revoked_at IS NULL
                """, relationId, granteeUserId, code);
            return;
        }
        int updated = jdbc.update("""
            UPDATE care_permission_grants
               SET revoked_at=NULL, expires_at=NULL, granted_by=?, granted_at=NOW()
             WHERE family_relation_id=? AND grantee_user_id=? AND permission_code=?
            """, grantor, relationId, granteeUserId, code);
        if (updated == 0) {
            jdbc.update("""
                INSERT INTO care_permission_grants
                    (id, family_relation_id, grantee_user_id, permission_code, granted_by)
                VALUES (?,?,?,?,?)
                """, UUID.randomUUID().toString(), relationId, granteeUserId, code, grantor);
        }
    }

    /** 整体替换某位受让人在关系上的新表权限（未提交的撤销，不删行） */
    public void replacePermissionGrants(String relationId, String granteeUserId,
                                        List<String> codes, String grantor) {
        List<Object> args = new ArrayList<>();
        args.add(relationId);
        args.add(granteeUserId);
        StringBuilder revoke = new StringBuilder("""
            UPDATE care_permission_grants SET revoked_at=NOW()
             WHERE family_relation_id=? AND grantee_user_id=? AND revoked_at IS NULL
            """);
        if (!codes.isEmpty()) {
            revoke.append(" AND permission_code NOT IN (")
                .append(String.join(",", codes.stream().map(c -> "?").toList())).append(")");
            args.addAll(codes);
        }
        jdbc.update(revoke.toString(), args.toArray());
        for (String code : codes) setPermissionGrant(relationId, granteeUserId, code, true, grantor);
    }

    public List<String> findActivePermissionGrants(String relationId, String granteeUserId) {
        return jdbc.queryForList("""
            SELECT permission_code FROM care_permission_grants
             WHERE family_relation_id=? AND grantee_user_id=? AND revoked_at IS NULL
               AND (expires_at IS NULL OR expires_at > CURRENT_TIMESTAMP)
             ORDER BY permission_code
            """, String.class, relationId, granteeUserId);
    }

    /** 档案本人/主要联系人 id：用于给被照护人授予「自行修改」例外 */
    public String findProfileOwnerId(String profileId) {
        List<String> ids = jdbc.queryForList("""
            SELECT COALESCE(owner_user_id, primary_contact_user_id) FROM medication_profiles WHERE id=?
            """, String.class, profileId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** 该关系上照护人已经允许被照护人自行修改的权限项（仅有效关系） */
    public List<String> findSelfEditCodes(String relationId) {
        return jdbc.queryForList("""
            SELECT g.permission_code FROM care_permission_grants g
              JOIN family_relations r ON r.id=g.family_relation_id
              JOIN medication_profiles p ON p.id=r.profile_id
             WHERE g.family_relation_id=? AND r.status='ACTIVE'
               AND g.grantee_user_id=COALESCE(p.owner_user_id,p.primary_contact_user_id)
               AND g.granted_by=r.related_user_id AND g.revoked_at IS NULL
               AND (g.expires_at IS NULL OR g.expires_at > CURRENT_TIMESTAMP)
             ORDER BY g.permission_code
            """, String.class, relationId);
    }

    /* --------------------------------- 邀请 --------------------------------- */

    /**
     * 与我有关的邀请：我发起的，或已经落到我名下的。
     *
     * 不再按"邀请人填的称呼 = 我的显示名"去匹配：名称不是唯一键，
     * 拿它认人等于谁把名字改成对方填的称呼，谁就能领走那条邀请。
     * 还没认领的邀请对谁都不可见——它只认码（见 findInvitationByCode）。
     */
    public List<InvitationRow> findInvitations(String userId, String status, String profileId) {
        StringBuilder sql = new StringBuilder(INVITATION_SQL)
            .append(" WHERE ((i.inviter_id = ?) OR (i.invitee_id = ?))");
        List<Object> args = new ArrayList<>(List.of(userId, userId));
        if (status != null && !status.isBlank()) {
            sql.append(" AND i.status = ?");
            args.add(status);
        }
        if (profileId != null && !profileId.isBlank()) {
            sql.append(" AND i.profile_id = ?");
            args.add(profileId);
        }
        sql.append(" ORDER BY i.created_at DESC");
        return jdbc.query(sql.toString(), this::mapInvitation, args.toArray());
    }

    public InvitationRow findInvitation(String invitationId) {
        return jdbc.query(INVITATION_SQL + " WHERE i.id = ?", this::mapInvitation, invitationId)
            .stream().findFirst().orElse(null);
    }

    /**
     * 按邀请码查邀请——被邀请人认领时唯一的入口。
     *
     * invitation_code 上有唯一索引，这里用等值查询走索引；
     * 不写 UPPER(...) 之类的函数：那会让索引失效，而库的排序规则本身已经大小写不敏感。
     */
    public InvitationRow findInvitationByCode(String code) {
        return jdbc.query(INVITATION_SQL + " WHERE i.invitation_code = ?", this::mapInvitation, code)
            .stream().findFirst().orElse(null);
    }

    public String insertInvitation(String inviterId, String profileId, String inviteeName,
                                   String proposedRelation, String code, LocalDateTime expiresAt) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO family_invitations (id, inviter_id, invitee_id, invitee_name, profile_id,
                   proposed_relation, invitation_code, status, expires_at)
            VALUES (?, ?, NULL, ?, ?, ?, ?, 'PENDING', ?)
            """, id, inviterId, inviteeName, profileId, proposedRelation, code, Timestamp.valueOf(expiresAt));
        return id;
    }

    /**
     * 认领：把 invitee_id 从空填成认领人，**状态仍是 PENDING**。
     *
     * 认领只是"这条邀请归到谁名下"，不是"答应加入"——接不接受是认领人接下来的事。
     * 所以这里不碰 status，也不写 accepted_at（后者是"邀请兑现"的证据，由接受那一步写）。
     * WHERE 带上 invitee_id IS NULL：并发下两个人各自输码时，只有一个能认领成功，
     * 另一个改到 0 行，由服务层据此报"已被认领"，而不是双方都以为自己拿到了。
     *
     * @return 影响行数，0 表示这条邀请已不在可认领状态
     */
    public int claimInvitation(String invitationId, String inviteeId) {
        return jdbc.update("""
            UPDATE family_invitations SET invitee_id = ?
             WHERE id = ? AND status = 'PENDING' AND invitee_id IS NULL
            """, inviteeId, invitationId);
    }

    /**
     * 撤销邀请：只改状态，不动 invitee_id 与 accepted_at。
     *
     * 撤销不等于"被拒绝"——被邀请人可能压根没看到。留着一个空的 invitee_id，
     * 正好说明"这条邀请从来没有落到具体账号上"，与接受的那条路径区分开。
     * WHERE 里再带一次 status，避免与并发的接受操作互相覆盖（后者已经改成了 ACCEPTED）。
     */
    public void markInvitationRevoked(String invitationId) {
        jdbc.update("UPDATE family_invitations SET status = 'REVOKED' WHERE id = ? AND status = 'PENDING'",
            invitationId);
    }

    /** 处理邀请。接受时把 invitee_id 从空填成真实用户，这就是"邀请已兑现"的证据 */
    public void markInvitationResponded(String invitationId, String status, String inviteeId) {
        jdbc.update("""
            UPDATE family_invitations
               SET status = ?, invitee_id = ?,
                   accepted_at = CASE WHEN ? = 'ACCEPTED' THEN NOW() ELSE NULL END
             WHERE id = ?
            """, status, inviteeId, status, invitationId);
    }

    private InvitationRow mapInvitation(java.sql.ResultSet rs, int index) throws java.sql.SQLException {
        return new InvitationRow(rs.getString("id"), rs.getString("inviter_id"), rs.getString("inviter_name"),
            rs.getString("invitee_id"), rs.getString("invitee_name"), rs.getString("profile_id"),
            rs.getString("profile_name"), rs.getString("proposed_relation"), rs.getString("invitation_code"),
            rs.getString("status"), iso(rs.getTimestamp("expires_at")), iso(rs.getTimestamp("created_at")),
            iso(rs.getTimestamp("accepted_at")));
    }

    /* ------------------------------ 照护申请（反方向） ------------------------------ */

    /**
     * 家属发起的照护申请。
     *
     * profile_id / profile_name 用 LEFT JOIN：申请提交时还不知道对方有哪些档案，
     * 共享哪一份要等档案主人审批那一刻才确定。用内连接会让所有待处理申请直接查不出来。
     */
    public record CareRequestRow(String id, String requesterId, String requesterName,
                                 String targetUserId, String targetName, String relationType, String note,
                                 String requestCode, String status, String profileId, String profileName,
                                 String offeredProfileId, String offeredProfileName,
                                 String relationId, String expiresAt, String createdAt, String respondedAt,
                                 String planBundle, boolean plansOnly, boolean startReminder) { }

    /** 按登录用户名查可用账号：状态过滤写进 SQL，停用与已注销账号不参与任何授权 */
    public record UserBrief(String id, String username, String displayName) { }

    private static final String CARE_REQUEST_SQL = """
        SELECT c.id, c.requester_id, rq.display_name AS requester_name,
               c.target_user_id, tg.display_name AS target_name,
               c.relation_type, c.note, c.request_code, c.status,
               c.profile_id, pr.display_name AS profile_name,
               c.offered_profile_id, op.display_name AS offered_profile_name, c.relation_id,
               c.expires_at, c.created_at, c.responded_at, c.plan_bundle, c.plans_only, c.start_reminder
          FROM care_requests c
          JOIN users rq ON rq.id = c.requester_id
          JOIN users tg ON tg.id = c.target_user_id
          LEFT JOIN medication_profiles pr ON pr.id = c.profile_id
          LEFT JOIN medication_profiles op ON op.id = c.offered_profile_id
        """;

    public UserBrief findActiveUserByUsername(String username) {
        return jdbc.query("""
            SELECT id, username, display_name FROM users
             WHERE username = ? AND status = 'ACTIVE' AND closed_at IS NULL
            """, (rs, index) -> new UserBrief(rs.getString("id"), rs.getString("username"),
            rs.getString("display_name")), username)
            .stream().findFirst().orElse(null);
    }

    /**
     * 按手机号查找可用账号。
     *
     * 手机号账号的用户名是系统生成的，本人之外没人记得住；家属能提供的是手机号，
     * 所以照护申请必须支持按手机号找人。phone_hash 是 HMAC 查找列，等值查询走唯一索引。
     */
    public UserBrief findActiveUserByPhoneHash(String phoneHash) {
        return jdbc.query("""
            SELECT id, username, display_name FROM users
             WHERE phone_hash = ? AND status = 'ACTIVE' AND closed_at IS NULL
            """, (rs, index) -> new UserBrief(rs.getString("id"), rs.getString("username"),
            rs.getString("display_name")), phoneHash)
            .stream().findFirst().orElse(null);
    }

    /** 与我有关的申请：我发起的，或发给我的 */
    public List<CareRequestRow> findCareRequests(String userId, String status) {
        StringBuilder sql = new StringBuilder(CARE_REQUEST_SQL)
            .append(" WHERE (c.target_user_id = ? OR c.requester_id = ?)");
        List<Object> args = new ArrayList<>(List.of(userId, userId));
        if (status != null && !status.isBlank()) {
            sql.append(" AND c.status = ?");
            args.add(status);
        }
        sql.append(" ORDER BY c.created_at DESC LIMIT 50");
        return jdbc.query(sql.toString(), this::mapCareRequest, args.toArray());
    }

    public CareRequestRow findCareRequest(String id) {
        return jdbc.query(CARE_REQUEST_SQL + " WHERE c.id = ?", this::mapCareRequest, id)
            .stream().findFirst().orElse(null);
    }

    /** 凭码查看——档案主人从消息中心点进来时唯一的入口 */
    public CareRequestRow findCareRequestByCode(String code) {
        return jdbc.query(CARE_REQUEST_SQL + " WHERE c.request_code = ?", this::mapCareRequest, code)
            .stream().findFirst().orElse(null);
    }

    /** 同一对账号之间只保留一条待处理申请：重复提交应当回到原来那条，而不是刷出一串码 */
    public CareRequestRow findPendingCareRequest(String requesterId, String targetUserId) {
        return jdbc.query(CARE_REQUEST_SQL
                + " WHERE c.requester_id = ? AND c.target_user_id = ? AND c.status = 'PENDING' AND c.expires_at > NOW()"
                + " ORDER BY c.created_at DESC LIMIT 1 FOR UPDATE",
            this::mapCareRequest, requesterId, targetUserId)
            .stream().findFirst().orElse(null);
    }

    public String insertCareRequest(String requesterId, String targetUserId, String relationType, String note,
                                    String offeredProfileId, String code, LocalDateTime expiresAt) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO care_requests
                (id, requester_id, target_user_id, relation_type, note, offered_profile_id,
                 request_code, status, expires_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?)
            """, id, requesterId, targetUserId, relationType, note, offeredProfileId, code,
            Timestamp.valueOf(expiresAt));
        return id;
    }

    public void lockRequest(String id) {
        jdbc.queryForList("SELECT id FROM care_requests WHERE id=? FOR UPDATE", id);
    }

    public void lockSender(String id) {
        jdbc.queryForList("SELECT id FROM users WHERE id=? FOR UPDATE", id);
    }

    /**
     * 我当前是否处于"被照护对象"身份：我是某份生效档案的本人/主要联系人，
     * 且这份档案上有一条别人照护我的有效关系（related_user_id 是照护人，不是我）。
     */
    public boolean isCaredPerson(String userId) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(*) FROM family_relations r
              JOIN medication_profiles p ON p.id = r.profile_id
             WHERE r.status = 'ACTIVE' AND r.related_user_id <> ?
               AND (p.owner_user_id = ? OR p.primary_contact_user_id = ?)
            """, Integer.class, userId, userId, userId);
        return count != null && count > 0;
    }

    /**
     * 我名下档案是否有一条正在执行的用药计划。
     * "执行阶段"与计划历史页的 ACTIVE 口径一致并按日期收窄：
     * 未删除、未撤回、未暂停、状态 ACTIVE、今天落在 start_date ~ end_date 之间。
     */
    public boolean hasPlanInExecution(String userId) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(*) FROM medication_plans p
              JOIN medication_profiles f ON f.id = p.profile_id
             WHERE (f.owner_user_id = ? OR f.primary_contact_user_id = ?)
               AND p.care_pending = 0 AND p.deleted_at IS NULL AND p.withdrawn_at IS NULL
               AND p.status = 'ACTIVE' AND p.paused_at IS NULL
               AND p.start_date <= CURRENT_DATE
               AND (p.end_date IS NULL OR p.end_date >= CURRENT_DATE)
            """, Integer.class, userId, userId);
        return count != null && count > 0;
    }

    /**
     * 指定档案下是否有一条正在执行的用药计划。
     * 口径与 hasPlanInExecution 一致，只是按档案 id 精确判断，
     * 供「解除照护关系前需先停止计划」这类按档案校验的场景使用。
     */
    public boolean hasProfilePlanInExecution(String profileId) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(*) FROM medication_plans p
             WHERE p.profile_id = ?
               AND p.care_pending = 0 AND p.deleted_at IS NULL AND p.withdrawn_at IS NULL
               AND p.status = 'ACTIVE' AND p.paused_at IS NULL
               AND p.start_date <= CURRENT_DATE
               AND (p.end_date IS NULL OR p.end_date >= CURRENT_DATE)
            """, Integer.class, profileId);
        return count != null && count > 0;
    }

    public void attachPlans(String id, String bundle, CareRequestRow approved, boolean start) {
        jdbc.update("""
            UPDATE care_requests SET start_reminder=?, plan_bundle=?, plans_only=?, profile_id=?, relation_id=?
             WHERE id=? AND status='PENDING'
            """, start, bundle, approved == null ? 0 : 1, approved == null ? null : approved.profileId(),
            approved == null ? null : approved.relationId(), id);
    }

    /** 已发出的待处理申请补附件：只改还没被处置的那条，已处理的记录保持原样 */
    public int updatePendingOfferedProfile(String requestId, String offeredProfileId) {
        return jdbc.update("""
            UPDATE care_requests SET offered_profile_id = ?
             WHERE id = ? AND status = 'PENDING'
            """, offeredProfileId, requestId);
    }

    /**
     * 审批结果落库。
     *
     * WHERE 带 status = 'PENDING'：并发下同一份申请只能被处置一次，
     * 改到 0 行由服务层报"已处理"，而不是两边各自建出一条关系。
     */
    public int markCareRequestResponded(String id, String status, String profileId, String relationId) {
        return jdbc.update("""
            UPDATE care_requests
               SET status = ?, profile_id = ?, relation_id = ?, responded_at = NOW()
             WHERE id = ? AND status = 'PENDING'
            """, status, profileId, relationId, id);
    }

    /** 申请人撤回：没被处理过的申请才允许收回 */
    public int markCareRequestRevoked(String id) {
        return jdbc.update("""
            UPDATE care_requests SET status = 'REVOKED', responded_at = NOW()
             WHERE id = ? AND status = 'PENDING'
            """, id);
    }

    private CareRequestRow mapCareRequest(java.sql.ResultSet rs, int index) throws java.sql.SQLException {
        return new CareRequestRow(rs.getString("id"), rs.getString("requester_id"), rs.getString("requester_name"),
            rs.getString("target_user_id"), rs.getString("target_name"), rs.getString("relation_type"),
            rs.getString("note"), rs.getString("request_code"), rs.getString("status"),
            rs.getString("profile_id"), rs.getString("profile_name"),
            rs.getString("offered_profile_id"), rs.getString("offered_profile_name"),
            rs.getString("relation_id"),
            iso(rs.getTimestamp("expires_at")), iso(rs.getTimestamp("created_at")),
            iso(rs.getTimestamp("responded_at")), rs.getString("plan_bundle"), rs.getBoolean("plans_only"), rs.getBoolean("start_reminder"));
    }

    /* ------------------------------ 已发送的用药计划 ------------------------------ */

    public record SentPlanRow(String id, String targetProfileId, String plansJson, boolean startReminder,
                              String acceptedBy, String closedStatus, String expiresAt, String createdAt) { }

    /**
     * 我发给某份被照护人档案的计划（授权直发）。
     *
     * 只按 provider_user_id + target_profile_id 过滤，不按 relation 过滤：
     * 同一份档案可能先后存在多条关系（撤销后重建），计划本身属于"我发给这份档案"，
     * 不该因为关系行换了 id 就从视野里消失。
     */
    public List<SentPlanRow> findSentPlans(String providerUserId, String profileId, int limit) {
        return jdbc.query("""
            SELECT id, target_profile_id, plans_json, start_reminder, accepted_by, closed_status, expires_at, created_at
              FROM plan_invitations
             WHERE provider_user_id = ? AND target_profile_id = ? AND delivery = 'AUTHORIZATION'
             ORDER BY created_at DESC
             LIMIT ?
            """, (rs, index) -> new SentPlanRow(
                rs.getString("id"), rs.getString("target_profile_id"), rs.getString("plans_json"),
                startReminderOf(rs.getObject("start_reminder")),
                rs.getString("accepted_by"), rs.getString("closed_status"),
                iso(rs.getTimestamp("expires_at")), iso(rs.getTimestamp("created_at"))),
            providerUserId, profileId, limit);
    }

    /** V44 之前的行没有 start_reminder 列值，历史行为是"接收即开启" */
    private static boolean startReminderOf(Object value) {
        if (value == null) return true;
        if (value instanceof Boolean bool) return bool;
        if (value instanceof Number number) return number.intValue() != 0;
        String text = String.valueOf(value);
        return !"0".equals(text) && !"false".equalsIgnoreCase(text);
    }
}
