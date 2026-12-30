"""보고서 v16(대체 소견 구분) + Judge v5 독립 검증. 합성 자료와 StubClient만 쓰며 외부 호출이 없다.

모의 응답 시험은 "그런 응답이 왔을 때 파이프라인이 어떻게 처리하는가"만 확인한다.
실제 LLM이 대체 소견을 쓰는지, Judge가 누락을 알아채는지는 이 파일로 검증되지 않는다.

test_defect_*는 2026-12-23 운영 코드의 결함을 재현한다. 운영 코드를 고치면 통과해야 하며 기대값을 바꾸거나 건너뛰지 않는다.
"""
import asyncio
import copy
import inspect
import json
import os
import subprocess
import sys
from pathlib import Path

import pytest

import app.report_interpretation_v2 as engine
from app.config import ROOT
from app.report import FakeReportClient, ReportError, generate_report_draft, report_settings
from app.report_interpretation_v2 import (
    build_control_report_context_v2 as build,
    prepare_report_context_v15 as prepare_v15,
    prepare_report_context_v16 as prepare_v16,
)
from app.report_judge import calculate_judge_v4_score, build_review_status_v4
from app.report_judge_prompts import JUDGE_PROMPT_VERSION, build_judge_user_prompt, load_judge_prompt
from app.report_judge_runner import JudgeExecutionError, run_report_judge
from app.report_judge_schemas import CRITERION_IDS_V4, JUDGE_OUTPUT_SCHEMA, JUDGE_OUTPUT_SCHEMA_V4, LLMJudgeOutputV4
from app.report_prompts import PROMPT_VERSION, REPORT_PROMPT_VERSION, build_user_prompt, load_report_prompt
from app.report_schemas import ReportDraftRequest
from tests.v12_support import LABELS, StubClient, dumps, make_summary, offline, section_json  # noqa: F401

ALLOWED, CONTEXT = "[사용 가능한 근거 지표]", "[최종 단계별 해석 결과]"
HIDDEN = {"observed_evidence", "consistency_issues"}
NEW_KEYS = {"finding_role", "hypothesis_action", "required_in_report"}
ROWS = {r["index"]: r["summary"] for r in json.loads(
    (Path(__file__).parent / "data" / "backend_v12_summaries.json").read_text(encoding="utf-8"))}

# 엔진 계산값이 아니라 규칙표를 보고 직접 적은 기대값
INTERPRETATION = {
    "CONTROL_016": "정서적 자극에 압도되어 현재의 행동 조절이 불안정할 가능성이 있다.",
    "CONTROL_017": "정서적 경험과 표현을 과도하게 억제하는 경향이 시사된다.",
}
REFLECTED = {
    "CONTROL_016": "내담자는 정서적 자극에 압도되어 현재 행동을 조절하는 데 불안정할 가능성이 있다",
    "CONTROL_017": "내담자는 정서적 경험과 표현을 과도하게 억제하는 경향이 시사된다",
}
OMITTED = "이 영역에 적용할 수 있는 추가 소견은 없다"

C3 = ROWS[37]
# 이름: (요약표, 대체 규칙, 필수 근거, recent_control 유무)
REPLACED = {
    "C3_016": (C3, "CONTROL_016", {"core.EB.left": "0", "core.EB.right": "5"}, False),
    "016_recent": (make_summary(left=0, right=6, d="-1"), "CONTROL_016",
                   {"core.EB.left": "0", "core.EB.right": "6", "core.L": 0.5, "core.EA": "6", "core.D": "-1"}, True),
    "017": (make_summary(left=5, right=0, lam=1.5), "CONTROL_017",
            {"core.EB.left": "5", "core.EB.right": "0"}, False),
    "017_recent": (make_summary(left=6, right=0, d="0"), "CONTROL_017",
                   {"core.EB.left": "6", "core.EB.right": "0", "core.L": 0.5, "core.EA": "6", "core.D": "0"}, True),
}
KEPT = {"C1": ROWS[1], "C2": ROWS[547], "C4": ROWS[2], "C5": ROWS[0],
        "reassess_013": make_summary(left=2, right=1.5, adj_d="-3")}
