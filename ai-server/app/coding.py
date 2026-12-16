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
import re
import time
from dataclasses import dataclass, field
from functools import lru_cache
from pathlib import Path

from .config import Settings
from .llm import FatalLLMError, LLMClient, QuotaExceededError, RetryableLLMError
from .masking import mask
from .prompts import Prompt
from .schemas import PopularEntry, SuggestRequest, SuggestResponse
from . import cues, rules
from .symbols import ROMAN, OutputFormatError, output_schema, validate_output

log = logging.getLogger("inksight.coding")

LOW_CONFIDENCE_NO_REASON = 0.3


class SuggestFailed(Exception):
    """다시 요청해도 부호 제안을 만들지 못함(→ 502)."""


class QuotaExceeded(Exception):
    """LLM 회사 사용 한도·잔액 초과(→ 503). 다른 반응도 모두 실패하므로 Spring은 분석 전체를 멈춘다."""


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


ROTATION_NAMES = {"<": "왼쪽으로 돌림 <", ">": "오른쪽으로 돌림 >", "v": "거꾸로 V"}


def norm_rotation(rot: str | None) -> str | None:
    """방향 기호를 <, >, v 가운데 하나로. 바로 본 위치(∧)나 빈 값은 None"""
    if not rot or not rot.strip():
        return None
    r = rot.strip()
    if r in ("<", ">"):
        return r
    if r in ("v", "V", "∨"):
        return "v"
    return None


def visible_fq_table(req: SuggestRequest, by_rotation: bool) -> list:
    """모델에 보여 줄 형태질 표 항목(v5 fq_rotation). 카드를 돌리지 않았으면 돌린 위치 전용 항목은 뺀다.
    돌렸으면 그 방향 항목과 방향 표시 없는 항목을 함께 둔다."""
    if not by_rotation:
        return list(req.fq_table)
    rot = norm_rotation(req.rotation)
    return [e for e in req.fq_table if e.rot is None or e.rot == rot]


def popular_lines(req: SuggestRequest) -> list[str]:
    if not req.populars:
        return ["(없음 — 이 영역에는 평범반응이 없습니다)"]
    return [f"P{i}: {p.description}" for i, p in enumerate(req.populars, 1)]


def user_message(req: SuggestRequest, response_masked: str, reason_masked: str | None,
                 show_fq_table: bool = False, prompt: Prompt | None = None) -> str:
    """반응 1개 입력문. 정답 세트(gold.py model_input)와 같은 줄 형식이다.
    show_fq_table(v4~)이면 형태질 표 항목 이름을 덧붙인다. 형태질 값은 보여 주지 않는다(프로그램이 정함).
    v5 옵션(prompt): 영역 판정 메모, 평범반응 목록, 결정인 단서, 방향 조건을 따른 표 항목."""
    card = ROMAN[req.card_no - 1]
    by_rotation = bool(prompt and prompt.fq_rotation)
    rot = norm_rotation(req.rotation)
    if by_rotation:
        head = f"카드: {card} (방향: {ROTATION_NAMES[rot] if rot else '바로 봄'})"
    else:
        head = f"카드: {card}" + (f" (방향 {req.rotation})" if req.rotation else "")
    lines = [head, f"영역: {area_text(req)}"]
    if prompt and prompt.location_notes and req.location_notes:
        lines += ["영역 판정 메모(프로그램):", *[f"- {n}" for n in req.location_notes]]
    lines += [f"S 후보: {'예' if req.location.space_candidate else '아니오'}",
              f"반응: {response_masked}",
              "질문 단계:",
              reason_masked.strip() if reason_masked and reason_masked.strip() else "(없음)"]
    if prompt and prompt.cues:
        lines.append(cues.render(card, response_masked, reason_masked))
    if show_fq_table:
        names = list(dict.fromkeys(e.item for e in visible_fq_table(req, by_rotation)))
        lines += ["형태질 표 항목(이 영역):", " / ".join(names) if names else "(없음)"]
    if prompt and prompt.popular_list:
        lines += ["평범반응 목록(이 영역):", *popular_lines(req)]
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
    if "z_activities" in first:
        shown["z"] = first["z_activities"]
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
    multiple_z = prompt.version >= 8
    schema = output_schema(prompt.evidence_first, prompt.fq_table, prompt.review_hints, prompt.popular_list, multiple_z)
    delay = s.backoff
    message = user
    for attempt in range(1, s.max_attempts + 1):
        trace.attempts += 1
        try:
            result = await client.complete(prompt.text, message, schema)
            for k, v in result.usage.items():
                trace.usage[k] = trace.usage.get(k, 0) + v
            return validate_output(parse_json(result.text), prompt.fq_table, prompt.review_hints,
                                   prompt.popular_list, multiple_z)
        except QuotaExceededError as e:
            trace.errors.append(str(e))
            raise QuotaExceeded(str(e)) from e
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


