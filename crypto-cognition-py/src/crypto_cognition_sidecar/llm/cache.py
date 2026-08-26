"""LLM 响应缓存。

后端支持 Redis 与 DiskCache 两种；默认 Redis，单机或测试时降级 DiskCache。
Key = SHA256(purpose | prompt | system_prompt | model_hint | temperature | max_tokens)
"""

from __future__ import annotations

import hashlib
import json
import logging

import redis.asyncio as redis_aio
from diskcache import Cache as DiskCache

from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.llm.schemas import LlmRequest, LlmResponse

logger = logging.getLogger("crypto_cognition_sidecar.llm.cache")


def compute_cache_key(req: LlmRequest, model_hint: str = "") -> str:
    """计算缓存 key（确定性 hash）。"""
    if req.cache_key_override:
        return req.cache_key_override
    payload = {
        "purpose": req.purpose.value,
        "prompt": req.prompt,
        "system": req.system_prompt or "",
        # messages/tools 必须进 key：工具调用场景里 prompt 恒为空，仅靠 prompt 会让不同步骤
        # 撞同一 key 而错误命中缓存。messages 逐步增长，天然区分每一步。
        "messages": req.messages or "",
        # 工具 schema 和描述属于模型上下文；必须对完整定义取 hash，避免 schema/权限
        # 变更后误复用仅因工具名称相同而产生的旧响应。
        "tools": req.tools or [],
        "tool_choice": req.tool_choice or "",
        "model_hint": model_hint,
        "temperature": round(req.temperature, 3),
        "max_tokens": req.max_tokens,
        "response_format": req.response_format or "",
    }
    canonical = json.dumps(payload, sort_keys=True, ensure_ascii=False)
    return "cog:py:lcache:" + hashlib.sha256(canonical.encode("utf-8")).hexdigest()[:32]


class ResponseCache:
    """LLM 响应缓存抽象层"""

    def __init__(self) -> None:
        s = get_settings()
        self._settings = s
        self._redis: redis_aio.Redis | None = None
        self._disk: DiskCache | None = None
        self._backend = s.cache.cache_backend

    async def _r(self) -> redis_aio.Redis | None:
        if self._backend != "redis":
            return None
        if self._redis is None:
            try:
                self._redis = redis_aio.from_url(self._settings.redis.url, decode_responses=True)
                await self._redis.ping()
            except Exception as e:
                logger.warning("Redis cache unavailable, fallback to disk: %s", e)
                self._backend = "disk"
                self._redis = None
        return self._redis

    def _d(self) -> DiskCache:
        if self._disk is None:
            self._disk = DiskCache(self._settings.cache.disk_cache_path)
        return self._disk

    async def get(self, key: str) -> LlmResponse | None:
        try:
            if self._backend == "redis":
                r = await self._r()
                if r:
                    raw = await r.get(key)
                    if raw:
                        return LlmResponse.model_validate_json(raw)
            else:
                raw = self._d().get(key)
                if raw:
                    return LlmResponse.model_validate_json(raw)
        except Exception as e:
            logger.debug("Cache get failed (non-fatal): %s", e)
        return None

    async def put(self, key: str, value: LlmResponse, ttl_seconds: int | None = None) -> None:
        ttl = ttl_seconds or self._settings.cache.cache_ttl_seconds
        try:
            payload = value.model_dump_json()
            if self._backend == "redis":
                r = await self._r()
                if r:
                    await r.setex(key, ttl, payload)
                    return
            self._d().set(key, payload, expire=ttl)
        except Exception as e:
            logger.debug("Cache put failed (non-fatal): %s", e)

    async def close(self) -> None:
        if self._redis is not None:
            await self._redis.aclose()
            self._redis = None
        if self._disk is not None:
            self._disk.close()
            self._disk = None


_singleton: ResponseCache | None = None


def get_response_cache() -> ResponseCache:
    global _singleton
    if _singleton is None:
        _singleton = ResponseCache()
    return _singleton