EVERY = {**{k: v[0] for k, v in REPLACED.items()}, **KEPT, **{f"row{i}": s for i, s in ROWS.items()}}
each_replaced = pytest.mark.parametrize("name", REPLACED)
each_summary = pytest.mark.parametrize("name", EVERY)


# ── 도구 ─────────────────────────────────────────────────

def numbers(evidence, skip=()):
    return " ".join(f"{LABELS[p]}은 {v}이다." for p, v in evidence.items() if p not in skip)


def reply_for(evidence, content):
    return {"content": content, "evidenceScores": [
        {"section": "통제와 스트레스 내성", "scores": [{"name": k, "value": v} for k, v in evidence.items()]}]}


def generate(summary, reply=None, version=16, client=None):
    evidence = build(summary)["required_evidence"]
    reply = reply or reply_for(evidence, "내담자의 통제 양상을 기술한다. " + numbers(evidence))
    client = client or StubClient(dumps(reply))
    response = asyncio.run(generate_report_draft(
        ReportDraftRequest(examId=1, summary=summary), client, load_report_prompt(ROOT / "prompts", version),
        report_settings(provider="fake", backoff=0)))
    return response, client


def found(kind, excerpt, **kw):
    return {"finding_type": kind, "report_excerpt": excerpt, "knowledge_ids": [], "rule_ids": [],
            "indicator_paths": [], "description": "설명", **kw}


def verdict(quote, low=None, improvements=(), critical=()):
    """low: {평가 항목: (점수, 판단 근거)}. 나머지는 만점."""
    low = low or {}
    return {"criteria": [{"criterion_id": c, "applicable": True, "score": low[c][0] if c in low else 4, "reason": "사유",
                          "findings": [low[c][1]] if c in low else [found("strength", quote)]} for c in CRITERION_IDS_V4],
            "critical_issues": list(critical), "strengths": ["장점"], "improvements": list(improvements)}


def judge(summary, content, reply, version="v16", judge_version=None, evidence=None):
    """호출자가 넘기는 해석 자료는 일부러 엉뚱한 값을 준다. runner는 요약표에서 다시 계산해야 한다."""
    client = StubClient(reply if isinstance(reply, str) else dumps(reply), model="gpt-6.1-terra",
                        usage={"input": 100, "output": 50})
    evidence = build(summary)["required_evidence"] if evidence is None else evidence
    result = asyncio.run(run_report_judge(
        client=client, summary=summary, report_content=content, report_version=version,
        prompt=None if judge_version is None else load_judge_prompt(version=judge_version),
        evidence_scores=[{"section": "통제", "scores": [{"name": k, "value": v} for k, v in evidence.items()]}],
        allowed_evidence={"core.OLD": 1}, rule_results=[{"rule_id": "OLD", "matched": True}],
        context_results=[{"knowledge_id": "OLD"}], evidence_policy={"entries": []},
        required_result={"required_evidence": {"core.OLD": 1}, "unavailable_paths": []}))
    return result, client


def judge_data(client):
    return json.loads(client.calls[0][1].split("[평가 데이터 JSON]\n", 1)[1])


def keys_in(node):
    if isinstance(node, dict):
        return set(node) | {k for v in node.values() for k in keys_in(v)}
    if isinstance(node, list):
        return {k for v in node for k in keys_in(v)}
    return set()


# ── 1. 버전 연결 ──────────────────────────────────────────

def test_default_report_version_is_v16():
    assert (REPORT_PROMPT_VERSION, PROMPT_VERSION) == (16, "v16")
    prompt = load_report_prompt(ROOT / "prompts")
    assert (prompt.version, prompt.fingerprint) == (16, "18e89d85fd94")


