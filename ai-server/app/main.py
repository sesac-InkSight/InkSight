
"""InkSight AI 서버 (FastAPI). Spring만 부르는 내부 서버다. 외부에 열지 않는다.

실행: uvicorn app.main:app --port 8000
"""
import asyncio
import hmac
import logging
import os

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse, Response

from . import coding, document, hwpx_export, ocr
from .config import load_settings
from .llm import FatalLLMError, make_client
from .prompts import load_prompt

# [보고서 추가] 보고서 전용 설정 및 API 라우터
from .report import ReportError, report_settings
from .report_api import create_report_router, report_error_handler

from .masking import mask_document
from .schemas import ErrorBody, OcrResponse, SuggestRequest, SuggestResponse

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
log = logging.getLogger("inksight")

MAX_IMAGE_BYTES = 10 * 1024 * 1024  # Spring의 업로드 한도(10MB)와 같다

TOKEN_HEADER = "X-Internal-Token"  # Spring이 보내는 공유 비밀 헤더. 값은 환경 변수 AI_SERVER_TOKEN(양쪽이 같아야 한다)


def create_app(
    settings=None,
    client=None,
    token=None,
    report_config=None,  # [보고서 추가] 보고서 전용 설정
    report_client=None,  # [보고서 추가] 보고서 전용 LLM 클라이언트
) -> FastAPI:
    """token: 이 서버를 부르는 쪽이 헤더로 보내야 하는 공유 비밀. 비우면 인증 없이 동작한다(개발용, 127.0.0.1에서만 켠다).
    None이면 환경 변수 AI_SERVER_TOKEN을 읽는다."""
    s = settings or load_settings()
    token = (os.getenv("AI_SERVER_TOKEN", "") if token is None else token).strip()
    prompt = load_prompt(s.prompts_dir, s.private_data_dir, s.prompt_version)
    latest = [prompt]

    def current_prompt():
        """요청마다 파일 수정 시각을 보고, 바뀌었으면 다시 읽는다. 고치다 만 파일이면 직전 프롬프트를 계속 쓴다."""
        try:
            p = load_prompt(s.prompts_dir, s.private_data_dir, s.prompt_version)
            if p is not latest[0]:
                log.info("프롬프트 다시 읽음: v%s (%s)", p.version, p.fingerprint)
                latest[0] = p
        except (OSError, ValueError) as e:
            log.error("프롬프트를 다시 읽지 못해 직전 것을 씁니다: %s", e)
        return latest[0]
    llm = client or make_client(s)
    log.info("AI 서버 시작: provider=%s model=%s prompt=v%s (%s)", s.provider, llm.model, prompt.version,
             prompt.fingerprint)

    # 사진 읽기는 다른 회사를 쓸 수 있다(AI_OCR_PROVIDER). 시험처럼 client를 직접 넘기면 그것을 같이 쓴다
    ocr_llm = llm if client or s.ocr_provider == s.provider else make_client(load_settings(provider=s.ocr_provider))
    ocr_llm_provider = s.provider if ocr_llm is llm else s.ocr_provider
    if ocr_llm_provider == "openai":
        log.warning("사진 읽기(OCR)를 OpenAI로 쓰는 코드는 실제 호출로 시험하지 못했습니다. "
                    "쓰기 전에 가짜 데이터 사진 한 장으로 확인하세요: python eval/check_openai_ocr.py 사진.jpg")
    if token:
        log.info("AI 서버 인증 사용: %s 헤더가 없거나 다르면 거절한다(/health 제외)", TOKEN_HEADER)
    else:
        log.warning("AI_SERVER_TOKEN이 비어 있어 인증 없이 동작합니다. 개발용(127.0.0.1)에서만 쓰고, 외부에서 닿는 곳에서는 반드시 설정하세요.")
    # 인증을 켰으면 문서 화면(/docs)도 공개하지 않는다
    app = FastAPI(title="InkSight AI 서버", docs_url=None if token else "/docs", redoc_url=None,
                  openapi_url=None if token else "/openapi.json")
    app.state.settings, app.state.prompt, app.state.llm, app.state.ocr_llm = s, prompt, llm, ocr_llm

    @app.middleware("http")
    async def require_token(request: Request, call_next):
        # 값은 시간이 일정하게 걸리는 비교로 확인한다(추측 공격 방지). 토큰 값과 받은 값은 로그에 남기지 않는다
        sent = request.headers.get(TOKEN_HEADER, "")
        request.state.authorized = not token or hmac.compare_digest(sent.encode("utf-8"), token.encode("utf-8"))
        if not request.state.authorized and request.url.path != "/health":
            log.warning("인증 실패: %s %s", request.method, request.url.path)
            return JSONResponse(status_code=401, content={"message": "인증이 필요합니다."})
        return await call_next(request)

    # 보고서 라우터 밖에서 ReportError가 나도 같은 형식으로 돌려준다
    app.add_exception_handler(ReportError, report_error_handler)

    @app.exception_handler(RequestValidationError)
    async def invalid(_: Request, exc: RequestValidationError):
        # 칸 이름만 남기고 값(원문)은 로그에 남기지 않는다
        log.warning("요청 형식 오류: %s", [".".join(map(str, e["loc"])) for e in exc.errors()])
        return JSONResponse(status_code=422, content={"message": "요청 형식이 올바르지 않습니다."})

    @app.get("/health")
    async def health(request: Request):
        # 인증 없이 부르면 살아 있는지만 알려 준다(모델·프롬프트 정보는 숨긴다)
        if not request.state.authorized:
            return {"status": "ok"}
        prompt = current_prompt()
        return {"status": "ok", "provider": s.provider, "model": llm.model,
                "prompt_version": prompt.version, "prompt_fingerprint": prompt.fingerprint,
                "ocr_provider": ocr_llm_provider, "ocr_model": ocr_llm.ocr_model}

    @app.post("/coding/suggest", response_model=SuggestResponse,
              responses={422: {"model": ErrorBody}, 502: {"model": ErrorBody}, 503: {"model": ErrorBody}})
    async def suggest(req: SuggestRequest):
        try:
            return await coding.suggest(req, llm, current_prompt(), s)
        except coding.QuotaExceeded as e:
            log.error("LLM 사용 한도 초과: 관리자가 API 키 한도를 올려야 합니다")
            body = ErrorBody(message="AI 사용 한도를 넘었습니다.", usage=e.usage)
            return JSONResponse(status_code=503, content=body.model_dump(exclude_none=True))
        except coding.SuggestFailed as e:
            body = ErrorBody(message="AI 부호 제안을 만들지 못했습니다.", usage=e.usage)
            return JSONResponse(status_code=502, content=body.model_dump(exclude_none=True))

    @app.post("/report/hwpx", responses={422: {"model": ErrorBody}, 500: {"model": ErrorBody}})
    async def report_hwpx(req: hwpx_export.HwpxRequest):
        """결과지를 HWPX 파일로 만들어 돌려준다. 요약 값은 Spring 이 글자로 풀어 보낸다."""
        try:
            # 만드는 데 1초 넘게 걸릴 수 있어 별도 스레드에서 돌린다(다른 요청이 멈추지 않게)
            data = await asyncio.to_thread(hwpx_export.build, req)
        except Exception:
            log.exception("HWPX 결과지 생성 실패")
            return JSONResponse(status_code=500, content={"message": "HWPX 결과지를 만들지 못했습니다."})
        return Response(data, media_type="application/vnd.hancom.hwpx")

    @app.post("/ocr/read", response_model=OcrResponse,
              responses={413: {"model": ErrorBody}, 422: {"model": ErrorBody}, 502: {"model": ErrorBody},
                         503: {"model": ErrorBody}})
    async def ocr_read(request: Request):
        """검사지 사진 한 장(JPEG 바이트)을 읽는다. Spring이 긴 변 2576px 이하로 줄여서 보낸다."""
        jpeg = await body_within_limit(request)
        if jpeg is None:
            return not_read(413, "사진이 너무 큽니다.")
        if not jpeg:
            return not_read(422, "사진이 비어 있습니다.")
        return await read_with_ocr_model(jpeg)

    def not_read(status: int, message: str) -> JSONResponse:
        """AI를 부르기 전에 거절한다. ai_called를 보고 Spring이 쓴 사진 읽기 횟수를 돌려준다."""
        return JSONResponse(status_code=status, content={"message": message, "ai_called": False})

    async def body_within_limit(request: Request) -> bytes | None:
        """본문이 MAX_IMAGE_BYTES를 넘으면 None."""
        # 본문을 다 받기 전에 크기를 본다: 헤더에 적힌 길이가 한도를 넘으면 읽지 않고 거절하고,
        # 헤더가 없거나 거짓이어도 조각으로 받다가 한도를 넘는 순간 멈춘다
        declared = request.headers.get("content-length", "")
        if declared.isdigit() and int(declared) > MAX_IMAGE_BYTES:
            return None
        chunks, size = [], 0
        async for chunk in request.stream():
            size += len(chunk)
            if size > MAX_IMAGE_BYTES:
                return None
            chunks.append(chunk)
        return b"".join(chunks)

    @app.post("/import/read", response_model=OcrResponse,
              responses={413: {"model": ErrorBody}, 422: {"model": ErrorBody}, 502: {"model": ErrorBody},
                         503: {"model": ErrorBody}})
    async def import_read(request: Request, ext: str):
        """불러오기: 문서(docx·hwpx·pdf·txt)에서 글자를 뽑아 개인정보를 가린 뒤, 사진 읽기와 같은 모델로 반응을 정리한다."""
        data = await body_within_limit(request)
        if data is None:
            return not_read(413, "파일이 너무 큽니다.")
        try:
            text = await asyncio.to_thread(document.extract, data, ext)
        except document.DocumentError as e:
            return not_read(422, str(e))
        return await read_with_ocr_model(None, await asyncio.to_thread(mask_document, text))

    async def read_with_ocr_model(jpeg: bytes | None, text: str | None = None):
        try:
            return await ocr.read(jpeg, ocr_llm, s, text)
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


def _create_app_or_exit() -> FastAPI:
    """설정이 잘못돼 시작하지 못하면 트레이스백 대신 무엇을 고칠지 한 줄로 알리고 끝낸다(팀원이 덜 헤매게)."""
    try:
        # 값이 없으면 가짜 LLM이 되는데, .env를 빠뜨린 서버가 가짜 부호를 돌려주지 않게 시작을 거절한다
        if not os.getenv("AI_PROVIDER"):
            raise ValueError("AI_PROVIDER가 비어 있습니다(키 없이 시험하려면 AI_PROVIDER=fake)")
        return create_app()
    except (FatalLLMError, ValueError, FileNotFoundError) as e:
        raise SystemExit(f"AI 서버를 시작하지 못했습니다: {e} → ai-server/.env를 확인하세요(.env.example 참고)") from None


app = _create_app_or_exit()
