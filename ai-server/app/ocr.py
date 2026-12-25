"""검사지 사진 읽기(OCR). 사진 한 장에서 카드 번호와 반응·질문 단계 글, 행 위치만 읽는다.

- 부호·영역 기호(W/D/Dd)는 정하지 않는다. 읽은 글은 초안이며 사람이 확인하기 전에는 검사 기록이 아니다.
- JSON 형식 검사는 Spring이 한다. 여기서는 모델이 돌려준 글을 그대로 넘긴다.
- 로그에는 걸린 시간·횟수·토큰만 남기고 사진이나 읽은 글은 남기지 않는다.
"""
import asyncio
import io
import json
import logging
import random
import time

from .config import ROOT, Settings
from .llm import FatalLLMError, LLMClient, OutputTooLongError, QuotaExceededError, RetryableLLMError
from .schemas import OcrResponse

log = logging.getLogger("inksight")

PROMPT = (ROOT / "prompts" / "ocr-v1.md").read_text(encoding="utf-8")
REVIEW_PROMPT = (ROOT / "prompts" / "ocr-review-v1.md").read_text(encoding="utf-8")

CROP_MARGIN = 0.01  # 행 위·아래에 덧붙이는 여백(사진 높이 비율). 모델이 준 좌표가 조금 어긋나도 글이 잘리지 않게 한다
REVIEW_PARALLEL = 4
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


def _crop(jpeg: bytes, box: dict, reach: float = 0.0) -> bytes | None:
    """rowBox(사진 전체를 1로 본 비율)의 세로 범위로 한 행을 잘라 JPEG로 돌려준다. 좌표가 이상하면 None.
    reach는 다음 행이 시작하는 높이다. 모델이 준 h가 줄바꿈된 아랫줄을 빼먹어도 다음 행 직전까지는 이 행으로 보고 자른다.
    가로는 사진 전체 폭을 쓴다. 1차 모델이 준 x·w가 손글씨 끝보다 안쪽이라 오른쪽 글자가 잘린 적이 있다."""
    from PIL import Image

    try:
        y, h = float(box["y"]), float(box["h"])
        if h <= 0:
            return None
        with Image.open(io.BytesIO(jpeg)) as img:
            img.load()
            width, height = img.size
            top, bottom = max(0.0, y - CROP_MARGIN), min(1.0, max(y + h, reach) + CROP_MARGIN)
            if bottom <= top:
                return None
            piece = img.convert("RGB").crop((0, round(top * height), width, round(bottom * height)))
        out = io.BytesIO()
        piece.save(out, "JPEG", quality=92)
        return out.getvalue()
    except (KeyError, TypeError, ValueError, OSError):
        return None


def _top(row: dict) -> float:
    try:
        return float(row["rowBox"]["y"])
    except (KeyError, TypeError, ValueError):
        return 0.0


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


async def _review(jpeg: bytes, draft: dict, client: LLMClient, s: Settings,
                  seconds_left: float | None = None) -> tuple[int, int, int]:
    """1차가 "확인 필요"로 표시한 행만 잘라 더 좋은 모델로 다시 읽는다. (다시 읽은 행 수, 입력·출력 토큰)을 돌려준다.
    다시 읽기가 실패하면 그 행은 1차 결과를 그대로 둔다(비용만 더 들고 결과는 나빠지지 않는다)."""
    rows = [r for c in draft.get("cards") or [] if isinstance(c, dict) for r in c.get("responses") or []
            if isinstance(r, dict) and r.get("needsReview") and isinstance(r.get("rowBox"), dict)]
    rows.sort(key=lambda r: r.get("confidence") if isinstance(r.get("confidence"), (int, float)) else 0.0)  # 상한을 넘으면 불확실한 행부터
    if len(rows) > s.ocr_review_max_rows:
        log.warning("ocr 다시 읽기 행이 너무 많아 앞 %s행만 읽음 (표시된 행 %s)", s.ocr_review_max_rows, len(rows))
        rows = rows[:s.ocr_review_max_rows]
    starts = sorted(_top(r) for c in draft.get("cards") or [] if isinstance(c, dict) for r in c.get("responses") or []
                    if isinstance(r, dict) and isinstance(r.get("rowBox"), dict))
    gate = asyncio.Semaphore(REVIEW_PARALLEL)
    done = {"rows": 0, "input": 0, "output": 0}

    async def one(row: dict) -> None:
        top = _top(row)
        piece = _crop(jpeg, row["rowBox"], next((y for y in starts if y > top + 1e-6), 0.0))
        if piece is None:
            return
        async with gate:
            try:
                r = await client.read_image(piece, REVIEW_PROMPT, model=s.ocr_review_model)
            except Exception as e:  # 다시 읽기는 덤이다. 어떤 실패든 1차 결과를 지키고 종류만 남긴다
                log.warning("ocr 다시 읽기 실패: %s", type(e).__name__)
                return
        done["input"] += r.usage.get("input", 0)
        done["output"] += r.usage.get("output", 0)
        got = _json_of(r.text)
        if not got or not isinstance(got.get("responseText"), str) or not isinstance(got.get("inquiryText"), str):
            return
        if not (got["responseText"].strip() or got["inquiryText"].strip()):
            return  # 비어 있으면 1차 글을 잃지 않는다
        if len(got["responseText"].strip() + got["inquiryText"].strip()) < 0.7 * len(
                str(row.get("responseText", "")).strip() + str(row.get("inquiryText", "")).strip()):
            row["needsReview"], row["note"] = True, "다시 읽은 글이 처음보다 많이 짧아 줄이 빠졌을 수 있음"
            return  # 한 줄을 통째로 놓친 것일 수 있다. 처음 글을 지키고 사람이 보게 한다
        row["responseText"], row["inquiryText"] = got["responseText"], got["inquiryText"]
        row["needsReview"] = bool(got.get("needsReview", True))
        row["note"] = got["note"] if isinstance(got.get("note"), str) else ""
        if isinstance(got.get("confidence"), (int, float)):
            row["confidence"] = got["confidence"]
        done["rows"] += 1

    try:
        # 시간이 다 되면 거기서 멈춘다. 이미 다시 읽은 행은 그대로 쓰고 나머지는 1차 결과를 둔다
        await asyncio.wait_for(asyncio.gather(*(one(r) for r in rows)), timeout=seconds_left)
    except asyncio.TimeoutError:
        log.warning("ocr 다시 읽기 시간 초과로 중단 (다시 읽은 행 %s/%s)", done["rows"], len(rows))
    return done["rows"], done["input"], done["output"]


