import pytest

from app.ops.ops_diagnoser import OpsDiagnoser


@pytest.mark.asyncio
async def test_ops_diagnoser():
    diagnoser = OpsDiagnoser()
    res = await diagnoser.diagnose(
        jvm_metrics_json='{"heapUsage": 85.5, "cpuLoad": 90.2}',
        git_log_json='[{"hash": "a1b2c3d", "message": "Add kline index"}]'
    )
    assert res is not None
    assert "heapUsage" in res or "系统" in res or "诊断" in res
