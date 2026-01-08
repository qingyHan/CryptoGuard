# 加密货币异常交易实时预警系统 - 前端应用

基于 Vue 3 + Vite + Element Plus + ECharts 的现代化前端应用。

## 技术栈

- **框架**: Vue 3 (Composition API)
- **构建工具**: Vite 5
- **UI 组件库**: Element Plus
- **图表库**: ECharts 5 + vue-echarts
- **路由**: Vue Router 4
- **状态管理**: Pinia
- **HTTP 客户端**: Axios
- **日期处理**: Day.js
- **工具库**: Lodash-es

## 功能模块

### 1. 仪表盘 (Dashboard)
- 系统概览统计
- 实时价格趋势图表
- 预警类型分布分析
- 最新预警列表

### 2. 市场数据 (Market)
- 实时市场行情
- K线图展示
- 多时间周期切换
- 交易量分析

### 3. 预警管理 (Alerts)
- 预警列表查询
- 多条件筛选
- 批量操作
- 预警详情查看

### 4. 策略配置 (Strategies)
- 策略列表管理
- 策略启用/禁用
- 策略参数配置

### 5. 数据分析 (Analysis)
- 交易量趋势分析
- 价格波动率分析
- 多币种价格对比

## 项目结构

```
crypto-frontend/
├── src/
│   ├── api/              # API接口定义
│   │   ├── market.js     # 市场数据接口
│   │   ├── alert.js      # 预警接口
│   │   └── strategy.js   # 策略接口
│   ├── assets/           # 静态资源
│   ├── components/       # 通用组件
│   ├── router/           # 路由配置
│   │   └── index.js
│   ├── utils/            # 工具函数
│   │   └── request.js    # Axios封装
│   ├── views/            # 页面组件
│   │   ├── Layout.vue    # 布局组件
│   │   ├── Dashboard.vue # 仪表盘
│   │   ├── Market.vue    # 市场数据
│   │   ├── Alerts.vue    # 预警管理
│   │   ├── Strategies.vue# 策略配置
│   │   └── Analysis.vue  # 数据分析
│   ├── App.vue           # 根组件
│   └── main.js           # 入口文件
├── index.html            # HTML模板
├── vite.config.js        # Vite配置
└── package.json          # 项目依赖

## 快速开始

### 安装依赖

```bash
npm install
# 或
yarn install
# 或
pnpm install
```

### 开发环境运行

```bash
npm run dev
```

访问 http://localhost:3000

### 生产环境构建

```bash
npm run build
```

构建产物位于 `dist/` 目录

### 预览生产构建

```bash
npm run preview
```

## 环境配置

在项目根目录创建 `.env` 文件：

```env
# API基础URL
VITE_API_BASE_URL=http://localhost:8080/api

# WebSocket URL
VITE_WS_URL=ws://localhost:8080/ws
```

## API代理配置

开发环境下，通过 Vite 代理转发API请求，避免跨域问题：

```javascript
// vite.config.js
server: {
  proxy: {
    '/api': {
      target: 'http://localhost:8080',
      changeOrigin: true,
      rewrite: (path) => path.replace(/^\/api/, '')
    }
  }
}
```

## 主要特性

### 1. 自动导入
使用 `unplugin-auto-import` 和 `unplugin-vue-components` 自动导入 Vue、Element Plus 组件

### 2. 响应式设计
支持桌面端和移动端，自适应不同屏幕尺寸

### 3. 实时数据
通过 WebSocket 实现实时数据推送

### 4. 数据可视化
使用 ECharts 提供丰富的图表展示

### 5. 状态管理
使用 Pinia 进行全局状态管理

## 浏览器支持

- Chrome >= 87
- Firefox >= 78
- Safari >= 14
- Edge >= 88

## 开发规范

- 使用 Composition API (setup script)
- 组件命名采用 PascalCase
- 事件处理函数使用 handle 前缀
- API 调用统一使用 try-catch 处理错误

## 部署

### Docker 部署

```bash
# 构建镜像
docker build -t crypto-frontend .

# 运行容器
docker run -d -p 3000:80 crypto-frontend
```

### Nginx 部署

```nginx
server {
    listen 80;
    server_name yourdomain.com;

    location / {
        root /usr/share/nginx/html;
        try_files $uri $uri/ /index.html;
    }

    location /api {
        proxy_pass http://backend-api:8080;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
    }
}
```

## 许可证

MIT License

## 联系方式

- 项目地址: https://github.com/yourusername/crypto-analysis-platform
- 问题反馈: https://github.com/yourusername/crypto-analysis-platform/issues
