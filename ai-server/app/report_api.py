"""보고서 초안 API 라우터. POST /internal/reports/draft

팀 서버(app/main.py create_app)에 붙일 때는 app.include_router(create_report_router(s))만 하면 된다.

팀 서버는 요청 형식 오류를 모든 경로에서 {"message": ...}로 바꾼다. 보고서 API는 기존 Spring 계약
({"error": {"code", "message"}}, INVALID_SUMMARY)을 지켜야 하므로, 이 라우터의 경로 안에서
요청 형식 오류와 ReportError를 먼저 받아 기존 형식으로 돌려준다(ReportRoute). 팀 main.py를 고치지 않아도 된다.
"""
import logging
import os

from fastapi import APIRouter, Request
from fastapi.exception_handlers import request_validation_exception_handler
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from fastapi.routing import APIRoute

from . import report
from .config import Settings
from .llm import FatalLLMError, LLMClient
from .report_prompts import load_report_prompt
from .report_judge_api import create_report_judge_router
from .report_judge_runner import judge_settings
from .report_schemas import ReportDraftRequest, ReportDraftResponse

log = logging.getLogger("inksight.report")

DRAFT_PATH = "/internal/reports/draft"

# 해석 자료 선택. 비우면 기존 v16 자료, refined3은 v16-cm3, refined4는 v16-cm4로 표시한다.
# composed는 LLM 없이 서버가 조립하고 compose-1로 표시한다
CONTROL_MATERIAL_ENV = "AI_REPORT_CONTROL_MATERIAL"


def control_material_setting() -> str:
    value = (os.getenv(CONTROL_MATERIAL_ENV) or "base").strip().lower()
    if value not in ("base", "refined3", "refined4", "composed"):
        raise ValueError(f"{CONTROL_MATERIAL_ENV}는 base, refined3, refined4, composed 가운데 하나여야 합니다: {value}")
    return value


def report_error_response(exc: report.ReportError) -> JSONResponse:
    return JSONResponse(
        status_code=exc.status_code,
        content={
            "error": {
                "code": exc.code,
                "message": exc.message
            }
        }
    )


async def report_error_handler(request: Request, exc: report.ReportError):
    return report_error_response(exc)


async def validation_error_handler(
    request: Request,
    exc: RequestValidationError
):
    for error in exc.errors():
        if error["loc"][:2] == ("body", "summary"):
            return JSONResponse(
                status_code=422,
                content={
                    "error": {
                        "code": "INVALID_SUMMARY",
                        "message": "유효하지 않은 요약표입니다."
                    }
                }
            )

    return await request_validation_exception_handler(
        request, exc
    )


class ReportRoute(APIRoute):
    """보고서 경로의 오류를 앱 전체 처리기보다 먼저 기존 형식으로 바꾼다."""

    def get_route_handler(self):
        handler = super().get_route_handler()

        async def route_handler(request: Request):
            try:
                return await handler(request)
            except RequestValidationError as exc:
                return await validation_error_handler(request, exc)
            except report.ReportError as exc:
                return report_error_response(exc)

        return route_handler


def create_report_router(
    settings: Settings | None = None,
    client: LLMClient | None = None,
    judge_client: LLMClient | None = None,
) -> APIRouter:
    s = settings or report.report_settings()
    prompt = load_report_prompt(s.prompts_dir)
    control_material = control_material_setting()
    log.info("보고서 API 준비: provider=%s model=%s prompt=%s (%s) control_material=%s",
             s.provider, client.model if client else s.model, prompt.label, prompt.fingerprint, control_material)

    # LLM 클라이언트는 첫 요청 때 만든다. 키가 없어도 팀 서버(부호 제안·OCR)는 켜지게 하려고.
    holder = {"client": client}

    def get_client() -> LLMClient:
        if holder["client"] is None:
            try:
                holder["client"] = report.make_report_client(s)
            except FatalLLMError as e:
                log.error("보고서 LLM 준비 실패: %s", e)
                raise report.llm_call_failed() from None
        return holder["client"]

    router = APIRouter(route_class=ReportRoute)

    @router.post(
        DRAFT_PATH,
        response_model=ReportDraftResponse
    )
    async def generate_report(request: ReportDraftRequest):
        # 서버 조립은 LLM을 쓰지 않으므로 키가 없어도 된다
        client = None if control_material == "composed" else get_client()
        return await report.generate_report_draft(request, client, prompt, s,
                                                  control_material=control_material)

    router.include_router(create_report_judge_router(
        judge_client, judge_settings(report_provider=s.provider)))

    return router
