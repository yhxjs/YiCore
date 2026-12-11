# multi-stage：node 构建 yicore-ui，nginx 静态托管
# build context 为仓库根目录
FROM node:24-alpine@sha256:c20202e30389495313c0525dea9595a486ff2b09dda6bdf40bf95706e2498a54 AS build

ARG VERSION=0.0.0-dev
WORKDIR /app

COPY yicore-ui/package.json yicore-ui/package-lock.json ./
RUN npm ci

COPY yicore-ui/ ./
RUN npm version "${VERSION}" --no-git-tag-version --allow-same-version \
    && VITE_VERSION="${VERSION}" npm run build

FROM nginx:alpine@sha256:7fc0fb4af7bf006aeb31aea88069976060f8f0a0a86b667126742cc17f4e31ae

RUN apk upgrade --no-cache

COPY docker/ui/nginx.conf /etc/nginx/templates/default.conf.template
COPY docker/ui/nginx-main.conf /etc/nginx/nginx.conf
COPY --chmod=0555 docker/ui/15-validate-body-limits.sh /docker-entrypoint.d/15-validate-body-limits.sh
ENV YICORE_ENGINE_MAX_BODY_BYTES=5242880 \
    YICORE_WEBHOOK_MAX_REQUEST_BYTES=1048576 \
    NGINX_ENVSUBST_OUTPUT_DIR=/var/cache/nginx/conf.d \
    NGINX_ENVSUBST_FILTER="^YICORE_(ENGINE_MAX_BODY_BYTES|WEBHOOK_MAX_REQUEST_BYTES)$"
COPY --from=build /app/dist /usr/share/nginx/html

USER 101:101

EXPOSE 8080
