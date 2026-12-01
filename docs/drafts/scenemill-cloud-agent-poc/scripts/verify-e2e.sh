#!/usr/bin/env bash
set -euo pipefail

JAVA_BASE="${JAVA_BASE:-http://localhost:18080}"
SESSION_ID="sess_e2e_$(date +%s)"
USER_JWT_SECRET_B64="${AGENT_POC_USER_JWT_SECRET:-c2NlbmVtaWxsLWxvY2FsLWNvbXBvc2UtdXNlci1qd3Qta2V5LTMyYnl0ZXMtbWlu}"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "${TMP_DIR}"' EXIT

sign_hs256_jwt() {
  local sub="$1"
  local tenant="$2"
  local role="$3"
  local projects_json="$4"
  node -e '
    const crypto = require("node:crypto");
    const key = Buffer.from(process.argv[1], "base64");
    const header = Buffer.from(JSON.stringify({ alg: "HS256", typ: "JWT" })).toString("base64url");
    const now = Math.floor(Date.now() / 1000);
    const payload = Buffer.from(JSON.stringify({
      iss: "scenemill-identity",
      sub: process.argv[2],
      tenantId: process.argv[3],
      role: process.argv[4],
      grantedProjectIds: JSON.parse(process.argv[5]),
      iat: now,
      exp: now + 3600
    })).toString("base64url");
    const sig = crypto.createHmac("sha256", key).update(header + "." + payload).digest("base64url");
    process.stdout.write(header + "." + payload + "." + sig);
  ' "${USER_JWT_SECRET_B64}" "${sub}" "${tenant}" "${role}" "${projects_json}"
}

JWT_TENANT_A_PRODUCER="$(sign_hs256_jwt "user-alpha" "tenant-alpha" "PRODUCER" "[]")"
JWT_TENANT_A_EXTERNAL_OTHER="$(sign_hs256_jwt "user-ext" "tenant-alpha" "EXTERNAL" '["proj-other-999"]')"
JWT_TENANT_B_PRODUCER="$(sign_hs256_jwt "user-beta" "tenant-beta" "PRODUCER" "[]")"

echo "[1/9] Waiting for Java Control Plane & Prometheus endpoint..."
# `curl ... | grep -q` races under pipefail: grep exits on first match and curl
# then dies with a write error (exit 23) if it still has body bytes to flush.
# Capture first, match second.
for i in $(seq 1 30); do
  HEALTH_BODY="$(curl -sf "${JAVA_BASE}/actuator/health" || true)"
  if echo "${HEALTH_BODY}" | grep -q '"status":"UP"'; then
    break
  fi
  sleep 2
done
HEALTH_BODY="$(curl -sf "${JAVA_BASE}/actuator/health")"
echo "${HEALTH_BODY}" | grep -q '"status":"UP"'
PROMETHEUS_BODY="$(curl -sf "${JAVA_BASE}/actuator/prometheus")"
echo "${PROMETHEUS_BODY}" | grep -q 'jvm_memory_used_bytes'

echo "[2/9] Verifying legacy X-Demo-* header auth is rejected with 401..."
LEGACY_STATUS="$(curl -s -o /dev/null -w "%{http_code}" "${JAVA_BASE}/api/agent/sessions/${SESSION_ID}/events" \
  -H "X-Demo-Tenant-Id: tenant-alpha" \
  -H "X-Demo-User-Id: user-alpha" \
  -H "X-Demo-Role: PRODUCER")"
if [ "${LEGACY_STATUS}" != "401" ]; then
  echo "FAIL: legacy X-Demo-* header returned ${LEGACY_STATUS} instead of 401"
  exit 1
fi

echo "[3/9] Turn 1: MCP tool call with signed HS256 Bearer JWT..."
TURN1_OUT="${TMP_DIR}/turn1.sse"
curl -sf -N -X POST "${JAVA_BASE}/api/agent/sessions/${SESSION_ID}/turns" \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer ${JWT_TENANT_A_PRODUCER}" \
  -d '{"projectId":"proj-demo-001","preset":"script_copilot","text":"请帮我检查角色参考图缺失情况"}' \
  | tee "${TURN1_OUT}"

grep -q '"type":"tool_call"' "${TURN1_OUT}"
grep -q 'mcp__scenemill__character_list' "${TURN1_OUT}"
grep -q '"type":"turn_ended"' "${TURN1_OUT}"
SEQ1="$(grep -oE '"lastDurableSeq":[0-9]+' "${TURN1_OUT}" | tail -n1 | cut -d: -f2)"
echo " -> Turn 1 lastDurableSeq=${SEQ1}"

echo "[4/9] Turn 2: Tier 2 proposal persisted in PG with authoritative credits..."
TURN2_OUT="${TMP_DIR}/turn2.sse"
curl -sf -N -X POST "${JAVA_BASE}/api/agent/sessions/${SESSION_ID}/turns" \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer ${JWT_TENANT_A_PRODUCER}" \
  -d '{"projectId":"proj-demo-001","preset":"storyboard_director","text":"请帮我生成视频，镜头 panel-ep03-s01"}' \
  | tee "${TURN2_OUT}"

APPROVAL_COUNT="$(grep -c '"type":"approval_required"' "${TURN2_OUT}" || true)"
if [ "${APPROVAL_COUNT}" != "1" ]; then
  echo "FAIL: expected 1 approval_required frame, got ${APPROVAL_COUNT}"
  exit 1
