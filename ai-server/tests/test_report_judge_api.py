"""보고서 평가 API(#97) POST /internal/reports/judge. 가짜 LLM만 쓰며 외부 호출이 없다."""
import asyncio
import json
import logging
import re
from pathlib import Path

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

import app.report_judge_api as judge_api
from app.config import load_settings
from app.llm import FatalLLMError, QuotaExceededError, RetryableLLMError
from app.main import create_app
from app.report import FakeReportClient, ReportError, report_settings
from app.report_api import create_report_router
from app.report_evidence_restore import java_string, restore_evidence_types
from app.report_interpretation_v2 import build_control_report_context_v2 as build
from app.report_prompts import PROMPT_VERSION
from app.report_judge_runner import FakeJudgeClient, judge_settings, make_judge_client
from tests.test_report_v16_judge_v5 import EVERY, generate, judge_data, numbers, reply_for, verdict
from tests.v12_support import StubClient, dumps, make_summary, offline  # noqa: F401

URL = "/internal/reports/judge"
SECRET = "합성비밀문장"
SUMMARY = make_summary(adj_d="-3", left=2, right=1.5, lam=0.57, r=22, es=16, adj_es=12,
                       eb_left=6, eb_right=10, sum_c=4, sum_v=1)
USAGE = {"input": 1000, "output": 300, "cache_read": 200, "cache_write": 0}


def stored(value):
    """ServerReportAi가 저장하는 문자열"""
    return "null" if value is None else value if isinstance(value, str) else java_string(value)


def body(summary=SUMMARY, **changed):
    response, _ = generate(summary)
    basis = {f"{s.section} / {x.name}": stored(x.value) for s in response.evidenceScores for x in s.scores}
    return {"examId": 1, "summary": summary, "content": response.content, "basis": basis, "reportVersion": PROMPT_VERSION, **changed}


def client_for(reply, usage=USAGE):
    return StubClient(reply if isinstance(reply, str) else dumps(reply), model="gpt-6.1-terra", usage=usage)


def http(client):
    app = FastAPI()
    app.include_router(create_report_router(report_settings(provider="fake"), FakeReportClient(), client))
    return TestClient(app, raise_server_exceptions=False)


class Raising(StubClient):
    def __init__(self, error):
        super().__init__("", model="gpt-6.1-terra")
        self.error = error

    async def complete(self, system, user, schema=None):
        self.calls.append((system, user, schema))
        raise self.error


def test_backend_judges_the_version_that_is_generated():
    """프롬프트 버전만 올리면 새 보고서의 평가가 모두 거절된다. Java 상수와 평가 쪽(report_judge_*)을 함께 바꾼다."""
    java = Path(__file__).parents[2] / "backend/src/main/java/com/inksight/exam/ExamReportJudgeStorage.java"
    assert re.findall(r'REPORT_VERSION = "(v\d+)"', java.read_text(encoding="utf-8")) == [PROMPT_VERSION]


@pytest.mark.parametrize("name", EVERY)
def test_generated_reports_can_be_evaluated_from_their_stored_form(name):
    """생성 → 백엔드 문자열 저장 → 평가. 근거의 자료형이 모두 복원돼야 한다."""
    sent = body(EVERY[name])
    llm = client_for(verdict(sent["content"][:10]))
    r = http(llm).post(URL, json=sent)
    assert r.status_code in (200, 502), r.text
    data = judge_data(llm)
    given = {x["name"]: x["value"] for s in data["evidence_scores"] for x in s["scores"]}
    required = build(EVERY[name])["required_evidence"]
    assert given == required
    assert {k: type(v) for k, v in given.items()} == {k: type(v) for k, v in required.items()}


