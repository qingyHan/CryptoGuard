# 生产环境使用无特权 Nginx (兼容 Rootless Podman)
FROM nginxinc/nginx-unprivileged:alpine

# 镜像自带的站点配置：预压缩下发（gzip_static）、SPA 回退、安全头与 /health。
# docker compose 会用 docker/nginx/nginx.conf 覆盖它（另含 /api 与 /ws 代理）；k8s 由 ingress 转发 /api 与 /ws。
COPY nginx/default.conf /etc/nginx/conf.d/default.conf
COPY dist /usr/share/nginx/html

# 暴露端口 (非特权 8080)
EXPOSE 8080

CMD ["nginx", "-g", "daemon off;"]
