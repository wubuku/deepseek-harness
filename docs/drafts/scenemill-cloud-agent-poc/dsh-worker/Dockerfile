ARG SCENEMILL_POC_NODE_IMAGE=node:22-alpine

FROM ${SCENEMILL_POC_NODE_IMAGE}

WORKDIR /app

COPY package.json pnpm-workspace.yaml ./
# Only the two third-party packages the trimmed plugin tree reaches are copied;
# the full workspace dependency store is not a Worker runtime input.
COPY node_modules/zod ./node_modules/zod
COPY node_modules/.pnpm/zod@4.4.3 ./node_modules/.pnpm/zod@4.4.3
COPY node_modules/.pnpm/@standard-schema+spec@1.1.0 ./node_modules/.pnpm/@standard-schema+spec@1.1.0
COPY vendor ./vendor
COPY packages ./packages
COPY docs/drafts/scenemill-cloud-agent-poc/dsh-worker ./poc-worker

# The copied tree has no `node_modules/@deepseek-ai` links. Link every copied
# workspace package by its manifest name so the Cordis plugin tree resolves
# exactly as it does in a repository checkout.
COPY docs/drafts/scenemill-cloud-agent-poc/dsh-worker/link-workspace-packages.mjs /tmp/link-workspace-packages.mjs
RUN node /tmp/link-workspace-packages.mjs /app

USER node
EXPOSE 3100

ENV NODE_ENV=production
ENV WORKER_PORT=3100
ENV NODE_OPTIONS="--max-old-space-size=384"

CMD ["node", "/app/poc-worker/src/index.mjs"]