def test_success_response_matches_what_the_backend_stores():
    sent = body()
    llm = client_for(verdict(sent["content"][:10]))
    r = http(llm).post(URL, json=sent)
    assert r.status_code == 200, r.text
    out = r.json()
    assert set(out) == {"metadata", "deterministic_evaluation", "judge_evaluation", "score_summary", "review_status"}
    meta = out["metadata"]
    assert (meta["report_version"], meta["judge_prompt_version"], meta["judge_prompt_fingerprint"], meta["judge_model"]) == (
        "v16", "v5", "575a79729872", "gpt-6.1-terra")
    assert (meta["usage"]["input_tokens"], meta["usage"]["output_tokens"], meta["usage"]["cached_tokens"]) == (1200, 300, 200)
    assert meta["usage"]["estimated_cost_usd"] > 0 and meta["elapsed_seconds"] >= 0
    assert out["deterministic_evaluation"]["required_evidence_check"]["passed"] is True
    assert set(out["score_summary"]) == {"clinical", "writing_quality"}
    assert len(llm.calls) == 1 and judge_data(llm)["report_content"] == sent["content"]


@pytest.mark.parametrize("change", [
    {"통제 / core.없는지표": "1"}, {"통제 / core.EA": "99"}, {"통제 / core.EA": "null"}, {"구분자없음": "1"}])
def test_mismatched_evidence_is_refused_before_the_call(change):
    sent = body()
    name = next(iter(change)).split(" / ")[-1]
    sent["basis"] = {k: v for k, v in sent["basis"].items() if not k.endswith(" / " + name)} | change
    llm = client_for("{}")
    r = http(llm).post(URL, json=sent)
    assert (r.status_code, r.json()["error"]["code"]) == (422, "INVALID_JUDGE_EVIDENCE")
    if "구분자없음" not in change:
        assert r.json()["metadata"] == {"unresolved_paths": [name]}
    assert llm.calls == []


@pytest.mark.parametrize("original,value,resolved", [
    (None, "null", True), (None, "", False), (None, "None", False), (None, "0", False),
    ("null", "null", True), (0, "null", False), (False, "null", False), ("", "null", False), ("", "", True),
    (True, "true", True), (1, "1", True), (1, "1.0", False), (1.0, "1.0", True), (1.0, "1", False), ("1", "1", True)])
def test_null_and_scalar_types_are_restored_exactly(original, value, resolved):
    result = restore_evidence_types({"core": {"X": original}}, [{"section": "s", "scores": [{"name": "core.X", "value": value}]}])
    assert result["unresolved_paths"] == ([] if resolved else ["core.X"])
    got = result["evidence_scores"][0]["scores"][0]["value"]
    if resolved:
        assert got == original and type(got) is type(original)
    else:
        assert got == value


@pytest.mark.parametrize("value", ["null", None])
def test_null_for_a_path_missing_from_the_summary_is_not_restored(value):
    result = restore_evidence_types({"core": {"X": 1}}, [{"section": "s", "scores": [{"name": "core.Y", "value": value}]}])
    assert (result["restored_paths"], result["unresolved_paths"]) == ([], ["core.Y"])


@pytest.mark.parametrize("change", [
    {"reportVersion": "v15"}, {"reportVersion": None}, {"examId": 0}, {"summary": {}}, {"basis": {}}, {"basis": {"a / b": 1}},
    {"content": ""}, {"content": "  \n"}, {"text": SECRET}])
def test_invalid_requests_do_not_echo_the_input(change, caplog):
    llm = client_for("{}")
    with caplog.at_level(logging.DEBUG):
        r = http(llm).post(URL, json={**body(), **change})
    assert (r.status_code, r.json()["error"]["code"]) == (422, "INVALID_JUDGE_REQUEST")
    assert SECRET not in r.text + caplog.text and llm.calls == []


@pytest.mark.parametrize("error,status,code", [
    (QuotaExceededError(SECRET), 503, "QUOTA_EXCEEDED"), (FatalLLMError(SECRET), 502, "JUDGE_LLM_CALL_FAILED"),
    (RetryableLLMError(SECRET), 502, "JUDGE_LLM_CALL_FAILED"), (RuntimeError(SECRET), 500, "JUDGE_INTERNAL_ERROR")])
