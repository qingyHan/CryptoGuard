# Why-Engine 评测体系（Golden Set）

对应 1.3 战略规划 §17 第 2-3 层：Prompt 合约测试 + Golden Set。

## 目录结构

```
promptfoo/
├── promptfooconfig.yaml          # promptfoo CLI 配置（运行真 LLM 对比）
├── golden_set/
│   ├── cases.jsonl               # 200 条合成案例（程序生成，结构化输入）
│   ├── reference/
│   │   └── why_engine_reference.yaml  # 人工金标（叙事骨架），团队补到 100+ 条
│   ├── promptfoo_tests.yaml      # 由 build_promptfoo_tests.py 生成
│   ├── generators/
│   │   ├── case_factory.py       # 案例生成器（8 event × 5 symbol × 5 pattern）
│   │   └── build_promptfoo_tests.py
│   └── last_run_report.json      # 在线评测最近一次结果（git 忽略）
└── README.md
```

## Case Library Recall@5

P2-1 的 Case Library 检索质量评测入口：

```bash
# 离线冒烟：只验证标签和 evaluator 计算链路，不代表真实 pgvector 质量
python promptfoo/evaluate_case_recall.py --backend oracle --k 5

# 真实评测：通过 Java 内部 API 调用生产 Case Library 检索责任方
JAVA_API_BASE_URL=http://localhost:8080 \
JAVA_API_INTERNAL_TOKEN=replace-with-local-token \
python promptfoo/evaluate_case_recall.py --backend java-api --k 5
```

标签文件为 `golden_set/case_recall_labels.jsonl`。当前 50 条初始标签来自 synthetic golden set，已显式标记 `SEMI_AUTOMATED_GOLDEN_SYNTHETIC` / `SYNTHETIC`；它只能验证评测链路，不能替代生产样本验收。

## Golden Set 覆盖对账

P2-5 的 golden set 覆盖率对账入口：

```bash
python promptfoo/golden_set_coverage.py --production-counts /path/to/production-alert-type-counts.json
```

它比较 `golden_set/cases.jsonl` 的 `trigger.event_type` 与生产 `alert_type` 分布并输出缺口列表；生产分布缺失时不得宣称覆盖率达标。

## 三层评测

| 层 | 工具 | 触发 | 通过条件 |
|----|----|----|----|
| L1 数据合规 | `pytest tests/test_golden_set.py` | 每次 PR / CI | 200 案例结构自洽 |
| L2 Prompt 合约（离线） | 同上 | 同上 | 人工 reference skeleton 全过 CitationLinter |
| L3 真 LLM 抽样 | `GOLDEN_RUN_LIVE=1 pytest -k test_live_llm` 或 `promptfoo eval` | Prompt / 模型升级前 | 抽样通过率 ≥ 80%（阶段 1 Exit Gate） |

## 常用命令

```bash
# 1. 重新生成 200 案例（修改了 case_factory.py 之后）
python promptfoo/golden_set/generators/case_factory.py

# 2. 构建 promptfoo 测试文件
python promptfoo/golden_set/generators/build_promptfoo_tests.py

# 3. 离线回归（无需 API key）
pytest tests/test_golden_set.py -v

# 4. 在线抽样评测（需 LLM_PRIMARY_API_KEY）
GOLDEN_RUN_LIVE=1 GOLDEN_SAMPLE_SIZE=30 pytest tests/test_golden_set.py::test_live_llm -v

# 5. promptfoo 双模型对比评测
npx promptfoo eval -c promptfoo/promptfooconfig.yaml
npx promptfoo view  # 浏览器看 diff
```

## 如何补人工金标（每周）

1. 从 `last_run_report.json` 找 LLM 输出"边缘正确 / 错误"的案例
2. 在 `reference/why_engine_reference.yaml` 追加条目（verdict + must_contain_concepts + ideal_skeleton）
3. 跑 `pytest tests/test_golden_set.py::test_reference_skeletons_pass_linter` 自检
4. 提交 PR

## 守约纪律

- Prompt 模板（`src/crypto_cognition_sidecar/why_engine/prompts/*.tmpl`）改动后**必须**先跑 L1+L2，再跑 L3 抽样 ≥ 30 条
- 模型升级（Claude / GPT 主备换）前必须跑 L3 全量并归档报告
- 单条 reference 弃用：把 verdict 改为 `deprecated`，保留历史
