from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


def test_frontend_ci_runs_core_playwright_e2e_gate():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")
    package_json = (ROOT / "crypto-frontend" / "package.json").read_text(encoding="utf-8")

    assert '"test:e2e:core": "playwright test tests/e2e/dashboard.spec.js tests/e2e/market-kline.spec.js"' in package_json
    assert "name: Core Playwright e2e smoke" in workflow
    assert "run: npm run test:e2e:core" in workflow


def test_ci_runs_repository_governance_tests():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")

    assert "name: Repository governance tests" in workflow
    assert "python -m pytest tests -q" in workflow


def test_root_pytest_entrypoint_is_scoped_to_repository_governance_tests():
    """根 pytest 不得收集拥有独立依赖环境的 Python 子项目。

    Sidecar 与 SDK 各自拥有依赖环境和 pytest 配置；若从仓库根自动发现它们，结果会取决于
    调用方 Python 版本和环境中的 LLM 设置，而不是包自身契约。
    """
    pytest_config = (ROOT / "pytest.ini").read_text(encoding="utf-8")

    assert "testpaths = tests" in pytest_config
    assert "python_files = test_*.py" in pytest_config


def test_surefire_preserves_jacoco_agent_instead_of_overwriting_argline():
    """Mockito/ByteBuddy agent 必须追加到 JaCoCo 生成的 argLine。"""
    root_pom = (ROOT / "pom.xml").read_text(encoding="utf-8")

    assert "<argLine>@{argLine} -javaagent:" in root_pom


def test_ci_runs_one_java_reactor_install_with_coverage_and_spotbugs_ratchets():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")

    assert "run: mvn clean install" in workflow
    assert "mvn -pl crypto-api-service -am test" not in workflow
    assert "mvn -pl crypto-collector -am test" not in workflow
    assert "mvn -pl crypto-flink-jobs -am test" not in workflow
    assert "mvn -pl crypto-cognition -am test" not in workflow
    assert "tools/model/verify_signal_model.py" in workflow
    assert "mvn -q spotbugs:spotbugs" in workflow
    assert "tools/quality/spotbugs_baseline.py" in workflow


def test_ci_enforces_declared_frontend_and_python_static_quality_gates():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")

    assert "npm run lint:check" in workflow
    assert "npm run format:check" in workflow
    assert 'pip install -e ".[dev]"' in workflow
    assert "crypto-cognition-py/pyproject.toml" in workflow
    assert "python -m ruff check src tests promptfoo" in workflow
    assert "python -m ruff format --check src tests promptfoo" in workflow
    assert "python -m ruff check src tests examples" in workflow
    assert "python -m ruff format --check src tests examples" in workflow
    assert "python tools/quality/source_conventions.py" in workflow


def test_jacoco_verify_phase_enforces_module_owned_line_and_branch_floors():
    root_pom = (ROOT / "pom.xml").read_text(encoding="utf-8")

    assert "<id>jacoco-check</id>" in root_pom
    assert "<haltOnFailure>true</haltOnFailure>" in root_pom
    assert "<haltOnFailure>false</haltOnFailure>" not in root_pom
    assert "<minimum>${jacoco.line.minimum}</minimum>" in root_pom
    assert "<minimum>${jacoco.branch.minimum}</minimum>" in root_pom
    for module in (
        "crypto-common",
        "crypto-collector",
        "crypto-flink-jobs",
        "crypto-cognition",
        "crypto-api-service",
    ):
        module_pom = (ROOT / module / "pom.xml").read_text(encoding="utf-8")
        assert "<jacoco.line.minimum>" in module_pom, module
        assert "<jacoco.branch.minimum>" in module_pom, module


def test_core_e2e_specs_mock_auth_refresh_without_backend():
    core_specs = [
        ROOT / "crypto-frontend" / "tests" / "e2e" / "dashboard.spec.js",
        ROOT / "crypto-frontend" / "tests" / "e2e" / "market-kline.spec.js",
    ]

    for spec in core_specs:
        content = spec.read_text(encoding="utf-8")
        assert "/api/auth/refresh" in content, f"{spec.name} must mock token refresh for CI e2e"


def test_all_e2e_specs_mock_auth_refresh_without_backend():
    e2e_specs = sorted((ROOT / "crypto-frontend" / "tests" / "e2e").glob("*.spec.js"))
    missing = []

    for spec in e2e_specs:
        content = spec.read_text(encoding="utf-8")
        if "/api/auth/refresh" not in content:
            missing.append(spec.name)

    assert not missing, "E2E specs must mock token refresh for backend-free runs:\n" + "\n".join(missing)


def test_all_e2e_specs_mock_current_user_without_backend():
    e2e_specs = sorted((ROOT / "crypto-frontend" / "tests" / "e2e").glob("*.spec.js"))
    missing = []

    for spec in e2e_specs:
        content = spec.read_text(encoding="utf-8")
        if "/api/auth/me" not in content:
            missing.append(spec.name)

    assert not missing, "E2E specs must mock current-user lookup for backend-free runs:\n" + "\n".join(missing)


def test_all_e2e_specs_mock_realtime_socket_modules_without_backend():
    e2e_specs = sorted((ROOT / "crypto-frontend" / "tests" / "e2e").glob("*.spec.js"))
    missing = []

    for spec in e2e_specs:
        content = spec.read_text(encoding="utf-8")
        if "sockjs-client" not in content or "stompjs" not in content:
            missing.append(spec.name)

    assert not missing, "E2E specs must mock realtime socket modules for backend-free runs:\n" + "\n".join(missing)


def test_core_e2e_specs_do_not_keep_versioned_api_alias_mocks():
    core_specs = [
        ROOT / "crypto-frontend" / "tests" / "e2e" / "dashboard.spec.js",
        ROOT / "crypto-frontend" / "tests" / "e2e" / "market-kline.spec.js",
    ]

    for spec in core_specs:
        content = spec.read_text(encoding="utf-8")
        assert "/api/v2/" not in content, f"{spec.name} must use unversioned API mocks"
