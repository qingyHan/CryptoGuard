"""N-05：Flink 作业丢失后补提交应从最近完成的 checkpoint 恢复，而不是空状态、从最新位移开始。

通过 source docker/flink/submit-jobs.sh 复用其函数，用假的 flink CLI 与 curl 观察实际调用参数。
"""

from __future__ import annotations

import hashlib
import json
import os
import shutil
import subprocess
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "docker" / "flink" / "submit-jobs.sh"
BASH = shutil.which("bash")

pytestmark = pytest.mark.skipif(
    BASH is None, reason="bash is required to exercise submit-jobs.sh"
)

JID_OLD = "a" * 32
JID_NEW = "b" * 32


def _write_exec(path: Path, body: str) -> None:
    path.write_text("#!/usr/bin/env bash\n" + body, encoding="utf-8", newline="\n")
    path.chmod(0o755)


def _run(
    tmp_path: Path, state: str, failed_restore: bool = False
) -> tuple[list[str], str]:
    checkpoints = tmp_path / "checkpoints"
    registry = checkpoints / ".job-registry"
    registry.mkdir(parents=True)
    (registry / "Kline_Aggregation_Job.jobs").write_text(
        f"{JID_OLD} -\n", encoding="utf-8"
    )
    for n in (3, 12):
        chk = checkpoints / JID_OLD / f"chk-{n}"
        chk.mkdir(parents=True)
        (chk / "_metadata").write_bytes(b"x")
    (checkpoints / JID_OLD / "chk-13").mkdir()  # 未完成：没有 _metadata
    if failed_restore:
        (registry / "failed-restores").write_text(
            f"{(checkpoints / JID_OLD / 'chk-12').as_posix()}\n", encoding="utf-8"
        )

    bin_dir = tmp_path / "bin"
    bin_dir.mkdir()
    calls = tmp_path / "flink-calls"
    _write_exec(
        bin_dir / "flink",
        f'echo "$*" >> "{calls.as_posix()}"\necho "Job has been submitted with JobID {JID_NEW}"\n',
    )
    _write_exec(bin_dir / "curl", f'echo \'{{"jid":"{JID_NEW}","state":"{state}"}}\'\n')

    env = {
        **os.environ,
        "PATH": f"{bin_dir.as_posix()}:{os.environ.get('PATH', '')}",
        "FLINK_CLI": (bin_dir / "flink").as_posix(),
        "CLICKHOUSE_PASSWORD": "unused",
        "FLINK_CHECKPOINTS_DIR": "file://" + checkpoints.as_posix(),
        "FLINK_RESTORE_VERIFY_SECONDS": "6",
    }
    script = (
        f'source "{SCRIPT.as_posix()}"\n'
        "active_job_records() { :; }\n"
        'submit_job_if_needed "Kline Aggregation Job" --class com.crypto.flink.job.KlineAggregationJob job.jar\n'
    )
    result = subprocess.run(
        [BASH, "-c", script], env=env, capture_output=True, text=True, timeout=60
    )
    assert result.returncode == 0, result.stderr
    return calls.read_text(encoding="utf-8").splitlines(), result.stdout


def test_resubmission_restores_from_latest_completed_checkpoint(tmp_path: Path) -> None:
    calls, out = _run(tmp_path, "RUNNING")

    assert len(calls) == 1
    assert (
        f"-s {(tmp_path / 'checkpoints' / JID_OLD / 'chk-12').as_posix()}" in calls[0]
    )
    assert "Restored Kline Aggregation Job" in out
    registry = (
        tmp_path / "checkpoints" / ".job-registry" / "Kline_Aggregation_Job.jobs"
    ).read_text()
    assert registry.splitlines()[-1].startswith(JID_NEW)


def test_failed_restore_is_recorded_and_job_starts_fresh_once(tmp_path: Path) -> None:
    calls, out = _run(tmp_path, "FAILED")

    assert len(calls) == 2
    assert " -s " in calls[0]
    assert " -s " not in calls[1]
    assert "failed to restore" in out
    failed = (
        tmp_path / "checkpoints" / ".job-registry" / "failed-restores"
    ).read_text()
    assert "chk-12" in failed


def test_checkpoint_known_to_fail_is_not_retried(tmp_path: Path) -> None:
    calls, _ = _run(tmp_path, "RUNNING", failed_restore=True)

    assert len(calls) == 1
    assert " -s " not in calls[0]


