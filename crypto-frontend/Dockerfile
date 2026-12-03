# 生产环境使用无特权 Nginx (兼容 Rootless Podman)
FROM nginxinc/nginx-unprivileged:alpine

# 镜像自带的站点配置：预压缩下发（gzip_static）、SPA 回退、安全头与 /health。
# Compose 挂载自己的代理配置。Kubernetes 网关只将公开 API 路径组和 /ws 转发到 API 服务。
COPY nginx/default.conf /etc/nginx/conf.d/default.conf
COPY dist /usr/share/nginx/html

# 暴露端口 (非特权 8080)
EXPOSE 8080

CMD ["nginx", "-g", "daemon off;"]