async def read(jpeg: bytes, client: LLMClient, s: Settings) -> OcrResponse:
    start = time.monotonic()
    for attempt in range(1, s.max_attempts + 1):
        left = s.ocr_budget - (time.monotonic() - start)
        if left <= 0:
            log.warning("ocr 시간 예산(%ss)을 넘겨 포기", s.ocr_budget)
            raise OcrFailed("사진을 읽는 데 너무 오래 걸렸습니다. 잠시 뒤 다시 시도해 주세요.")
        try:
            r = await asyncio.wait_for(client.read_image(jpeg, PROMPT), timeout=left)
        except asyncio.TimeoutError as e:
            log.warning("ocr 시간 예산(%ss)을 넘겨 포기", s.ocr_budget)
            raise OcrFailed("사진을 읽는 데 너무 오래 걸렸습니다. 잠시 뒤 다시 시도해 주세요.") from e
        except QuotaExceededError as e:
            raise QuotaExceeded(str(e)) from e
        except OutputTooLongError as e:
            raise OcrFailed("한 장에 반응이 너무 많아 끝까지 읽지 못했습니다. 카드별로 나누어 찍어 다시 올려 주세요.", 422) from e
        except RetryableLLMError as e:
            log.warning("ocr 다시 요청 %s/%s: %s", attempt, s.max_attempts, e)
            if attempt == s.max_attempts:
                raise OcrFailed("AI가 사진을 읽지 못했습니다. 잠시 뒤 다시 시도해 주세요.") from e
            wait = s.backoff * 2 ** (attempt - 1)
            if e.rate_limited:
                # 분당 한도는 몇 초 안에 풀리지 않는다. 여러 장이 한꺼번에 다시 몰리지 않게 조금씩 흩는다
                wait = max(wait * 10, min(e.retry_after, MAX_RETRY_AFTER)) * (1 + random.random() / 4)
                if wait >= s.ocr_budget - (time.monotonic() - start):
                    raise OcrFailed("AI 요청이 몰려 사진을 읽지 못했습니다. 잠시 뒤 다시 시도해 주세요.") from e
            await asyncio.sleep(wait)
        except FatalLLMError as e:
            log.warning("ocr 실패: %s", e)
            raise OcrFailed("AI가 이 사진을 처리하지 못했습니다.") from e
        else:
            log.info("ocr attempts=%s seconds=%.2f usage=%s", attempt, time.monotonic() - start, r.usage)
            res = OcrResponse(raw_text=r.text, model=client.ocr_model,
                              input_tokens=r.usage.get("input", 0), output_tokens=r.usage.get("output", 0))
            draft = _json_of(r.text)
            if draft is None:
                return res
            if _flag_low_confidence(draft, s.ocr_review_confidence):
                res.raw_text = json.dumps(draft, ensure_ascii=False)  # 다시 읽지 못해도 사람에게 "확인 필요"로 보인다
            if not s.ocr_review_model:
                return res
            n, tokens_in, tokens_out = await _review(jpeg, draft, client, s,
                                                     max(1.0, s.ocr_budget - (time.monotonic() - start)))
            log.info("ocr 다시 읽음 rows=%s input=%s output=%s", n, tokens_in, tokens_out)
            res.input_tokens += tokens_in  # 다시 읽기가 실패해도 이미 쓴 토큰은 센다
            res.output_tokens += tokens_out
            if n:
                res.raw_text = json.dumps(draft, ensure_ascii=False)
                res.model = f"{client.ocr_model} + {s.ocr_review_model}"
            return res
    raise OcrFailed("AI가 사진을 읽지 못했습니다.")  # max_attempts가 0일 때