def test_llm_errors_are_mapped_once_without_leaking(error, status, code, caplog):
    llm = Raising(error)
    with caplog.at_level(logging.DEBUG):
        r = http(llm).post(URL, json=body())
    assert (r.status_code, r.json()["error"]["code"]) == (status, code)
    assert len(llm.calls) == 1, "재시도하지 않는다"
    assert SECRET not in r.text + caplog.text
    if status != 500:
        assert r.json()["metadata"]["judge_model"] == "gpt-6.1-terra" and r.json()["metadata"]["usage"] is None


@pytest.mark.parametrize("reply", ["", SECRET, "{}", dumps({"criteria": [], "x": SECRET}), dumps(verdict(SECRET))])
def test_bad_llm_output_is_rejected_but_usage_is_kept(reply, caplog):
    with caplog.at_level(logging.DEBUG):
        r = http(client_for(reply)).post(URL, json=body())
    assert (r.status_code, r.json()["error"]["code"]) == (502, "JUDGE_OUTPUT_CHECK_FAILED")
    assert r.json()["metadata"]["usage"]["input_tokens"] == 1200
    assert SECRET not in r.text + caplog.text


def test_missing_usage_is_unknown_not_zero():
    sent = body()
    r = http(client_for(verdict(sent["content"][:10]), usage={})).post(URL, json=sent)
    assert r.status_code == 200 and set(r.json()["metadata"]["usage"].values()) == {None}


def test_missing_api_key_is_unavailable(monkeypatch):
    monkeypatch.setenv("AI_JUDGE_PROVIDER", "openai")
    monkeypatch.delenv("AI_API_KEY_OPENAI", raising=False)
    monkeypatch.delenv("AI_API_KEY", raising=False)
    r = http(None).post(URL, json=body())
    assert (r.status_code, r.json()["error"]["code"]) == (503, "JUDGE_LLM_CALL_FAILED")
    assert "API_KEY" not in r.text


# ---------- 평가 전용 provider (AI_JUDGE_PROVIDER) ----------

@pytest.fixture
def no_openai(monkeypatch):
    """키가 있어도 OpenAI 클라이언트를 만들면 실패한다"""
    import openai

    def refuse(*a, **k):
        raise AssertionError("OpenAI 클라이언트를 만들면 안 된다")

    monkeypatch.setattr(openai, "AsyncOpenAI", refuse)
    monkeypatch.setenv("AI_API_KEY_OPENAI", "sk-synthetic")


@pytest.mark.parametrize("judge,report,provider,model", [
    (None, None, "openai", "gpt-6.1-terra"), (None, "openai", "openai", "gpt-6.1-terra"), ("", "openai", "openai", "gpt-6.1-terra"),
    (None, "anthropic", "openai", "gpt-6.1-terra"), (None, "fake", "fake", "fake-judge"), (" ", "FAKE", "fake", "fake-judge"),
    ("fake", "openai", "fake", "fake-judge"), ("Fake", None, "fake", "fake-judge"), ("openai", "fake", "openai", "gpt-6.1-terra")])
def test_judge_provider_selection(monkeypatch, judge, report, provider, model):
    monkeypatch.setenv("AI_PROVIDER", "fake")  # 부호 제안 설정은 영향을 주지 않는다
    for name, value in (("AI_JUDGE_PROVIDER", judge), ("AI_REPORT_PROVIDER", report)):
        monkeypatch.delenv(name, raising=False)
        if value is not None:
            monkeypatch.setenv(name, value)
    s = judge_settings()
    assert (s.provider, s.model, s.max_attempts, s.max_tokens, s.llm_timeout) == (provider, model, 1, 8192, 180)


@pytest.mark.parametrize("value", ["anthropic", "gemini", "opneai"])
def test_unknown_judge_provider_stops_the_server_at_startup(monkeypatch, value):
    monkeypatch.setenv("AI_JUDGE_PROVIDER", value)
    with pytest.raises(ValueError, match="AI_JUDGE_PROVIDER"):
        http(None)


