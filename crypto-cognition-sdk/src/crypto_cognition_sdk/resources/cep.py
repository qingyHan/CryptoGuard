"""提供 CEP 编译与确定性近似评估资源。"""

from typing import Any

from crypto_cognition_sdk.resources.base import ApiResource


class CepResource(ApiResource):
    async def compile(self, rule: str, symbol: str | None = None) -> str:
        data = await self._data(
            "POST",
            "/api/cognition/cep/compile",
            json_body={"rule": rule, "symbol": symbol},
        )
        return str(data)

    async def dry_run(self, compiled_rule_json: str) -> dict[str, Any]:
        data = await self._data(
            "POST",
            "/api/cognition/cep/dryrun",
            json_body={"compiledRuleJson": compiled_rule_json},
        )
        return dict(data)
