---
name: full-review
description: 对 Crypto 项目进行全量 8 维度代码评审，输出结构化评审报告
---

# 全量代码评审 Skill

## 目标
对整个 Crypto 项目进行系统化的全面代码评审，覆盖 8 个维度，输出包含严重程度分级的评审报告。

## 评审维度

| # | 维度 | 核心审查点 | 合格标准 |
|---|---|---|---|
| 1 | **架构设计** | Controller/Service/Repository 分层、类大小、耦合度 | 无 Controller 含业务逻辑；单文件 ≤500 行 |
| 2 | **安全合规** | 认证授权、敏感信息、注入风险、CORS/CSRF | 无硬编码密码；全接口权限覆盖 |
| 3 | **代码质量** | 异常处理、命名、重复度、魔术数字 | 异常处理器 ≥5 种异常类型；重复率 <20% |
| 4 | **性能效率** | N+1 查询、内存泄漏、缓存策略、并发安全 | 无循环内 DB 调用；集合有边界限制 |
| 5 | **数据正确性** | 金融计算精度、公式正确性、边界条件 | 统一 BigDecimal；Sharpe 等指标年化 |
| 6 | **可测试性** | 覆盖率、核心逻辑可 mock 性 | 测试文件数/源文件数 ≥30% |
| 7 | **运维部署** | Docker 配置、健康检查、日志、监控 | 无明文密码；全服务有 healthcheck |
| 8 | **前端工程** | 组件粒度、状态管理、错误处理 | 单组件 ≤500 行；API 错误统一处理 |

## 执行步骤

### Step 1: 后端扫描

// turbo
1. 运行命令获取项目代码统计：
```
find e:\desktop\crypto -name "*.java" -not -path "*/target/*" | head -200
```

2. 扫描所有 Service 文件（重点关注行数 >500 的文件）：
   - 查看每个 Service 的 outline（方法列表和行数）
   - 检查是否存在代码重复模式

3. 扫描所有 Controller 文件：
   - 检查 Controller 中是否包含 SQL 拼接、业务计算等应下沉的逻辑
   - 检查方法参数校验是否完整

4. 扫描安全配置：
   - 检查 `SecurityConfig.java` 的 URL 权限配置
   - 搜索所有硬编码的密码/密钥：`grep -rn "password\|secret\|token\|key" --include="*.java" --include="*.yml" --include="*.properties"`
   - 检查 `GlobalExceptionHandler.java` 异常类型覆盖

5. 检查数据正确性：
   - 搜索 `double` 类型用于金融计算的位置：`grep -rn "double.*price\|double.*amount\|double.*fee" --include="*.java"`
   - 检查所有 `divide` 调用是否指定了 RoundingMode

### Step 2: 前端扫描

6. 扫描所有 Vue 文件：
   - 检查文件行数（>500 行需报告）
   - 检查 API 调用的 error 处理是否统一
   - 检查是否有未处理的 Promise rejection

### Step 3: 数据与部署层扫描

7. 检查 Docker 配置：
   - `docker-compose.yml` 中敏感信息
   - 健康检查配置完整性
   - 日志轮转配置

8. 检查测试覆盖：
   - 统计测试文件数量 vs 源文件数量
   - 列出缺少测试的核心 Service/Controller

### Step 4: 输出报告

9. 按以下格式输出评审报告：

```markdown
# 评审报告 - [日期]

## 问题优先级汇总
| 级别 | 编号 | 问题 | 文件 |
|---|---|---|---|
| 🔴 | ARCH-01 | ... | ... |

## 详细发现
### [编号] 问题标题
- **严重程度**: 🔴致命 / 🟡重要 / 🟢建议
- **文件**: 路径#行号
- **问题**: 代码片段
- **影响**: 不修复的后果
- **建议**: 具体修复方案

## 修复优先级
### 第一波（立即）
### 第二波（本周）
### 第三波（持续）
```

## 严重程度判定规则

| 条件 | 严重级别 |
|---|---|
| Controller 包含 SQL / 业务逻辑 | 🔴 致命 |
| 硬编码密码或密钥 | 🔴 致命 |
| 测试覆盖率 <15% | 🔴 致命 |
| 异常被静默吞没 | 🟡 重要 |
| 金融计算使用 double | 🟡 重要 |
| 单文件 >800 行 | 🟡 重要 |
| normalizeSymbol 等工具方法重复 | 🟡 重要 |
| 缺少 Javadoc | 🟢 建议 |
| 命名不规范 | 🟢 建议 |

## 已知问题基线（上次评审 2026-02-24）

以下问题在上次评审中已发现，本次评审应检查是否已修复：
- ARCH-01: BacktestV2Controller 业务逻辑过重 (737行)
- ARCH-02: BacktestService 代码重复 (903行)
- SEC-01: docker-compose.yml 明文密码
- TEST-01: 测试覆盖率 9.4%
- DATA-01: Sharpe 比率未年化
- DATA-02: 年化收益率硬编码假设
