---
name: security-audit
description: 对 Crypto 项目进行安全专项审计，模拟渗透测试工程师视角
---

# 安全专项审计 Skill

## 目标
模拟渗透测试工程师视角，对项目进行安全审计，识别 OWASP Top 10 相关风险。

## 审计清单

### 1. 认证与授权 (A01:2021 - Broken Access Control)

// turbo
1. 查看 SecurityConfig.java 完整内容：
```
type e:\desktop\crypto\crypto-api-service\src\main\java\com\crypto\api\config\SecurityConfig.java
```

2. 逐条审查 URL 权限规则：
   - `permitAll()` 的端点是否合理？是否包含了不应公开的接口？
   - `hasRole("ADMIN")` 的端点是否完整覆盖所有管理功能？
   - `.authenticated()` 是否遗漏了应保护的端点？

3. 检查 JWT 实现：
   - Token 签名算法是否安全（是否使用 HS256+ 或 RS256）？
   - Token 过期时间是否合理（建议 ≤30min + refresh token）？
   - Token 是否可被撤销？
   - refresh token 是否有独立的过期时间和存储？

4. 检查数据隔离：
   - 多租户查询是否每次都带 `tenant_id` 条件？
   - 搜索所有 SQL 查询，检查是否有遗漏 tenant 过滤的情况

### 2. 注入攻击 (A03:2021 - Injection)

// turbo
5. 搜索可能的 SQL 注入点：
```
cd /d e:\desktop\crypto && findstr /s /n /r "\"SELECT\|\"INSERT\|\"UPDATE\|\"DELETE\|+ .*sql\|String.format.*sql" *.java
```

6. 对每个 SQL 语句检查：
   - 是否使用参数化查询（`?` 占位符）？
   - 是否存在字符串拼接构建 SQL？
   - `ORDER BY`、`LIMIT` 是否可被用户控制？

7. 检查用户输入在 Redis 中的使用：
   - Key 是否可被用户注入特殊字符？
   - 是否有 `keys *` 等危险操作？

### 3. 敏感信息暴露 (A02:2021 - Cryptographic Failures)

// turbo
8. 搜索所有硬编码密码/密钥：
```
cd /d e:\desktop\crypto && findstr /s /n /i "password\|secret\|apikey\|api_key\|token\|credential" *.java *.yml *.properties *.env 2>nul
```

9. 检查日志输出：
   - 搜索 `log.info` / `log.debug` 中是否打印了密码、Token、个人信息
   - 异常信息是否泄露数据库表结构或内部路径

10. 检查 API 响应：
    - 错误响应是否暴露了堆栈跟踪？
    - 是否返回了不必要的内部 ID 或字段？

### 4. 依赖安全 (A06:2021 - Vulnerable Components)

// turbo
11. 检查 Maven 依赖版本：
```
cd /d e:\desktop\crypto && type pom.xml | findstr "<version>"
```

12. 关注这些常见有漏洞的依赖：
    - fastjson2（版本是否 ≥2.0.40？）
    - Spring Boot（版本是否有已知 CVE？）
    - Log4j2（是否已完全移除 log4j 1.x？）

### 5. CORS / CSRF 配置

13. 检查 CORS 配置：
    - 是否允许 `*` 源？（生产环境不应允许）
    - Credentials 是否与通配符源同时启用？

14. 检查 CSRF 保护：
    - 是否全局禁用？如果是，是否有补偿措施（如 JWT Bearer）？

## 输出格式

```markdown
## 安全审计报告 - [日期]

### 审计摘要
- 高风险: X 个
- 中风险: X 个
- 低风险: X 个

### 发现列表
| # | 风险等级 | OWASP分类 | 发现 | 文件位置 | 修复建议 |
|---|---|---|---|---|---|
| 1 | 高 | A01 | ... | ... | ... |
```
