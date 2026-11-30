#!/usr/bin/env bash
set -euo pipefail

JAVA_BASE="http://localhost:18080"
SESSION_ID="sess-e2e-$(date +%s)"

echo "==> 1. Check Java Control Plane health"
curl -sf "${JAVA_BASE}/actuator/health" && echo ""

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

echo "==> 3. Run Turn 1 (MCP character_list tool call + streamed SSE)"
curl -sf -N -X POST "${JAVA_BASE}/api/agent/sessions/${SESSION_ID}/turns" \
  -H "Content-Type: application/json" \
  -H "X-Demo-Tenant-Id: tenant-A" \
  -H "X-Demo-User-Id: user-1" \
  -H "X-Demo-Role: PRODUCER" \
  -d '{"projectId":"proj-demo-001","preset":"script_copilot","text":"请检查当前项目的角色参考图缺失情况"}'
echo ""

echo "==> 4. Run Turn 2 (Tier 2 video generation proposal with concludeTurn)"
curl -sf -N -X POST "${JAVA_BASE}/api/agent/sessions/${SESSION_ID}/turns" \
  -H "Content-Type: application/json" \
  -H "X-Demo-Tenant-Id: tenant-A" \
  -H "X-Demo-User-Id: user-1" \
  -H "X-Demo-Role: PRODUCER" \
  -d '{"projectId":"proj-demo-001","preset":"storyboard_director","text":"帮我生成视频，镜头 panel-ep03-s01"}'
echo ""

echo "==> 5. Verify cross-tenant RLS isolation on replay endpoint (Tenant B -> 404)"
TENANT_B_STATUS=$(curl -s -o /dev/null -w "%{http_code}" "${JAVA_BASE}/api/agent/sessions/${SESSION_ID}/events" \
  -H "X-Demo-Tenant-Id: tenant-B" \
  -H "X-Demo-User-Id: user-2" \
  -H "X-Demo-Role: PRODUCER")
echo "Tenant B replay HTTP status: ${TENANT_B_STATUS} (expected 404)"
test "${TENANT_B_STATUS}" -eq 404

echo "==> E2E smoke passed!"
