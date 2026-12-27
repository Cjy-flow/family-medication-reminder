"""Audit and retire phone-less members using the MySQL command-line client."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

MISSING_PHONE = "u.phone IS NULL OR REGEXP_LIKE(u.phone, '^[[:space:]]*$')"
MISSING_HASH = "u.phone_hash IS NULL OR REGEXP_LIKE(u.phone_hash, '^[[:space:]]*$')"
MEMBER = """EXISTS (SELECT 1 FROM user_roles r WHERE r.user_id=u.id AND r.role_code='USER')
  AND NOT EXISTS (SELECT 1 FROM user_roles r WHERE r.user_id=u.id AND r.role_code <> 'USER')"""
ELIGIBLE = f"({MISSING_PHONE}) AND ({MISSING_HASH}) AND ({MEMBER}) AND u.closed_at IS NULL"
CANDIDATES = f"{ELIGIBLE} AND u.status IN ('ACTIVE','SUSPENDED')"


def mysql(args, sql):
    command = ["mysql"]
    if args.login_path:
        command.append(f"--login-path={args.login_path}")
    command += ["--batch", "--skip-force", "--skip-column-names", "--raw", "--default-character-set=utf8mb4",
                "--protocol=tcp", "--host", args.host, "--port", str(args.port),
                "--user", args.user, "--database", args.database]
    env = os.environ.copy()
    if env.get("DB_PASSWORD") and not args.login_path:
        env["MYSQL_PWD"] = env["DB_PASSWORD"]
    result = subprocess.run(command, input=sql, text=True, encoding="utf-8",
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=env, check=False)
    if result.returncode:
        raise SystemExit(result.stderr.strip() or "MySQL command failed.")
    return result.stdout.splitlines()


def identifier(value):
    return chr(96) + value.replace(chr(96), chr(96)*2) + chr(96)


def report(args):
    identity = mysql(args, "SELECT @@server_uuid, DATABASE();")[0].split("\t")
    raw = mysql(args, f"""
    SELECT JSON_OBJECT('id', u.id, 'status', u.status, 'version', u.session_version,
        'wechat_linked', IF(u.wechat_openid IS NULL OR REGEXP_LIKE(u.wechat_openid, '^[[:space:]]*$'), 0, 1),
        'phone_kind', CASE WHEN u.phone IS NULL THEN 'null' WHEN OCTET_LENGTH(u.phone)=0
                           THEN 'empty' ELSE 'whitespace' END,
        'action', CASE WHEN NOT ({MEMBER}) THEN 'protected_role'
                       WHEN NOT ({MISSING_HASH}) THEN 'review_phone_hash'
                       WHEN u.closed_at IS NOT NULL THEN 'already_closed'
                       WHEN u.status='DISABLED' THEN 'already_disabled'
                       WHEN u.status IN ('ACTIVE','SUSPENDED') THEN 'retire'
                       ELSE 'review_status' END)
      FROM users u WHERE {MISSING_PHONE} ORDER BY u.id;
    """)
    members = [json.loads(row) for row in raw]
    counts = {}
    for member in members:
        key = "/".join([member["phone_kind"], member["action"]])
        counts[key] = counts.get(key, 0) + 1
    relations = {}
    keys = mysql(args, """
    SELECT TABLE_NAME, COLUMN_NAME, CONSTRAINT_NAME FROM information_schema.KEY_COLUMN_USAGE
     WHERE TABLE_SCHEMA=DATABASE() AND REFERENCED_TABLE_SCHEMA=DATABASE()
       AND REFERENCED_TABLE_NAME='users' AND REFERENCED_COLUMN_NAME='id'
     ORDER BY TABLE_NAME, COLUMN_NAME;
    """)
    for row in keys:
        table, column, _ = row.split("\t")
        relations.setdefault(table, set()).add(column)
    for row in mysql(args, """
    SELECT TABLE_NAME, COLUMN_NAME FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME <> 'users'
       AND (COLUMN_NAME LIKE '%user\\_id' OR COLUMN_NAME IN ('owner_id','actor_id','requester_id','created_by','recipient_id','operator_id'))
       AND DATA_TYPE IN ('char','varchar');
    """):
        table, column = row.split("\t")
        relations.setdefault(table, set()).add(column)
    queries = []
    for table, columns in sorted(relations.items()):
        predicate = " OR ".join("r." + identifier(column) + "=u.id" for column in sorted(columns))
        queries.append(f"SELECT COUNT(*) FROM {identifier(table)} r "
                       f"WHERE EXISTS (SELECT 1 FROM users u WHERE {CANDIDATES} AND ({predicate}));")
    queries.extend([
        f"""SELECT COUNT(*) FROM medication_plans p JOIN medication_profiles d ON d.id=p.profile_id
        WHERE EXISTS (SELECT 1 FROM users u WHERE {CANDIDATES}
          AND u.id IN (d.owner_user_id,d.primary_contact_user_id,d.created_by));""",
        f"""SELECT COUNT(*) FROM reminder_tasks t JOIN medication_plans p ON p.id=t.plan_id
        JOIN medication_profiles d ON d.id=p.profile_id
        WHERE EXISTS (SELECT 1 FROM users u WHERE {CANDIDATES}
          AND u.id IN (d.owner_user_id,d.primary_contact_user_id,d.created_by));"""
    ])
    counts_by_relation = dict(zip([*sorted(relations), "plans_of_linked_profiles", "reminders_of_linked_profiles"],
                                  map(int, mysql(args, "\n".join(queries)))))
    rules = mysql(args, """
    SELECT TABLE_NAME, CONSTRAINT_NAME, DELETE_RULE FROM information_schema.REFERENTIAL_CONSTRAINTS
     WHERE CONSTRAINT_SCHEMA=DATABASE() AND UNIQUE_CONSTRAINT_SCHEMA=DATABASE()
       AND REFERENCED_TABLE_NAME='users' ORDER BY TABLE_NAME, CONSTRAINT_NAME;
    """)
    user_triggers = mysql(args, """SELECT TRIGGER_NAME FROM information_schema.TRIGGERS
     WHERE EVENT_OBJECT_SCHEMA=DATABASE() AND EVENT_OBJECT_TABLE='users'
       AND EVENT_MANIPULATION='UPDATE' ORDER BY TRIGGER_NAME;""")
    return {"server_uuid": identity[0], "database": identity[1], "counts": counts,
            "members": members, "related_rows": counts_by_relation,
            "user_fk_delete_rules": [row.split("\t") for row in rules],
            "user_update_triggers": user_triggers}


def change(args, backup, rollback):
    identity = mysql(args, "SELECT @@server_uuid, DATABASE();")[0].split("\t")
    if identity != [backup["server_uuid"], backup["database"]]:
        raise SystemExit("Report belongs to a different database.")
    if mysql(args, """SELECT TRIGGER_NAME FROM information_schema.TRIGGERS
      WHERE EVENT_OBJECT_SCHEMA=DATABASE() AND EVENT_OBJECT_TABLE='users'
        AND EVENT_MANIPULATION='UPDATE';"""):
        raise SystemExit("Review unexpected users UPDATE triggers before applying.")
    rows = [m for m in backup["members"] if m["action"] == "retire"]
    if not rows:
        print("No reviewed accounts to change.")
        return
    values = []
    for row in rows:
        user_id, version, status = row["id"], row["version"], row["status"]
        if not re.fullmatch(r"[a-fA-F0-9-]{36}", user_id) or status not in {"ACTIVE", "SUSPENDED"}:
            raise SystemExit("Invalid account snapshot.")
        if not isinstance(version, int) or version < 0:
            raise SystemExit("Invalid session version.")
        values.append(f"('{user_id}',{version},'{status}')")
    expected_status = "'DISABLED'" if rollback else "r.previous_status"
    expected_version = "r.previous_version+1" if rollback else "r.previous_version"
    new_status = "r.previous_status" if rollback else "'DISABLED'"
    result = mysql(args, f"""
    CREATE TEMPORARY TABLE reviewed_members (
        id CHAR(36) CHARACTER SET ascii PRIMARY KEY, previous_version BIGINT NOT NULL,
        previous_status VARCHAR(24) NOT NULL);
    INSERT INTO reviewed_members VALUES {','.join(values)};
    CREATE TEMPORARY TABLE assert_changed (ok INT NOT NULL CHECK (ok=1));
    START TRANSACTION;
    UPDATE users u JOIN reviewed_members r ON u.id = CONVERT(r.id USING utf8mb4)
       SET u.status={new_status}, u.session_version=u.session_version+1
     WHERE {ELIGIBLE} AND u.status={expected_status} AND u.session_version={expected_version};
    INSERT INTO assert_changed VALUES (ROW_COUNT()={len(rows)});
    COMMIT;
    SELECT COUNT(*) FROM reviewed_members;
    """)
    print(f"{'Restored' if rollback else 'Retired'} {result[-1]} account(s).")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["dry-run", "apply", "rollback"])
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=3306)
    parser.add_argument("--user", default=os.getenv("DB_USERNAME", "root"))
    parser.add_argument("--database", required=True)
    parser.add_argument("--login-path")
    parser.add_argument("--report", type=Path, required=True)
    parser.add_argument("--confirm-sha256", help="SHA-256 of the reviewed dry-run report")
    args = parser.parse_args()
    if args.action == "dry-run":
        snapshot = report(args)
        with args.report.open("x", encoding="utf-8") as output:
            json.dump(snapshot, output, indent=2, ensure_ascii=False)
            output.write("\n")
        print(hashlib.sha256(args.report.read_bytes()).hexdigest())
    else:
        raw = args.report.read_bytes()
        if hashlib.sha256(raw).hexdigest() != (args.confirm_sha256 or "").lower():
            parser.error("--confirm-sha256 must match the reviewed report")
        change(args, json.loads(raw), args.action == "rollback")


if __name__ == "__main__":
    main()
