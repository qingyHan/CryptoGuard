"""读取与事件关联的 Java 事实包。

这个工具只读取已经存在的事件事实，不构造图结构，也不把“存在一个事件”
误标成因果关系。因果或解释关系必须由后续证据验证器根据返回的事实字段建立。
"""

from __future__ import annotations

from typing import Any

from crypto_cognition_sidecar.agent.tools.base import AbstractTool, ToolSchema
from crypto_cognition_sidecar.integrations.java_api import get_java_client


class GetEventEvidenceTool(AbstractTool):
    def schema(self) -> ToolSchema:
        return ToolSchema(
            name="get_event_evidence",
            description="读取指定事件的只读事实包，不推断因果关系。",
            input_schema={
                "type": "object",
                "properties": {
                    "event_id": {
                        "type": "string",
                        "minLength": 1,
                        "maxLength": 128,
                        "pattern": "[A-Za-z0-9][A-Za-z0-9._:-]*",
                    }
                },
                "required": ["event_id"],
                "additionalProperties": False,
            },
            output_schema={
                "type": "object",
                "properties": {
                    "available": {"type": "boolean"},
                    "event_id": {"type": "string"},
                    "event": {"type": "object"},
                    "source": {"type": "string"},
                    "provenance": {"type": "string"},
                    "error": {"type": "string"},
                },
                "required": ["available"],
                "additionalProperties": False,
            },
            cost_tokens_estimate=0,
            latency_p95_ms=800,
        )

    async def invoke(self, args: dict[str, Any]) -> Any:
        event_id = args["event_id"]
        alert = await get_java_client().get_alert_by_id(event_id)
        if not alert:
            return {"available": False, "error": "event_not_found", "event_id": event_id}
        return {
            "available": True,
            "event": alert,
            "source": "java-alert-facts",
            # 告警记录是 Java 持久化的规则/模型产物，不是交易所原始观测；
            # 证据契约必须保留这一语义边界。
            "provenance": "DERIVED",
        }
