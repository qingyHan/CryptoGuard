"""Java 已回标统计的传输合同；资格校验不修正或补造读数。"""

from pydantic import BaseModel, ConfigDict, Field, FiniteFloat
from pydantic.alias_generators import to_camel


class HistoricalOutcomeStatistics(BaseModel):
    model_config = ConfigDict(
        alias_generator=to_camel, populate_by_name=True, strict=True, extra="forbid"
    )

    horizon_minutes: int = Field(gt=0)
    sample_count: int = Field(gt=0)
    win_rate: FiniteFloat = Field(ge=0, le=1)
    average_aligned_return: FiniteFloat
