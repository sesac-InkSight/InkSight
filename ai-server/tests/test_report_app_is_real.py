"""보고서 시험이 쓰는 앱(report_main)은 실제 AI 서버 앱(main)이어야 한다. 따로 조립하면 main이 깨져도 시험이 통과한다."""
from app.report import report_settings
from app.report_main import create_app


def test_report_tests_run_against_the_real_server_app():
    app = create_app(report_settings(provider="fake", backoff=0.0))
    paths = set(app.openapi()["paths"])
    assert {"/coding/suggest", "/report/hwpx", "/health"} <= paths
