"""HTTP 경유 시험에서 보고서 앱이 쓰는 프롬프트 버전을 고정한다(시험 전용 도구).

운영 코드의 앱(report_api.create_report_router)은 기본 프롬프트(현재 v16)만 읽고
버전을 고르는 설정이 없다. 기존 v6 회귀 시험은 앱을 만들기 전에 이 함수로
load_report_prompt를 감싸 v6을 읽게 한 뒤 앱을 만든다. monkeypatch라 시험이 끝나면 원래대로 돌아온다.
"""
import app.report as report
import app.report_api as report_api
from app.report_prompts import load_report_prompt

# v6 사용자 메시지에만 있는 제목 / v7 사용자 메시지에만 있는 제목
V6_ONLY_HEADING = "[해석 기준 제공 상태]"
V7_ONLY_HEADING = "[해석 규칙 판단 결과]"

# v12 이상·gpt-6.1-terra로 바뀌기 전의 기본값. 그 시절 동작을 보는 시험은 이 값을 명시해 고정한다.
LEGACY_REPORT_VERSION = 7
LEGACY_REPORT_MODEL = "gpt-4.1-mini"


def pin_app_report_prompt(monkeypatch, version: int) -> None:
    """이후 만드는 보고서 앱이 report-v{version}.md를 시스템 프롬프트로 쓰게 한다."""

    def pinned(prompts_dir, *args, **kwargs):
        return load_report_prompt(prompts_dir, version)

    monkeypatch.setattr(report_api, "load_report_prompt", pinned)


def pin_legacy_report_defaults(monkeypatch) -> None:
    """이전 기본값(프롬프트 v7 + gpt-4.1-mini)을 고정한다. report_settings()를 부르기 전에 써야 한다."""
    pin_app_report_prompt(monkeypatch, LEGACY_REPORT_VERSION)
    monkeypatch.setattr(report, "REPORT_MODEL", LEGACY_REPORT_MODEL)


def assert_v6_user_message(user: str) -> None:
    """LLM에 실제로 넘어간 사용자 메시지가 v6 형식(RAG 없음)인지 확인한다."""
    assert V6_ONLY_HEADING in user
    assert V7_ONLY_HEADING not in user
    assert "[전문 지식 검색 결과]" not in user
