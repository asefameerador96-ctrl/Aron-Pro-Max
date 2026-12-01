# syntax=docker/dockerfile:1.7
# Aron web image: Next.js standalone server (BFF with the HttpOnly refresh cookie needs a server runtime, so this
# runs on Container Apps, not static hosting; docs/24 s6.5). Build context = web/.
#   docker build -f infra/docker/web.Dockerfile web
# The Maps key is a run-time secret (env MAPS_WEB_KEY, read by the BFF loader), never a build-arg.
# Requires `output: 'standalone'` in web/next.config.* (docs/requests/infra-web-standalone.md).

ARG NODE_IMAGE=node:22-bookworm-slim@sha256:43ac6c60b8f89723f746e8a92ce91abd5017e627ce1ddfe4238355d3a30b772c

FROM ${NODE_IMAGE} AS build
WORKDIR /src
# .npmrc: ignore-scripts=true (AUD-SEC-05); the audit runs in CI (web job), not in the image build.
COPY package.json package-lock.json .npmrc ./
RUN npm ci --no-audit --no-fund
COPY . .
RUN mkdir -p public
ENV NEXT_TELEMETRY_DISABLED=1
RUN npm run build

FROM ${NODE_IMAGE}
# Debian security fixes newer than the pinned base (the Trivy gate in ci.yml fails on a fixable CRITICAL; on
# 2026-10-07 the newest node:22-bookworm-slim still carried three in perl-base).
RUN apt-get update && apt-get -y upgrade && apt-get clean && rm -rf /var/lib/apt/lists/*
# The runtime only runs `node server.js`: npm, npx and corepack are not needed here and carry their own bundled packages
# (the image scan failed on npm's bundled cross-spawn 7.0.6, CVE-2026-137199). Removed instead of patched.
RUN rm -rf /usr/local/lib/node_modules/npm /usr/local/lib/node_modules/corepack /usr/local/bin/npm /usr/local/bin/npx /usr/local/bin/corepack
WORKDIR /app
ENV NODE_ENV=production NEXT_TELEMETRY_DISABLED=1 PORT=3000 HOSTNAME=0.0.0.0
COPY --from=build --chown=node:node /src/.next/standalone ./
COPY --from=build --chown=node:node /src/.next/static ./.next/static
COPY --from=build --chown=node:node /src/public ./public
USER node
EXPOSE 3000
CMD ["node", "server.js"]