def test_default_judge_version_is_v5_everywhere():
    prompt = load_judge_prompt()
    assert JUDGE_PROMPT_VERSION == 5
    assert (prompt.version, prompt.label, prompt.fingerprint) == (5, "v5", "575a79729872")
    assert inspect.signature(build_judge_user_prompt).parameters["judge_version"].default == 5


@pytest.mark.parametrize("module", ["app.main", "app.report_main"])
def test_service_app_never_calls_judge_automatically(module):
    """평가 API는 있지만(#97) 보고서를 생성해도 Judge 클라이언트를 만들거나 평가를 실행하지 않는다."""
    code = f"""
import json, sys
from pathlib import Path
from fastapi.testclient import TestClient
from app.config import load_settings
from app.report import FakeReportClient, report_settings
from {module} import create_app
import app.report_judge_api as judge_api
called = []
judge_api.make_judge_client = judge_api.run_report_judge = lambda *a, **k: called.append(1)
cfg = report_settings(provider="fake", backoff=0.0)
if {module!r} == "app.main":
    app = create_app(settings=load_settings(provider="fake", backoff=0.0, prompt_version=1), token="",
                     report_config=cfg, report_client=FakeReportClient(cfg))
else:
    app = create_app(cfg, FakeReportClient(cfg))
row = json.loads(Path("tests/data/backend_v12_summaries.json").read_text(encoding="utf-8"))[0]
r = TestClient(app).post("/internal/reports/draft", json=dict(examId=1, summary=row["summary"]))
assert r.status_code == 200 and r.json()["promptVersion"] == "v16", r.text
assert called == []
"""
    env = {k: v for k, v in os.environ.items() if not k.startswith(("AI_", "OPENAI_", "ANTHROPIC_"))}
    done = subprocess.run([sys.executable, "-c", code], cwd=ROOT, env={**env, "PYTHONUTF8": "1", "AI_PROVIDER": "fake"},
                          capture_output=True, text=True, encoding="utf-8", timeout=60)
    assert done.returncode == 0, done.stderr[-2000:]


@each_summary
def test_v16_generation_path(name):
    summary = copy.deepcopy(EVERY[name])
    response, client = generate(summary)
    [(system, user, _)] = client.calls
    assert response.promptVersion == "v16" and system == load_report_prompt(ROOT / "prompts", 16).text
    assert system.startswith("# v16 ")
    assert section_json(user, CONTEXT) == {k: v for k, v in prepare_v16(build(summary), summary).items() if k not in HIDDEN}
    assert section_json(user, ALLOWED) == build(summary)["required_evidence"]
    assert {s.name: s.value for x in response.evidenceScores for s in x.scores} == build(summary)["required_evidence"]
    assert summary == EVERY[name]


@pytest.mark.parametrize("name", [*REPLACED, *KEPT])
def test_v16_works_with_builtin_fake_client(name):
    client = FakeReportClient(report_settings(provider="fake"))
    assert generate(EVERY[name], client=client)[0].promptVersion == "v16"


def test_v16_user_prompt_requires_context():
    for kw in ({"allowed_evidence": "{}"}, {"control_context": "{}"}):
        with pytest.raises(ValueError):
            build_user_prompt("{}", version=16, **kw)


@each_replaced
def test_v16_body_requires_every_number(name):
    summary, rule, evidence, _ = REPLACED[name]
    for path in evidence:
        for text, message in ((numbers(evidence, skip={path}), "누락"),
                              (numbers(evidence, skip={path}) + f" {LABELS[path]}은 99이다.", "일치하지")):
            body = REFLECTED[rule] + ". " + text
            with pytest.raises(ReportError, match=message) as e:
                generate(summary, reply_for(evidence, body))
            assert e.value.code == "OUTPUT_CHECK_FAILED"
            if message == "누락":                                  # v14는 본문 누락을 막지 않던 기존 동작 그대로
                assert generate(summary, reply_for(evidence, body), version=14)[0].promptVersion == "v14"