def mark_for_review(out: dict, field: str) -> None:
    fields = out.setdefault("uncertain", [])
    if field not in fields:
        fields.append(field)


def _program_rules(out: dict, req: SuggestRequest, v8: bool) -> dict:
    """지도와 S 판단이 다르면 v8에서 검토 대상으로 표시한다."""
    if not req.location.space_candidate:
        if v8 and out["s"]:
            mark_for_review(out, "s")
        elif not v8:
            out["s"] = False
    if not (req.reason and req.reason.strip()):
        out["confidence"] = min(out["confidence"], LOW_CONFIDENCE_NO_REASON)
    return out


def _norm(item: str) -> str:
    return "".join(item.split())


def apply_fq_table(out: dict, req: SuggestRequest, by_rotation: bool = False) -> dict:
    """모델이 고른 표 항목(fq_item)의 형태질을 표에서 꺼내 쓴다(v4~).

    - 목록에 없는 항목 이름이면 버리고(fq_item=None) 모델의 형태질을 그대로 둔다.
    - 형태가 없는 결정인만 있으면(fq none) 건드리지 않는다.
    - 표가 o이고 모델이 +이면 +를 둔다(+는 o 가운데 정교한 것).
    """
    item = out.get("fq_item")
    out["fq_source"] = "ai"
    if not item:
        return out
    # 같은 이름이 방향별로 따로 있으면 카드 방향과 같은 항목, 없으면 방향 표시 없는 항목을 쓴다.
    # (12-12 고침: 전에는 v5에서만 방향을 봐서, v4는 표에서 먼저 나온 줄을 썼다. 예: II D1 "개" 바로 봄 o / 거꾸로 u)
    rot = norm_rotation(req.rotation)
    same = [e for e in visible_fq_table(req, by_rotation) if _norm(e.item) == _norm(item)]
    entry = (next((e for e in same if e.rot == rot), None) or next((e for e in same if e.rot is None), None)
             or next(iter(same), None))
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


def apply_popular(out: dict, req: SuggestRequest, require_agreement: bool = False) -> dict:
    """모델이 고른 평범반응 번호(p_item, 예: "P1")로 P를 정한다(v5~). 목록에 없거나 비었으면 P 아님."""
    item = (out.get("p_item") or "").strip().upper()
    idx = int(item[1:]) if re.fullmatch(r"P[0-9]{1,2}", item) else 0
    out["p_ai"] = out["p"]
    listed = 1 <= idx <= len(req.populars)
    if require_agreement and (out["p"] != listed or (item and not listed)):
        mark_for_review(out, "p")
    if listed and (not require_agreement or out["p"]):
        out["p_item"] = req.populars[idx - 1].description
        out["p"] = True
    else:
        out["p_item"] = None
        out["p"] = False
    out["p_source"] = "list"
    return out


@lru_cache(maxsize=4)
def _z_tables(path: Path) -> dict:
    if not path.is_file():
        return {}
    return json.loads(path.read_text(encoding="utf-8"))


def apply_z_candidates(out: dict, card: str, location: str | None, private_dir: Path) -> None:
    """평가용 대표 기호를 정한다. Spring에는 가능한 후보 전체를 보낸다."""
    allowed = rules.possible_z(out, location)
    candidates = [z for z in out["z_activities"] if z in allowed]
    if len(candidates) != len(out["z_activities"]):
        mark_for_review(out, "z")
    if location == "W" and "ZW" in allowed and "ZW" not in candidates:
        candidates.append("ZW")
    out["z_activities"] = candidates
    values = _z_tables(private_dir / "card-tables.json").get(card, {}).get("z", {})
    out["z"] = max(candidates, key=lambda z: values.get(rules.Z_TABLE_KEYS[z], 0), default="none")


def mentions(text: str, name: str) -> bool:
    """이름이 글에 나오는지. 한 글자 이름(게 등)은 낱말로 쓰였을 때만(뒤에 조사 한 글자까지) 본다.
    Spring RuleChecker.mentions, eval/fq_table._mentions와 같은 규칙(바닷가재의 '게'를 잡지 않으려고)."""
    if len(name) >= 2:
        return name in text
    return any(t.startswith(name) and len(t) <= 2 for t in re.split(r"[\s,.!?]+", text))


