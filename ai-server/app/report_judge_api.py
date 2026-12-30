"""보고서 평가 내부 API (#97). POST /internal/reports/judge

Spring이 사용자의 요청을 받았을 때만 부른다. 보고서 생성은 이 경로를 부르지 않는다.
로그와 오류 응답에는 요약표·보고서·LLM 응답 원문을 넣지 않는다.
"""

import logging

from typing import Any, Literal

from fastapi import APIRouter, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from fastapi.routing import APIRoute
from pydantic import BaseModel, ConfigDict, Field

from .config import Settings
from .llm import FatalLLMError, LLMClient
from .report_evidence_restore import (
    basis_to_evidence_scores,
    restore_evidence_types,
)
from .report_judge_runner import (
    JudgeExecutionError,
    judge_settings,
    make_judge_client,
    run_report_judge,
)

log = logging.getLogger("inksight.report.judge")

JUDGE_PATH = "/internal/reports/judge"


class ReportJudgeRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    examId: int = Field(gt=0)
    summary: dict[str, Any] = Field(min_length=1)
    content: str = Field(min_length=1)
    basis: dict[str, str] = Field(min_length=1)
    reportVersion: Literal["v16"]

def error_response(
    status: int,
    code: str,
    message: str,
    metadata: dict[str, Any] | None = None,
) -> JSONResponse:
    return JSONResponse(
        status_code=status,
        content={
            "error": {
                "code": code,
                "message": message,
            },
            "metadata": metadata or {},
        },
    )

class JudgeRoute(APIRoute):
    def get_route_handler(self):
        handler = super().get_route_handler()

        async def route_handler(request: Request):
            try:
                return await handler(request)
            except RequestValidationError:
                return error_response(
                    422,
                    "INVALID_JUDGE_REQUEST",
                    "Invalid report evaluation request.",
                )

        return route_handler

def log_judge_usage(exam_id: int, code: str, metadata: dict[str, Any]) -> None:
    """LLM을 부른 평가마다 한 줄. 결과가 DB에 남지 않아도 비용을 셀 수 있게 숫자와 정해 둔 이름만 적는다."""
    usage = metadata.get("usage") or {}
    log.info(
        "report judge exam=%s code=%s model=%s input_tokens=%s output_tokens=%s "
        "estimated_cost_usd=%s elapsed_seconds=%.2f",
        exam_id, code, metadata.get("judge_model"), usage.get("input_tokens"), usage.get("output_tokens"),
        usage.get("estimated_cost_usd"), metadata.get("elapsed_seconds") or 0,
    )


def create_report_judge_router(
    client: LLMClient | None = None,
    settings: Settings | None = None,
) -> APIRouter:

    # 잘못된 AI_JUDGE_PROVIDER는 첫 평가가 아니라 서버를 켤 때 알린다
    s = settings or judge_settings()
    log.info("보고서 평가 API 준비: provider=%s model=%s", s.provider, client.model if client else s.model)

    router = APIRouter(route_class=JudgeRoute)
    holder = {"client": client}

    def get_client() -> LLMClient:
        if holder["client"] is None:
            holder["client"] = make_judge_client(s)

        return holder["client"]

    @router.post(JUDGE_PATH)
    async def evaluate_report(request: ReportJudgeRequest):
        if not request.content.strip():
            return error_response(
                422,
                "INVALID_JUDGE_REQUEST",
                "Report content is empty.",
            )

        try:
            evidence_scores = basis_to_evidence_scores(request.basis)

            restored = restore_evidence_types(
                request.summary,
                evidence_scores,
            )

        except ValueError:
            return error_response(
                422,
                "INVALID_JUDGE_EVIDENCE",
                "Invalid stored report evidence.",
            )

        # 요약표와 다르거나 되돌릴 수 없는 근거가 하나라도 있으면 LLM을 부르지 않는다
        if restored["unresolved_paths"]:
            log.warning("보고서 평가 거절: 일치하지 않는 근거 %d개", len(restored["unresolved_paths"]))
            return error_response(
                422,
                "INVALID_JUDGE_EVIDENCE",
                "Stored report evidence does not match the summary.",
                {"unresolved_paths": restored["unresolved_paths"]},
            )

        try:
            result = await run_report_judge(
                client=get_client(),
                summary=request.summary,
                allowed_evidence={},
                rule_results=[],
                context_results=[],
                evidence_policy={},
                required_result={},
                report_content=request.content,
                evidence_scores=restored["evidence_scores"],
                report_version=request.reportVersion,
            )

        except JudgeExecutionError as error:
            log.warning("보고서 평가 실패: code=%s", error.code)
            log_judge_usage(request.examId, error.code, error.metadata)
            return error_response(
                503 if error.code == "QUOTA_EXCEEDED" else 502,
                error.code,
                error.message,
                error.metadata,
            )

        except FatalLLMError:
            log.error("평가 LLM을 준비하지 못했습니다. AI_API_KEY_OPENAI를 확인하세요.")
            return error_response(
                503,
                "JUDGE_LLM_CALL_FAILED",
                "Judge service is unavailable.",
            )

        except ValueError:
            return error_response(
                422,
                "INVALID_JUDGE_REQUEST",
                "Report evaluation input is invalid.",
            )

        except Exception as error:
            # 예외 메시지와 트레이스백에 보고서 내용이 섞일 수 있어 종류만 남긴다
            log.error("보고서 평가 중 예상하지 못한 오류: %s", type(error).__name__)
            return error_response(
                500,
                "JUDGE_INTERNAL_ERROR",
                "Report evaluation failed.",
            )

        log_judge_usage(request.examId, "OK", result["metadata"])
        return result

    return router