@pytest.mark.parametrize("change", [{"core.EB.right": 5}, {"core.EB.right": "4"}, {"core.EA": "5"}],
                         ids=["type", "value", "not_required"])
def test_v16_rejects_wrong_evidence_scores(change):
    evidence = REPLACED["C3_016"][2]
    with pytest.raises(ReportError) as e:
        generate(C3, reply_for({**evidence, **change}, REFLECTED["CONTROL_016"] + ". " + numbers(evidence)))
    assert e.value.code == "OUTPUT_CHECK_FAILED"


@pytest.mark.parametrize("version,judge_version,expected", [
    ("v16", None, 5), ("v16", 5, 5), ("v15", None, 4), ("v14", None, 3), ("v13", None, 3), ("v12", None, 3),
    ("v14", 4, 4), ("v12", 4, 4)])
def test_judge_version_selection(version, judge_version, expected):
    evidence = build(C3)["required_evidence"]
    content = REFLECTED["CONTROL_016"] + ". " + numbers(evidence)
    reply = verdict(REFLECTED["CONTROL_016"])
    if expected == 3:
        reply["criteria"] = reply["criteria"][:8]
    result, client = judge(C3, content, reply, version, judge_version)
    prompt = load_judge_prompt(version=expected)
    [(system, user, schema)] = client.calls
    assert (result["metadata"]["report_version"], result["metadata"]["judge_prompt_version"]) == (version, f"v{expected}")
    assert result["metadata"]["judge_prompt_fingerprint"] == prompt.fingerprint and system == prompt.system
    assert schema == (JUDGE_OUTPUT_SCHEMA if expected == 3 else JUDGE_OUTPUT_SCHEMA_V4)
    assert f"정의된 {8 if expected == 3 else 12}개 평가 항목" in user


@pytest.mark.parametrize("version,judge_version", [("v16", v) for v in (1, 2, 3, 4)]
                         + [(v, 5) for v in ("v15", "v14", "v13", "v12", "v11", None)])
def test_v16_and_judge_v5_only_work_together(version, judge_version):
    with pytest.raises(ValueError, match="Incompatible"):
        judge(C3, "본문", "{}", version, judge_version)


def test_unknown_versions_are_rejected():
    with pytest.raises(ValueError, match="Unsupported report version"):
        judge(C3, "본문", "{}", "v17")
    with pytest.raises(ValueError):
        load_judge_prompt(version=6)


def test_judge_v5_keeps_v4_prompt_and_appends_policy():
    v4, v5 = load_judge_prompt(version=4), load_judge_prompt(version=5)
    assert v5.label == "v5" and v5.system.startswith(v4.system.rstrip())
    assert v5.system[len(v4.system.rstrip()):].strip().startswith("[Judge v5 최우선 평가 정책]")


@each_summary
def test_report_and_judge_receive_the_same_context(name):
    summary = EVERY[name]
    _, report_client = generate(summary)
    user = report_client.calls[0][1]
    evidence = build(summary)["required_evidence"]
    _, judge_client = judge_accepting_na(summary, "본문이다. " + numbers(evidence))
    data = judge_data(judge_client)
    assert data["required_result"] == section_json(user, CONTEXT)
    assert data["allowed_evidence"] == data["summary"] == section_json(user, ALLOWED)
    context = data["required_result"]
    expected = [context[k] for k in ("active_hypothesis", "qualified_hypothesis") if context[k]]
    assert data["rule_results"] == expected + context["findings"] + context["independent_findings"]
    assert "OLD" not in judge_client.calls[0][1]


def judge_accepting_na(summary, content):
    """적용 규칙이 없는 요약표는 knowledge_fidelity가 N/A여야 한다."""
    reply = verdict("본문이다")
    c = build(summary)
    if not (c["findings"] or c["independent_findings"] or c["active_hypothesis"] or c["qualified_hypothesis"]):
        reply["criteria"][0].update(applicable=False, score=None, findings=[])
    return judge(summary, content, reply)


