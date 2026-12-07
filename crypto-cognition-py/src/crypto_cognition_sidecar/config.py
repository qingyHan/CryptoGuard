"""
Crypto Cognition Python Sidecar - 集中化配置层
============================================
所有环境变量通过 pydantic-settings 统一管理，并提供分组访问。
"""

from __future__ import annotations

import os
import re
from functools import lru_cache
from typing import Literal
from urllib.parse import quote

from pydantic import AliasChoices, Field, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

from crypto_cognition_sidecar.request_budget import MAX_TIMEOUT_MS


class ServiceSettings(BaseSettings):
    """服务级别配置"""

    host: str = "0.0.0.0"
    port: int = 8090
    # Sidecar 使用单进程，避免 Windows selector loop、会话池和 LangGraph
    # 检查点在多 worker 下各自初始化后互相覆盖。完成容量实测后才允许显式扩容。
    workers: int = Field(default=1, ge=1, le=8)
    log_level: str = "info"
    cognition_py_timeout_ms: int = Field(default=60_000, ge=1, le=MAX_TIMEOUT_MS)
    cognition_chat_turn_timeout_ms: int = Field(default=105_000, ge=1, le=MAX_TIMEOUT_MS)
    env: Literal["dev", "test", "prod"] = Field(
        default="dev",
        validation_alias=AliasChoices("COGNITION_ENV", "SERVICE_ENV", "ENV"),
    )

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class LlmSettings(BaseSettings):
    """LLM 调用相关"""

    primary_base_url: str = Field(
        default="",
        validation_alias=AliasChoices(
            "COGNITION_LLM_PRIMARY_BASE_URL", "LLM_PRIMARY_BASE_URL", "OPENAI_BASE_URL"
        ),
    )
    primary_model: str = Field(
        default="",
        validation_alias=AliasChoices(
            "COGNITION_LLM_PRIMARY_MODEL", "LLM_PRIMARY_MODEL", "OPENAI_MODEL"
        ),
    )
    primary_api_key: str = Field(
        default="",
        validation_alias=AliasChoices(
            "COGNITION_LLM_PRIMARY_KEY", "LLM_PRIMARY_API_KEY", "OPENAI_API_KEY"
        ),
    )

    secondary_base_url: str = Field(
        default="",
        validation_alias=AliasChoices("COGNITION_LLM_SECONDARY_BASE_URL", "LLM_SECONDARY_BASE_URL"),
    )
    secondary_model: str = Field(
        default="",
        validation_alias=AliasChoices("COGNITION_LLM_SECONDARY_MODEL", "LLM_SECONDARY_MODEL"),
    )
    secondary_api_key: str = Field(
        default="",
        validation_alias=AliasChoices("COGNITION_LLM_SECONDARY_KEY", "LLM_SECONDARY_API_KEY"),
    )

    llm_timeout_seconds: int = Field(default=30, ge=1, le=300)
    llm_max_retries: int = Field(default=2, ge=0, le=10)

    # 成本核算价目（美元 / 每百万 token）。留 0 表示"未计价"：
    # 此时 cog_llm_call_log.cost_usd 保持 0 且 status 记为 unpriced，
    # 而不是用一个拍脑袋的估算值冒充真实成本。
    price_input_per_1m_usd: float = Field(
        default=0.0,
        ge=0.0,
        allow_inf_nan=False,
        validation_alias=AliasChoices(
            "COGNITION_LLM_PRICE_INPUT_PER_1M_USD", "LLM_PRICE_INPUT_PER_1M_USD"
        ),
    )
    price_output_per_1m_usd: float = Field(
        default=0.0,
        ge=0.0,
        allow_inf_nan=False,
        validation_alias=AliasChoices(
            "COGNITION_LLM_PRICE_OUTPUT_PER_1M_USD", "LLM_PRICE_OUTPUT_PER_1M_USD"
        ),
    )

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class BudgetSettings(BaseSettings):
    budget_daily_tokens: int = Field(default=5_000_000, ge=1, le=2_000_000_000)
    budget_monthly_tokens: int = Field(default=150_000_000, ge=1, le=10_000_000_000)
    budget_warn_threshold: float = Field(default=0.80, gt=0.0, le=1.0)
    budget_hard_limit: float = Field(default=1.00, gt=0.0, le=1.0)
    budget_slack_webhook_url: str = ""
    budget_fail_open_on_redis_error: bool | None = Field(
        default=None,
        validation_alias=AliasChoices(
            "COGNITION_BUDGET_FAIL_OPEN_ON_REDIS_ERROR",
            "BUDGET_FAIL_OPEN_ON_REDIS_ERROR",
        ),
    )

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class RedisSettings(BaseSettings):
    redis_host: str = "redis"
    redis_port: int = 6379
    redis_password: str = ""
    redis_db: int = 2
    redis_ssl_enabled: bool = False

    @property
    def url(self) -> str:
        auth = f":{quote(self.redis_password, safe='')}@" if self.redis_password else ""
        scheme = "rediss" if self.redis_ssl_enabled else "redis"
        return f"{scheme}://{auth}{self.redis_host}:{self.redis_port}/{self.redis_db}"

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class PostgresSettings(BaseSettings):
    pg_host: str = "postgres"
    pg_port: int = 5432
    pg_database: str = "crypto_analysis"
    pg_user: str = "postgres"
    pg_password: str = ""
    pg_sslmode: Literal["disable", "prefer", "allow", "require", "verify-ca", "verify-full"] = (
        "prefer"
    )
    pg_pool_min: int = Field(default=2, ge=0, le=200)
    pg_pool_max: int = Field(default=10, ge=1, le=200)

    @model_validator(mode="after")
    def validate_pool_bounds(self) -> PostgresSettings:
        if self.pg_pool_min > self.pg_pool_max:
            raise ValueError("PG_POOL_MIN must not exceed PG_POOL_MAX")
        return self

    @property
    def dsn(self) -> str:
        user = quote(self.pg_user, safe="")
        password = quote(self.pg_password, safe="")
        auth = f"{user}:{password}" if self.pg_password else user
        database = quote(self.pg_database, safe="")
        return f"postgresql://{auth}@{self.pg_host}:{self.pg_port}/{database}?sslmode={self.pg_sslmode}"

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class ClickHouseSettings(BaseSettings):
    clickhouse_host: str = "clickhouse"
    clickhouse_port: int = 8123
    clickhouse_user: str = "default"
    clickhouse_password: str = ""
    clickhouse_database: str = "crypto_data"
    clickhouse_secure: bool = False

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class JavaApiSettings(BaseSettings):
    """Java 业务 API 出站调用配置。"""

    java_api_base_url: str = "http://crypto-api:8080"
    java_api_internal_token: str = ""

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class SecuritySettings(BaseSettings):
    """Python sidecar 入站鉴权配置。"""

    internal_token: str = Field(
        default="",
        validation_alias=AliasChoices(
            "COGNITION_PY_INTERNAL_TOKEN",
            "PY_SIDECAR_INTERNAL_TOKEN",
        ),
    )
    internal_token_rotation: str = Field(
        default="",
        validation_alias=AliasChoices(
            "COGNITION_PY_INTERNAL_TOKEN_ROTATION",
            "PY_SIDECAR_INTERNAL_TOKEN_ROTATION",
        ),
    )
    principal_signing_secret: str = Field(
        default="",
        validation_alias=AliasChoices(
            "COGNITION_PRINCIPAL_SIGNING_SECRET",
            "PY_SIDECAR_PRINCIPAL_SIGNING_SECRET",
        ),
    )
    principal_signing_secret_rotation: str = Field(
        default="",
        validation_alias=AliasChoices(
            "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION",
            "PY_SIDECAR_PRINCIPAL_SIGNING_SECRET_ROTATION",
        ),
    )

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class ObservabilitySettings(BaseSettings):
    """当前 sidecar 只暴露 Prometheus 指标（``app/observability/metrics.py`` + ``GET /metrics``）。

    这里曾经还有 langfuse_* 与 otel_* 字段，但 ``app/`` 下从未有过任何 Instrumentor 或
    TracerProvider 初始化代码——链路追踪从未生效。2026-07-26 起按"要么真接线、要么不留配置"
    的原则移除，避免让接手者误以为 tracing 已就绪。若未来要接入 OTel，
    请连同 ``app/`` 内的初始化代码一起加回，``tests/test_no_unwired_observability_config.py`` 会校验两者不脱节。
    """

    prometheus_enabled: bool = True

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class AgentSettings(BaseSettings):
    agent_max_steps: int = Field(default=4, ge=1, le=32)
    agent_token_budget_per_session: int = Field(default=30_000, ge=1, le=200_000)
    # turn 所有权以 PostgreSQL DB time 为准；下限高于 asyncpg command_timeout。
    agent_turn_lease_seconds: int = Field(default=120, ge=120, le=3600)
    # 单工具执行超时(秒)：防止某工具阻塞拖垮整轮调查
    agent_tool_timeout_seconds: float = Field(default=15.0, gt=0.0, le=300.0)
    # 调查上下文仅保留最近 N 步，防止长会话 prompt 膨胀爆 token
    agent_context_window_steps: int = Field(default=4, ge=2, le=32)
    # 已完成且长期未访问的会话自动清理，避免 chat ledger 无限增长。
    agent_session_retention_days: int = Field(default=30, ge=1, le=3650)
    # 生产环境必须显式打开 LangGraph PostgreSQL 检查点；开发环境默认关闭，
    # 避免没有数据库时阻塞 facts-only 本地调试。
    agent_checkpoint_enabled: bool = Field(
        default=False,
        validation_alias=AliasChoices(
            "COGNITION_AGENT_CHECKPOINT_ENABLED", "AGENT_CHECKPOINT_ENABLED"
        ),
    )

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class WhyEngineSettings(BaseSettings):
    why_engine_rank_top_k: int = Field(default=12, ge=1, le=1000)
    why_engine_build_timeout_ms: int = Field(default=800, ge=1, le=60_000)

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class CepSettings(BaseSettings):
    """自然语言省略项的唯一默认所有者；运行时语义边界由 IR 固定。"""

    default_symbol: str = Field(default="BTC-USDT", pattern=r"^[A-Z0-9]{1,20}-[A-Z0-9]{1,20}$")
    default_sequence_window_minutes: int = Field(default=10, ge=1, le=1440)

    model_config = SettingsConfigDict(env_file=".env", env_prefix="COGNITION_CEP_", extra="ignore")


