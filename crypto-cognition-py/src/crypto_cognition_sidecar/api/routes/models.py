"""学习模型内部接口。"""

from fastapi import APIRouter, HTTPException, Path, status

from crypto_cognition_sidecar.models.inference import (
    PredictionBatchRequest,
    PredictionBatchResponse,
    ShadowComparisonRequest,
    ShadowComparisonResponse,
    compare_shadow,
    predict_batch,
)
from crypto_cognition_sidecar.models.training import (
    TrainingJobRequest,
    TrainingJobStatus,
    unscheduled_status,
)

router = APIRouter(prefix="/internal/models", tags=["models"])


@router.post("/predict", response_model=PredictionBatchResponse)
async def predict(request: PredictionBatchRequest) -> PredictionBatchResponse:
    return predict_batch(request)


@router.post("/shadow-comparisons", response_model=ShadowComparisonResponse)
async def shadow_comparison(request: ShadowComparisonRequest) -> ShadowComparisonResponse:
    return compare_shadow(request)


@router.post(
    "/training-jobs",
    response_model=TrainingJobStatus,
    status_code=status.HTTP_202_ACCEPTED,
)
async def submit_training_job(request: TrainingJobRequest) -> TrainingJobStatus:
    return unscheduled_status(request)


@router.get("/training-jobs/{job_id}", response_model=TrainingJobStatus)
async def get_training_job(
    job_id: str = Path(
        min_length=8,
        max_length=128,
        pattern=r"^[A-Za-z0-9][A-Za-z0-9._:-]*$",
    ),
) -> TrainingJobStatus:
    # 当前部署没有持久 worker/作业表，不能把任意 job id 包装成看似真实的状态。
    # worker 接入后由同一套持久化记录实现查询；现在明确返回未找到。
    raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="training_job_not_found")