fi
PROPOSAL_ID="$(node -e '
  const fs = require("node:fs");
  const lines = fs.readFileSync(process.argv[1], "utf8").split("\n").filter(l => l.startsWith("data:")).map(l => l.slice(5).trim());
  for (const l of lines) {
    try {
      const f = JSON.parse(l);
      if (f.type === "approval_required" && f.proposal?.proposalId) {
        process.stdout.write(f.proposal.proposalId);
        process.exit(0);
      }
    } catch {}
  }
  process.exit(1);
' "${TURN2_OUT}")"
echo " -> Persisted proposalId=${PROPOSAL_ID}"

echo "[5/9] Concurrent double-click confirm on ${PROPOSAL_ID}: must execute AT MOST ONCE..."
C1_OUT="${TMP_DIR}/c1.status"
C2_OUT="${TMP_DIR}/c2.status"
(curl -s -o "${TMP_DIR}/c1.json" -w "%{http_code}" -X POST "${JAVA_BASE}/api/agent/proposals/${PROPOSAL_ID}/confirm" \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer ${JWT_TENANT_A_PRODUCER}" \
  -d '{"displayedEstimatedCredits":40.0000}' > "${C1_OUT}") &
(curl -s -o "${TMP_DIR}/c2.json" -w "%{http_code}" -X POST "${JAVA_BASE}/api/agent/proposals/${PROPOSAL_ID}/confirm" \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer ${JWT_TENANT_A_PRODUCER}" \
  -d '{"displayedEstimatedCredits":40.0000}' > "${C2_OUT}") &
wait
CODES="$(printf "%s\n%s\n" "$(cat "${C1_OUT}")" "$(cat "${C2_OUT}")" | sort | tr '\n' ',')"
if [ "${CODES}" != "200,409," ]; then
  echo "FAIL: concurrent double-click confirm expected 200,409 but got ${CODES}"
  exit 1
fi
echo " -> Concurrent confirm verified (200 + 409)"

echo "[6/9] Turn 3: Internal HTTP/1.1 LLM Proxy + usage ledger..."
TURN3_OUT="${TMP_DIR}/turn3.sse"
curl -sf -N -X POST "${JAVA_BASE}/api/agent/sessions/${SESSION_ID}/turns" \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer ${JWT_TENANT_A_PRODUCER}" \
  -d '{"projectId":"proj-demo-001","preset":"script_copilot","provider":"scenemill-proxy","model":"deepseek-chat","text":"通过内网代理回复"}' \
  | tee "${TURN3_OUT}"

node -e '
  const fs = require("node:fs");
  const raw = fs.readFileSync(process.argv[1], "utf8");
  const frames = raw.split("\n").filter(l => l.startsWith("data:")).map(l => { try { return JSON.parse(l.slice(5).trim()); } catch { return null; } }).filter(Boolean);
  const text = frames.filter(f => f.type === "text_delta").map(f => f.delta).join("");
  if (!text.includes("已通过 SceneMill 内网 LLM 代理响应")) { console.error("FAIL: missing proxy text:", text); process.exit(1); }
  if (!frames.some(f => f.type === "turn_ended")) { console.error("FAIL: missing turn_ended"); process.exit(1); }
' "${TURN3_OUT}"

echo "[7/9] Replay-then-Tail SSE reconnect (GET /stream?afterSeq=0)..."
STREAM_OUT="${TMP_DIR}/stream.sse"
curl -sf -N "${JAVA_BASE}/api/agent/sessions/${SESSION_ID}/stream?afterSeq=0" \
  -H "Authorization: Bearer ${JWT_TENANT_A_PRODUCER}" > "${STREAM_OUT}"
grep -q 'event:replay' "${STREAM_OUT}"

echo "[8/9] Cross-tenant (Tenant B) AND same-tenant EXTERNAL cross-project isolation -> all 404..."
for LABEL_JWT in "tenantB:${JWT_TENANT_B_PRODUCER}" "externalOther:${JWT_TENANT_A_EXTERNAL_OTHER}"; do
  LABEL="${LABEL_JWT%%:*}"
  TOK="${LABEL_JWT#*:}"
  for EP in "GET /api/agent/sessions/${SESSION_ID}/events" "GET /api/agent/sessions/${SESSION_ID}/stream" "POST /api/agent/sessions/${SESSION_ID}/cancel" "POST /api/agent/proposals/${PROPOSAL_ID}/confirm"; do
    METHOD="${EP%% *}"
    PATH_EP="${EP#* }"
    ST="$(curl -s -o /dev/null -w "%{http_code}" -X "${METHOD}" "${JAVA_BASE}${PATH_EP}" -H "Authorization: Bearer ${TOK}" -H "Content-Type: application/json" -d '{}')"
    if [ "${ST}" != "404" ]; then
      echo "FAIL: ${LABEL} ${METHOD} ${PATH_EP} returned ${ST} instead of 404"
      exit 1
    fi
  done
done
echo " -> All cross-tenant & same-tenant cross-project ACL checks returned 404"

echo "[9/9] Unregistered model rejection -> 400..."
BAD_MODEL_STATUS="$(curl -s -o /dev/null -w "%{http_code}" -X POST "${JAVA_BASE}/api/agent/sessions/${SESSION_ID}/turns" \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer ${JWT_TENANT_A_PRODUCER}" \
  -d '{"projectId":"proj-demo-001","preset":"script_copilot","model":"rogue-unregistered-model","text":"hi"}')"
if [ "${BAD_MODEL_STATUS}" != "400" ]; then
  echo "FAIL: unregistered model returned ${BAD_MODEL_STATUS} instead of 400"
  exit 1
fi

echo "Production-hardened E2E verification passed!"
