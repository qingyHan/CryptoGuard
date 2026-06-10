# 生产环境使用无特权 Nginx (兼容 Rootless Podman)
FROM nginxinc/nginx-unprivileged:alpine

COPY dist /usr/share/nginx/html

# 暴露端口 (非特权 8080)
EXPOSE 8080

CMD ["nginx", "-g", "daemon off;"]
