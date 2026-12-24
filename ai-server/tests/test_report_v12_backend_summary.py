"""실제 백엔드 요약표와 운영 기본 보고서(v16)·이전 기본 v12의 호환성.

data/backend_v12_summaries.json은 무작위 합성 부호를 실제 백엔드 StructuralSummaryCalculator로 계산하고
ExamSummaryDto ↔ ExamSummary(DB 엔티티) 왕복을 거친 sections() JSON이다. 실제 내담자 자료가 아니다.
해석 상태 5종과 Lambda "-"(전 반응 F), Adj D 양수·0·음수를 포함한다.
"""
import copy
import json
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from app.report import FakeReportClient, report_settings
from app.report_interpretation_v2 import build_control_report_context_v2
from app.report_main import create_app
from tests.report_prompt_pin import pin_app_report_prompt

DATA = Path(__file__).parent / "data"
ROWS = json.loads((DATA / "backend_v12_summaries.json").read_text(encoding="utf-8"))
SYNTHETIC = json.loads((DATA / "synthetic_structural_summary_sections.json").read_text(encoding="utf-8"))
SECTIONS = ["location", "fq", "determinants", "contents", "approach", "specialScores", "core", "ideation", "affect",
            "mediation", "processing", "interpersonal", "selfPerception", "specialIndices"]


def lookup(summary, path):
    node = summary
    for key in path.split("."):
        node = node[key]
    return node


@pytest.fixture(params=["default", "v12"])
def http(request, monkeypatch):
    """default: 버전 고정 없음 = 운영 기본 v16. v12: 이전 기본값을 명시해 계속 확인한다."""
    if request.param == "v12":
        pin_app_report_prompt(monkeypatch, 12)
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    s = report_settings(provider="fake", backoff=0.0)
    client = TestClient(create_app(s, FakeReportClient(s)))
    client.expected_version = {"default": "v16", "v12": "v12"}[request.param]
    return client


def test_data_covers_every_status_and_backend_shape():
    assert {r["status"] for r in ROWS} == {"supported", "reassess", "discarded", "abandoned", "undetermined"}
    assert any(r["summary"]["core"]["L"] == "-" for r in ROWS)
    assert {(int(r["summary"]["core"]["Adj D"]) > 0) - (int(r["summary"]["core"]["Adj D"]) < 0) for r in ROWS} == {-1, 0, 1}
    assert all(list(r["summary"]) == SECTIONS for r in ROWS)


@pytest.mark.parametrize("row", ROWS, ids=lambda r: f"{r['status']}-{r['index']}")
def test_backend_summary_produces_report(http, row):
    summary = copy.deepcopy(row["summary"])
    context = build_control_report_context_v2(summary)
    assert summary == row["summary"]                       # 입력을 바꾸지 않는다
    assert context["hypothesis_status"] == row["status"]
    assert context["consistency_issues"] == []             # 계산기 EA·EB 표기가 불일치로 오인되지 않는다
    assert context["unavailable_paths"] == (["core.L"] if summary["core"]["L"] == "-" else [])

    r = http.post("/internal/reports/draft", json={"examId": 1, "summary": summary})
    assert r.status_code == 200, r.text
    assert r.json()["promptVersion"] == http.expected_version
    scores = [s for sec in r.json()["evidenceScores"] for s in sec["scores"]]
    assert scores and len({s["name"] for s in scores}) == len(scores)   # Spring은 같은 근거 이름이 겹치면 거부한다
    for s in scores:
        original = lookup(summary, s["name"])
        assert s["value"] == original and type(s["value"]) is type(original)


def test_existing_synthetic_fixture_produces_report(http):
    r = http.post("/internal/reports/draft", json={"examId": 1, "summary": SYNTHETIC})
    assert r.status_code == 200, r.text
    assert r.json()["promptVersion"] == http.expected_version
    values = {s["name"]: s["value"] for sec in r.json()["evidenceScores"] for s in sec["scores"]}
    assert values["core.EA"] == "3.5" and values["core.Adj D"] == "-3" and values["core.L"] == 0.57


def test_edited_ea_that_breaks_ea_eb_sum_is_never_used_as_evidence():
    """임상가가 EA만 고쳐 EB 합과 어긋나면 고친 EA를 근거로 쓰지 않는다(다른 근거가 있으면 보고서는 만든다)."""
    summary = copy.deepcopy(SYNTHETIC)
    summary["core"]["EA"] = "9"
    context = build_control_report_context_v2(summary)
    assert [i["code"] for i in context["consistency_issues"]] == ["EA_EB_MISMATCH"]
    assert "core.EA" not in context["required_evidence"] and context["required_evidence"]