class Settings:
    """聚合配置入口；通过 lru_cache 保证单例。"""

    service: ServiceSettings
    llm: LlmSettings
    budget: BudgetSettings
    redis: RedisSettings
    postgres: PostgresSettings
    clickhouse: ClickHouseSettings
    java_api: JavaApiSettings
    security: SecuritySettings
    observability: ObservabilitySettings
    agent: AgentSettings
    why_engine: WhyEngineSettings
    cep: CepSettings

    SETTINGS_TYPES: tuple[tuple[str, type[BaseSettings]], ...] = (
        ("service", ServiceSettings),
        ("llm", LlmSettings),
        ("budget", BudgetSettings),
        ("redis", RedisSettings),
        ("postgres", PostgresSettings),
        ("clickhouse", ClickHouseSettings),
        ("java_api", JavaApiSettings),
        ("security", SecuritySettings),
        ("observability", ObservabilitySettings),
        ("agent", AgentSettings),
        ("why_engine", WhyEngineSettings),
        ("cep", CepSettings),
    )

    WEAK_PROD_VALUE_PATTERNS = (
        "admin123456",
        "changeme",
        "replace_with",
        "local-placeholder",
        "local-dev-placeholder",
        "local_dev",
        "local-dev",
    )
    TOKEN_WEAK_PROD_VALUE_PATTERNS = WEAK_PROD_VALUE_PATTERNS + (
        "default",
        "test-secret",
        "test_secret",
        "test-token",
        "test_token",
        "example",
    )
    TOKEN_PATTERN = re.compile(r"^[A-Za-z0-9_-]{43,128}$")
    MIN_DISTINCT_TOKEN_CHARACTERS = 12

    def __init__(self, env_file: str | None = ".env") -> None:
        for name, settings_type in self.SETTINGS_TYPES:
            setattr(self, name, settings_type(_env_file=env_file))
        self._validate_prod_runtime()

    @property
    def is_prod(self) -> bool:
        return self.service.env == "prod"

    @property
    def budget_fail_closed(self) -> bool:
        if self.is_prod:
            return True
        explicit = getattr(self.budget, "budget_fail_open_on_redis_error", None)
        if explicit is not None:
            return not bool(explicit)
        return False

    def _validate_required_settings(self) -> dict[str, str]:
        required_settings = {
            "COGNITION_PY_INTERNAL_TOKEN/PY_SIDECAR_INTERNAL_TOKEN": self.security.internal_token,
            "JAVA_API_INTERNAL_TOKEN": self.java_api.java_api_internal_token,
            "COGNITION_PRINCIPAL_SIGNING_SECRET": self.security.principal_signing_secret,
            "COGNITION_LLM_PRIMARY_BASE_URL/LLM_PRIMARY_BASE_URL/OPENAI_BASE_URL": self.llm.primary_base_url,
            "COGNITION_LLM_PRIMARY_MODEL/LLM_PRIMARY_MODEL/OPENAI_MODEL": self.llm.primary_model,
            "COGNITION_LLM_PRIMARY_KEY/LLM_PRIMARY_API_KEY/OPENAI_API_KEY": self.llm.primary_api_key,
        }
        missing = [key for key, value in required_settings.items() if not value.strip()]
        if missing:
            raise RuntimeError(
                "Production cognition sidecar settings missing required env: " + ", ".join(missing)
            )
        weak = [
            key
            for key, value in required_settings.items()
            if any(pattern in value.strip().lower() for pattern in self.WEAK_PROD_VALUE_PATTERNS)
        ]
        if weak:
            raise RuntimeError(
                "Production cognition sidecar settings contain local placeholder values: "
                + ", ".join(weak)
            )
        return required_settings

    def _validate_production_token(self, name: str, value: str) -> str:
        if value != value.strip():
            raise RuntimeError(f"{name} must not contain surrounding whitespace in production")
        token = value
        if not self.TOKEN_PATTERN.fullmatch(token):
            raise RuntimeError(
                f"{name} must contain 43 to 128 unpadded base64url characters in production"
            )
        if any(pattern in token.lower() for pattern in self.TOKEN_WEAK_PROD_VALUE_PATTERNS):
            raise RuntimeError(f"{name} contains a known weak development pattern")
        if len(set(token)) < self.MIN_DISTINCT_TOKEN_CHARACTERS:
            raise RuntimeError(f"{name} must contain at least 12 distinct characters in production")
        return token

    def _validate_internal_tokens(self) -> None:
        inbound_active = self._validate_production_token(
            "COGNITION_PY_INTERNAL_TOKEN/PY_SIDECAR_INTERNAL_TOKEN",
            self.security.internal_token,
        )
        outbound_active = self._validate_production_token(
            "JAVA_API_INTERNAL_TOKEN", self.java_api.java_api_internal_token
        )
        inbound_rotation = self.security.internal_token_rotation
        if inbound_rotation:
            inbound_rotation = self._validate_production_token(
                "COGNITION_PY_INTERNAL_TOKEN_ROTATION", inbound_rotation
            )
            if inbound_rotation == inbound_active:
                raise RuntimeError(
                    "Production sidecar active and rotation ingress tokens must differ"
                )
        if {inbound_active, inbound_rotation} & {outbound_active}:
            raise RuntimeError(
                "Production cognition sidecar directional internal tokens must be distinct"
            )

    def _validate_principal_signing_secret(self) -> None:
        active = self.security.principal_signing_secret
        rotation = self.security.principal_signing_secret_rotation
        values = [("COGNITION_PRINCIPAL_SIGNING_SECRET", active)]
        if rotation:
            values.append(("COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION", rotation))
        for name, value in values:
            if value != value.strip() or not re.fullmatch(r"[A-Za-z0-9_-]{43,128}", value):
                raise RuntimeError(
                    f"{name} must contain 43 to 128 unpadded base64url characters in production"
                )
            if len(set(value)) < self.MIN_DISTINCT_TOKEN_CHARACTERS:
                raise RuntimeError(
                    f"{name} must contain at least 12 distinct characters in production"
                )
        if rotation and rotation == active:
            raise RuntimeError(
                "Production principal signing active and rotation secrets must differ"
            )

    def _validate_prod_runtime(self) -> None:
        if not self.is_prod:
            return
        self._validate_required_settings()
        if self.postgres.pg_sslmode not in {"require", "verify-ca", "verify-full"}:
            raise RuntimeError("Production PostgreSQL connections must use TLS")
        self._validate_internal_tokens()
        self._validate_principal_signing_secret()


@lru_cache(maxsize=1)
def get_settings() -> Settings:
    configured_env_file = os.environ.get("COGNITION_ENV_FILE")
    if configured_env_file is not None:
        if not configured_env_file:
            return Settings(env_file=None)
        env_path = os.path.abspath(os.path.expanduser(configured_env_file))
        if not os.path.isfile(env_path) or not os.access(env_path, os.R_OK):
            raise RuntimeError("configured cognition env file is unavailable")
        return Settings(env_file=env_path)
    return Settings()
