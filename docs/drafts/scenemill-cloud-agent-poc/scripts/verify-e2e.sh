#!/usr/bin/env bash
set -euo pipefail

JAVA_BASE="http://localhost:18080"
SESSION_ID="sess-e2e-$(date +%s)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "${TMP_DIR}"' EXIT

echo "==> 1. Check Java Control Plane health"
JAVA_READY=0
for _ in $(seq 1 90); do
  if curl -sf "${JAVA_BASE}/actuator/health"; then
    echo ""
    JAVA_READY=1
    break
  fi
  sleep 1
done
test "${JAVA_READY}" -eq 1

echo "==> 1b. Wait for DSH Worker readiness"
WORKER_READY=0
for _ in $(seq 1 60); do
  if docker exec scenemill-java-backend wget -qO- http://scenemill-dsh-worker:3100/internal/v1/health >/dev/null 2>&1; then
    WORKER_READY=1
    break
  fi
  sleep 1
done
test "${WORKER_READY}" -eq 1

echo "==> 2. Verify EXTERNAL collaborator is blocked (404) for unauthorized project"
STATUS=$(curl -s -o /dev/null -w "%{http_code}" -X POST "${JAVA_BASE}/api/agent/sessions/${SESSION_ID}/turns" \
  -H "Content-Type: application/json" \
  -H "X-Demo-Tenant-Id: tenant-A" \
  -H "X-Demo-User-Id: user-ext" \
  -H "X-Demo-Role: EXTERNAL" \
  -H "X-Demo-Projects: proj-other" \
  -d '{"projectId":"proj-demo-001","preset":"script_copilot","text":"检查角色参考图"}')
echo "Unauthorized EXTERNAL HTTP status: ${STATUS} (expected 404)"
test "${STATUS}" -eq 404

echo "==> 3. Run Turn 1 (MCP character_list tool call + streamed SSE) with hard assertions"
TURN1_OUT="${TMP_DIR}/turn1.sse"
curl -sf -N -X POST "${JAVA_BASE}/api/agent/sessions/${SESSION_ID}/turns" \
  -H "Content-Type: application/json" \
  -H "X-Demo-Tenant-Id: tenant-A" \
  -H "X-Demo-User-Id: user-1" \
  -H "X-Demo-Role: PRODUCER" \
  -d '{"projectId":"proj-demo-001","preset":"script_copilot","text":"请检查当前项目的角色参考图缺失情况"}' \
  | tee "${TURN1_OUT}"
echo ""

grep -q '"type":"tool_call"' "${TURN1_OUT}" || { echo "FAIL: Turn 1 missing tool_call frame"; exit 1; }
grep -q 'mcp__scenemill__character_list' "${TURN1_OUT}" || { echo "FAIL: Turn 1 missing MCP character_list call"; exit 1; }
grep -q '"type":"text_delta"' "${TURN1_OUT}" || { echo "FAIL: Turn 1 missing text_delta stream"; exit 1; }
grep -q '"type":"turn_ended"' "${TURN1_OUT}" || { echo "FAIL: Turn 1 missing turn_ended frame"; exit 1; }
SEQ1=$(grep -oE '"lastDurableSeq":[0-9]+' "${TURN1_OUT}" | tail -n 1 | cut -d: -f2 || true)
test -n "${SEQ1}" && test "${SEQ1}" -ge 0 || { echo "FAIL: Turn 1 lastDurableSeq invalid (${SEQ1})"; exit 1; }
echo "Turn 1 hard assertions passed (lastDurableSeq=${SEQ1})"

echo "==> 4. Run Turn 2 (Tier 2 video generation proposal with concludeTurn) with hard assertions"
TURN2_OUT="${TMP_DIR}/turn2.sse"
curl -sf -N -X POST "${JAVA_BASE}/api/agent/sessions/${SESSION_ID}/turns" \
  -H "Content-Type: application/json" \
  -H "X-Demo-Tenant-Id: tenant-A" \
  -H "X-Demo-User-Id: user-1" \
  -H "X-Demo-Role: PRODUCER" \
  -d '{"projectId":"proj-demo-001","preset":"storyboard_director","text":"帮我生成视频，镜头 panel-ep03-s01"}' \
  | tee "${TURN2_OUT}"
echo ""