@pytest.mark.parametrize("judge,report", [(None, "fake"), ("fake", "openai")])
@pytest.mark.parametrize("name", EVERY)
def test_fake_mode_completes_without_openai(monkeypatch, no_openai, judge, report, name):
    monkeypatch.delenv("AI_JUDGE_PROVIDER", raising=False)
    if judge:
        monkeypatch.setenv("AI_JUDGE_PROVIDER", judge)
    app = FastAPI()
    app.include_router(create_report_router(report_settings(provider=report), FakeReportClient()))
    r = TestClient(app).post(URL, json=body(EVERY[name]))
    assert r.status_code == 200, r.text
    out = r.json()
    assert (out["metadata"]["judge_model"], out["metadata"]["judge_prompt_version"]) == ("fake-judge", "v5")
    assert set(out["metadata"]["usage"].values()) == {None}, "부르지 않은 비용을 지어내지 않는다"
    assert (out["score_summary"]["clinical"]["normalized_score"], out["score_summary"]["writing_quality"]["normalized_score"]) == (0, 0)
    assert out["review_status"]["additional_review_required"] is True


def test_openai_mode_still_builds_the_openai_client(no_openai):
    assert isinstance(make_judge_client(judge_settings(provider="fake")), FakeJudgeClient)
    with pytest.raises(AssertionError):
        make_judge_client(judge_settings(provider="openai"))


# ---------- null 근거 ----------

def test_null_evidence_reaches_the_judge_as_null():
    summary = make_summary(adj_d="-3", left=2, right=1.5, cdi=None)
    sent = body(summary)
    sent["basis"]["통제 / specialIndices.CDI.score"] = "null"
    llm = client_for(verdict(sent["content"][:10]))
    r = http(llm).post(URL, json=sent)
    assert r.status_code == 200, r.text
    given = {x["name"]: x["value"] for s in judge_data(llm)["evidence_scores"] for x in s["scores"]}
    assert given == {**build(summary)["required_evidence"], "specialIndices.CDI.score": None}
    check = r.json()["deterministic_evaluation"]["required_evidence_check"]
    assert check["unexpected_paths"] == ["specialIndices.CDI.score"], "v16의 필수 근거에는 null이 없다"
    assert r.json()["review_status"]["additional_review_required"] is True


def test_v16_generation_refuses_null_evidence():
    summary = make_summary(adj_d="-3", left=2, right=1.5, cdi=None)
    evidence = build(summary)["required_evidence"]
    assert None not in evidence.values()
    with pytest.raises(ReportError):
        generate(summary, reply_for({**evidence, "specialIndices.CDI.score": None}, "내담자의 통제 양상을 기술한다. " + numbers(evidence)))


# ---------- 비용 기록 ----------

@pytest.mark.parametrize("reply,code", [(None, "OK"), (SECRET, "JUDGE_OUTPUT_CHECK_FAILED")])
def test_every_paid_call_logs_its_cost_only(reply, code, caplog):
    sent = body()
    with caplog.at_level(logging.INFO):
        http(client_for(reply or verdict(sent["content"][:10], improvements=[SECRET]))).post(URL, json=sent)
    [line] = [r.getMessage() for r in caplog.records if r.getMessage().startswith("report judge exam=")]
    assert f"exam=1 code={code} model=gpt-6.1-terra input_tokens=1200 output_tokens=300 estimated_cost_usd=0." in line
    assert SECRET not in caplog.text and sent["content"][:10] not in caplog.text and "score" not in line


def test_refused_requests_log_no_cost(caplog):
    with caplog.at_level(logging.INFO):
        http(client_for("{}")).post(URL, json=body(basis={"통제 / core.EA": "99"}))
    assert "report judge exam=" not in caplog.text


def test_team_app_requires_the_internal_token(monkeypatch):
    called = []
    monkeypatch.setattr(judge_api, "make_judge_client", lambda s: called.append(s))
    cfg = report_settings(provider="fake")
    app = create_app(settings=load_settings(provider="fake", prompt_version=1), token="synthetic", report_config=cfg,
                     report_client=FakeReportClient(cfg))
    http_ = TestClient(app)
    for headers in ({}, {"X-Internal-Token": "wrong"}):
        assert http_.post(URL, json=body(), headers=headers).status_code == 401
    assert called == []
    assert http_.post(URL, json={}, headers={"X-Internal-Token": "synthetic"}).json()["error"]["code"] == "INVALID_JUDGE_REQUEST"
