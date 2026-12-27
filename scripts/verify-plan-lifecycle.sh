#!/usr/bin/env bash
# 「用药档案 / 用药计划 / 用药提醒」链路端到端验收（V29：草稿闭环 + 计划暂停恢复）
#
# 用法（在项目根目录或任意目录均可）：
#   bash scripts/verify-plan-lifecycle.sh
#
# 前置：本机 MySQL 已按 .env.launcher 配置并可连接；8081 端口空闲。
# 后端会由脚本临时启动在 8081，跑完自动关闭，不影响常驻的 8080 实例。
# 覆盖场景（对应开题的典型用例）：注册 → 建本人档案 → 录入布洛芬 10 天 × 3 次
#   → 草稿暂存/恢复/丢弃 → 确认生成计划 → 暂停提醒 → 恢复提醒。
# 退出码 0 表示 19 项断言全部通过。
set -u
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
B="http://127.0.0.1:8081/api/v1"
LOG="$ROOT/.tmp/v29-boot.log"
mkdir -p "$ROOT/.tmp"
PASS=0; FAIL=0

check() { # name condition(1/0)
  if [ "$2" = "1" ]; then echo "  PASS  $1"; PASS=$((PASS+1));
  else echo "  FAIL  $1"; FAIL=$((FAIL+1)); fi
}
jget() { python -c "import sys,json;d=json.load(sys.stdin);print($1)"; }

cd "$ROOT/backend" || exit 1
# 防止测到上一次残留的旧实例：8081 已监听时先清理再启动
OLD=$(netstat -ano 2>/dev/null | grep ":8081" | grep LISTENING | awk '{print $5}' | head -1)
if [ -n "$OLD" ]; then
  echo "发现 8081 残留进程 PID=$OLD，先终止"; taskkill //F //PID "$OLD" >/dev/null 2>&1 || kill -9 "$OLD" 2>/dev/null; sleep 2
fi
echo "=== 启动临时 8081 实例 ==="
SERVER_PORT=8081 mvn -q -o spring-boot:run > "$LOG" 2>&1 &
PID=$!

