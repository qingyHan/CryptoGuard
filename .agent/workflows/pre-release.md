---
description: 发布前全面检查，确保代码质量、安全性和功能正确性满足发布标准
---

# 发布前检查

## 执行步骤

// turbo-all

### Phase 1: 编译与构建

1. 全量编译（含所有子模块）：
```
cd /d e:\desktop\crypto && mvn clean compile -q 2>&1 | tail -10
```

2. 运行所有单元测试：
```
cd /d e:\desktop\crypto && mvn test -q 2>&1 | tail -30
```

3. 前端构建（生产模式）：
```
cd /d e:\desktop\crypto\crypto-frontend && npm run build 2>&1 | tail -15
```

### Phase 2: 安全检查

4. 搜索硬编码密码：
```
cd /d e:\desktop\crypto && findstr /s /n /i "password.*=\|secret.*=\|apikey.*=" *.java *.yml *.properties 2>nul | findstr /v "target\\ test\\"
```

5. 搜索 TODO / FIXME / HACK 标记：
```
cd /d e:\desktop\crypto && findstr /s /n /i "TODO\|FIXME\|HACK\|XXX" *.java *.vue 2>nul | findstr /v "target\\"
```

### Phase 3: 质量检查

6. 检查大文件（>500行）：
```
cd /d e:\desktop\crypto && for /r %f in (*.java *.vue) do @find /c /v "" "%f" 2>nul | findstr /r "[5-9][0-9][0-9] \|[0-9][0-9][0-9][0-9]" 2>nul
```

7. 检查废弃 API 使用：
```
cd /d e:\desktop\crypto && findstr /s /n "@SuppressWarnings.*deprecation\|@Deprecated" *.java 2>nul | findstr /v "target\\"
```

### Phase 4: Docker 检查

8. 验证 Docker Compose 配置：
```
cd /d e:\desktop\crypto && docker compose config --quiet 2>&1
```

### Phase 5: 综合评估

9. 对以上结果进行综合评估，输出发布报告：

```markdown
## 发布前检查报告 - [日期]

### 发布可行性: ✅ 可发布 / ⚠️ 有风险 / 🔴 阻塞

### 检查结果
| 项目 | 状态 | 阻塞级别 | 详情 |
|---|---|---|---|
| 编译 | ✅/❌ | 阻塞 | ... |
| 测试 | ✅/❌ | 阻塞 | ... |
| 前端构建 | ✅/❌ | 阻塞 | ... |
| 明文密码 | ✅/❌ | 阻塞 | ... |
| TODO/FIXME | ⚠️ | 警告 | X 个 |
| 大文件 | ⚠️ | 警告 | ... |
| 废弃API | ⚠️ | 警告 | ... |
| Docker 配置 | ✅/❌ | 阻塞 | ... |

### 风险项
- ...

### 建议
- ...
```
