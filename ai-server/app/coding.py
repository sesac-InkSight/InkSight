"""부호 제안 처리: 가리기 → 프롬프트 + 입력으로 LLM 호출 → 출력 형식 검사 → (실패 시 다시 요청)
→ (프롬프트 옵션 rule_recheck이면) 기호 조합 규칙 위반 시 위반 내용을 알려 주고 한 번 다시 묻기.

재요청 규칙(노션 API 명세서):
- 반응 하나당 처음 요청 포함 최대 3번(AI_MAX_ATTEMPTS).
- 다시 요청: 요청 과다(429), LLM 서버 오류(5xx), 시간 초과, 출력 형식 오류.
- 다시 요청하지 않음: 요청 오류(400), 인증 실패(401·403), 답변 거절.
- 기다리는 간격은 AI_RETRY_BACKOFF_SECONDS에서 시작해 두 배씩 늘린다.
"""
import asyncio
import json
import logging
import time
from dataclasses import dataclass, field

from .config import Settings
from .llm import FatalLLMError, LLMClient, RetryableLLMError
from .masking import mask
from .prompts import Prompt
from .schemas import SuggestRequest, SuggestResponse
from . import rules
from .symbols import ROMAN, OutputFormatError, output_schema, validate_output

log = logging.getLogger("inksight.coding")

LOW_CONFIDENCE_NO_REASON = 0.3


class SuggestFailed(Exception):
    """다시 요청해도 부호 제안을 만들지 못함(→ 502)."""


@dataclass
class Trace:
    """요청 1건의 기록. 원문은 담지 않는다."""
    attempts: int = 0  # LLM 요청 횟수(형식 오류 재요청·규칙 다시 묻기 포함)
    errors: list = field(default_factory=list)
    usage: dict = field(default_factory=dict)
    seconds: float = 0.0
    issues_first: list = field(default_factory=list)  # 첫 답의 기호 조합 규칙 위반
    issues: list = field(default_factory=list)  # 최종 답의 규칙 위반
    rechecked: bool = False  # 규칙 위반으로 한 번 다시 물었는지
    first: dict | None = None  # 다시 묻기 전 첫 답(평가에서 효과를 나눠 보려고)


def area_text(req: SuggestRequest) -> str:
    loc = req.location
    if loc.uncertain or not loc.code:
        return "확인 필요(프로그램이 정하지 못함)"
    if loc.code == "W":
        return "W"
    return ", ".join(loc.area_codes) if loc.area_codes else loc.code


def user_message(req: SuggestRequest, response_masked: str, reason_masked: str | None,
                 show_fq_table: bool = False) -> str:
    """반응 1개 입력문. 정답 세트(gold.py model_input)와 같은 줄 형식이다.
    show_fq_table(v4~)이면 형태질 표 항목 이름을 덧붙인다. 형태질 값은 보여 주지 않는다(프로그램이 정함)."""
    card = ROMAN[req.card_no - 1]
    lines = [f"카드: {card}" + (f" (방향 {req.rotation})" if req.rotation else ""),
             f"영역: {area_text(req)}",
             f"S 후보: {'예' if req.location.space_candidate else '아니오'}",
             f"반응: {response_masked}",
             "질문 단계:",
             reason_masked.strip() if reason_masked and reason_masked.strip() else "(없음)"]
    if show_fq_table:
        names = list(dict.fromkeys(e.item for e in req.fq_table))
        lines += ["형태질 표 항목(이 영역):", " / ".join(names) if names else "(없음)"]
    return "\n".join(lines)


def parse_json(text: str) -> dict:
    try:
        return json.loads(text)
    except json.JSONDecodeError:
        # 구조화 출력이면 생기지 않지만, 앞뒤에 글이 붙은 경우를 한 번 더 살핀다
        start, end = text.find("{"), text.rfind("}")
        if start >= 0 and end > start:
            try:
                return json.loads(text[start:end + 1])
            except json.JSONDecodeError:
                pass
        raise OutputFormatError("JSON 오류") from None


def recheck_message(user: str, first: dict, issues: list[str]) -> str:
    """규칙 위반 답을 다시 판단하게 하는 입력문. 원래 입력 + 이전 답 + 위반 목록."""
    shown = {k: first[k] for k in ("dq", "det", "fq", "pair", "cont", "p", "z", "sp", "s")}
    return "\n".join([
        user, "",
        "이전 답:", json.dumps(shown, ensure_ascii=False), "",
        "프로그램의 기호 조합 규칙 검사에서 다음 문제가 나왔습니다:",
        *[f"- {i}" for i in issues], "",
        "반응과 질문 단계를 다시 보고, 규칙에 맞게 판단해 전체 JSON을 다시 내세요. "
        "규칙에 맞추려고 수검자가 말하지 않은 기호를 새로 넣지는 마세요.",
    ])


