#!/usr/bin/env bash
set -euo pipefail

# Concurrency probe for the SceneMill cloud Agent PoC.
#
# Phase A proves the per-tenant concurrency limit is enforced at dispatch time:
# a same-tenant burst past the limit must see 429s, and after the admitted Turns
# finish the slots must be fully released (follow-up request succeeds again).
# Phase B proves throughput: several tenants each running up to the limit must
# all complete, the Worker stays far below its 512 MiB cap, and idle eviction
# returns `activeHandles` to zero.
#
# Usage: bash scripts/verify-concurrency.sh [tenants] [perTenant]

JAVA_BASE="${JAVA_BASE:-http://localhost:18080}"
WORKER="${WORKER:-scenemill-dsh-worker}"
BACKEND="${BACKEND:-scenemill-java-backend}"
TENANTS="${1:-4}"
PER_TENANT="${2:-5}"
BURST="${BURST:-10}"
USER_JWT_SECRET_B64="${AGENT_POC_USER_JWT_SECRET:-c2NlbmVtaWxsLWxvY2FsLWNvbXBvc2UtdXNlci1qd3Qta2V5LTMyYnl0ZXMtbWlu}"
IDLE_EVICT_WAIT_SECONDS="${IDLE_EVICT_WAIT_SECONDS:-65}"
TMP_DIR="$(mktemp -d)"
KEEP_TMP="${KEEP_TMP:-0}"

cleanup() {
  if [ "${KEEP_TMP}" != "1" ]; then
    rm -rf "${TMP_DIR}"
  else
    echo "KEEP_TMP=1: diagnostics kept in ${TMP_DIR}"
  fi
  local jobs_to_kill
  jobs_to_kill="$(jobs -p)"
  [ -n "${jobs_to_kill}" ] && kill ${jobs_to_kill} 2>/dev/null || true
}
trap cleanup EXIT

sign_jwt() {
  local tenant="$1" sub="$2"
  node -e '
    const crypto = require("node:crypto");
    const key = Buffer.from(process.argv[1], "base64");
    const now = Math.floor(Date.now() / 1000);
    const header = Buffer.from(JSON.stringify({ alg: "HS256", typ: "JWT" })).toString("base64url");
    const payload = Buffer.from(JSON.stringify({
      iss: "scenemill-identity",
      sub: process.argv[2],
      tenantId: process.argv[3],
      role: "PRODUCER",
      grantedProjectIds: ["proj-demo-001"],
      iat: now,
      exp: now + 3600
    })).toString("base64url");
    const sig = crypto.createHmac("sha256", key).update(header + "." + payload).digest("base64url");
    process.stdout.write(header + "." + payload + "." + sig);
  ' "${USER_JWT_SECRET_B64}" "${sub}" "${tenant}"
}

worker_health() {
  docker exec "${BACKEND}" wget -qO- "http://${WORKER}:3100/internal/v1/health" 2>/dev/null
}

# docker stats prints "<value><unit>" where the unit is KiB, MiB, or GiB
# depending on the reading; normalize everything to MiB.
peak_rss_mib() {
  awk '{
    raw = $1
    value = raw; sub(/[A-Za-z]+$/, "", value)
    unit = raw; sub(/^[0-9.]+/, "", unit)
    mib = value + 0
    if (unit == "KiB") mib = value / 1024
    else if (unit == "GiB") mib = value * 1024
    print mib
  }' "$1" | sort -n | tail -1
}

# Stream worker RSS while the given PID runs, so a sub-second burst cannot be
# missed by polling. `docker stats --no-stream` in a sleep loop loses samples
# whenever the daemon is slow to answer.
start_mem_sampling() {
  local log_file="$1" watch_pid="$2"
  while kill -0 "${watch_pid}" 2>/dev/null; do
    docker stats --no-stream --format '{{.MemUsage}}' "${WORKER}" >> "${log_file}" 2>/dev/null
    sleep 0.2
  done
}

run_turn_async() {
  local out_file="$1" code_file="$2" session_id="$3" jwt="$4"
  curl -s -N -X POST "${JAVA_BASE}/api/agent/sessions/${session_id}/turns" \
    -H "Content-Type: application/json" \
    -H "Authorization: Bearer ${jwt}" \
    -d '{"projectId":"proj-demo-001","preset":"script_copilot","text":"请帮我检查角色参考图缺失情况"}' \
    -o "${out_file}" \
    -w "%{http_code}" > "${code_file}" &
}

echo "[1/5] Waiting for Java control plane and Worker..."
for _ in $(seq 1 60); do
  if curl -sf "${JAVA_BASE}/actuator/health" >/dev/null 2>&1 && worker_health >/dev/null 2>&1; then break; fi
  sleep 1
done
curl -sf "${JAVA_BASE}/actuator/health" >/dev/null
worker_health >/dev/null

echo " -> starting RSS sampler (runs across both phases)"
start_mem_sampling "${TMP_DIR}/mem.log" $$ &
SAMPLER_PID=$!

echo "[2/5] Phase A: single tenant bursts ${BURST} concurrent Turns (limit 5)..."
RL_TENANT="tenant-ratelimit-$(date +%s)"
RL_JWT="$(sign_jwt "${RL_TENANT}" "user-ratelimit")"
RL_BASE="sess_rl_$(date +%s)"
RL_PIDS=""
for i in $(seq 1 "${BURST}"); do
  run_turn_async "${TMP_DIR}/rl_${i}.sse" "${TMP_DIR}/rl_${i}.code" "${RL_BASE}_${i}" "${RL_JWT}"
  RL_PIDS="${RL_PIDS} $!"
done
for pid in ${RL_PIDS}; do wait "${pid}" || true; done

