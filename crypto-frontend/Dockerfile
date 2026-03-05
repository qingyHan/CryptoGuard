# 第一阶段：构建前端
FROM node:18-alpine AS builder

WORKDIR /app

# 复制 package.json
COPY package.json ./

# 安装依赖（仓库未提交 package-lock.json，使用 install 以兼容）
RUN npm install --registry=https://registry.npmmirror.com

# 复制源代码
COPY . .

# 构建生产版本
RUN npm run build

# 第二阶段：生产环境
FROM nginx:alpine

# 复制构建产物到 Nginx
COPY --from=builder /app/dist /usr/share/nginx/html

# Nginx 配置由 docker-compose volume mount 或 K8s ConfigMap 注入
# 如需独立部署，将 nginx.conf 复制到此目录后取消下行注释：
# COPY nginx.conf /etc/nginx/conf.d/default.conf

# 暴露端口
EXPOSE 80

CMD ["nginx", "-g", "daemon off;"]