async def _ask(client: LLMClient, prompt: Prompt, s: Settings, user: str, trace: Trace) -> dict:
    """LLM에 한 번 묻고 형식을 검사한다. 재요청 규칙(맨 위 설명)대로 최대 AI_MAX_ATTEMPTS번."""
    schema = output_schema(prompt.evidence_first, prompt.fq_table, prompt.review_hints)
    delay = s.backoff
    message = user
    for attempt in range(1, s.max_attempts + 1):
        trace.attempts += 1
        try:
            result = await client.complete(prompt.text, message, schema)
            for k, v in result.usage.items():
                trace.usage[k] = trace.usage.get(k, 0) + v
            return validate_output(parse_json(result.text), prompt.fq_table, prompt.review_hints)
        except FatalLLMError as e:
            trace.errors.append(str(e))
            raise SuggestFailed(str(e)) from e
        except (RetryableLLMError, OutputFormatError) as e:
            trace.errors.append(f"{type(e).__name__}: {e}")
            if isinstance(e, OutputFormatError) and prompt.format_feedback:
                message = f"{user}\n\n이전 답의 형식 문제: {e}. 이 문제를 고쳐서 전체 JSON을 다시 내세요."
            if attempt == s.max_attempts:
                raise SuggestFailed(str(e)) from e
            await asyncio.sleep(delay)
            delay *= 2
    raise SuggestFailed("요청 횟수 초과")  # pragma: no cover


def _program_rules(out: dict, req: SuggestRequest) -> dict:
    """프로그램 규칙: S 후보가 아니면 S가 될 수 없고, 질문 단계가 비면 확신도를 낮춘다."""
    if not req.location.space_candidate:
        out["s"] = False
    if not (req.reason and req.reason.strip()):
        out["confidence"] = min(out["confidence"], LOW_CONFIDENCE_NO_REASON)
    return out


def _norm(item: str) -> str:
    return "".join(item.split())


def apply_fq_table(out: dict, req: SuggestRequest) -> dict:
    """모델이 고른 표 항목(fq_item)의 형태질을 표에서 꺼내 쓴다(v4~).

    - 목록에 없는 항목 이름이면 버리고(fq_item=None) 모델의 형태질을 그대로 둔다.
    - 형태가 없는 결정인만 있으면(fq none) 건드리지 않는다.
    - 표가 o이고 모델이 +이면 +를 둔다(+는 o 가운데 정교한 것).
    """
    item = out.get("fq_item")
    out["fq_source"] = "ai"
    if not item:
        return out
    entry = next((e for e in req.fq_table if _norm(e.item) == _norm(item)), None)
    if entry is None:
        out["fq_item"] = None
        return out
    out["fq_item"] = entry.item
    if all(rules.base_of(d) in rules.NO_FORM for d in out["det"]):
        return out
    out["fq_ai"] = out["fq"]
    out["fq"] = "+" if entry.fq == "o" and out["fq"] == "+" else entry.fq
    out["fq_source"] = "table"
    return out


async def suggest_raw(req: SuggestRequest, client: LLMClient, prompt: Prompt, s: Settings,
                      trace: Trace | None = None) -> tuple[dict, str, str | None]:
    """LLM 출력(짧은 칸 이름)과 가린 원문을 돌려준다. 평가 스크립트도 이 함수를 쓴다."""
    trace = trace or Trace()
    response_masked = mask(req.response)
    reason_masked = mask(req.reason)
    user = user_message(req, response_masked, reason_masked, prompt.fq_table)

    def finish(answer: dict) -> dict:
        answer = _program_rules(answer, req)
        return apply_fq_table(answer, req) if prompt.fq_table else answer

    location = None if req.location.uncertain else req.location.code
    t0 = time.perf_counter()
    try:
        out = finish(await _ask(client, prompt, s, user, trace))
        trace.issues_first = rules.check(out, req.card_no, location)
        trace.issues = trace.issues_first
        if trace.issues_first and prompt.rule_recheck:
            # 규칙 위반이면 위반 내용을 알려 주고 딱 한 번 다시 묻는다. 실패하거나 더 나빠지면 첫 답을 쓴다
            trace.first = dict(out)
            trace.rechecked = True
            try:
                second = finish(await _ask(client, prompt, s, recheck_message(user, out, trace.issues_first), trace))
                issues2 = rules.check(second, req.card_no, location)
                if len(issues2) <= len(trace.issues_first):
                    out, trace.issues = second, issues2
            except SuggestFailed as e:
                trace.errors.append(f"다시 묻기 실패(첫 답 사용): {e}")
    finally:
        trace.seconds = time.perf_counter() - t0
    return out, response_masked, reason_masked


async def suggest(req: SuggestRequest, client: LLMClient, prompt: Prompt, s: Settings) -> SuggestResponse:
    trace = Trace()
    try:
        out, response_masked, reason_masked = await suggest_raw(req, client, prompt, s, trace)
    finally:
        # 시간 제한 값을 정하려고 걸린 시간·횟수·토큰만 남긴다(반응 원문은 남기지 않음)
        log.info("coding exam=%s no=%s card=%s attempts=%s seconds=%.2f usage=%s rechecked=%s "
                 "rule_issues=%s->%s errors=%s",
                 req.exam_id, req.response_no, req.card_no, trace.attempts, trace.seconds, trace.usage,
                 trace.rechecked, len(trace.issues_first), len(trace.issues), trace.errors)
    return SuggestResponse(
        exam_id=req.exam_id, response_no=req.response_no,
        dq=out["dq"], determinants=out["det"], fq=out["fq"], pair=out["pair"], contents=out["cont"],
        popular=out["p"], z_activity=None if out["z"] == "none" else out["z"], specials=out["sp"],
        space=out["s"], evidence=out["evidence"], confidence=round(out["confidence"], 3),
        response_masked=response_masked, reason_masked=reason_masked,
        ai_model=client.model, prompt_version=prompt.version,
        fq_item=out.get("fq_item"), uncertain_fields=out.get("uncertain", []),
        alternatives=out.get("alternatives", []),
    )
