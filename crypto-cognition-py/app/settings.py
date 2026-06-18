"""
Crypto Cognition Python Sidecar - 集中化配置层
============================================
所有环境变量通过 pydantic-settings 统一管理，并提供分组访问。
"""
from __future__ import annotations

from functools import lru_cache
from typing import Literal

from pydantic import AliasChoices, Field
from pydantic_settings import BaseSettings, SettingsConfigDict


class ServiceSettings(BaseSettings):
    """服务级别配置"""
    host: str = "0.0.0.0"
    port: int = 8090
    workers: int = 4
    log_level: str = "info"
    env: Literal["dev", "test", "prod"] = "dev"

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class LlmSettings(BaseSettings):
    """LLM 调用相关"""
    primary_base_url: str = Field(
        default="",
        validation_alias=AliasChoices("COGNITION_LLM_PRIMARY_BASE_URL", "LLM_PRIMARY_BASE_URL", "OPENAI_BASE_URL"),
    )
    primary_model: str = Field(
        default="",
        validation_alias=AliasChoices("COGNITION_LLM_PRIMARY_MODEL", "LLM_PRIMARY_MODEL", "OPENAI_MODEL"),
    )
    primary_api_key: str = Field(
        default="",
        validation_alias=AliasChoices("COGNITION_LLM_PRIMARY_KEY", "LLM_PRIMARY_API_KEY", "OPENAI_API_KEY"),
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

    llm_timeout_seconds: int = 30
    llm_max_retries: int = 2

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class BudgetSettings(BaseSettings):
    budget_daily_tokens: int = 5_000_000
    budget_monthly_tokens: int = 150_000_000
    budget_warn_threshold: float = 0.80
    budget_hard_limit: float = 1.00
    budget_slack_webhook_url: str = ""

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class CacheSettings(BaseSettings):
    cache_ttl_seconds: int = 21600
    cache_backend: Literal["redis", "disk"] = "redis"
    disk_cache_path: str = "/tmp/cognition-cache"

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class RedisSettings(BaseSettings):
    redis_host: str = "redis"
    redis_port: int = 6379
    redis_password: str = ""
    redis_db: int = 2

    @property
    def url(self) -> str:
        auth = f":{self.redis_password}@" if self.redis_password else ""
        return f"redis://{auth}{self.redis_host}:{self.redis_port}/{self.redis_db}"

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class PostgresSettings(BaseSettings):
    pg_host: str = "postgres"
    pg_port: int = 5432
    pg_database: str = "crypto_analysis"
    pg_user: str = "postgres"
    pg_password: str = ""
    pg_pool_min: int = 2
    pg_pool_max: int = 10

    @property
    def dsn(self) -> str:
        auth = f"{self.pg_user}:{self.pg_password}" if self.pg_password else self.pg_user
        return f"postgresql://{auth}@{self.pg_host}:{self.pg_port}/{self.pg_database}"

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class ClickHouseSettings(BaseSettings):
    clickhouse_host: str = "clickhouse"
    clickhouse_port: int = 8123
    clickhouse_user: str = "default"
    clickhouse_password: str = ""
    clickhouse_database: str = "crypto_data"

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class JavaSidecarSettings(BaseSettings):
    """Java 业务系统回调（数据查询型 Tool 用）"""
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
            "JAVA_API_INTERNAL_TOKEN",
        ),
    )

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class ObservabilitySettings(BaseSettings):
    langfuse_enabled: bool = False
    langfuse_public_key: str = ""
    langfuse_secret_key: str = ""
    langfuse_host: str = "https://cloud.langfuse.com"

    otel_enabled: bool = False
    otel_exporter_otlp_endpoint: str = "http://otel-collector:4318"
    otel_service_name: str = "crypto-cognition-py"

    prometheus_enabled: bool = True

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class AgentSettings(BaseSettings):
    agent_max_steps: int = 8
    agent_token_budget_per_session: int = 30000
    # 单工具执行超时(秒)：防止某工具阻塞拖垮整轮 ReAct
    agent_tool_timeout_seconds: float = 15.0
    # ReAct running_context 仅保留最近 N 步，防止长会话 prompt 膨胀爆 token
    agent_context_window_steps: int = 4

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class WhyEngineSettings(BaseSettings):
    why_engine_rank_top_k: int = 12
    why_engine_build_timeout_ms: int = 800

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class FundingSettings(BaseSettings):
    """资金费率/期现基差数据源（Binance USDⓈ-M 期货公开 REST）。"""

    # premiumIndex 给出 markPrice / indexPrice / lastFundingRate / nextFundingTime
    base_url: str = Field(
        default="https://fapi.binance.com",
        validation_alias=AliasChoices("FUNDING_BASE_URL", "COGNITION_FUNDING_BASE_URL"),
    )
    timeout_seconds: float = Field(
        default=6.0,
        validation_alias=AliasChoices("FUNDING_TIMEOUT_SECONDS",),
    )

    model_config = SettingsConfigDict(env_file=".env", env_prefix="", extra="ignore")


class Settings:
    """聚合配置入口；通过 lru_cache 保证单例。"""

    def __init__(self) -> None:
        self.service = ServiceSettings()
        self.llm = LlmSettings()
        self.budget = BudgetSettings()
        self.cache = CacheSettings()
        self.redis = RedisSettings()
        self.postgres = PostgresSettings()
        self.clickhouse = ClickHouseSettings()
        self.java = JavaSidecarSettings()
        self.security = SecuritySettings()
        self.observability = ObservabilitySettings()
        self.agent = AgentSettings()
        self.why_engine = WhyEngineSettings()
        self.funding = FundingSettings()

    @property
    def is_prod(self) -> bool:
        return self.service.env == "prod"


@lru_cache(maxsize=1)
def get_settings() -> Settings:
    return Settings()
