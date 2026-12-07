"""历史统计的资格与固定三十分钟简报指标。"""

from enum import StrEnum

from pydantic import BaseModel, ConfigDict, Field, FiniteFloat
from pydantic.alias_generators import to_camel


class BriefHistoryStatus(StrEnum):
    AVAILABLE = "AVAILABLE"
    EMPTY = "EMPTY"
    UNAVAILABLE = "UNAVAILABLE"
    NOT_APPLICABLE = "NOT_APPLICABLE"


class HistoricalHitRate(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True)

    sample_count: int = Field(gt=0)
    win_rate: FiniteFloat = Field(ge=0, le=1)
    avg_return30m: FiniteFloat = Field(alias="avgReturn30m")