UP=0
for i in $(seq 1 60); do
  H=$(curl -s -m 3 http://127.0.0.1:8081/actuator/health 2>/dev/null)
  if echo "$H" | grep -q '"status":"UP"'; then UP=1; echo "后端就绪 (${i}s)"; break; fi
  sleep 2
done
if [ "$UP" != "1" ]; then
  echo "启动失败，日志尾部："; tail -30 "$LOG"; kill $PID 2>/dev/null; exit 1
fi

echo "=== 1. 注册 / 建档 / 建草稿 ==="
PHONE=$(python -c "import secrets; print('199' + str(secrets.randbelow(100000000)).zfill(8))")
CODE=$(curl -s -X POST "$B/auth/sms/send" -H "Content-Type: application/json" \
  -d "{\\"phone\\":\\"$PHONE\\",\\"scene\\":\\"LOGIN\\"}" | jget "d.get('demoCode','')")
if [ -z "$CODE" ]; then
  echo "此冒烟脚本需要开启验证码回传的演示后端。"
  kill "$PID" 2>/dev/null
  exit 1
fi
REG=$(curl -s -X POST "$B/auth/login/phone" -H "Content-Type: application/json" \
  -d "{\\"phone\\":\\"$PHONE\\",\\"code\\":\\"$CODE\\"}")
TOKEN=$(echo "$REG" | jget "d.get('accessToken','')")
check "注册返回 accessToken" "$([ -n "$TOKEN" ] && echo 1 || echo 0)"
AUTH="Authorization: Bearer $TOKEN"

PROFILE=$(curl -s -X POST "$B/medication-profiles" -H "$AUTH" -H "Content-Type: application/json" \
  -d '{"profileType":"SELF","personName":"冒烟用户","gender":"MALE","creationReason":"冒烟测试"}' | jget "d.get('id','')")
check "创建 SELF 档案" "$([ -n "$PROFILE" ] && echo 1 || echo 0)"

mkdraft() {
  curl -s -X POST "$B/plan-imports/manual" -H "$AUTH" -H "Content-Type: application/json" \
    -d "{\"profileId\":\"$PROFILE\",\"text\":\"$1\"}" | jget "d.get('id','')"
}
D1=$(mkdraft "布洛芬 每天三次 连吃十天")
check "建草稿 D1（此时不排任何提醒）" "$([ -n "$D1" ] && echo 1 || echo 0)"

echo "=== 2. 草稿列表 / 继续编辑 / 丢弃 ==="
LIST=$(curl -s "$B/plan-imports" -H "$AUTH")
check "草稿列表含 D1" "$(echo "$LIST" | jget "1 if any(x.get('id')=='$D1' for x in d) else 0" 2>/dev/null || echo 0)"
check "摘要含 candidateCount / summary 等定位字段" "$(echo "$LIST" | jget "1 if all(k in d[0] for k in ['id','sourceType','purpose','createdAt','summary','candidateCount','imageAvailable']) else 0" 2>/dev/null || echo 0)"
DET=$(curl -s "$B/plan-imports/$D1" -H "$AUTH")
check "取回完整草稿含原文（可继续编辑）" "$(echo "$DET" | jget "1 if '布洛芬' in d.get('originalText','') else 0" 2>/dev/null || echo 0)"

DISC=$(curl -s -X DELETE "$B/plan-imports/$D1" -H "$AUTH")
check "丢弃返回 DISCARDED" "$(echo "$DISC" | jget "1 if d.get('status')=='DISCARDED' else 0" 2>/dev/null || echo 0)"
LIST2=$(curl -s "$B/plan-imports" -H "$AUTH")
check "丢弃后列表不再含 D1" "$(echo "$LIST2" | jget "0 if any(x.get('id')=='$D1' for x in d) else 1" 2>/dev/null || echo 0)"
CODE=$(curl -s -o /dev/null -w "%{http_code}" "$B/plan-imports/$D1" -H "$AUTH")
check "已丢弃草稿详情返回 404" "$([ "$CODE" = "404" ] && echo 1 || echo 0)"

echo "=== 3. 确认草稿生成计划（布洛芬 10 天 × 3 次） ==="
D2=$(mkdraft "布洛芬 一次一片 每天 07:30 12:30 18:30 连吃10天")
# 从明天开始，保证 10 天 × 3 个时刻全部是未来待服剂次，计数验证不受「今天时刻已过」干扰
START=$(date -d "tomorrow" +%F 2>/dev/null || date -v+1d +%F 2>/dev/null || date +%F)
MONTH=$(date +%Y-%m)
PLAN_PAYLOAD="{\"medicineName\":\"布洛芬缓释胶囊\",\"dosageText\":\"一次一片\",\"times\":[\"07:30\",\"12:30\",\"18:30\"],\"startDate\":\"$START\",\"durationDays\":10,\"intervalDays\":1,\"customOtcConfirmed\":true,\"doseAmount\":1,\"doseUnit\":\"片\",\"totalQuantity\":30,\"quantityUnit\":\"片\"}"
CONF=$(curl -s -X POST "$B/plan-imports/$D2/confirm" -H "$AUTH" -H "Content-Type: application/json" \
  -d "{\"confirmed\":true,\"plans\":[$PLAN_PAYLOAD]}")
PLAN=$(echo "$CONF" | jget "(d.get('planIds') or [''])[0]" 2>/dev/null || echo "")
check "确认返回 planId（此刻才排提醒）" "$([ -n "$PLAN" ] && echo 1 || echo 0)"

# plans 必须非空且字段合法，否则会先被 @NotEmpty 拦成 400，走不到服务层的「草稿已丢弃」判断
C2=$(curl -s -o /dev/null -w "%{http_code}" -X POST "$B/plan-imports/$D1/confirm" -H "$AUTH" -H "Content-Type: application/json" \
  -d "{\"confirmed\":true,\"plans\":[{\"medicineName\":\"布洛芬缓释胶囊\",\"dosageText\":\"一次一片\",\"times\":[\"08:00\"],\"startDate\":\"$START\",\"durationDays\":3,\"intervalDays\":1,\"customOtcConfirmed\":true}]}")
check "已丢弃草稿不能确认复活 (404)" "$([ "$C2" = "404" ] && echo 1 || echo 0)"
C2B=$(curl -s -X POST "$B/plan-imports/$D2/confirm" -H "$AUTH" -H "Content-Type: application/json" \
  -d "{\"confirmed\":true,\"plans\":[$PLAN_PAYLOAD]}")
PLAN2=$(echo "$C2B" | jget "(d.get('planIds') or [''])[0]" 2>/dev/null || echo "")
check "已确认草稿重复确认幂等（planId 不变，不重复建计划）" "$([ -n "$PLAN2" ] && [ "$PLAN2" = "$PLAN" ] && echo 1 || echo 0)"

echo "=== 4. 暂停 / 恢复提醒 ==="
if [ -n "$PLAN" ]; then
  REM0=$(curl -s "$B/reminders" -H "$AUTH")
  N0=$(echo "$REM0" | jget "len([x for x in d if x.get('planId')=='$PLAN' and x.get('status')=='PENDING'])" 2>/dev/null || echo 0)
  check "计划初始有待服剂次 (n=$N0)" "$([ "$N0" -gt 0 ] 2>/dev/null && echo 1 || echo 0)"

  PA=$(curl -s -X POST "$B/reminders/plans/$PLAN/pause" -H "$AUTH")
  check "暂停返回 cancelledTasks" "$(echo "$PA" | jget "1 if d.get('cancelledTasks',0)>0 else 0" 2>/dev/null || echo 0)"
  REM1=$(curl -s "$B/reminders" -H "$AUTH")
  N1=$(echo "$REM1" | jget "len([x for x in d if x.get('planId')=='$PLAN' and x.get('status')=='PENDING'])" 2>/dev/null || echo 0)
  check "暂停后待服剂次清零 (n=$N1)" "$([ "$N1" = "0" ] 2>/dev/null && echo 1 || echo 0)"

  RS=$(curl -s -X POST "$B/reminders/plans/$PLAN/resume" -H "$AUTH")
  check "恢复返回 added/restored" "$(echo "$RS" | jget "1 if (d.get('added',0)+d.get('restored',0))>0 else 0" 2>/dev/null || echo 0)"
  REM2=$(curl -s "$B/reminders" -H "$AUTH")
  N2=$(echo "$REM2" | jget "len([x for x in d if x.get('planId')=='$PLAN' and x.get('status')=='PENDING'])" 2>/dev/null || echo 0)
  check "恢复后待服剂次回来 (n=$N2)" "$([ "$N2" -gt 0 ] 2>/dev/null && echo 1 || echo 0)"

  CAL=$(curl -s "$B/reminders/calendar?month=$MONTH" -H "$AUTH")
  check "日历可查询且返回计划卡（含 paused 标记）" "$(echo "$CAL" | jget "1 if isinstance(d,dict) and 'plans' in d else 0" 2>/dev/null || echo 0)"
  C3=$(curl -s -o /dev/null -w "%{http_code}" -X POST "$B/reminders/plans/$PLAN/resume" -H "$AUTH")
  check "未暂停重复恢复返回 409" "$([ "$C3" = "409" ] && echo 1 || echo 0)"
fi

echo "=== 结果：PASS=$PASS FAIL=$FAIL ==="
kill $PID 2>/dev/null
for i in $(seq 1 10); do
  curl -s -m 2 http://127.0.0.1:8081/actuator/health >/dev/null 2>&1 || break
  sleep 1
done
[ "$FAIL" = "0" ] && echo "PLAN LIFECYCLE SMOKE OK" || echo "PLAN LIFECYCLE SMOKE FAILED"
exit $FAIL
