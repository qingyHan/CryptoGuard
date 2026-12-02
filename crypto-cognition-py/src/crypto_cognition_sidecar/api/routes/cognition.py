"""提供 Why、CEP、诊断与报告类认知路由。"""

from __future__ import annotations

import logging

from fastapi import APIRouter, HTTPException, status

from crypto_cognition_sidecar.api.contracts import (
    CepCompileRequest,
    CepCompileResponse,
    DqDiagnoseRequest,
    DqDiagnoseResponse,
    MonthlyReviewRequest,
    MonthlyReviewResponse,
    OpsDiagnoseRequest,
    OpsDiagnoseResponse,
    ReportAggregateRequest,
    ReportAggregateResponse,
    WhyRequest,
    WhyResponse,
)
from crypto_cognition_sidecar.cep import CepRuleCompiler
from crypto_cognition_sidecar.cep.compiler import CepCompilerUnavailableError
from crypto_cognition_sidecar.diagnostics import DataQualityDiagnoser, OperationsDiagnoser
from crypto_cognition_sidecar.reporting import MonthlyReviewer, ReportAggregator
from crypto_cognition_sidecar.why_engine.why_service import get_why_engine_service

logger = logging.getLogger(__name__)
router = APIRouter(prefix="/api/cognition", tags=["cognition"])

# 这些服务无请求级可变状态，进程内复用即可。
_why_service = get_why_engine_service()
_cep_compiler = CepRuleCompiler()
_monthly_reviewer = MonthlyReviewer()
_report_aggregator = ReportAggregator()
_dq_diagnoser = DataQualityDiagnoser()
_operations_diagnoser = OperationsDiagnoser()


@router.post("/why/analyze", response_model=WhyResponse)
async def analyze_why(request: WhyRequest) -> WhyResponse:
    return await _why_service.analyze(request)


@router.post("/cep/compile", response_model=CepCompileResponse)
async def compile_cep(request: CepCompileRequest) -> CepCompileResponse:
    try:
        compiled = await _cep_compiler.compile(
            natural_language=request.natural_language,
            default_symbol=request.default_symbol,
        )
        return CepCompileResponse(compiled_rule_json=compiled)
    except ValueError as e:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST, detail="cep_rule_invalid"
        ) from e
    except CepCompilerUnavailableError as e:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail="cep_compiler_unavailable"
        ) from e


@router.post("/review/monthly", response_model=MonthlyReviewResponse)
async def generate_monthly_review(request: MonthlyReviewRequest) -> MonthlyReviewResponse:
    report_md = await _monthly_reviewer.generate_review(
        user_id=request.user_id,
        year=request.year,
        month=request.month,
        feedback_metric_status=request.feedback_metric_status,
        feedback_sample_count=request.feedback_sample_count,
        recommendation_acceptance_rate=request.recommendation_acceptance_rate,
        decision_history_json=request.decision_history_json,
    )
    return MonthlyReviewResponse(report_markdown=report_md)


@router.post("/report/aggregate", response_model=ReportAggregateResponse)
async def aggregate_report(request: ReportAggregateRequest) -> ReportAggregateResponse:
    """把 Java 构建的 Why 证据聚合为叙事报告契约。"""
    result = await _report_aggregator.aggregate(
        report_type=request.report_type,
        analyses=request.analyses,
        severity_distribution_json=request.severity_distribution_json,
        window_start=request.window_start,
        window_end=request.window_end,
        truncated=request.truncated,
    )
    return ReportAggregateResponse.model_validate(result)


@router.post("/dq/diagnose", response_model=DqDiagnoseResponse)
async def diagnose_data_quality(request: DqDiagnoseRequest) -> DqDiagnoseResponse:
    return await _dq_diagnoser.diagnose(request)


@router.post("/ops/diagnose", response_model=OpsDiagnoseResponse)
async def diagnose_operations(request: OpsDiagnoseRequest) -> OpsDiagnoseResponse:
    return await _operations_diagnoser.diagnose(request)
