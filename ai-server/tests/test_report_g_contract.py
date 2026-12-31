"""합성 요약표와 가짜 클라이언트로 G 보고서의 HTTP 계약을 확인한다."""
import asyncio
import json
import re
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from app import report, report_g
from app.config import load_settings
from app.llm import FakeClient, FatalLLMError, QuotaExceededError, RetryableLLMError
from app.main import create_app
from app.report_api import control_material_setting
from tests.test_report_g_quality import GOOD, draft, summary


@pytest.fixture
def api(monkeypatch):
    monkeypatch.delenv("AI_REPORT_PROVIDER", raising=False)
    monkeypatch.delenv("AI_REPORT_MODEL", raising=False)
    monkeypatch.setenv("AI_JUDGE_PROVIDER", "fake")

    def build(script=(), mode="g"):
        if mode is None:
            monkeypatch.delenv("AI_REPORT_CONTROL_MATERIAL", raising=False)
        else:
            monkeypatch.setenv("AI_REPORT_CONTROL_MATERIAL", mode)
        settings = report.report_settings(provider="fake", backoff=0)
        llm = report.FakeReportClient(settings, script)
        app = create_app(settings=load_settings(provider="fake"), client=FakeClient(),
                         token="test", report_config=settings, report_client=llm)
        return TestClient(app, headers={"X-Internal-Token": "test"}), llm

    return build


def post(http, scores, **kwargs):
    return http.post("/internal/reports/draft", json={"examId": 1, "summary": scores}, **kwargs)


@pytest.fixture
def outputs():
    _, plan = report_g.prepare(summary())
    good = GOOD["similar"]
    blocked = good.replace("대부분의 사람과 비슷한 수준으로", "대부분의 사람보다 높은 수준으로")
    return draft(blocked, plan), draft(good, plan)


def test_regenerates_blocked_report_once(api, outputs):
    http, llm = api(outputs)
    response = post(http, summary())
    assert response.status_code == 200
    assert response.json()["content"] == GOOD["similar"]
    assert llm.calls == 2
    assert json.loads(llm.last_user)["재작성 시 수정 사항"]


def test_regeneration_reports_usage(api, outputs, monkeypatch):
    http, llm = api(outputs)
    complete = llm.complete

    async def metered(*args, **kwargs):
        result = await complete(*args, **kwargs)
        result.usage.update(input=10, output=3)
        return result

    monkeypatch.setattr(llm, "complete", metered)
    response = post(http, summary())
    assert response.status_code == 200
    usage = response.json()["usage"]
    assert (usage["input_tokens"], usage["output_tokens"]) == (20, 6)


def test_second_block_ends_generation(api, outputs):
    http, llm = api([outputs[0]] * 2)
    response = post(http, summary())
    assert (response.status_code, response.json()["error"]["code"], llm.calls) == (
        502, "OUTPUT_CHECK_FAILED", 2)


@pytest.mark.parametrize("error,status,code,calls", [
    (QuotaExceededError, 503, "QUOTA_EXCEEDED", 1),
    (FatalLLMError, 502, "LLM_CALL_FAILED", 1),
    (RetryableLLMError, 502, "LLM_CALL_FAILED", 2),
])
def test_llm_error(api, error, status, code, calls):
    http, llm = api([error("test") for _ in range(calls)])
    response = post(http, summary())
    assert (response.status_code, response.json()["error"]["code"], llm.calls) == (status, code, calls)


def assert_invalid(api, scores):
    http, llm = api()
    response = post(http, scores)
    assert (response.status_code, response.json()["error"]["code"], llm.calls) == (
        422, "G_SUMMARY_UNAVAILABLE", 0)
    assert response.json()["error"]["message"].strip()


@pytest.mark.parametrize("name", ["left", "right", "es", "Adj es"])
def test_inconsistent_total(api, name):
    scores = summary()
    core = scores["core"]
    target = core["eb"] if name in ("left", "right") else core
    target[name] += 0.5 if name == "right" else 1
    assert_invalid(api, scores)


@pytest.mark.parametrize("name", ["D", "Adj D"])
def test_inconsistent_d_score(api, name):
    scores = summary()
    scores["core"][name] = str(int(scores["core"][name]) + 1)
    assert_invalid(api, scores)


@pytest.mark.parametrize("name", ["EA", "EB", "D", "Adj D", "es", "Adj es", "L", "CDI"])
@pytest.mark.parametrize("absent", [True, False], ids=["absent", "null"])
def test_missing_required_score(api, name, absent):
    scores = summary()
    section = scores["specialIndices" if name == "CDI" else "core"]
    if absent:
        del section[name]
    else:
        section[name] = None
    assert_invalid(api, scores)


def test_stopped_interpretation_accepts_inconsistent_total(api):
    scores = summary(M=1, C=2, L=1)
    scores["core"]["eb"]["right"] += 0.5
    http, llm = api()
    response = post(http, scores)
    assert response.status_code == 200
    assert response.json()["promptVersion"] == "v21-g"
    assert llm.calls == 1


def test_auth_precedes_generation(api):
    http, llm = api()
    response = post(http, summary(), headers={"X-Internal-Token": "wrong"})
    assert (response.status_code, llm.calls) == (401, 0)


@pytest.mark.parametrize("mode", [None, "", "base"])
def test_default_draft_version(api, mode):
    http, _ = api(mode=mode)
    response = post(http, summary())
    assert response.status_code == 200
    assert response.json()["promptVersion"] == "v16"


def test_judge_rejects_g(api, outputs):
    http, llm = api([outputs[1]])
    scores = summary()
    response = post(http, scores)
    assert response.status_code == 200
    body = response.json()
    basis = {f"{row['section']} / {item['name']}": str(item["value"])
             for row in body["evidenceScores"] for item in row["scores"]}
    assert body["promptVersion"] == "v21-g"
    judged = http.post("/internal/reports/judge", json={
        "examId": 1, "summary": scores, "content": body["content"],
        "basis": basis, "reportVersion": body["promptVersion"]})
    assert (judged.status_code, judged.json()["error"]["code"]) == (422, "INVALID_JUDGE_REQUEST")


def test_unknown_mode_is_rejected(monkeypatch):
    monkeypatch.setenv("AI_REPORT_CONTROL_MATERIAL", "unknown")
    with pytest.raises(ValueError):
        control_material_setting()


def test_g_deadline_leaves_time_for_spring():
    config = Path(report.__file__).parents[2] / "backend/src/main/resources/application.yml"
    timeout = re.search(r"^\s*timeout-seconds:\s*(\d+)", config.read_text("utf-8"), re.M)
    assert report.G_REQUEST_TIMEOUT_SECONDS == 180
    assert int(timeout.group(1)) >= report.G_REQUEST_TIMEOUT_SECONDS + 20


def test_timeout_cancels_regeneration(api, outputs, monkeypatch):
    http, llm = api([outputs[0]])
    complete = llm.complete
    attempts = []
    cancelled = []

    async def delayed(*args, **kwargs):
        attempts.append(1)
        if len(attempts) == 1:
            return await complete(*args, **kwargs)
        try:
            await asyncio.sleep(10)
        except asyncio.CancelledError:
            cancelled.append(1)
            raise

    monkeypatch.setattr(llm, "complete", delayed)
    monkeypatch.setattr(report, "G_REQUEST_TIMEOUT_SECONDS", 1)
    with http:
        response = post(http, summary())
        assert (response.status_code, response.json()["error"]["code"]) == (502, "LLM_CALL_FAILED")
        http.portal.call(asyncio.sleep, 0.1)
        assert len(attempts) == 2 and len(cancelled) == 1
