"""보고서 시험이 쓰는 앱 만들기. 실제 AI 서버 앱(app/main.py)을 만들되 보고서 설정과 LLM만 바꿔 끼운다.

보고서 시험이 main.py의 조립(라우터·예외 처리·인증)을 그대로 거치게 한다. 서버는 app.main으로 켠다.
"""
from fastapi import FastAPI

from .config import Settings, load_settings
from .llm import FakeClient, LLMClient
from .main import create_app as create_server_app
from .report import report_settings


def create_app(settings: Settings | None = None, client: LLMClient | None = None) -> FastAPI:
    # 부호 제안 쪽은 가짜 LLM을 쓰고, 인증은 끈다(인증 시험은 test_report_auth.py)
    return create_server_app(settings=load_settings(provider="fake"), client=FakeClient(script=[]), token="",
                             report_config=settings or report_settings(), report_client=client)