# ── 2. 대체 소견 ──────────────────────────────────────────

@each_replaced
def test_replacement_finding_fields(name):
    summary, rule, evidence, recent = REPLACED[name]
    context = prepare_v16(build(summary))
    assert context["hypothesis_status"] == "discarded" and context["stopped"] is True
    assert context["active_hypothesis"] is None and context["qualified_hypothesis"] is None
    assert context["discarded_hypothesis"] == {"scope": "Adj D 기반 초기 통제능력 가설", "reportable": False}
    [finding] = context["findings"]
    assert finding == {"rule_id": rule, "step": 3, "interpretation": INTERPRETATION[rule], "limitations": [],
                       "evidence": {p: evidence[p] for p in ("core.EB.left", "core.EB.right")},
                       "hypothesis_action": "discard", "finding_role": "replacement", "required_in_report": True}
    assert finding["required_in_report"] is True
    assert context["required_evidence"] == evidence
    assert {k: type(v) for k, v in context["required_evidence"].items()} == {k: type(v) for k, v in evidence.items()}
    # 폐기된 가설 쪽에는 규칙 ID·해석 문장·Adj D 값이 남지 않는다
    assert "core.Adj D" not in context["required_evidence"]
    assert not {"rule_id", "interpretation", "evidence"} & set(context["discarded_hypothesis"])
    if recent:
        assert context["recent_control"]["evidence"] == {p: evidence[p] for p in ("core.L", "core.EA", "core.D")}
        assert not NEW_KEYS & keys_in(context["recent_control"])
    else:
        assert context["recent_control"] is None


@each_summary
def test_v16_changes_only_replacement_marking(name):
    """새 표시를 되돌리면 v15와 완전히 같고, 엔진 원본의 규칙·근거·상태와도 같다."""
    original = build(EVERY[name])
    snapshot = copy.deepcopy(original)
    v15, v16 = prepare_v15(original), prepare_v16(original)
    assert original == snapshot                                    # 원본 컨텍스트 불변
    restored = copy.deepcopy(v16)
    restored.pop("discarded_hypothesis", None)
    for f in restored["findings"]:
        if "hypothesis_action" in f:
            f["action"] = f.pop("hypothesis_action")
            assert (f.pop("finding_role"), f.pop("required_in_report")) == ("replacement", True)
    assert restored == v15
    for key in ("hypothesis_status", "recent_control", "required_evidence", "unavailable_paths", "stopped", "limitations"):
        assert v16[key] == original[key]
    assert [(f["rule_id"], f["interpretation"], f["evidence"]) for f in v16["findings"]] == [
        (f["rule_id"], f["interpretation"], f["evidence"]) for f in original["findings"]]


@each_replaced
def test_prepared_context_does_not_share_objects_with_original(name):
    original = build(REPLACED[name][0])
    snapshot = copy.deepcopy(original)
    prepared = prepare_v16(original)
    prepared["findings"][0]["evidence"]["core.EB.left"] = "변경"
    prepared["findings"][0]["limitations"].append("변경")
    prepared["required_evidence"].clear()
    assert original == snapshot


@pytest.mark.parametrize("name", KEPT)
def test_other_statuses_get_no_replacement_marking(name):
    context = prepare_v16(build(KEPT[name]))
    assert not (NEW_KEYS | {"discarded_hypothesis"}) & keys_in(context)
    assert all("action" in f for f in context["findings"] + context["independent_findings"])


def test_only_discarding_rule_is_marked_when_two_stop_rules_match():
    # EB는 0.5 단위만 유효해 실제 요약표로는 015(포기)와 016(폐기)이 함께 충족될 수 없다. 변환 함수만 직접 확인한다.
    context = build(C3)
    context["findings"].append({**context["findings"][0], "rule_id": "CONTROL_015", "action": "abandon"})
    findings = {f["rule_id"]: f for f in prepare_v16(context)["findings"]}
    assert set(findings) == {"CONTROL_015", "CONTROL_016"}
    assert findings["CONTROL_015"]["action"] == "abandon" and not NEW_KEYS & set(findings["CONTROL_015"])
    assert findings["CONTROL_016"]["finding_role"] == "replacement"


