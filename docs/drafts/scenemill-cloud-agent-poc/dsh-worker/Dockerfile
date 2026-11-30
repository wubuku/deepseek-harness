ARG SCENEMILL_POC_NODE_IMAGE=node:22-alpine

FROM ${SCENEMILL_POC_NODE_IMAGE}

WORKDIR /app

COPY package.json pnpm-workspace.yaml ./
# Only the two third-party packages the trimmed plugin tree reaches are copied;
# the full workspace dependency store is not a Worker runtime input.
COPY node_modules/zod ./node_modules/zod
COPY node_modules/.pnpm/zod@4.4.3 ./node_modules/.pnpm/zod@4.4.3
COPY node_modules/.pnpm/@standard-schema+spec@1.1.0 ./node_modules/.pnpm/@standard-schema+spec@1.1.0

# Copy ONLY the minimal Cordis vendor runtime and ~13 core DSH packages (zero dsh-base)
COPY vendor/cordis ./vendor/cordis
COPY vendor/timer ./vendor/timer
COPY vendor/cosmokit ./vendor/cosmokit
COPY vendor/schemastery ./vendor/schemastery
COPY packages/llm/llm ./packages/llm/llm
COPY packages/llm/llm-retry ./packages/llm/llm-retry
COPY packages/llm/token-meter ./packages/llm/token-meter
COPY packages/core/session ./packages/core/session
COPY packages/core/scope ./packages/core/scope
COPY packages/core/system-prompt ./packages/core/system-prompt
COPY packages/core/tools ./packages/core/tools
COPY packages/core/agent ./packages/core/agent
COPY packages/core/agent-loop ./packages/core/agent-loop
COPY packages/session/session-projection ./packages/session/session-projection
COPY packages/session/session-checkpoint-policy ./packages/session/session-checkpoint-policy
COPY packages/session/session-persistence ./packages/session/session-persistence
COPY packages/compaction/compaction-basic ./packages/compaction/compaction-basic

COPY docs/drafts/scenemill-cloud-agent-poc/dsh-worker ./poc-worker

COPY docs/drafts/scenemill-cloud-agent-poc/dsh-worker/link-workspace-packages.mjs /tmp/link-workspace-packages.mjs
RUN node /tmp/link-workspace-packages.mjs /app

USER node
EXPOSE 3100

ENV NODE_ENV=production
ENV WORKER_PORT=3100
ENV NODE_OPTIONS="--max-old-space-size=384"
ENV LEASE_RENEW_INTERVAL_MS="3000"
ENV GRACEFUL_SHUTDOWN_MS="25000"

HEALTHCHECK --interval=10s --timeout=3s --start-period=5s --retries=3 \
  CMD node -e "fetch('http://localhost:' + (process.env.WORKER_PORT || 3100) + '/internal/v1/health').then(r => process.exit(r.ok ? 0 : 1)).catch(() => process.exit(1))"

CMD ["node", "/app/poc-worker/src/index.mjs"]
