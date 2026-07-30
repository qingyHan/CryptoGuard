"""提供数据质量与运行故障诊断资源。"""

from typing import Any

from crypto_cognition_sdk.contracts import DataQualityDiagnosis, OperationsDiagnosis
from crypto_cognition_sdk.resources.base import ApiResource


class DiagnosticsResource(ApiResource):
    async def diagnose_data_quality(self, **metrics: Any) -> DataQualityDiagnosis:
        data = await self._data("POST", "/api/cognition/diagnose", json_body=metrics)
        return DataQualityDiagnosis.model_validate(data)

    async def diagnose_operations(
        self,
        service_name: str,
        error_message: str,
        stack_trace: str = "",
    ) -> OperationsDiagnosis:
        data = await self._data(
            "POST",
            "/api/cognition/ops/diagnose",
            json_body={
                "serviceName": service_name,
                "errorMessage": error_message,
                "stackTrace": stack_trace,
            },
        )
        return OperationsDiagnosis.model_validate(data)
