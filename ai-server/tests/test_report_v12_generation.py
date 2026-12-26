"""보고서 v12 생성 경로 독립 검증. LLM은 StubClient/FakeReportClient로 대체한다."""
import ast
import asyncio
import copy
import inspect
import json

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

import app.report as report
import app.report_api as report_api
from app.config import ROOT
from app.report import FakeReportClient, ReportError, generate_report_draft, report_settings
from app.report_interpretation_v2 import build_control_report_context_v2 as build
from app.report_prompts import build_user_prompt, load_report_prompt
from app.report_schemas import ReportDraftRequest
from tests.v12_support import LABELS, StubClient, dumps, make_summary, offline, section_json, set_path  # noqa: F401

ALLOWED = "[사용 가능한 근거 지표]"
CONTEXT = "[최종 단계별 해석 결과]"
PROMPT = load_report_prompt(ROOT / "prompts", 12)

CASES = {
    "supported": make_summary(adj_d="-1", fm=6),
    "reassess": make_summary(left=2, right=1.5, adj_d="-3"),
    "discarded": make_summary(left=0, right=6, d="-1"),
    "abandoned": make_summary(left=2, right=1.5, lam=1.2),
    "undetermined": set_path(make_summary(left=2, right=1.5, fm=6), "core.L", "-"),
}


def good(summary):
    required = build(summary)["required_evidence"]
    return {
        "content": "내담자의 통제 양상을 잠정적으로 기술한다. "
                   + ", ".join(f"{LABELS[k]} {v}" for k, v in required.items()),
        "evidenceScores": [{"section": "통제와 스트레스 내성",
                            "scores": [{"name": k, "value": v} for k, v in required.items()]}],
    }


def generate(summary, reply):
    client = reply if hasattr(reply, "complete") else StubClient(reply if isinstance(reply, str) else dumps(reply))
    request = ReportDraftRequest(examId=1, summary=summary)
    s = report_settings(provider="fake", backoff=0)
    return asyncio.run(generate_report_draft(request, client, PROMPT, s)), client


# ── 전달 내용 ─────────────────────────────────────────────

@pytest.mark.parametrize("status", CASES)
def test_final_context_reaches_llm_and_report_is_returned(status):
    summary = copy.deepcopy(CASES[status])
    before = copy.deepcopy(summary)
    response, client = generate(summary, good(summary))
    assert response.promptVersion == "v12" and summary == before and len(client.calls) == 1
    system, user, _ = client.calls[0]
    assert system == PROMPT.text
    full = build(summary)
    sent = section_json(user, CONTEXT)
    assert sent["hypothesis_status"] == status
    assert sent == {k: v for k, v in full.items() if k not in {"observed_evidence", "consistency_issues"}}
    assert section_json(user, ALLOWED) == full["required_evidence"]
    returned = {s.name: s.value for sec in response.evidenceScores for s in sec.scores}
    assert returned == full["required_evidence"]


@pytest.mark.parametrize("status", CASES)
def test_raw_summary_is_not_sent(status):
    summary = copy.deepcopy(CASES[status])
    summary["affect"] = {"Afr": 0.777123}
    summary["memo"] = {"note": "원본요약표표식"}
    _, client = generate(summary, good(summary))
    user = client.calls[0][1]
    assert "0.777123" not in user and "원본요약표표식" not in user
    assert "[구조적 요약표]" not in user and "observed_evidence" not in user


def test_qualified_and_independent_findings_reach_llm():
    sent = section_json(generate(CASES["reassess"], good(CASES["reassess"]))[1].calls[0][1], CONTEXT)
    assert sent["qualified_hypothesis"]["rule_id"] == "CONTROL_005" and sent["qualified_hypothesis"]["limitations"]
    sent = section_json(generate(CASES["undetermined"], good(CASES["undetermined"]))[1].calls[0][1], CONTEXT)
    assert [f["scope"] for f in sent["independent_findings"]] == ["indicator_only"] and sent["findings"] == []


@pytest.mark.parametrize("status", CASES)
def test_builtin_fake_client_runs_v12(status):
    client = FakeReportClient(report_settings(provider="fake"))
    response, _ = generate(CASES[status], client)
    assert {s.name for sec in response.evidenceScores for s in sec.scores} == set(build(CASES[status])["required_evidence"])


def test_no_evidence_stops_before_llm_call():
    client = StubClient("{}")
    with pytest.raises(ReportError) as e:
        generate({"core": {}, "x": 1}, client)
    assert e.value.code == "OUTPUT_CHECK_FAILED" and client.calls == []


