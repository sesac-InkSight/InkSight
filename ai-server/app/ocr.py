"""검사지 사진 읽기(OCR). 사진 한 장에서 카드 번호와 반응·질문 단계 글, 행 위치만 읽는다.

- 부호·영역 기호(W/D/Dd)는 정하지 않는다. 읽은 글은 초안이며 사람이 확인하기 전에는 검사 기록이 아니다.
- JSON 형식 검사는 Spring이 한다. 여기서는 모델이 돌려준 글을 그대로 넘긴다.
- 로그에는 걸린 시간·횟수·토큰만 남기고 사진이나 읽은 글은 남기지 않는다.
"""
import asyncio
import logging
import time

from .config import ROOT, Settings
from .llm import FatalLLMError, LLMClient, OutputTooLongError, QuotaExceededError, RetryableLLMError
from .schemas import OcrResponse

log = logging.getLogger("inksight")

PROMPT = (ROOT / "prompts" / "ocr-v1.md").read_text(encoding="utf-8")


class OcrFailed(Exception):
    """읽지 못했다. message는 사용자에게 그대로 보여 줄 수 있는 문장이다."""

    def __init__(self, message: str, status: int = 502):
        super().__init__(message)
        self.message, self.status = message, status


class QuotaExceeded(Exception):
    pass


async def read(jpeg: bytes, client: LLMClient, s: Settings) -> OcrResponse:
    start = time.monotonic()
    for attempt in range(1, s.max_attempts + 1):
        try:
            r = await client.read_image(jpeg, PROMPT)
        except QuotaExceededError as e:
            raise QuotaExceeded(str(e)) from e
        except OutputTooLongError as e:
            raise OcrFailed("한 장에 반응이 너무 많아 끝까지 읽지 못했습니다. 카드별로 나누어 찍어 다시 올려 주세요.", 422) from e
        except RetryableLLMError as e:
            log.warning("ocr 다시 요청 %s/%s: %s", attempt, s.max_attempts, e)
            if attempt == s.max_attempts:
                raise OcrFailed("AI가 사진을 읽지 못했습니다. 잠시 뒤 다시 시도해 주세요.") from e
            await asyncio.sleep(s.backoff * 2 ** (attempt - 1))
        except FatalLLMError as e:
            log.warning("ocr 실패: %s", e)
            raise OcrFailed("AI가 이 사진을 처리하지 못했습니다.") from e
        else:
            log.info("ocr attempts=%s seconds=%.2f usage=%s", attempt, time.monotonic() - start, r.usage)
            return OcrResponse(raw_text=r.text, model=client.ocr_model,
                               input_tokens=r.usage.get("input", 0), output_tokens=r.usage.get("output", 0))
    raise OcrFailed("AI가 사진을 읽지 못했습니다.")  # max_attempts가 0일 때