@pytest.mark.parametrize(
    "inventory",
    [
        "empty",
        "same",
        "different",
        "unavailable",
        "malformed",
        "missing_jobs",
        "empty_body",
    ],
)
def test_cep_deployment_binds_file_and_refuses_unknown_or_conflicting_inventory(
    tmp_path: Path, inventory: str
) -> None:
    rule = tmp_path / "rule.json"
    rule.write_text(
        (ROOT / "docker/flink/rules/active-rule.json").read_text(encoding="utf-8"),
        encoding="utf-8",
    )
    digest = hashlib.sha256(rule.read_bytes()).hexdigest()
    expected_name = f"CEP Rule Runtime v2 {digest[:16]} "
    name = (
        expected_name + "btc@v2"
        if inventory == "same"
        else "CEP Rule Runtime legacy@v1"
    )
    payload = (
        {"jobs": [{"jid": JID_OLD, "name": name, "state": "RUNNING"}]}
        if inventory in {"same", "different"}
        else {"jobs": []}
    )
    payload_file = tmp_path / "inventory.json"
    payload_file.write_text(
        ""
        if inventory == "empty_body"
        else "not JSON"
        if inventory == "malformed"
        else "{}"
        if inventory == "missing_jobs"
        else json.dumps(payload, indent=2),
        encoding="utf-8",
    )
    bin_dir = tmp_path / "bin"
    bin_dir.mkdir()
    calls = tmp_path / "flink-calls"
    _write_exec(
        bin_dir / "flink",
        f'echo "$*" >> "{calls.as_posix()}"\necho "Job has been submitted with JobID {JID_NEW}"\n',
    )
    _write_exec(
        bin_dir / "curl",
        "exit 22\n"
        if inventory == "unavailable"
        else f'cat "{payload_file.as_posix()}"\n',
    )
    env = {
        **os.environ,
        "PATH": f"{bin_dir}:{os.environ.get('PATH', '')}",
        "FLINK_CLI": str(bin_dir / "flink"),
        "CEP_RULE_FILE": str(rule),
        "CLICKHOUSE_PASSWORD": "synthetic-unused",
        "FLINK_CHECKPOINTS_DIR": "file://" + str(tmp_path / "checkpoints"),
    }
    command = f'source "{SCRIPT.as_posix()}"\nsubmit_cep_job_if_needed --class com.crypto.flink.job.CepRuleRuntimeJob job.jar --cep.rule.file "{rule.as_posix()}"\n'
    result = subprocess.run(
        [BASH, "-c", command], env=env, capture_output=True, text=True, timeout=30
    )
    submitted = calls.read_text().splitlines() if calls.exists() else []
    if inventory == "empty":
        assert result.returncode == 0, result.stderr
        assert len(submitted) == 1
        assert f"--cep.rule.sha256 {digest}" in submitted[0]
        registry = list((tmp_path / "checkpoints/.job-registry").glob("*.jobs"))
        assert len(registry) == 1
        assert digest[:16] in registry[0].name
    elif inventory == "same":
        assert result.returncode == 0, result.stderr
        assert submitted == []
    else:
        assert result.returncode != 0
        assert submitted == []


def test_watch_context_aborts_remaining_submissions_on_inventory_failure(
    tmp_path: Path,
) -> None:
    jar = tmp_path / "job.jar"
    jar.touch()
    observations = tmp_path / "inventory-attempts"
    command = f'''source "{SCRIPT.as_posix()}"
wait_for_jobmanager() {{ :; }}
wait_for_taskmanager() {{ :; }}
active_job_records() {{ printf '%s\\n' "$1" >> "{observations.as_posix()}"; return 1; }}
if submit_all_jobs_once; then exit 9; else exit 0; fi
'''
    env = {
        **os.environ,
        "CLICKHOUSE_PASSWORD": "synthetic-unused",
        "FLINK_JAR_PATH": str(jar),
    }
    result = subprocess.run(
        [BASH, "-c", command], env=env, capture_output=True, text=True, timeout=30
    )
    assert result.returncode == 0, result.stderr
    assert observations.read_text().splitlines() == ["Kline Aggregation Job"]


def test_failed_watch_round_does_not_report_global_counts_as_deployment_health(
    tmp_path: Path,
) -> None:
    checked = tmp_path / "health-checked"
    command = f'''source "{SCRIPT.as_posix()}"
submit_all_jobs_once() {{ return 1; }}
running_job_count() {{ touch "{checked.as_posix()}"; printf '7'; }}
fully_running_job_count() {{ touch "{checked.as_posix()}"; printf '7'; }}
sleep() {{ exit 0; }}
main
'''
    result = subprocess.run(
        [BASH, "-c", command],
        env={
            **os.environ,
            "CLICKHOUSE_PASSWORD": "synthetic-unused",
            "FLINK_SUBMITTER_WATCH_MODE": "true",
        },
        capture_output=True,
        text=True,
        timeout=30,
    )
    assert result.returncode == 0, result.stderr
    assert not checked.exists()
    assert "Fully deployed jobs healthy" not in result.stdout