@pytest.mark.parametrize("bad", [float("nan"), float("inf")])
def test_non_json_numbers_in_summary_are_rejected(bad):
    client = StubClient("{}")
    with pytest.raises(ReportError) as e:
        generate(set_path(make_summary(), "core.SumV", bad), client)
    assert (e.value.status_code, e.value.code, client.calls) == (422, "INVALID_SUMMARY", [])


def test_engine_failure_becomes_rag_error(monkeypatch):
    import app.report_interpretation_v2 as engine
    monkeypatch.setattr(engine, "load_control_knowledge_v2", lambda: (_ for _ in ()).throw(OSError("x")))
    with pytest.raises(ReportError) as e:
        generate(make_summary(), "{}")
    assert e.value.code == "RAG_PREPARATION_FAILED"


def test_v12_user_prompt_requires_context():
    for kwargs in ({"allowed_evidence": "{}"}, {"control_context": "{}"}, {"allowed_evidence": " ", "control_context": "{}"}):
        with pytest.raises(ValueError):
            build_user_prompt("{}", version=12, **kwargs)


# ── 잘못된 응답 ───────────────────────────────────────────

BASE = CASES["supported"]  # core.L=0.5, core.FM=6, core.EA="6.5", core.Adj D="-1"


def scores(out):
    return out["evidenceScores"][0]["scores"]


def score(out, name):
    return next(s for s in scores(out) if s["name"] == name)


def setv(name, value):
    return lambda o: score(o, name).update(value=value)


BAD_EVIDENCE = {
    "missing": lambda o: scores(o).pop(),
    "duplicate": lambda o: scores(o).append(dict(scores(o)[0])),
    "duplicate_other_section": lambda o: o["evidenceScores"].append({"section": "기타", "scores": [dict(scores(o)[0])]}),
    "unknown_path": lambda o: scores(o).append({"name": "core.XYZ", "value": 1}),
    "observed_but_not_allowed": lambda o: scores(o).append({"name": "core.R", "value": 22}),
    "short_name": lambda o: score(o, "core.EA").update(name="EA"),
    "wrong_value": setv("core.FM", 7),
    "string_to_number": setv("core.EA", 6.5),
    "number_to_string": setv("core.FM", "6"),
    "reformatted_string": setv("core.EA", "6.50"),
    "bool": setv("core.FM", True),
    "null": setv("core.FM", None),
    "object": setv("core.FM", {"v": 6}),
    "nan": setv("core.L", float("nan")),
    "infinity": setv("core.L", float("inf")),
}
BAD_TEXT = {
    "field": "hypothesis_status 기준",
    "field_case_and_zero_width": "Qualified_\u200bHypothesis",
    "path_not_required": "근거는 core.Adj es 이다",
    "path_unavailable_style": "specialIndices.CDI.score 참고",
}
BAD_STRUCTURE = {
    "not_json": "보고서입니다", "code_fence": "```json\n{}\n```", "array": "[]", "empty": "", "blank": "  ",
    "no_scores": dumps({"content": "본문"}), "empty_scores": dumps({"content": "본문", "evidenceScores": []}),
    "null_content": dumps({"content": None, "evidenceScores": good(BASE)["evidenceScores"]}),
    "number_content": dumps({"content": 1, "evidenceScores": good(BASE)["evidenceScores"]}),
    "blank_content": dumps({"content": " ", "evidenceScores": good(BASE)["evidenceScores"]}),
}


def broken(kind):
    out = good(BASE)
    if kind in BAD_EVIDENCE:
        BAD_EVIDENCE[kind](out)
    else:
        out["content"] += " " + BAD_TEXT[kind]
    return out


@pytest.mark.parametrize("kind", [*BAD_EVIDENCE, *BAD_TEXT])
def test_bad_output_is_never_returned(kind):
    """오류 종류와 관계없이 잘못된 보고서가 정상 응답으로 나가지 않는다."""
    with pytest.raises(Exception):
        generate(BASE, broken(kind))


@pytest.mark.parametrize("kind", [*BAD_EVIDENCE, *BAD_TEXT])
def test_bad_output_raises_report_error(kind):
    """잘못된 LLM 응답은 TypeError가 아니라 ReportError(502, OUTPUT_CHECK_FAILED)여야 한다."""
    with pytest.raises(ReportError) as e:
        generate(BASE, broken(kind))
    assert (e.value.status_code, e.value.code) == (502, "OUTPUT_CHECK_FAILED")


