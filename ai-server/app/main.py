"""InkSight AI 서버 (FastAPI). Spring만 부르는 내부 서버다. 외부에 열지 않는다.

실행: uvicorn app.main:app --port 8000
"""
import logging

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from . import coding, ocr
from .config import load_settings
from .llm import make_client
from .prompts import load_prompt

# [보고서 추가] 보고서 전용 설정 및 API 라우터
from .report import report_settings
from .report_api import create_report_router

from .schemas import ErrorBody, OcrResponse, SuggestRequest, SuggestResponse

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
log = logging.getLogger("inksight")

MAX_IMAGE_BYTES = 10 * 1024 * 1024  # Spring의 업로드 한도(10MB)와 같다


def create_app(
    settings=None,
    client=None,
    report_config=None,  # [보고서 추가] 보고서 전용 설정
    report_client=None,  # [보고서 추가] 보고서 전용 LLM 클라이언트
) -> FastAPI:
    s = settings or load_settings()
    prompt = load_prompt(s.prompts_dir, s.private_data_dir, s.prompt_version)
    llm = client or make_client(s)
    log.info("AI 서버 시작: provider=%s model=%s prompt=v%s (%s)", s.provider, llm.model, prompt.version,
             prompt.fingerprint)

    # 사진 읽기는 다른 회사를 쓸 수 있다(AI_OCR_PROVIDER). 시험처럼 client를 직접 넘기면 그것을 같이 쓴다
    ocr_llm = llm if client or s.ocr_provider == s.provider else make_client(load_settings(provider=s.ocr_provider))
    ocr_llm_provider = s.provider if ocr_llm is llm else s.ocr_provider
    app = FastAPI(title="InkSight AI 서버", docs_url="/docs", redoc_url=None)
    app.state.settings, app.state.prompt, app.state.llm, app.state.ocr_llm = s, prompt, llm, ocr_llm

    @app.exception_handler(RequestValidationError)
    async def invalid(_: Request, exc: RequestValidationError):
        # 칸 이름만 남기고 값(원문)은 로그에 남기지 않는다
        log.warning("요청 형식 오류: %s", [".".join(map(str, e["loc"])) for e in exc.errors()])
        return JSONResponse(status_code=422, content={"message": "요청 형식이 올바르지 않습니다."})

    @app.get("/health")
    async def health():
        return {"status": "ok", "provider": s.provider, "model": llm.model,
                "prompt_version": prompt.version, "prompt_fingerprint": prompt.fingerprint,
                "ocr_provider": ocr_llm_provider, "ocr_model": ocr_llm.ocr_model}

    @app.post("/coding/suggest", response_model=SuggestResponse,
              responses={422: {"model": ErrorBody}, 502: {"model": ErrorBody}, 503: {"model": ErrorBody}})
    async def suggest(req: SuggestRequest):
        try:
            return await coding.suggest(req, llm, prompt, s)
        except coding.QuotaExceeded:
            log.error("LLM 사용 한도 초과: 관리자가 API 키 한도를 올려야 합니다")
            return JSONResponse(status_code=503, content={"message": "AI 사용 한도를 넘었습니다."})
        except coding.SuggestFailed:
            return JSONResponse(status_code=502, content={"message": "AI 부호 제안을 만들지 못했습니다."})

    @app.post("/ocr/read", response_model=OcrResponse,
              responses={413: {"model": ErrorBody}, 422: {"model": ErrorBody}, 502: {"model": ErrorBody},
                         503: {"model": ErrorBody}})
    async def ocr_read(request: Request):
        """검사지 사진 한 장(JPEG 바이트)을 읽는다. Spring이 긴 변 2576px 이하로 줄여서 보낸다."""
        jpeg = await request.body()
        if not jpeg:
            return JSONResponse(status_code=422, content={"message": "사진이 비어 있습니다."})
        if len(jpeg) > MAX_IMAGE_BYTES:
            return JSONResponse(status_code=413, content={"message": "사진이 너무 큽니다."})
        try:
            return await ocr.read(jpeg, ocr_llm, s)
        except ocr.QuotaExceeded:
            log.error("LLM 사용 한도 초과: 관리자가 API 키 한도를 올려야 합니다")
            return JSONResponse(status_code=503, content={"message": "AI 사용 한도를 넘었습니다."})
        except ocr.OcrFailed as e:
            return JSONResponse(status_code=e.status, content={"message": e.message})

    # [보고서 추가] 보고서 초안 생성 API 등록
    app.include_router(
        create_report_router(
            report_config or report_settings(),
            report_client,
        )
    )

    return app


app = create_app()