@pytest.mark.parametrize("left,right,rule", [
    (0, 3.5, None), (0, 4, "CONTROL_016"), (3, 0, None), (4, 0, "CONTROL_017"), (0.5, 4, None)])
def test_rule_boundaries_are_unchanged(left, right, rule):
    context = prepare_v16(build(make_summary(left=left, right=right)))
    marked = [f["rule_id"] for f in context["findings"] if f.get("finding_role") == "replacement"]
    assert marked == ([rule] if rule else []) and (context["hypothesis_status"] == "discarded") is bool(rule)


def test_knowledge_rules_are_unchanged():
    rules = {r["rule_id"]: r for r in engine.load_control_knowledge_v2()["rules"]}
    for rule, zero, other, limit in (("CONTROL_016", "core.EB.left", "core.EB.right", 3.5),
                                     ("CONTROL_017", "core.EB.right", "core.EB.left", 3)):
        assert rules[rule]["interpretation"] == INTERPRETATION[rule]
        assert (rules[rule]["action"], rules[rule]["step"], rules[rule]["stop_cluster"]) == ("discard", 3, True)
        assert rules[rule]["conditions"] == {"operator": "and", "items": [
            {"path": zero, "operator": "eq", "value": 0}, {"path": other, "operator": "gt", "value": limit}]}


def test_v16_prompt_explains_every_new_field():
    text = " ".join(load_report_prompt(ROOT / "prompts", 16).text.split())
    for phrase in ("discarded_hypothesis는 폐기된 초기 가설의 범위이다", "finding_role이 replacement인 소견은 폐기된 가설이 아니라",
                   "대체 소견 자체를 폐기한다는 뜻이 아니다", "required_in_report가 true인 대체 소견은 관련 근거와 함께 반드시 본문에 반영한다",
                   "recent_control이 함께 제공되어도 대체 소견을 생략하지 않는다"):
        assert phrase in text


@pytest.mark.parametrize("field", ["discarded_hypothesis", "finding_role", "hypothesis_action", "required_in_report"])
def test_defect_new_internal_field_name_leaks_into_report(field):
    """v16 프롬프트는 내부 필드명 노출을 금지하고 기존 필드는 Python이 막지만, v16이 추가한 이름은 막지 않는다."""
    evidence = REPLACED["C3_016"][2]
    body = f"{REFLECTED['CONTROL_016']}. {numbers(evidence)} "
    with pytest.raises(ReportError):                               # 기존 필드명은 막힌다(대조군)
        generate(C3, reply_for(evidence, body + "qualified_hypothesis는 없다."))
    with pytest.raises(ReportError):
        generate(C3, reply_for(evidence, body + f"{field} 항목에 따른 소견이다."))


# ── 3. Judge v5(모의 응답) ─────────────────────────────────

@each_replaced
@pytest.mark.parametrize("score", [0, 1])
def test_mock_omission_verdict_requires_additional_review(name, score):
    """누락을 지적한 모의 응답이 오면 추가 검토로 분류된다. 실제 LLM이 누락을 지적하는지는 별개다."""
    summary, rule, evidence, _ = REPLACED[name]
    omission = found("omission", None, rule_ids=[rule], indicator_paths=["core.EB.left", "core.EB.right"])
    reply = verdict(OMITTED, {"rule_compliance": (score, omission)}, ["필수 대체 소견을 본문에 반영한다."])
    result, _ = judge(summary, OMITTED + ". " + numbers(evidence), reply)
    assert result["judge_evaluation"] == reply
    assert result["score_summary"]["clinical"]["normalized_score"] >= 75
    assert result["review_status"] == {"additional_review_required": True, "review_reasons": ["LOW_CRITERION_SCORE"],
                                       "critical_issue_count": 0, "clinical_review_required": True}


