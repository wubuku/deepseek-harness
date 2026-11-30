FROM node:22-alpine

WORKDIR /app

COPY package.json pnpm-workspace.yaml ./
COPY node_modules ./node_modules
COPY vendor ./vendor
COPY packages/core ./packages/core
COPY packages/llm ./packages/llm
COPY packages/session ./packages/session
COPY packages/compaction ./packages/compaction
COPY packages/util ./packages/util
COPY packages/typert ./packages/typert
COPY packages/attachment ./packages/attachment
COPY docs/drafts/scenemill-cloud-agent-poc/dsh-worker ./poc-worker

USER node
EXPOSE 3100

ENV NODE_ENV=production
ENV WORKER_PORT=3100
ENV NODE_OPTIONS="--max-old-space-size=384"

CMD ["node", "/app/poc-worker/src/index.mjs"]
