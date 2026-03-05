---
description: 快速检查项目整体健康状态，确认编译通过、测试通过、服务可启动
---

# 项目健康检查

## 执行步骤

// turbo-all

1. 后端编译检查：
```
cd /d e:\desktop\crypto && mvn clean compile -pl crypto-collector,crypto-api-service,crypto-flink-jobs,crypto-common -q 2>&1 | tail -20
```

2. 单元测试检查：
```
cd /d e:\desktop\crypto && mvn test -pl crypto-api-service -q 2>&1 | tail -30
```

3. 前端构建检查：
```
cd /d e:\desktop\crypto\crypto-frontend && npm run build 2>&1 | tail -20
```

4. 检查是否有编译警告（废弃 API 等）：
```
cd /d e:\desktop\crypto && mvn compile -pl crypto-api-service 2>&1 | findstr /i "warning\|deprecated"
```

5. 检查代码行数统计（监控代码膨胀）：
```
cd /d e:\desktop\crypto && git ls-files "*.java" "*.vue" | xargs wc -l 2>nul | sort -rn | head -20
```

6. 检查未提交的变更：
```
cd /d e:\desktop\crypto && git status --short
```

7. 输出健康报告：

```
## 健康检查报告 - [日期]

| 检查项 | 状态 | 详情 |
|---|---|---|
| 后端编译 | ✅/❌ | ... |
| 单元测试 | ✅/❌ | X/Y 通过 |
| 前端构建 | ✅/❌ | ... |
| 编译警告 | ✅/❌ | X 个 |
| 代码热点 | ℹ️ | 最大文件: ... |
| Git状态 | ℹ️ | X 文件未提交 |
```