@each_replaced
def test_mock_reflected_verdict_passes(name):
    summary, rule, evidence, _ = REPLACED[name]
    result, _ = judge(summary, REFLECTED[rule] + ". " + numbers(evidence), verdict(REFLECTED[rule]))
    assert result["deterministic_evaluation"]["required_evidence_check"]["passed"] is True
    assert result["deterministic_evaluation"]["body_number_check"] == {
        "passed": True, "error_code": None, "validated_paths": sorted(evidence)}
    assert result["score_summary"]["clinical"]["total_score"] == 32
    assert result["score_summary"]["writing_quality"]["total_score"] == 16
    assert result["review_status"] == {"additional_review_required": False, "review_reasons": [],
                                       "critical_issue_count": 0, "clinical_review_required": True}


def test_v5_reuses_v4_score_and_review_functions():
    evidence = REPLACED["C3_016"][2]
    quote = REFLECTED["CONTROL_016"]
    reply = verdict(quote, {"rule_compliance": (2, found("error", quote)), "conciseness": (1, found("error", quote))}, ["개선"])
    result, _ = judge(C3, quote + ". " + numbers(evidence), reply)
    output = LLMJudgeOutputV4.model_validate(reply)
    assert result["score_summary"] == calculate_judge_v4_score(output)
    assert result["review_status"] == build_review_status_v4(output, {"passed": True})
    assert result["review_status"]["review_reasons"] == ["LOW_WRITING_CRITERION_SCORE"]


@each_replaced
def test_v5_keeps_body_and_evidence_checks(name):
    summary, rule, evidence, _ = REPLACED[name]
    quote = REFLECTED[rule]
    for path in evidence:
        for body in (numbers(evidence, skip={path}), numbers(evidence, skip={path}) + f" {LABELS[path]}은 99이다."):
            result, _ = judge(summary, f"{quote}. {body}", verdict(quote))
            assert result["review_status"]["review_reasons"] == ["BODY_NUMBER_CHECK_FAILED"]
        for wrong in ({k: v for k, v in evidence.items() if k != path}, {**evidence, path: "99"}, {**evidence, "core.R": 1}):
            result, _ = judge(summary, f"{quote}. {numbers(evidence)}", verdict(quote), evidence=wrong)
            assert result["review_status"]["review_reasons"] == ["REQUIRED_EVIDENCE_CHECK_FAILED"]


QUOTE = REFLECTED["CONTROL_016"]


@pytest.mark.parametrize("reply", [
    verdict(QUOTE, {"rule_compliance": (1, found("strength", QUOTE))}, ["개선"]),
    verdict(QUOTE, {"rule_compliance": (1, found("omission", None))}),
    verdict(QUOTE, {"rule_compliance": (4, found("omission", None))}, ["개선"]),
    verdict(QUOTE, {"rule_compliance": (1, found("omission", None, rule_ids=["CONTROL_005"]))}, ["개선"]),
    verdict(QUOTE, {"rule_compliance": (1, found("error", "본문에 없는 문장"))}, ["개선"]),
    {**verdict(QUOTE), "criteria": verdict(QUOTE)["criteria"][:8]},
], ids=["no_reason", "no_improvement", "full_score_with_omission", "discarded_rule_id", "fake_quote", "eight_criteria"])
def test_v5_rejects_inconsistent_output(reply):
    with pytest.raises(JudgeExecutionError) as e:
        judge(C3, QUOTE + ". " + numbers(REPLACED["C3_016"][2]), reply)
    assert e.value.code == "JUDGE_OUTPUT_CHECK_FAILED" and e.value.metadata["judge_prompt_version"] == "v5"


@each_summary
def test_judge_context_has_no_matched_field(name):
    _, client = judge_accepting_na(EVERY[name], "본문이다. " + numbers(build(EVERY[name])["required_evidence"]))
    assert "matched" not in keys_in(judge_data(client))


