import json
import re
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


def read(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")


def test_alert_presentation_and_filters_cover_backend_types():
    """告警枚举变化必须同步标签与筛选项，跨模块检查由仓库治理测试承担。

    C-15：前端已由 Vue 重建为 React，原断言读取的 useAlertPresentation.js、AlertsManagementCard.vue 已删除；
    同一约束改为断言 React 的结构：筛选类型表 ALERT_TYPES 与后端枚举一致、每个类型都有中文标签、
    筛选器的选项由 ALERT_TYPES 生成。
    """
    backend = read("crypto-common/src/main/java/com/crypto/common/enums/AlertType.java")
    model = read("crypto-frontend/src/domains/alerts/model/alert.ts")
    backend_types = set(re.findall(r'^\s+([A-Z_]+)\("', backend, re.MULTILINE))
    filter_block = model.split("export const ALERT_TYPES = [", 1)[1].split(
        "] as const", 1
    )[0]
    filter_types = set(re.findall(r"'([A-Z_]+)'", filter_block))
    label_block = model.split("const ALERT_TYPE_TEXT", 1)[1].split("\n}\n", 1)[0]
    labelled_types = set(re.findall(r"^\s+([A-Z_]+):", label_block, re.MULTILINE))
    assert filter_types == backend_types
    assert backend_types <= labelled_types
    assert "options={ALERT_TYPES.map(" in read(
        "crypto-frontend/src/pages/alerts/AlertFilters.tsx"
    )


def test_spring_beans_with_test_constructors_declare_the_injection_constructor():
    """多构造器 Bean 必须声明注入构造器，避免 Spring 回退寻找不存在的无参构造器。"""
    java_root = ROOT / "crypto-api-service" / "src" / "main" / "java"
    offenders: list[str] = []
    stereotype = re.compile(
        r"@(Service|Component|Repository|Controller|RestController|Configuration)\b"
    )

    for path in java_root.rglob("*.java"):
        source = path.read_text(encoding="utf-8")
        if not stereotype.search(source):
            continue
        class_match = re.search(r"\bclass\s+(\w+)", source)
        if not class_match:
            continue
        class_name = class_match.group(1)
        constructors = re.findall(
            rf"(?m)^\s*(?:public|protected|private)?\s*{re.escape(class_name)}\s*\(",
            source,
        )
        public_no_arg = re.search(
            rf"(?m)^\s*public\s+{re.escape(class_name)}\s*\(\s*\)", source
        )
        if len(constructors) > 1 and not public_no_arg and "@Autowired" not in source:
            offenders.append(str(path.relative_to(ROOT)))

    assert not offenders, "Spring beans have ambiguous constructors: " + ", ".join(
        offenders
    )


def test_docs_use_semantic_directories_instead_of_phase_diaries():
    phase_docs = sorted(path.name for path in (ROOT / "docs").glob("P[0-9]-*.md"))

    assert not phase_docs
    for path in (
        "docs/README.md",
        "docs/architecture/system-overview.md",
        "docs/development/setup-and-handoff.md",
        "docs/development/ai-codebase-handoff.md",
        "docs/development/standards.md",
        "docs/plans/roadmap.md",
        "docs/plans/implementation-evidence-ledger.md",
        "docs/plans/b10-backtest-paper-trading-design.md",
        "docs/reviews/engineering-review-2026-07-30.md",
    ):
        assert (ROOT / path).is_file(), path


def test_ai_handoff_requires_current_code_reconstruction_and_preserves_safety_boundaries():
    handoff = read("docs/development/ai-codebase-handoff.md")

    for required in (
        "当前源码与可执行契约永远优先于本文",
        "git status --porcelain=v2 --branch",
        "IMPLEMENTED_OFFLINE",
        "RUNTIME_PENDING",
        "Python Sidecar 是 Agent 权威",
        "不自动晋升模型",
        "不切 reader",
        "Test-K8sStageReadiness.ps1",
        "Test-K8sProductionReadiness.ps1",
        "git add -A",
        "document/",
    ):
        assert required in handoff, required

    assert "development/ai-codebase-handoff.md" in read("docs/README.md")
    assert "docs/development/ai-codebase-handoff.md" in read("Readme.md")


def test_implemented_offline_roadmap_items_have_complete_evidence_packages():
    """离线完成声明必须可追溯到设计、验收、扩展审查和真实运行边界。"""
    ledger = read("docs/plans/implementation-evidence-ledger.md")
    required_sections = (
        "范围和非目标",
        "当前事实与研究设计",
        "失败模式、权限与数据/API 合同",
        "RED → 实现 → GREEN",
        "扩展审查",
        "运行时后续",
    )
    packages = ledger.split("\n## ")[1:]
    implemented_packages = [
        package for package in packages if "**状态**：`IMPLEMENTED_OFFLINE" in package
    ]

    assert implemented_packages, (
        "实施证据台账必须至少包含一个 IMPLEMENTED_OFFLINE 实施包"
    )
    for package in implemented_packages:
        title, _, body = package.partition("\n")
        missing = [
            section for section in required_sections if f"**{section}**" not in body
        ]
        assert not missing, f"{title} 缺少实施证据字段: {', '.join(missing)}"
        assert "`RUNTIME_PENDING`" in body, f"{title} 必须明确真实运行边界"


def test_roadmap_and_review_link_to_implementation_evidence_ledger():
    roadmap = read("docs/plans/roadmap.md")
    review = read("docs/reviews/planning-implementation-review-2026-07-30.md")

    assert "implementation-evidence-ledger.md" in roadmap
    assert "implementation-evidence-ledger.md" in review
    assert "b10-backtest-paper-trading-design.md" in read(
        "docs/plans/implementation-evidence-ledger.md"
    )


def test_root_readme_describes_current_runtime_shape():
    readme = read("Readme.md")

    required_terms = [
        "Java API",
        "Python Agent Sidecar",
        "Flink",
        "ClickHouse",
        "Vue3",
    ]
    missing = [term for term in required_terms if term not in readme]

    assert not missing, "Readme.md 必须描述当前运行形态，缺少: " + ", ".join(missing)


def test_legacy_cognition_readme_is_marked_as_historical_adr():
    readme = read("crypto-cognition/README.md")

    assert "历史 ADR" in readme
    assert "crypto-cognition-py" in readme
    assert "当前 Agent/LLM 推理主路径" in readme
    assert "Embedded Cognition Layer" not in readme


def test_cognition_sdk_readme_uses_java_public_api_contract():
    readme = read("crypto-cognition-sdk/README.md")

    unsupported_current_terms = [
        "Multi-Agent",
        "多 Agent",
        "联邦协同",
        "FastAPI v1 路径",
        "v2 等",
    ]
    offenders = [term for term in unsupported_current_terms if term in readme]

    assert not offenders, (
        "SDK README keeps unsupported current architecture terms: "
        + ", ".join(offenders)
    )
    assert "/api/cognition/chat" in readme
    assert "CRYPTO_API_TOKEN" in readme
    assert "X-Internal-Token" not in readme


def test_cognition_py_readme_uses_current_python_primary_scope():
    readme = read("crypto-cognition-py/README.md")

    unsupported_current_terms = [
        "Multi-Agent",
        "多 Agent",
        "联邦协同",
    ]
    offenders = [term for term in unsupported_current_terms if term in readme]

    assert not offenders, (
        "Python sidecar README keeps unsupported current architecture terms: "
        + ", ".join(offenders)
    )
    assert "AI 编排 Sidecar" in readme
    assert "/api/cognition/agent" in readme
    assert "X-Internal-Token" in readme


def test_cognition_py_package_metadata_matches_python_sidecar_scope():
    pyproject = read("crypto-cognition-py/pyproject.toml")

    unsupported_current_terms = ["Multi-Agent"]
    offenders = [term for term in unsupported_current_terms if term in pyproject]

    assert not offenders, (
        "Python sidecar metadata keeps unsupported current architecture terms: "
        + ", ".join(offenders)
    )
    assert "Python AI Sidecar" in pyproject


def test_signal_outcome_schema_exposes_mae_fact_column():
    ddl = read("docker/clickhouse/init/schema-00-layered.sql")
    release_gate = read(
        "crypto-api-service/src/main/java/com/crypto/api/service/ReleaseGateService.java"
    )
    repository = read(
        "crypto-api-service/src/main/java/com/crypto/api/repository/FeatureModelRepository.java"
    )

    assert "max_adverse_excursion_bps Decimal(12, 4)" in ddl
    assert "ALTER TABLE ads_signal_outcome_eval_1m" in ddl
    assert "ADD COLUMN IF NOT EXISTS max_adverse_excursion_bps Decimal(12, 4)" in ddl
    assert '"max_adverse_excursion_bps"' in release_gate
    assert "max_adverse_excursion_bps" in repository


def test_packaged_model_identity_is_canonical_and_not_historical():
    """当前运行身份必须与随包工件一致，历史 stat-v1 只能留在迁移/夹具中。"""
    manifest = json.loads(
        read(
            "crypto-api-service/src/main/resources/models/model_registry_manifest.json"
        )
    )
    signal_model = json.loads(
        read("crypto-api-service/src/main/resources/models/signal_model.json")
    )
    application = read("crypto-api-service/src/main/resources/application.yml")

    assert manifest["modelName"] == "linear-candidate"
    assert manifest["modelVersion"] == signal_model["version"]
    assert "baselineModelName: ${MODEL_BASELINE_NAME:rule-baseline}" in application
    assert "canaryModelName: ${MODEL_CANARY_NAME:linear-candidate}" in application

    for path in (
        ROOT / "crypto-api-service" / "src" / "main" / "java",
        ROOT / "crypto-api-service" / "src" / "main" / "resources",
    ):
        offenders = [
            str(file.relative_to(ROOT))
            for file in path.rglob("*")
            if file.is_file()
            and "stat-v1" in file.read_text(encoding="utf-8", errors="ignore")
        ]
        assert not offenders, (
            "historical stat-v1 identity leaked into runtime sources: "
            + ", ".join(offenders)
        )


def test_alert_and_quality_outputs_are_replay_safe():
    ddl = read("docker/clickhouse/init/schema-00-layered.sql")
    for table, engine in (
        ("ads_dq_event_quarantine", "ReplacingMergeTree(quarantined_at)"),
        ("ads_dq_metrics_1m", "ReplacingMergeTree()"),
        ("ads_source_health_1m", "ReplacingMergeTree()"),
        ("ads_arbitrage_alerts", "ReplacingMergeTree()"),
    ):
        table_start = ddl.index(f"CREATE TABLE IF NOT EXISTS {table}")
        table_end = ddl.index(";", table_start)
        statement = ddl[table_start:table_end]
        assert engine in statement


def test_clickhouse_schema_validator_checks_replay_sensitive_outputs():
    initializer = read(
        "crypto-api-service/src/main/java/com/crypto/api/service/ClickHouseSchemaInitializer.java"
    )
    for table in (
        "ads_dq_event_quarantine",
        "ads_dq_metrics_1m",
        "ads_source_health_1m",
        "ads_arbitrage_alerts",
    ):
        assert f'"{table}"' in initializer


def test_decision_trace_event_read_model_normalizes_existing_kpi_events():
    ddl = read("docker/clickhouse/init/schema-00-layered.sql")
    release_gate = read(
        "crypto-api-service/src/main/java/com/crypto/api/service/ReleaseGateService.java"
    )

    assert "CREATE OR REPLACE VIEW ads_decision_trace_event" in ddl
    assert "cog_kpi_event" in ddl
    assert "UNION ALL" in ddl
    assert "FROM ads_model_signal_1m model_signal" in ddl
    assert "FROM ads_signal_outcome_eval_1m model_outcome" in ddl
    assert "'MODEL_SIGNAL'" in ddl
    assert "'model_signal'" in ddl
    assert "'model_signal_outcome'" in ddl
    assert "'OUTCOME'" in ddl
    assert "'model:'" in ddl
    assert "model_signal.std_symbol" in ddl
    assert "model_signal.timeframe" in ddl
    assert "model_signal.model_name" in ddl
    assert "model_outcome.std_symbol" in ddl
    assert "model_outcome.timeframe" in ddl
    assert "model_outcome.model_name" in ddl
    for event_type in [
        "agent_chat_response",
        "agent_chat_feedback",
        "paper_trading_signal",
        "alert_brief_generated",
        "alert_action",
        "alert_view_duration",
        "evidence_drilldown",
    ]:
        assert event_type in ddl
    for column in [
        "decision_trace_id",
        "decision_source",
        "event_role",
        "decision_trigger_ts_ms",
        "feedback_action",
        "outcome_mode",
        "risk_metric_type",
        "outcome_provenance",
        "advisory_only",
        "account_id",
        "feed_mode",
        "data_source",
        "data_freshness_ms",
        "last_bar_ts_ms",
        "signal",
        "signal_source",
        "strategy_type",
        "timeframe",
        "outcome_return_pct",
        "outcome_max_drawdown_pct",
        "outcome_win_rate_pct",
        "outcome_trade_count",
        "outcome_final_capital",
        "outcome_horizon_minutes",
        "outcome_return_bps",
        "outcome_aligned_return_bps",
        "outcome_max_adverse_excursion_bps",
        "outcome_label",
        "outcome_evaluated_at_ms",
    ]:
        assert column in ddl
        assert f'"{column}"' in release_gate
    assert "JSONExtractString(extra_json, 'decisionTraceId')" in ddl
    assert "JSONExtractString(extra_json, 'traceId')" in ddl
    assert "JSONExtractInt(extra_json, 'decisionTriggerTimestamp')" in ddl
    assert "JSONExtractString(extra_json, 'accountId')" in ddl
    assert "JSONExtractString(extra_json, 'feedMode')" in ddl
    assert "JSONExtractString(extra_json, 'dataSource')" in ddl
    assert "JSONExtractInt(extra_json, 'dataFreshnessMs')" in ddl
    assert "JSONExtractInt(extra_json, 'lastBarTimestamp')" in ddl
    assert "JSONExtractString(extra_json, 'signal')" in ddl
    assert "JSONExtractString(extra_json, 'signalSource')" in ddl
    assert "JSONExtractString(extra_json, 'strategyType')" in ddl
    assert "JSONExtractString(extra_json, 'interval')" in ddl
    assert "JSONExtractFloat(extra_json, 'resultTotalReturnPct')" in ddl
    assert "JSONExtractFloat(extra_json, 'resultMaxDrawdownPct')" in ddl
    assert "JSONExtractFloat(extra_json, 'resultWinRatePct')" in ddl
    assert "JSONExtractInt(extra_json, 'resultTotalTrades')" in ddl
    assert "JSONExtractFloat(extra_json, 'resultFinalCapital')" in ddl
    assert "JSONExtractInt(extra_json, 'outcomeHorizonMinutes')" in ddl
    assert "JSONExtractFloat(extra_json, 'outcomeReturnBps')" in ddl
    assert "JSONExtractFloat(extra_json, 'outcomeAlignedReturnBps')" in ddl
    assert "JSONExtractFloat(extra_json, 'outcomeMaxAdverseExcursionBps')" in ddl
    assert "JSONExtractString(extra_json, 'outcomeLabel')" in ddl
    assert "JSONExtractInt(extra_json, 'outcomeEvaluatedAt')" in ddl
    assert "'FIXED_HORIZON'" in ddl
    assert "'MAX_ADVERSE_EXCURSION'" in ddl
    assert "event_type = 'paper_trading_signal'" in ddl
    assert (
        "event_type IN ('alert_action', 'alert_view_duration', 'evidence_drilldown', 'alert_brief_generated')"
        in ddl
    )
    assert (
        "event_type IN ('agent_chat_response', 'paper_trading_signal', 'alert_brief_generated')"
        in ddl
    )
    assert "JSONExtractBool(extra_json, 'isAdvisoryOnly')" in ddl
    assert "'SYNTHETIC'" in ddl
    assert "AS outcome_provenance" in ddl
    assert "JSONExtractBool(extra_json, 'advisoryOnly')" in ddl
    assert "AS advisory_only" in ddl
    assert "event_type IN ('agent_chat_feedback', 'alert_action')" not in ddl
    assert "event_type = 'alert_action' AND (" in ddl
    assert "JSONExtractString(extra_json, 'verdict') != ''" in ddl
    assert "JSONExtractString(extra_json, 'feedback') != ''" in ddl
    assert '"ads_decision_trace_event"' in release_gate


def test_decision_quality_fact_view_aggregates_trace_events_by_decision_trace_id():
    ddl = read("docker/clickhouse/init/schema-00-layered.sql")
    release_gate = read(
        "crypto-api-service/src/main/java/com/crypto/api/service/ReleaseGateService.java"
    )

    assert "CREATE OR REPLACE VIEW ads_decision_quality_fact" in ddl
    trace_view_index = ddl.index("CREATE OR REPLACE VIEW ads_decision_trace_event")
    fixed_horizon_view_index = ddl.index(
        "CREATE OR REPLACE VIEW ads_paper_trading_fixed_horizon_outcome_1m"
    )
    fact_view_index = ddl.index("CREATE OR REPLACE VIEW ads_decision_quality_fact")
    assert trace_view_index < fixed_horizon_view_index < fact_view_index
    assert "FROM ads_decision_trace_event" in ddl
    assert "SELECT * FROM ads_decision_trace_event" not in ddl
    for expression in [
        "SELECT\n        event_time,\n        event_type,\n        decision_trace_id",
        "outcome_evaluated_at_ms\n    FROM ads_decision_trace_event",
        "'paper_trading_fixed_horizon_outcome' AS event_type",
        "'PAPER_TRADING' AS decision_source",
        "'OUTCOME' AS event_role",
        "FROM ads_paper_trading_fixed_horizon_outcome_1m",
        "toInt64(toUnixTimestamp(evaluated_at) * 1000) AS outcome_evaluated_at_ms",
    ]:
        assert expression in ddl
    assert "GROUP BY decision_trace_id" in ddl
    assert "tuple(event_time, source_decision_trigger_ts_ms)" in ddl
    for expression in [
        "argMaxIf(source_decision_source, tuple(event_time, source_decision_trigger_ts_ms), source_decision_source != '') AS decision_source",
        "argMaxIf(source_symbol, tuple(event_time, source_decision_trigger_ts_ms), source_symbol != '') AS symbol",
        "argMaxIf(source_alert_id, tuple(event_time, source_decision_trigger_ts_ms), source_alert_id != '') AS alert_id",
        "countIf(source_event_role = 'SUGGESTION') AS suggestion_event_count",
        "countIf(source_event_role = 'FEEDBACK') AS feedback_event_count",
        "countIf(source_event_role = 'EVIDENCE_INTERACTION') AS evidence_interaction_count",
        "countIf(source_outcome_mode != '') > 0 AS has_outcome",
        "argMaxIf(source_feedback_action, tuple(event_time, source_decision_trigger_ts_ms), source_feedback_action != '') AS feedback_action",
    ]:
        assert expression in ddl
    for column in [
        "decision_trace_id",
        "decision_source",
        "symbol",
        "alert_id",
        "first_event_time",
        "last_event_time",
        "decision_trigger_ts_ms",
        "suggestion_event_count",
        "feedback_event_count",
        "evidence_interaction_count",
        "has_suggestion",
        "has_feedback",
        "has_evidence_interaction",
        "has_outcome",
        "feedback_action",
        "outcome_mode",
        "risk_metric_type",
        "outcome_provenance",
        "advisory_only",
        "account_id",
        "feed_mode",
        "data_source",
        "data_freshness_ms",
        "last_bar_ts_ms",
        "signal",
        "signal_source",
        "strategy_type",
        "timeframe",
        "outcome_return_pct",
        "outcome_max_drawdown_pct",
        "outcome_win_rate_pct",
        "outcome_trade_count",
        "outcome_final_capital",
        "outcome_horizon_minutes",
        "outcome_return_bps",
        "outcome_aligned_return_bps",
        "outcome_max_adverse_excursion_bps",
        "outcome_label",
        "outcome_evaluated_at_ms",
    ]:
        assert column in ddl
        assert f'"{column}"' in release_gate
    for expression in [
        "argMaxIf(source_outcome_mode, tuple(event_time, source_decision_trigger_ts_ms), source_outcome_mode != '') AS outcome_mode",
        "argMaxIf(source_risk_metric_type, tuple(event_time, source_decision_trigger_ts_ms), source_risk_metric_type != '') AS risk_metric_type",
        "argMaxIf(source_outcome_provenance, tuple(event_time, source_decision_trigger_ts_ms), source_outcome_provenance != '') AS outcome_provenance",
        "countIf(source_event_role = 'SUGGESTION' AND source_advisory_only = 0) = 0 AS advisory_only",
        "argMaxIf(source_account_id, tuple(event_time, source_decision_trigger_ts_ms), source_account_id != '') AS account_id",
        "argMaxIf(source_feed_mode, tuple(event_time, source_decision_trigger_ts_ms), source_feed_mode != '') AS feed_mode",
        "argMaxIf(source_data_source, tuple(event_time, source_decision_trigger_ts_ms), source_data_source != '') AS data_source",
        "argMaxIf(source_data_freshness_ms, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_data_freshness_ms)) AS data_freshness_ms",
        "argMaxIf(source_last_bar_ts_ms, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_last_bar_ts_ms)) AS last_bar_ts_ms",
        "argMaxIf(source_signal, tuple(event_time, source_decision_trigger_ts_ms), source_signal != '') AS signal",
        "argMaxIf(source_signal_source, tuple(event_time, source_decision_trigger_ts_ms), source_signal_source != '') AS signal_source",
        "argMaxIf(source_strategy_type, tuple(event_time, source_decision_trigger_ts_ms), source_strategy_type != '') AS strategy_type",
        "argMaxIf(source_timeframe, tuple(event_time, source_decision_trigger_ts_ms), source_timeframe != '') AS timeframe",
        "argMaxIf(source_outcome_return_pct, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_return_pct)) AS outcome_return_pct",
        "argMaxIf(source_outcome_max_drawdown_pct, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_max_drawdown_pct)) AS outcome_max_drawdown_pct",
        "argMaxIf(source_outcome_win_rate_pct, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_win_rate_pct)) AS outcome_win_rate_pct",
        "argMaxIf(source_outcome_trade_count, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_trade_count)) AS outcome_trade_count",
        "argMaxIf(source_outcome_final_capital, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_final_capital)) AS outcome_final_capital",
        "argMaxIf(source_outcome_horizon_minutes, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_horizon_minutes)) AS outcome_horizon_minutes",
        "argMaxIf(source_outcome_return_bps, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_return_bps)) AS outcome_return_bps",
        "argMaxIf(source_outcome_aligned_return_bps, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_aligned_return_bps)) AS outcome_aligned_return_bps",
        "argMaxIf(source_outcome_max_adverse_excursion_bps, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_max_adverse_excursion_bps)) AS outcome_max_adverse_excursion_bps",
        "argMaxIf(source_outcome_label, tuple(event_time, source_decision_trigger_ts_ms), source_outcome_label != '') AS outcome_label",
        "argMaxIf(source_outcome_evaluated_at_ms, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_evaluated_at_ms)) AS outcome_evaluated_at_ms",
    ]:
        assert expression in ddl
    assert '"ads_decision_quality_fact"' in release_gate


def test_decision_quality_read_models_are_recreated_for_existing_volumes():
    """已有 volume 上的视图定义随 schema 刷新。

    C-12：此前用「先按依赖倒序 DROP VIEW、再 CREATE VIEW IF NOT EXISTS」实现，重启期间视图短暂缺失，原断言
    断言的正是这种先删后建；现改为 CREATE OR REPLACE VIEW 原地替换，同样刷新旧定义且视图不会缺失。
    断言改为：没有 DROP VIEW，四个视图都用 CREATE OR REPLACE，并按依赖顺序创建。
    """
    ddl = read("docker/clickhouse/init/schema-00-layered.sql")

    create_view_order = [
        "ads_decision_trace_event",
        "ads_paper_trading_fixed_horizon_outcome_1m",
        "ads_decision_quality_fact",
        "ads_decision_quality_horizon_fact",
    ]

    for view in create_view_order:
        assert f"DROP VIEW IF EXISTS {view}" not in ddl
        assert f"CREATE VIEW IF NOT EXISTS {view}" not in ddl
        assert f"CREATE OR REPLACE VIEW {view} AS" in ddl
    create_indexes = [
        ddl.index(f"CREATE OR REPLACE VIEW {view}") for view in create_view_order
    ]
    assert create_indexes == sorted(create_indexes)


def test_decision_quality_horizon_fact_preserves_each_outcome_window():
    ddl = read("docker/clickhouse/init/schema-00-layered.sql")
    release_gate = read(
        "crypto-api-service/src/main/java/com/crypto/api/service/ReleaseGateService.java"
    )

    assert "CREATE OR REPLACE VIEW ads_decision_quality_horizon_fact" in ddl
    horizon_view = ddl[
        ddl.index("CREATE OR REPLACE VIEW ads_decision_quality_horizon_fact") :
    ]
    assert "FROM ads_decision_quality_fact base" in horizon_view
    assert "FROM ads_decision_trace_event" in horizon_view
    assert "FROM ads_paper_trading_fixed_horizon_outcome_1m" in horizon_view
    assert "GROUP BY decision_trace_id, source_outcome_horizon_minutes" in horizon_view
    assert "outcome.decision_trace_id = base.decision_trace_id" in horizon_view
    assert "WHERE base.has_suggestion" in horizon_view
    assert '"ads_decision_quality_horizon_fact"' in release_gate
    for column in [
        "decision_trace_id",
        "decision_source",
        "symbol",
        "decision_trigger_ts_ms",
        "account_id",
        "feed_mode",
        "signal",
        "signal_source",
        "strategy_type",
        "timeframe",
        "outcome_horizon_minutes",
        "outcome_return_bps",
        "outcome_aligned_return_bps",
        "outcome_max_adverse_excursion_bps",
        "outcome_label",
        "outcome_mode",
        "risk_metric_type",
        "outcome_provenance",
        "outcome_evaluated_at_ms",
    ]:
        assert column in horizon_view
        assert f'"{column}"' in release_gate


def test_cross_module_redis_market_and_health_keys_use_common_contract():
    redis_keys = read(
        "crypto-common/src/main/java/com/crypto/common/constants/RedisKeys.java"
    )
    assert "buildMarketSourceStateKey" in redis_keys
    assert "buildMarketFusedPriceKey" in redis_keys
    assert "buildSourceLastSeenKey" in redis_keys
    assert 'DQ_AVG_SCORE = "monitor:dq:avg_score"' in redis_keys

    forbidden_literals = [
        '"market:source:',
        '"market:price:fused:',
        '"market:fused:',
        '"market:dq:',
        '"monitor:source:last_seen:',
        '"monitor:source:health:global"',
        '"monitor:source:coverage:global"',
        '"monitor:dq:avg_score"',
        '"monitor:dq:missing_rate"',
        '"monitor:dq:outlier_rate"',
        '"monitor:dq:total"',
        '"monitor:dq:outliers"',
        '"monitor:kafka:messages_received"',
        '"monitor:kafka:messages_per_second"',
        '"monitor:kafka:last_message_time"',
        '"monitor:kafka:topic:',
        '"monitor:flink:records_processed"',
        '"monitor:flink:subtask:',
        '"monitor:clickhouse:records_written"',
        '"monitor:clickhouse:subtask:',
        '"monitor:throughput:subtask:',
        '"okx:ticker:',
        '"strategy:cooldown:',
        '"monitor:model:gate:current:',
        '"monitor:model:gate:audit"',
    ]
    source_roots = [
        ROOT / "crypto-api-service" / "src" / "main" / "java",
        ROOT / "crypto-collector" / "src" / "main" / "java",
        ROOT / "crypto-cognition" / "src" / "main" / "java",
        ROOT / "crypto-flink-jobs" / "src" / "main" / "java",
    ]
    violations = []
    for source_root in source_roots:
        for source_file in source_root.rglob("*.java"):
            text = source_file.read_text(encoding="utf-8")
            for literal in forbidden_literals:
                if literal in text:
                    violations.append(f"{source_file.relative_to(ROOT)}: {literal}")
    assert not violations, "跨模块 Redis key 不得在生产代码中硬编码:\n" + "\n".join(
        violations
    )


def test_cross_module_redis_market_values_use_explicit_string_contract():
    # 仅约束 Redis 客户端与写入所有权；载荷数值和 Lua 原子性由生产类行为测试验证。
    trade_processor = read(
        "crypto-collector/src/main/java/com/crypto/collector/service/TradeEventProcessor.java"
    )
    source_writer = read(
        "crypto-collector/src/main/java/com/crypto/collector/service/SourceMarketStateWriter.java"
    )
    fusion_engine = read(
        "crypto-collector/src/main/java/com/crypto/collector/service/FusionPriceEngine.java"
    )
    collector_dq = read(
        "crypto-collector/src/main/java/com/crypto/collector/service/DqMetricsService.java"
    )
    api_market = read(
        "crypto-api-service/src/main/java/com/crypto/api/service/impl/MarketDataServiceImpl.java"
    )
    api_dq = read(
        "crypto-api-service/src/main/java/com/crypto/api/service/DqMetricsScheduler.java"
    )

    for producer in [source_writer, fusion_engine, collector_dq]:
        assert "StringRedisTemplate" in producer
        assert "RedisTemplate<String, Object>" not in producer

    assert "SourceMarketStateWriter" in trade_processor
    assert "RedisTemplate" not in trade_processor
    assert "JsonUtil.toJson(" in source_writer
    assert "JsonUtil.fromJsonToMap(raw)" in fusion_engine
    assert "JsonUtil.toJson(" in fusion_engine
    assert "StringRedisTemplate stringRedisTemplate" in api_market
    assert "stringRedisTemplate.opsForValue().get(" in api_market
    assert "StringRedisTemplate" in api_dq

    collector_service = read(
        "crypto-collector/src/main/java/com/crypto/collector/service/DataCollectorService.java"
    )
    collector_monitor = read(
        "crypto-collector/src/main/java/com/crypto/collector/service/CollectorMonitorDaemon.java"
    )
    flink_monitor = read(
        "crypto-api-service/src/main/java/com/crypto/api/service/FlinkMonitorService.java"
    )
    assert "RedisTemplate<String, Object>" not in collector_service
    assert "RedisTemplate<String, Object>" not in collector_monitor
    assert "StringRedisTemplate" in collector_service
    assert "StringRedisTemplate" in collector_monitor
    assert "RedisScanSupport.scanValues" in flink_monitor
    assert 'FLINK_SUBTASK_MONITOR_PREFIX + "*:last_update"' in flink_monitor

    source_roots = [
        ROOT / "crypto-api-service" / "src" / "main" / "java",
        ROOT / "crypto-collector" / "src" / "main" / "java",
        ROOT / "crypto-cognition" / "src" / "main" / "java",
        ROOT / "crypto-flink-jobs" / "src" / "main" / "java",
    ]
    object_template_violations = []
    for source_root in source_roots:
        for source_file in source_root.rglob("*.java"):
            text = source_file.read_text(encoding="utf-8")
            if (
                "RedisTemplate<String, Object>" in text
                or "GenericJackson2JsonRedisSerializer" in text
            ):
                object_template_violations.append(str(source_file.relative_to(ROOT)))
    assert not object_template_violations, (
        "生产代码不得恢复带 Java 类型元数据的 Redis 对象模板:\n"
        + "\n".join(object_template_violations)
    )


def test_decision_quality_fact_avoids_clickhouse_aggregate_alias_collision():
    ddl = read("docker/clickhouse/init/schema-00-layered.sql")

    assert "decision_trigger_ts_ms AS source_decision_trigger_ts_ms" in ddl
    assert "min(source_decision_trigger_ts_ms) AS decision_trigger_ts_ms" in ddl
    assert "tuple(event_time, source_decision_trigger_ts_ms)" in ddl
    assert (
        "tuple(event_time, decision_trigger_ts_ms)"
        not in ddl[ddl.index("CREATE OR REPLACE VIEW ads_decision_quality_fact") :]
    )


def test_paper_trading_fixed_horizon_outcome_view_replays_one_minute_klines():
    ddl = read("docker/clickhouse/init/schema-00-layered.sql")
    release_gate = read(
        "crypto-api-service/src/main/java/com/crypto/api/service/ReleaseGateService.java"
    )

    assert "CREATE OR REPLACE VIEW ads_paper_trading_fixed_horizon_outcome_1m" in ddl
    assert "FROM ads_decision_trace_event" in ddl
    assert "INNER JOIN dws_kline_1m entry" in ddl
    assert "INNER JOIN dws_kline_1m exit" in ddl
    assert "entry.open_time = toDateTime(intDiv(signal.last_bar_ts_ms, 1000))" in ddl
    assert "exit.open_time = entry.open_time + INTERVAL 1 MINUTE" in ddl
    assert "signal.feed_mode = 'REALTIME'" in ddl
    assert "signal.data_source = 'REALTIME_KLINE'" in ddl
    assert "modulo(signal.last_bar_ts_ms, 60000) = 0" in ddl
    assert "now64(3) AS evaluated_at" not in ddl
    assert "base.exit_time + INTERVAL 1 MINUTE AS evaluated_at" in ddl
    assert "signal.decision_source = 'PAPER_TRADING'" in ddl
    assert "signal.event_role = 'SUGGESTION'" in ddl
    assert "'FIXED_HORIZON'" in ddl
    assert "'MAX_ADVERSE_EXCURSION'" in ddl
    assert "'DERIVED'" in ddl
    assert "multiIf(\n        base.signal = 'BUY'" in ddl
    assert "base.signal = 'SELL'" in ddl
    assert "base.signal = 'HOLD'" in ddl
    for column in [
        "decision_trace_id",
        "symbol",
        "account_id",
        "feed_mode",
        "signal",
        "signal_source",
        "strategy_type",
        "timeframe",
        "horizon_minutes",
        "decision_trigger_ts_ms",
        "entry_time",
        "exit_time",
        "entry_price",
        "exit_price",
        "return_bps",
        "aligned_return_bps",
        "max_adverse_excursion_bps",
        "outcome_label",
        "outcome_mode",
        "risk_metric_type",
        "outcome_provenance",
        "evaluated_at",
    ]:
        assert column in ddl
        assert f'"{column}"' in release_gate
    assert '"ads_paper_trading_fixed_horizon_outcome_1m"' in release_gate


def test_latency_sensitive_kline_and_feature_sinks_do_not_wait_for_checkpoint_flush():
    dws_sink = read(
        "crypto-flink-jobs/src/main/java/com/crypto/flink/sink/DwsKlineClickHouseSink.java"
    )
    feature_sink = read(
        "crypto-flink-jobs/src/main/java/com/crypto/flink/sink/FeatureSnapshotClickHouseSink.java"
    )

    for sink in (dws_sink, feature_sink):
        assert "BATCH_SIZE = 100" in sink
        assert "FLUSH_INTERVAL_MS = 1000L" in sink
        assert "context.getProcessingTimeService()" in sink
        assert "processingTimeService, FLUSH_INTERVAL_MS" in sink

    writer = read(
        "crypto-flink-jobs/src/main/java/com/crypto/flink/sink/AbstractClickHouseSinkWriter.java"
    )
    assert "registerTimer" in writer
    assert "registerNextFlushTimer" in writer
