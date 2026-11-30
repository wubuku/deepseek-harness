#!/usr/bin/env bash
set -euo pipefail

# Concurrency probe for the SceneMill cloud Agent PoC.
#
# The Worker keeps one Turn per Session and must survive many Sessions at once
# while staying far below its 512 MiB cap. This script measures the peak RSS
# under load and confirms idle eviction returns `activeHandles` to zero.
#
# Usage: bash scripts/verify-concurrency.sh [concurrency] [turnsPerWorker]

JAVA_BASE="${JAVA_BASE:-http://localhost:18080}"
WORKER="${WORKER:-scenemill-dsh-worker}"
BACKEND="${BACKEND:-scenemill-java-backend}"
CONCURRENCY="${1:-20}"
USER_JWT_SECRET_B64="${AGENT_POC_USER_JWT_SECRET:-c2NlbmVtaWxsLWxvY2FsLWNvbXBvc2UtdXNlci1qd3Qta2V5LTMyYnl0ZXMtbWlu}"
IDLE_EVICT_WAIT_SECONDS="${IDLE_EVICT_WAIT_SECONDS:-65}"
TMP_DIR="$(mktemp -d)"
cleanup() {
  local jobs_to_kill
  jobs_to_kill="$(jobs -p)"
  [ -n "${jobs_to_kill}" ] && kill ${jobs_to_kill} 2>/dev/null || true
  rm -rf "${TMP_DIR}"
}
trap cleanup EXIT

JWT="$(node -e '
  const crypto = require("node:crypto");
  const key = Buffer.from(process.argv[1], "base64");
  const now = Math.floor(Date.now() / 1000);
  const header = Buffer.from(JSON.stringify({ alg: "HS256", typ: "JWT" })).toString("base64url");
  const payload = Buffer.from(JSON.stringify({
    iss: "scenemill-identity",
    sub: "user-load",
    tenantId: "tenant-load",
    role: "PRODUCER",
    grantedProjectIds: ["proj-demo-001"],
    iat: now,
    exp: now + 3600
  })).toString("base64url");
  const sig = crypto.createHmac("sha256", key).update(header + "." + payload).digest("base64url");
  process.stdout.write(header + "." + payload + "." + sig);
' "${USER_JWT_SECRET_B64}")"

worker_health() {
  docker exec "${BACKEND}" wget -qO- "http://${WORKER}:3100/internal/v1/health" 2>/dev/null
}

echo "[1/4] Waiting for Java control plane and Worker..."
for _ in $(seq 1 60); do
  curl -sf "${JAVA_BASE}/actuator/health" >/dev/null 2>&1 && worker_health >/dev/null 2>&1 && break
  sleep 1
done
curl -sf "${JAVA_BASE}/actuator/health" >/dev/null
worker_health >/dev/null

echo "[2/4] Sampling RSS while ${CONCURRENCY} concurrent Turns run..."
BASE_ID="sess_load_$(date +%s)"
(
  while :; do
    docker stats --no-stream --format '{{.MemUsage}}' "${WORKER}" >> "${TMP_DIR}/mem.log" 2>/dev/null
    sleep 1
  done
) &
STATS_PID=$!

START_MS="$(node -e 'process.stdout.write(String(Date.now()))')"
TURN_PIDS=""
for i in $(seq 1 "${CONCURRENCY}"); do
  curl -sf -N -X POST "${JAVA_BASE}/api/agent/sessions/${BASE_ID}_${i}/turns" \
    -H "Content-Type: application/json" \
    -H "Authorization: Bearer ${JWT}" \
    -d '{"projectId":"proj-demo-001","preset":"script_copilot","text":"请帮我检查角色参考图缺失情况"}' \
    > "${TMP_DIR}/turn_${i}.sse" 2>&1 &
  TURN_PIDS="${TURN_PIDS} $!"
done
for pid in ${TURN_PIDS}; do wait "${pid}" || true; done
kill "${STATS_PID}" 2>/dev/null || true
wait "${STATS_PID}" 2>/dev/null || true
END_MS="$(node -e 'process.stdout.write(String(Date.now()))')"

FAILED=0
for i in $(seq 1 "${CONCURRENCY}"); do
  if ! grep -q '"type":"turn_ended"' "${TMP_DIR}/turn_${i}.sse"; then
    echo "FAIL: concurrent Turn ${i} did not complete"
    FAILED=$((FAILED + 1))
  fi
done
test "${FAILED}" -eq 0

PEAK_MIB="$(awk '{gsub("MiB","",$1); print $1}' "${TMP_DIR}/mem.log" | sort -n | tail -1)"
echo " -> ${CONCURRENCY}/${CONCURRENCY} Turns completed in $(( END_MS - START_MS )) ms; peak worker RSS ${PEAK_MIB} MiB"

echo "[3/4] Waiting for idle eviction (IDLE_EVICT_MS window)..."
sleep "${IDLE_EVICT_WAIT_SECONDS}"
HEALTH="$(worker_health)"
echo " -> ${HEALTH}"
echo "${HEALTH}" | grep -q '"activeHandles":0' || {
  echo "FAIL: activeHandles did not return to 0 after idle eviction"
  exit 1
}

echo "[4/4] Concurrency verification passed!"