def apply_popular_table(out: dict, req: SuggestRequest) -> dict:
    """P를 평범반응 표로 정한다(12-12, popular_list가 아닌 모든 버전). Spring이 보낸 목록(표시 영역의 평범반응,
    W면 카드 전체) 중 모델이 낸 반응내용과 내용 기호가 하나라도 같은 것이 있으면 P. 목록 칸을 보내지 않은 요청이면
    모델의 P를 그대로 둔다. 개발용 230문항(정답 내용 기준) 216개 맞음. 모델 스스로 정한 P는 v4 60문항에서 88%였다.
    12-12 고침: 이름이 정해진 평범반응(names)은 반응·질문 단계·표 항목에 그 이름이 있어야 P. 전에는 카드 I의
    랍스타, V의 모기·토끼도 내용이 A라서 P가 됐다. 정답 내용 기준 개발용 216 → 221개, 시험용 65개 그대로."""
    if "populars" not in req.model_fields_set:
        return out
    text = f"{req.response or ''} {req.reason or ''} {out.get('fq_item') or ''}"
    hit = next((p for p in req.populars if any(c in p.contents for c in out.get("cont", []))
                and (not p.names or any(mentions(text, n) for n in p.names))), None)
    out["p_ai"] = out["p"]
    out["p"] = hit is not None
    out["p_item"] = hit.description if hit else None
    out["p_source"] = "table"
    return out


async def suggest_raw(req: SuggestRequest, client: LLMClient, prompt: Prompt, s: Settings,
                      trace: Trace | None = None) -> tuple[dict, str, str | None]:
    """LLM 출력(짧은 칸 이름)과 가린 원문을 돌려준다. 평가 스크립트도 이 함수를 쓴다."""
    trace = trace or Trace()
    v8 = prompt.version >= 8
    card = ROMAN[req.card_no - 1]
    if v8 and card == "VII":
        # 워크북 표 5-2의 Dd23 조건을 적용한다. 기존 버전용 표는 그대로 읽는다.
        has_area = req.location.code == "W" or bool({"D9", "D1", "D2", "Dd23"}.intersection(req.location.area_codes))
        populars = [PopularEntry(description="D9를 사람의 머리 또는 얼굴로 지각. D1, D2, Dd23을 포함할 수 있으나 "
                                    "D2·Dd23을 썼으면 머리나 얼굴에 해당하는 부분을 D9에 한정해야 함.",
                                 contents=["Hd"])] if has_area else []
        req = req.model_copy(update={"populars": populars})
    response_masked = mask(req.response)
    reason_masked = mask(req.reason)
    user = user_message(req, response_masked, reason_masked, prompt.fq_table, prompt)
    location = None if req.location.uncertain else req.location.code

    def finish(answer: dict) -> dict:
        answer = _program_rules(answer, req, v8)
        if prompt.fq_table:
            answer = apply_fq_table(answer, req, prompt.fq_rotation)
        if prompt.popular_list:
            answer = apply_popular(answer, req, require_agreement=v8)
        else:
            answer = apply_popular_table(answer, req)
        if v8:
            apply_z_candidates(answer, card, location, s.private_data_dir)
        return answer

    def issues_for(answer: dict) -> list[str]:
        issues = rules.check(answer, card, location)
        if v8:
            issues.extend(rules.content_issues(answer["cont"]))
        return issues

    t0 = time.perf_counter()
    try:
        out = finish(await _ask(client, prompt, s, user, trace))
        trace.issues_first = issues_for(out)
        trace.issues = trace.issues_first
        if trace.issues_first and prompt.rule_recheck:
            # 규칙 위반이면 위반 내용을 알려 주고 딱 한 번 다시 묻는다. 실패하거나 더 나빠지면 첫 답을 쓴다
            trace.first = dict(out)
            trace.rechecked = True
            try:
                second = finish(await _ask(client, prompt, s, recheck_message(user, out, trace.issues_first), trace))
                issues2 = issues_for(second)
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
        z_activities=out.get("z_activities"),
        space=out["s"], evidence=out["evidence"], confidence=round(out["confidence"], 3),
        response_masked=response_masked, reason_masked=reason_masked,
        ai_model=client.model, prompt_version=prompt.version,
        fq_item=out.get("fq_item"), uncertain_fields=out.get("uncertain", []),
        alternatives=out.get("alternatives", []),
        p_item=out.get("p_item"), p_source=out.get("p_source", "ai"),
    )
