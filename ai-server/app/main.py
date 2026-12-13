"""InkSight AI 서버 (FastAPI). Spring만 부르는 내부 서버다. 외부에 열지 않는다.

실행: uvicorn app.main:app --port 8000
"""
import logging

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from . import coding
from .config import load_settings
from .llm import make_client
from .prompts import load_prompt
from .schemas import ErrorBody, SuggestRequest, SuggestResponse

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
log = logging.getLogger("inksight")


def create_app(settings=None, client=None) -> FastAPI:
    s = settings or load_settings()
    prompt = load_prompt(s.prompts_dir, s.private_data_dir, s.prompt_version)
    llm = client or make_client(s)
    log.info("AI 서버 시작: provider=%s model=%s prompt=v%s (%s)", s.provider, llm.model, prompt.version,
             prompt.fingerprint)

    app = FastAPI(title="InkSight AI 서버", docs_url="/docs", redoc_url=None)
    app.state.settings, app.state.prompt, app.state.llm = s, prompt, llm

    @app.exception_handler(RequestValidationError)
    async def invalid(_: Request, exc: RequestValidationError):
        # 칸 이름만 남기고 값(원문)은 로그에 남기지 않는다
        log.warning("요청 형식 오류: %s", [".".join(map(str, e["loc"])) for e in exc.errors()])
        return JSONResponse(status_code=422, content={"message": "요청 형식이 올바르지 않습니다."})

    @app.get("/health")
    async def health():
        return {"status": "ok", "provider": s.provider, "model": llm.model,
                "prompt_version": prompt.version, "prompt_fingerprint": prompt.fingerprint}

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

    return app


app = create_app()
