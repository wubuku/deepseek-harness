ARG SCENEMILL_POC_NODE_IMAGE=node:22-alpine

# Stage the runtime closure from the real workspace. Only the closure reaches the
# final image: `node_modules` entries are pnpm symlinks relative to the host
# store, so copying them would either break or drag in the whole 2 GB store.
FROM ${SCENEMILL_POC_NODE_IMAGE} AS stage
WORKDIR /repo
COPY vendor ./vendor
COPY packages ./packages
COPY node_modules ./node_modules
COPY docs/drafts/scenemill-cloud-agent-poc/dsh-worker ./docs/drafts/scenemill-cloud-agent-poc/dsh-worker
RUN node /repo/docs/drafts/scenemill-cloud-agent-poc/dsh-worker/stage-runtime.mjs /repo /runtime

FROM ${SCENEMILL_POC_NODE_IMAGE}

WORKDIR /app
COPY --from=stage /runtime ./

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