APPROVAL_COUNT=$(grep -c '"type":"approval_required"' "${TURN2_OUT}" || true)
echo "Turn 2 approval_required count: ${APPROVAL_COUNT} (expected 1)"
test "${APPROVAL_COUNT}" -eq 1 || { echo "FAIL: Turn 2 expected exactly 1 approval_required frame"; exit 1; }
grep -q 'AWAITING_HUMAN_CONFIRMATION' "${TURN2_OUT}" || { echo "FAIL: Turn 2 missing AWAITING_HUMAN_CONFIRMATION"; exit 1; }
SEQ2=$(grep -oE '"lastDurableSeq":[0-9]+' "${TURN2_OUT}" | tail -n 1 | cut -d: -f2 || true)
test -n "${SEQ2}" && test "${SEQ2}" -gt "${SEQ1}" || { echo "FAIL: Turn 2 lastDurableSeq (${SEQ2}) did not advance past ${SEQ1}"; exit 1; }
echo "Turn 2 hard assertions passed (lastDurableSeq=${SEQ2})"

echo "==> 5. Verify Internal LLM Proxy auth rejection (401) and scenemill-proxy Turn 3 streaming"
LLM_UNAUTH=$(curl -s -o /dev/null -w "%{http_code}" -X POST "${JAVA_BASE}/internal/agent/llm/v1/chat/completions" \
  -H "Content-Type: application/json" \
  -d '{"model":"deepseek-chat","messages":[]}')
echo "Unauthenticated LLM proxy status: ${LLM_UNAUTH} (expected 401)"
test "${LLM_UNAUTH}" -eq 401

TURN3_OUT="${TMP_DIR}/turn3.sse"
curl -sf -N -X POST "${JAVA_BASE}/api/agent/sessions/${SESSION_ID}/turns" \
  -H "Content-Type: application/json" \
  -H "X-Demo-Tenant-Id: tenant-A" \
  -H "X-Demo-User-Id: user-1" \
  -H "X-Demo-Role: PRODUCER" \
  -d '{"projectId":"proj-demo-001","preset":"script_copilot","provider":"scenemill-proxy","model":"deepseek-chat","text":"测试内网代理"}' \
  | tee "${TURN3_OUT}"
echo ""

# Provider chunks split the assistant text at arbitrary boundaries, so the
# assertion is on the reassembled text, not on any single SSE frame.
TURN3_TEXT=$(node -e '
const fs = require("node:fs")
const deltas = []
for (const line of fs.readFileSync(process.argv[1], "utf8").split("\n")) {
  const match = /^data:(.*)$/.exec(line)
  if (!match) continue
  let frame
  try { frame = JSON.parse(match[1]) } catch { continue }
  if (frame.type === "text_delta" && typeof frame.delta === "string") deltas.push(frame.delta)
}
process.stdout.write(deltas.join(""))
' "${TURN3_OUT}")
case "${TURN3_TEXT}" in
  *"已通过 SceneMill 内网 LLM 代理响应"*) ;;
  *) echo "FAIL: Turn 3 proxy response missing (got: ${TURN3_TEXT})"; exit 1 ;;
esac
grep -q '"type":"turn_ended"' "${TURN3_OUT}" || { echo "FAIL: Turn 3 missing turn_ended frame"; exit 1; }
echo "Turn 3 LLM proxy hard assertion passed"

echo "==> 6. Verify Tenant A replay (200) and cross-tenant RLS isolation (Tenant B -> 404)"
TENANT_A_EVENTS=$(curl -sf "${JAVA_BASE}/api/agent/sessions/${SESSION_ID}/events" \
  -H "X-Demo-Tenant-Id: tenant-A" \
  -H "X-Demo-User-Id: user-1" \
  -H "X-Demo-Role: PRODUCER")
echo "${TENANT_A_EVENTS}" | grep -q '"events":\[' || { echo "FAIL: Tenant A replay missing events"; exit 1; }

TENANT_B_STATUS=$(curl -s -o /dev/null -w "%{http_code}" "${JAVA_BASE}/api/agent/sessions/${SESSION_ID}/events" \
  -H "X-Demo-Tenant-Id: tenant-B" \
  -H "X-Demo-User-Id: user-2" \
  -H "X-Demo-Role: PRODUCER")
echo "Tenant B replay HTTP status: ${TENANT_B_STATUS} (expected 404)"
test "${TENANT_B_STATUS}" -eq 404

echo "==> E2E smoke passed!"
