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
                              String relationType, String status, String confirmedAt, String profileName) { }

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
                   r.relation_type, r.status, r.confirmed_at, pr.display_name AS profile_name
              FROM family_relations r
              JOIN users u ON u.id = r.related_user_id
              JOIN medication_profiles pr ON pr.id = r.profile_id
             WHERE r.profile_id IN (""" + marks + ") ORDER BY r.confirmed_at", (rs, index) -> new RelationRow(
            rs.getString("id"), rs.getString("profile_id"), rs.getString("related_user_id"),
            rs.getString("related_user_name"), rs.getString("relation_type"), rs.getString("status"),
            iso(rs.getTimestamp("confirmed_at")), rs.getString("profile_name")), profileIds.toArray());
    }

    public RelationRow findRelation(String relationId) {
        return jdbc.query("""
            SELECT r.id, r.profile_id, r.related_user_id, u.display_name AS related_user_name,
                   r.relation_type, r.status, r.confirmed_at, pr.display_name AS profile_name
              FROM family_relations r
              JOIN users u ON u.id = r.related_user_id
              JOIN medication_profiles pr ON pr.id = r.profile_id
             WHERE r.id = ?
            """, (rs, index) -> new RelationRow(
            rs.getString("id"), rs.getString("profile_id"), rs.getString("related_user_id"),
            rs.getString("related_user_name"), rs.getString("relation_type"), rs.getString("status"),
            iso(rs.getTimestamp("confirmed_at")), rs.getString("profile_name")), relationId)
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
}