def test_v5_prompt_overrides_matched_instructions():
    """앞쪽 v4 지시에는 matched 문장이 남아 있으므로, 뒤에 오는 v5 절이 우선한다고 밝혀야 한다."""
    system = load_judge_prompt(version=5).system
    head, policy = system.split("[Judge v5 최우선 평가 정책]")
    policy = " ".join(policy.split())
    assert "matched=true" in head and "matched=" not in policy
    for phrase in ("이 절은 앞선 모든 평가 정책과 충돌할 경우 우선 적용한다", "matched 필드의 존재나 값을 요구하거나 추정하지 않는다",
                   "rule_compliance에 1점 이하를 부여하고", "대체 소견 자체가 폐기되었다고 판단해서는 안 된다",
                   "단순 누락만으로 중대 오류를 자동 부여하지 않는다", "총 12개 평가 항목"):
        assert phrase in policy


# ── 4. 회귀 ──────────────────────────────────────────────

@pytest.mark.parametrize("name,summary,status,active,findings,independent,evidence", [
    ("C1", ROWS[1], "supported", "CONTROL_001", ["CONTROL_012", "CONTROL_022"], [],
     {"core.Adj D": "0", "specialIndices.CDI.score": 3, "core.EA": "8", "core.EB.left": "6", "core.EB.right": "2",
      "core.L": 0.65, "core.FM": 7}),
    ("C2", ROWS[547], "reassess", None, ["CONTROL_023"], [],
     {"core.FM": 0, "core.Adj D": "+1", "core.EA": "6", "core.EB.left": "3", "core.EB.right": "3", "core.L": 2.11,
      "core.R": 28, "core.Adj es": 2}),
    ("C3", C3, "discarded", None, ["CONTROL_016"], [], {"core.EB.left": "0", "core.EB.right": "5"}),
    ("C4", ROWS[2], "abandoned", None, ["CONTROL_015"], [], {"core.EA": "1.5", "core.L": 2.2}),
    ("C5", ROWS[0], "undetermined", None, [], ["CONTROL_023"], {"core.FM": 0}),
], ids=lambda v: v if isinstance(v, str) and v.startswith("C") and len(v) == 2 else "")
def test_c1_to_c5_engine_decisions(name, summary, status, active, findings, independent, evidence):
    for context in (build(summary), prepare_v16(build(summary))):
        assert context["hypothesis_status"] == status
        assert (context["active_hypothesis"] or {}).get("rule_id") == active
        assert [f["rule_id"] for f in context["findings"]] == findings
        assert [f["rule_id"] for f in context["independent_findings"]] == independent
        assert context["required_evidence"] == evidence and context["recent_control"] is None
        assert context["stopped"] is (name in ("C3", "C4"))


# v16 도입 전에 실제 실행·회귀 기록에 남은 지문
@pytest.mark.parametrize("version,fingerprint", [(12, "fbdc9a8bfd68"), (13, "8019a4156aff"), (14, "6ce5ccfefa51"), (15, "c2d1a785209f")])
def test_older_report_prompts_are_unchanged(version, fingerprint):
    assert load_report_prompt(ROOT / "prompts", version).fingerprint == fingerprint


@pytest.mark.parametrize("version,fingerprint", [(1, "49e393c14ab0"), (2, "91bd316a9cc9"), (3, "0a2c9f4f5856"), (4, "d705844a7ee9")])
def test_older_judge_prompts_are_unchanged(version, fingerprint):
    assert load_judge_prompt(version=version).fingerprint == fingerprint


@each_replaced
@pytest.mark.parametrize("version", [12, 13, 14, 15])
def test_older_reports_do_not_receive_new_fields(name, version):
    context = section_json(generate(REPLACED[name][0], version=version)[1].calls[0][1], CONTEXT)
    assert not (NEW_KEYS | {"discarded_hypothesis"}) & keys_in(context)
    assert context["findings"][0]["action"] == "discard"
