# 前端镜像：node 构建静态文件，nginx 提供静态文件，并把 /api 反代到后端。
#
# - npm 源用 .npmrc 里固定的 https://registry.npmjs.org/，按 package-lock.json 安装。
# - 只用 Dockerfile 的基础语法，没有 buildx 的 Docker 也能构建。
# - 后端地址由环境变量 FAIRDROP_API_UPSTREAM 决定，默认 http://app:8080（docker-compose.yml 里 full profile 的后端）。
#
#   docker build -t fairdrop-web:local web

FROM node:24.22.3-alpine3.24 AS build
WORKDIR /web

COPY package.json package-lock.json .npmrc ./
RUN npm ci --no-audit --no-fund

COPY . .
ARG VITE_FAIRDROP_DEMO_LOGIN=false
RUN npm run build

FROM nginx:1.30.8-alpine3.24

# 镜像启动时用 envsubst 把模板里的 ${FAIRDROP_API_UPSTREAM}、${NGINX_LOCAL_RESOLVERS} 换成环境变量的值，
# 写到 /etc/nginx/conf.d/default.conf。NGINX_ENTRYPOINT_LOCAL_RESOLVERS 让入口脚本从 /etc/resolv.conf
# 读出 DNS 地址：后端容器重建、IP 变了，nginx 也能重新解析到
ENV FAIRDROP_API_UPSTREAM=http://app:8080 \
    NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1
COPY nginx.conf.template /etc/nginx/templates/default.conf.template
COPY --from=build /web/dist /usr/share/nginx/html

EXPOSE 80