ADMITTED=0
REJECTED=0
for i in $(seq 1 "${BURST}"); do
  CODE="$(cat "${TMP_DIR}/rl_${i}.code" 2>/dev/null || echo 000)"
  case "${CODE}" in
    200) ADMITTED=$((ADMITTED + 1)) ;;
    429) REJECTED=$((REJECTED + 1)) ;;
    *) echo "FAIL: Phase A request ${i} returned unexpected HTTP ${CODE}"; exit 1 ;;
  esac
done
echo " -> same-tenant burst: admitted=${ADMITTED} rejected_429=${REJECTED} (expect admitted<=5, rejected>=1)"
test "${REJECTED}" -ge 1 || { echo "FAIL: TOCTOU window still admits the whole burst (no 429)"; exit 1; }
test "${ADMITTED}" -le 5 || { echo "FAIL: admitted ${ADMITTED} Turns exceed the per-tenant limit of 5"; exit 1; }
for i in $(seq 1 "${BURST}"); do
  if grep -q '"type":"turn_ended"' "${TMP_DIR}/rl_${i}.sse"; then
    test "$(cat "${TMP_DIR}/rl_${i}.code")" = "200" || { echo "FAIL: 429 response contains a stream body"; exit 1; }
  fi
done

echo "[4/5] Phase B: ${TENANTS} tenants x ${PER_TENANT} concurrent Turns (= $(( TENANTS * PER_TENANT )))..."
MULTI_BASE="sess_mt_$(date +%s)"
MULTI_PIDS=""
EXPECTED_TOTAL=$(( TENANTS * PER_TENANT ))
for t in $(seq 1 "${TENANTS}"); do
  TENANT_JWT="$(sign_jwt "tenant-mt-${t}" "user-mt-${t}")"
  for i in $(seq 1 "${PER_TENANT}"); do
    run_turn_async "${TMP_DIR}/mt_${t}_${i}.sse" "${TMP_DIR}/mt_${t}_${i}.code" "${MULTI_BASE}_${t}_${i}" "${TENANT_JWT}"
    MULTI_PIDS="${MULTI_PIDS} $!"
  done
done

echo " -> launching ${EXPECTED_TOTAL} Turns with RSS sampling"

for pid in ${MULTI_PIDS}; do wait "${pid}" || true; done
# Stop the sampler's process group; SIGTERM to the subshell alone would leave
# its `docker stats` child sampling forever.
kill "${SAMPLER_PID}" 2>/dev/null || true
wait "${SAMPLER_PID}" 2>/dev/null || true

COMPLETED=0
for t in $(seq 1 "${TENANTS}"); do
  for i in $(seq 1 "${PER_TENANT}"); do
    CODE="$(cat "${TMP_DIR}/mt_${t}_${i}.code" 2>/dev/null || echo 000)"
    if [ "${CODE}" = "200" ] && grep -q '"type":"turn_ended"' "${TMP_DIR}/mt_${t}_${i}.sse"; then
      COMPLETED=$((COMPLETED + 1))
    else
      echo "FAIL: multi-tenant Turn tenant=${t} slot=${i} HTTP=${CODE} did not complete"
    fi
  done
done
test "${COMPLETED}" -eq "${EXPECTED_TOTAL}" || { echo "FAIL: only ${COMPLETED}/${EXPECTED_TOTAL} multi-tenant Turns completed"; exit 1; }

PEAK_MIB="$(peak_rss_mib "${TMP_DIR}/mem.log")"
echo " -> ${COMPLETED}/${EXPECTED_TOTAL} Turns completed; peak worker RSS ${PEAK_MIB} MiB"
test -n "${PEAK_MIB}" || { echo "FAIL: no RSS samples collected during Phase B"; exit 1; }
test "${COMPLETED}" -eq "${EXPECTED_TOTAL}"
node -e '
const peak = Number(process.argv[1]);
const limit = Number(process.argv[2]);
if (!(peak > 0) || peak >= limit) {
  console.error(`FAIL: peak worker RSS ${peak} MiB must stay below the ${limit} MiB budget`);
  process.exit(1);
}
' "${PEAK_MIB}" 256

echo "[5/5] Idle eviction (${IDLE_EVICT_WAIT_SECONDS}s), then slot-release check on the Phase A tenant..."
sleep "${IDLE_EVICT_WAIT_SECONDS}"
HEALTH="$(worker_health)"
echo " -> ${HEALTH}"
echo "${HEALTH}" | grep -q '"activeHandles":0' || {
  echo "FAIL: activeHandles did not return to 0 after idle eviction"
  exit 1
}

# After eviction both guards are back to zero: the Worker released its cached
# handles (and their PG leases), so a leak in the control-plane slot accounting
# would still keep Math.max(local, db) at the limit and 429 this follow-up.
RELEASE_CODE_FILE="${TMP_DIR}/rl_release.code"
run_turn_async "${TMP_DIR}/rl_release.sse" "${RELEASE_CODE_FILE}" "${RL_BASE}_release" "${RL_JWT}"
RELEASE_PID=$!
wait "${RELEASE_PID}" || true
RELEASE_CODE="$(cat "${RELEASE_CODE_FILE}")"
if [ "${RELEASE_CODE}" != "200" ]; then
  echo "FAIL: follow-up same-tenant Turn returned ${RELEASE_CODE}; slots leaked (expected 200)"
  exit 1
fi
grep -q '"type":"turn_ended"' "${TMP_DIR}/rl_release.sse" || {
  echo "FAIL: follow-up same-tenant Turn did not complete"; exit 1;
}
echo " -> follow-up Turn admitted and completed (slots fully released)"

echo "Concurrency & rate-limit verification passed!"
