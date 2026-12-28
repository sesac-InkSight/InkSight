"""검사지 사진 읽기(OCR). 사진 한 장에서 카드 번호와 반응·질문 단계 글, 행 위치만 읽는다.

- 부호·영역 기호(W/D/Dd)는 정하지 않는다. 읽은 글은 초안이며 사람이 확인하기 전에는 검사 기록이 아니다.
- JSON 형식 검사는 Spring이 한다. 여기서는 모델이 돌려준 글을 그대로 넘긴다.
- 로그에는 걸린 시간·횟수·토큰만 남기고 사진이나 읽은 글은 남기지 않는다.
"""
import asyncio
import json
import logging
import random
import time

from .config import ROOT, Settings
from .llm import FatalLLMError, LLMClient, OutputTooLongError, QuotaExceededError, RetryableLLMError
from .pricing import usage_of
from .schemas import OcrResponse

log = logging.getLogger("inksight")

PROMPT = (ROOT / "prompts" / "ocr-v1.md").read_text(encoding="utf-8")
IMPORT_PROMPT = (ROOT / "prompts" / "import-v1.md").read_text(encoding="utf-8")
MAX_RETRY_AFTER = 60.0


class OcrFailed(Exception):
    """읽지 못했다. message는 사용자에게 그대로 보여 줄 수 있는 문장이다."""

    def __init__(self, message: str, status: int = 502):
        super().__init__(message)
        self.message, self.status = message, status


class QuotaExceeded(Exception):
    pass


def _json_of(text: str) -> dict | None:
    """모델 답에서 JSON 객체를 꺼낸다. 앞뒤에 설명이 붙어도 가운데 {...}만 쓴다."""
    a, b = text.find("{"), text.rfind("}")
    if a < 0 or b <= a:
        return None
    try:
        v = json.loads(text[a:b + 1])
    except ValueError:
        return None
    return v if isinstance(v, dict) else None


def _flag_low_confidence(draft: dict, floor: float) -> int:
    """신뢰도가 floor 미만인 행(신뢰도가 없어도)을 확인 필요로 바꾼다. 바꾼 행 수를 돌려준다."""
    n = 0
    for c in draft.get("cards") or []:
        for r in c.get("responses") or [] if isinstance(c, dict) else []:
            if not isinstance(r, dict) or r.get("needsReview"):
                continue
            conf = r.get("confidence")
            if not isinstance(conf, (int, float)) or conf < floor:
                r["needsReview"], r["note"] = True, "신뢰도가 낮아 확인 필요"
                n += 1
    return n


async def read(jpeg: bytes | None, client: LLMClient, s: Settings, document: str | None = None) -> OcrResponse:
    """document를 주면 사진 대신 그 글을 읽는다(불러오기)."""
    prompt, obj, this, too_long = PROMPT, "사진을", "이 사진을", "한 장에 반응이 너무 많아 끝까지 읽지 못했습니다. 카드별로 나누어 찍어 다시 올려 주세요."
    if document is not None:
        prompt = f"{IMPORT_PROMPT}\n<document>\n{document}\n</document>"
        obj, this, too_long = "문서를", "이 문서를", "문서에 반응이 너무 많아 끝까지 읽지 못했습니다. 파일을 나누어 다시 올려 주세요."
    start = time.monotonic()
    for attempt in range(1, s.max_attempts + 1):
        left = s.ocr_budget - (time.monotonic() - start)
        if left <= 0:
            log.warning("ocr 시간 예산(%ss)을 넘겨 포기", s.ocr_budget)
            raise OcrFailed(f"{obj} 읽는 데 너무 오래 걸렸습니다. 잠시 뒤 다시 시도해 주세요.")
        try:
            r = await asyncio.wait_for(client.read_image(jpeg, prompt), timeout=left)
        except asyncio.TimeoutError as e:
            log.warning("ocr 시간 예산(%ss)을 넘겨 포기", s.ocr_budget)
            raise OcrFailed(f"{obj} 읽는 데 너무 오래 걸렸습니다. 잠시 뒤 다시 시도해 주세요.") from e
        except QuotaExceededError as e:
            raise QuotaExceeded(str(e)) from e
        except OutputTooLongError as e:
            raise OcrFailed(too_long, 422) from e
        except RetryableLLMError as e:
            log.warning("ocr 다시 요청 %s/%s: %s", attempt, s.max_attempts, e)
            if attempt == s.max_attempts:
                raise OcrFailed(f"AI가 {obj} 읽지 못했습니다. 잠시 뒤 다시 시도해 주세요.") from e
            wait = s.backoff * 2 ** (attempt - 1)
            if e.rate_limited:
                # 분당 한도는 몇 초 안에 풀리지 않는다. 여러 장이 한꺼번에 다시 몰리지 않게 조금씩 흩는다
                wait = max(wait * 10, min(e.retry_after, MAX_RETRY_AFTER)) * (1 + random.random() / 4)
                if wait >= s.ocr_budget - (time.monotonic() - start):
                    raise OcrFailed(f"AI 요청이 몰려 {obj} 읽지 못했습니다. 잠시 뒤 다시 시도해 주세요.") from e
            await asyncio.sleep(wait)
        except FatalLLMError as e:
            log.warning("ocr 실패: %s", e)
            raise OcrFailed(f"AI가 {this} 처리하지 못했습니다.") from e
        else:
            log.info("ocr attempts=%s seconds=%.2f usage=%s", attempt, time.monotonic() - start, r.usage)
            effort = getattr(client, "ocr_effort", None)  # None: 추론 강도가 없는 가짜 클라이언트
            label = client.ocr_model if effort is None else f"{client.ocr_model} · Effort {effort or '기본값'}"
            res = OcrResponse(raw_text=r.text, model=label,
                              input_tokens=r.usage.get("input", 0), output_tokens=r.usage.get("output", 0),
                              usage=usage_of(client.ocr_model, r.usage))
            draft = _json_of(r.text)
            if draft is None:
                return res
            if _flag_low_confidence(draft, s.ocr_review_confidence):
                res.raw_text = json.dumps(draft, ensure_ascii=False)
            return res
    raise OcrFailed(f"AI가 {obj} 읽지 못했습니다.")  # max_attempts가 0일 때
