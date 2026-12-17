"""보고서 API만 따로 켜는 개발용 앱. 팀 서버(app/main.py)에 합치기 전까지 쓴다.

실행(팀 ai-server 폴더 안에 report-ai 파일을 넣은 상태): uvicorn app.report_main:app --port 8001

팀 서버에 합친 뒤에는 이 파일 대신 app/main.py create_app에서
app.include_router(create_report_router(report_settings())) 한 줄로 붙인다.
"""
import logging

from fastapi import FastAPI

from .config import Settings
from .llm import LLMClient
from .report import ReportError, report_settings
from .report_api import create_report_router, report_error_handler

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")


def create_app(settings: Settings | None = None, client: LLMClient | None = None) -> FastAPI:
    s = settings or report_settings()
    app = FastAPI(
        title="InkSight Report AI",
        description="로르샤흐 검사 AI 보고서 생성 서버",
        version="0.1.0"
    )
    # 보고서 라우터 밖에서 ReportError가 나도 같은 형식으로 돌려준다(기존 앱 전체 처리기와 같다)
    app.add_exception_handler(ReportError, report_error_handler)

    @app.get("/health")
    def health_check():
        return {"status": "ok"}

    app.include_router(create_report_router(s, client))
    return app


app = create_app()