@pytest.mark.parametrize("kind", BAD_STRUCTURE)
def test_bad_structure_raises_report_error(kind):
    with pytest.raises(ReportError) as e:
        generate(BASE, BAD_STRUCTURE[kind])
    assert e.value.code == "OUTPUT_CHECK_FAILED"


def test_output_check_failed_is_always_called_with_message():
    tree = ast.parse(inspect.getsource(report))
    lines = [n.lineno for n in ast.walk(tree) if isinstance(n, ast.Call)
             and getattr(n.func, "id", None) == "output_check_failed" and not n.args and not n.keywords]
    assert lines == [], f"인자 없는 호출 줄: {lines}"


def test_http_returns_contract_error_for_bad_v12_output(monkeypatch):
    monkeypatch.setattr(report_api, "load_report_prompt", lambda *_: PROMPT)
    app = FastAPI()
    app.include_router(report_api.create_report_router(report_settings(provider="fake"), StubClient(dumps(broken("missing")))))
    r = TestClient(app, raise_server_exceptions=False).post(
        report_api.DRAFT_PATH, json={"examId": 1, "summary": BASE})
    assert r.status_code == 502 and r.json()["error"]["code"] == "OUTPUT_CHECK_FAILED"


def test_http_success_for_v12(monkeypatch):
    monkeypatch.setattr(report_api, "load_report_prompt", lambda *_: PROMPT)
    app = FastAPI()
    app.include_router(report_api.create_report_router(report_settings(provider="fake"), StubClient(dumps(good(BASE)))))
    r = TestClient(app).post(report_api.DRAFT_PATH, json={"examId": 1, "summary": BASE})
    assert r.status_code == 200 and r.json()["promptVersion"] == "v12"


def test_builtin_fake_client_reports_broken_prompt_as_report_error():
    client = FakeReportClient(report_settings(provider="fake"))
    with pytest.raises(ReportError):
        asyncio.run(client.complete("s", CONTEXT + "\n{}"))


# ── 숫자 동일성·자료형 ─────────────────────────────────────

@pytest.mark.parametrize("name,sent,expected", [("core.FM", 6.0, 6), ("core.L", 1, 1.0)])
def test_same_json_number_is_accepted_and_restored(name, sent, expected):
    summary = make_summary(adj_d="-1", fm=6, left=3, right=4, lam=1.0)
    out = good(summary)
    score(out, name)["value"] = sent
    response, _ = generate(summary, out)
    value = next(s.value for sec in response.evidenceScores for s in sec.scores if s.name == name)
    assert value == expected and type(value) is type(expected)


# ── 노출 검사 ─────────────────────────────────────────────

def context_keys(value):
    if isinstance(value, dict):
        for k, v in value.items():
            yield k
            yield from context_keys(v)
    elif isinstance(value, list):
        for v in value:
            yield from context_keys(v)


INTERNAL_KEYS = sorted({k for s in CASES.values() for k in context_keys(build(s)) if "_" in k and "." not in k})


@pytest.mark.parametrize("token", [*INTERNAL_KEYS, "CONTROL_005", "control-012", "core.EA", "core\\.EA", "core . SumV",
                                   "evidenceScores", "conditional_hypothesis"])
@pytest.mark.parametrize("where", ["content", "section"])
def test_internal_names_are_blocked(token, where):
    out = good(BASE)
    if where == "content":
        out["content"] += f" ({token})"
    else:
        out["evidenceScores"][0]["section"] = f"통제 {token}"
    with pytest.raises(Exception):
        generate(BASE, out)


@pytest.mark.parametrize("sentence", ["Z score. D 점수는 해석하지 않는다.", "T-score. EA를 함께 검토한다."])
def test_normal_sentence_is_not_mistaken_for_internal_path(sentence):
    out = good(BASE)
    out["content"] += " " + sentence
    generate(BASE, out)


# ── 프롬프트 정책 ─────────────────────────────────────────

def test_prompt_states_core_policies():
    text = PROMPT.text
    for phrase in ("폐기 또는 중단된 가설은 복원하지 않는다", "성인 또는 아동으로 가정하지 않는다", "recent_control이 제공되지 않으면",
                   "최상위 필드는 content와 evidenceScores만 허용한다", "점수를 재계산하지 않는다"):
        assert phrase in text
