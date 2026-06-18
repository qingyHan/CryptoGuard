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
