# 生产环境使用无特权 Nginx (兼容 Rootless Podman)
FROM nginxinc/nginx-unprivileged:alpine

# 直接从宿主机拷贝预先在 Darwin Host 上编译好的高精静态资源
COPY dist /usr/share/nginx/html

# 暴露端口 (非特权 8080)
EXPOSE 8080

CMD ["nginx", "-g", "daemon off;"]
