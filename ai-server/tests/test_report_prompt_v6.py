"""보고서 프롬프트 v6 시험.

report-v5 실제 OpenAI 응답이 배열 항목(상단부.혼합반응)의 원소를 문자열 근거 점수로 두 번 넣어
502 OUTPUT_CHECK_FAILED가 났다. v6는 서버가 flatten_summary로 뽑은 허용 목록을 사용자 메시지에
넣고, 허용 목록이 비면 LLM을 부르지 않는다.

주의: 프롬프트 문구 시험은 "지침이 들어 있는지"만 본다. 실제 모델이 지키는지는 알 수 없다(실제 API 호출 없음).

HTTP 시험 구분(기본 버전이 v7로 바뀐 뒤 정리):
- v6 전용 동작(v6 문구·v6 사용자 메시지·promptVersion "v6"): v6_client 등으로 앱을 v6에 고정한다.
- 버전 공통 동작(허용 목록·근거 점수 검사·LLM 0회): client / fake_report 픽스처가 v6·v7 앱을
  각각 고정해 두 번 돌고, LLM에 넘어간 사용자 메시지가 그 버전 형식인지도 확인한다.
"""
import asyncio
import json
import math
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from app.config import ROOT
from app.llm import FakeClient
from app.report import (
    FakeReportClient,
    ReportError,
    flatten_summary,
    generate_report_draft,
    report_settings,
    validate_evidence_scores,
)
from app.report_main import create_app
from app.report_prompts import (
    PROMPT_VERSION,
    REPORT_PROMPT_VERSION,
    build_user_prompt,
    load_report_prompt,
)
from app.report_schemas import REPORT_OUTPUT_SCHEMA, LLMReportOutput, ReportDraftRequest
from tests.report_prompt_pin import LEGACY_REPORT_MODEL, V7_ONLY_HEADING, assert_v6_user_message, pin_app_report_prompt
from tests.test_report import BACKEND_REQUEST, BACKEND_SUMMARY, DRAFT_URL, EXISTS, MISMATCH

PROMPTS = ROOT / "prompts"
V6 = load_report_prompt(PROMPTS, 6).text
V6_FINGERPRINT = "4d6565816faa"
OLD_FINGERPRINTS = {1: "219b7afc451f", 2: "2d14e8800af7", 3: "48659303843e",
                    4: "4d98f9c908b7", 5: "7477b93c0e48"}
NO_EVIDENCE = "요약표에 사용할 수 있는 근거 지표가 없습니다."
LIVE_V5 = json.loads((Path(__file__).parent / "data" / "pr31_live_response_v5.json").read_text(encoding="utf-8"))
ALLOWED_MARK = "[사용 가능한 근거 지표]\n"


def json_blocks(text: str) -> list:
    """줄 맨 앞 '{'로 시작하는 여러 줄 JSON 덩어리를 모두 읽는다(못 읽으면 예외)."""
    decoder = json.JSONDecoder()
    blocks, i = [], 0
    while True:
        i = text.find("\n{\n", i)
        if i < 0:
            return blocks
        obj, end = decoder.raw_decode(text, i + 1)
        blocks.append(obj)
        i = end


def one_line_examples(text: str) -> list:
    """줄 맨 앞 또는 들여쓰기 뒤에 있는 한 줄짜리 JSON 예시."""
    out = []
    for line in text.splitlines():
        line = line.strip()
        if line.startswith("{") and line.endswith("}") and "name" in line:
            out.append(json.loads(line))
        elif line.startswith(("잘못된 예:", "올바른 예:")) and "{" in line:
            out.append(json.loads(line.split(":", 1)[1].strip()))
    return out


def allowed_from_user(user: str) -> dict:
    _, marker, rest = user.partition(ALLOWED_MARK)
    assert marker, "사용자 메시지에 허용 목록 제목이 없음"
    obj, _ = json.JSONDecoder().raw_decode(rest.lstrip())
    return obj


def same_typed(a, b) -> bool:
    """dict 두 개가 키 순서·값·자료형까지 같은지(True==1 같은 느슨한 비교 금지)."""
    if list(a) != list(b):
        return False
    return all(type(a[k]) is type(b[k]) and a[k] == b[k] for k in a)


V6_BLOCKS = json_blocks(V6)


@pytest.fixture
def fake(monkeypatch):
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    # v6·v7 시절 모델을 명시한다(현재 기본 모델은 gpt-6.1-terra)
    return FakeClient(report_settings(model=LEGACY_REPORT_MODEL, backoff=0.0), script=[])


# 버전 공통 HTTP 시험: 허용 목록 생성·근거 점수 검사·LLM 0회 처리는 v6에서 들어와 v7에서도 같아야 한다.
# 기본 앱(v12)에 기대지 않고 v6·v7 앱을 각각 명시해 둘 다 확인한다. v6 전용 시험은 v6_client를 쓴다.
COMMON_VERSIONS = [6, 7]


def allowed_for(summary: dict, version: int) -> dict:
    """버전별 허용 목록 기대값: v7부터 null 지표는 허용 목록에서 빠진다(운영 정책 변경, report.py include_null)."""
    return flatten_summary(summary, include_null=version < 7)


def assert_user_message_version(user: str, version: int) -> None:
    if version == 6:
        assert_v6_user_message(user)
    else:
        assert V7_ONLY_HEADING in user and "[전문 지식 검색 결과]" in user


@pytest.fixture(params=COMMON_VERSIONS, ids=lambda v: f"v{v}")
def client(request, monkeypatch, fake):
    """버전 공통 시험용 앱(v6·v7 각각 고정)."""
    pin_app_report_prompt(monkeypatch, request.param)
    fake.app_version = request.param
    return TestClient(create_app(report_settings(backoff=0.0), fake))


@pytest.fixture(params=COMMON_VERSIONS, ids=lambda v: f"v{v}")
def fake_report(request, monkeypatch):
    """버전 공통 시험용 FakeReportClient 앱(v6·v7 각각 고정)."""
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    pin_app_report_prompt(monkeypatch, request.param)
    s = report_settings(provider="fake", backoff=0.0)
    f = FakeReportClient(s)
    f.app_version = request.param
    return f, TestClient(create_app(s, f))


def post_output(client, fake, output, request=BACKEND_REQUEST):
    fake.script = [output if isinstance(output, str) else json.dumps(output, ensure_ascii=False)]
    calls = fake.calls
    r = client.post(DRAFT_URL, json=request)
    # 버전 공통 앱이면 LLM에 실제로 넘어간 사용자 메시지가 고정한 버전 형식인지도 확인한다
    if fake.calls > calls and getattr(fake, "app_version", None):
        assert_user_message_version(fake.last_user, fake.app_version)
    return r


def v6_client(monkeypatch, fake):
    """앱 프롬프트를 v6으로 고정한 HTTP 클라이언트(운영 기본은 v16)."""
    pin_app_report_prompt(monkeypatch, 6)
    return TestClient(create_app(report_settings(backoff=0.0), fake))


def ok_output(scores):
    return {"content": "초안. 임상심리사의 추가 검토가 필요합니다.",
            "evidenceScores": [{"section": "영역", "scores": scores}]}


# ---- 1. v6 fingerprint(버전 명시), JSON 예시·스키마 ----

def test_v6_prompt_loads_explicitly_with_fingerprint():
    # 현재 기본 버전은 v16이므로 v6은 버전을 명시해 불러온다
    assert REPORT_PROMPT_VERSION == 16 and PROMPT_VERSION == "v16"
    p = load_report_prompt(PROMPTS, 6)
    assert (p.version, p.label, p.fingerprint) == (6, "v6", V6_FINGERPRINT)
    assert p.text == V6


def test_http_response_reports_v6_when_app_pinned_to_v6(monkeypatch, fake):
    r = post_output(v6_client(monkeypatch, fake), fake, ok_output([{"name": "R", "value": 18}]))
    assert r.status_code == 200, r.text
    assert r.json()["promptVersion"] == "v6"
    assert_v6_user_message(fake.last_user)


def test_v6_json_blocks_are_summary_allowed_output():
    assert len(V6_BLOCKS) == 3
    summary, allowed, output = V6_BLOCKS
    assert isinstance(summary["상단부"]["혼합반응"], list)
    assert set(output) == {"content", "evidenceScores"}


def test_v6_example_allowed_list_equals_flatten_of_example_summary():
    summary, allowed, _ = V6_BLOCKS
    assert same_typed(allowed, flatten_summary(summary))
    assert not any("혼합반응" in k for k in allowed)


def test_v6_output_example_matches_schema_and_validator():
    try:
        import jsonschema
    except ModuleNotFoundError:
        pytest.fail("jsonschema 없음: 시험 환경에 설치 필요(공통 requirements에는 없음)")
    summary, allowed, output = V6_BLOCKS
    jsonschema.validate(output, REPORT_OUTPUT_SCHEMA)
    validate_evidence_scores(LLMReportOutput.model_validate(output), summary)
    names = [s["name"] for sec in output["evidenceScores"] for s in sec["scores"]]
    assert names and all(n in allowed for n in names)
    assert all("." not in sec["section"] for sec in output["evidenceScores"])


def test_v6_one_line_examples():
    ex = one_line_examples(V6)
    array_bad = [e for e in ex if "혼합반응" in e.get("name", "")]
    assert len(array_bad) == 4
    wrong = next(e for e in ex if e.get("section") == "상단부.반응영역")
    right = next(e for e in ex if e.get("section") == "반응영역")
    summary = V6_BLOCKS[0]
    with pytest.raises(ReportError) as e:
        validate_evidence_scores(LLMReportOutput.model_validate({"content": "x", "evidenceScores": [wrong]}), summary)
    assert e.value.message == EXISTS
    validate_evidence_scores(LLMReportOutput.model_validate({"content": "x", "evidenceScores": [right]}), summary)
    # 금지 예로 든 배열 근거 4개는 모두 거부된다
    for bad in array_bad:
        out = LLMReportOutput.model_validate({"content": "x", "evidenceScores": [{"section": "혼합반응", "scores": [bad]}]})
        with pytest.raises(ReportError) as e:
            validate_evidence_scores(out, summary)
        assert e.value.message == EXISTS


def test_v6_key_rule_text():
    for line in ("[사용 가능한 근거 지표]", "[배열 및 객체 처리 원칙]",
                 "값이 배열인 항목은 본문과 evidenceScores에서 제외합니다.",
                 "배열의 원소를 개별 근거 지표로 변환하지 않습니다.",
                 "지표의 전체 경로는 반드시 name 하나에 작성합니다.",
                 "정신질환의 진단명을 부여하지 않습니다."):
        assert line in V6
    assert V6.endswith("생성된 보고서는 임상심리사의 검토를 위한 초안입니다.")


# ---- 2. 허용 목록 == flatten_summary 결과 ----

SUMMARIES = [
    BACKEND_SUMMARY,
    {"R": 3, "a": {"b": {"c": "x"}}, "arr": [1, 2]},
    {"z": 1, "a": 2, "m": {"y": 3, "b": 4}},  # 키 순서 보존 확인
    {"비고": "[사용 가능한 근거 지표]\n{\"가짜\": 1}", "R": 5},  # 값에 제목 문자열
]


@pytest.mark.parametrize("summary", SUMMARIES)
def test_allowed_list_in_user_prompt_equals_flatten(client, fake, summary):
    first = next(iter(flatten_summary(summary).items()))
    r = post_output(client, fake, ok_output([{"name": first[0], "value": first[1]}]),
                    request={"examId": 1, "summary": summary})
    assert r.status_code == 200, r.text
    assert fake.calls == 1
    assert same_typed(allowed_from_user(fake.last_user), allowed_for(summary, fake.app_version))


def test_allowed_list_comes_after_summary(monkeypatch, fake):
    r = post_output(v6_client(monkeypatch, fake), fake, ok_output([{"name": "R", "value": 18}]))
    assert r.status_code == 200, r.text
    u = fake.last_user
    assert_v6_user_message(u)
    assert u.index("[구조적 요약표]") < u.index(ALLOWED_MARK) < u.index("[해석 기준 제공 상태]")


def test_allowed_list_for_backend_summary_counts():
    flat = flatten_summary(BACKEND_SUMMARY)
    # 최상위 스칼라 32개 + 상단부 하위 스칼라(8+4+5+5+1+4+3=30), 혼합반응 배열은 빠짐
    assert len(flat) == 62
    assert "상단부.혼합반응" not in flat and "상단부.쌍반응" in flat


# ---- 3. 배열·배열 원소·모호한 중복 경로 제외 ----

@pytest.mark.parametrize(
    "summary, excluded, kept",
    [
        ({"a": [1, 2], "R": 1}, ["a", "a.0", "a.1"], ["R"]),
        ({"a": {"b": ["x", "y"]}, "R": 1}, ["a.b", "a.b.0", "a.b.1"], ["R"]),
        ({"a": [{"b": 1}], "R": 1}, ["a", "a.0", "a.0.b", "a.b"], ["R"]),
        ({"a": [[1]], "R": 1}, ["a", "a.0", "a.0.0"], ["R"]),
        ({"a.b": 1, "a": {"b": 2}, "R": 1}, ["a.b"], ["R"]),
        ({"a.b": 1, "a": {"b": 1}, "R": 1}, ["a.b"], ["R"]),  # 값이 같아도 모호
        ({"x.y.z": 1, "x": {"y.z": 2, "y": {"z": 3}}, "R": 1}, ["x.y.z"], ["R"]),  # 세 번 겹침
        ({"a.b": {"c": 1}, "a": {"b": {"c": 2}}, "R": 1}, ["a.b.c"], ["R"]),
    ],
)
def test_arrays_elements_and_ambiguous_paths_excluded(summary, excluded, kept):
    flat = flatten_summary(summary)
    for k in excluded:
        assert k not in flat
    for k in kept:
        assert k in flat


def test_object_itself_is_not_evidence():
    flat = flatten_summary({"a": {"b": 1}, "e": {}})
    assert "a" not in flat and "e" not in flat and flat == {"a.b": 1}


def test_non_finite_numbers_are_excluded():
    flat = flatten_summary({"n": float("nan"), "i": float("inf"), "ok": 1.5})
    assert flat == {"ok": 1.5}


@pytest.mark.parametrize(
    "summary, name, value",
    [
        (BACKEND_SUMMARY, "상단부.혼합반응", "M.CF"),
        (BACKEND_SUMMARY, "상단부.혼합반응.0", "M.CF"),
        (BACKEND_SUMMARY, "상단부.혼합반응", 2),
        (BACKEND_SUMMARY, "상단부.혼합반응", ["M.CF", "FM.FC'"]),
        ({"a.b": 1, "a": {"b": 2}, "R": 1}, "a.b", 1),
        ({"a.b": 1, "a": {"b": 2}, "R": 1}, "a.b", 2),
    ],
)
def test_array_and_ambiguous_evidence_rejected_over_http(client, fake, summary, name, value):
    r = post_output(client, fake, ok_output([{"name": name, "value": value}]),
                    request={"examId": 1, "summary": summary})
    assert r.status_code == 502
    assert r.json()["error"]["code"] == "OUTPUT_CHECK_FAILED"
    assert r.json()["error"]["message"] in (EXISTS, MISMATCH)


def test_ambiguous_path_not_in_prompt_allowed_list(client, fake):
    summary = {"a.b": 1, "a": {"b": 2}, "R": 1}
    post_output(client, fake, ok_output([{"name": "R", "value": 1}]), request={"examId": 1, "summary": summary})
    assert allowed_from_user(fake.last_user) == {"R": 1}


# ---- 4. 숫자·문자열·bool·null 자료형 보존 ----

TYPED = {"int": 18, "float": 0.64, "zero_str": "0", "dash": "-", "ratio": "3:2",
         "t": True, "f": False, "none": None, "neg": -1, "big": 10**15, "nested": {"x": 0.0}}


def test_types_preserved_in_flatten_and_prompt(client, fake):
    flat = allowed_for(TYPED, fake.app_version)
    post_output(client, fake, ok_output([{"name": "int", "value": 18}]), request={"examId": 1, "summary": TYPED})
    allowed = allowed_from_user(fake.last_user)
    assert same_typed(allowed, flat)
    assert type(allowed["int"]) is int and type(allowed["float"]) is float
    assert allowed["zero_str"] == "0" and allowed["t"] is True and allowed["f"] is False
    if fake.app_version < 7:
        assert allowed["none"] is None and "none" in allowed
    else:  # v7: null 지표만 빠지고 False·0.0은 남는다
        assert "none" not in allowed
    assert type(allowed["nested.x"]) is float


@pytest.mark.parametrize("name", list(flatten_summary(TYPED)))
def test_each_type_round_trips_over_http(client, fake, name):
    value = flatten_summary(TYPED)[name]
    r = post_output(client, fake, ok_output([{"name": name, "value": value}]), request={"examId": 1, "summary": TYPED})
    if value is None and fake.app_version >= 7:  # v7: null 근거는 허용 목록 밖(운영 정책 변경)
        assert r.status_code == 502
        assert r.json() == {"error": {"code": "OUTPUT_CHECK_FAILED", "message": EXISTS}}
        return
    assert r.status_code == 200, r.text
    got = r.json()["evidenceScores"][0]["scores"][0]["value"]
    assert type(got) is type(value) or (type(value) in (int, float) and type(got) in (int, float))
    assert got == value


@pytest.mark.parametrize(
    "name, wrong",
    [("int", "18"), ("float", "0.64"), ("zero_str", 0), ("t", 1), ("t", "true"),
     ("f", 0), ("none", "null"), ("none", 0), ("none", False), ("int", True)],
)
def test_type_changed_value_rejected(client, fake, name, wrong):
    r = post_output(client, fake, ok_output([{"name": name, "value": wrong}]), request={"examId": 1, "summary": TYPED})
    assert r.status_code == 502
    # v7: null 지표("none")는 허용 목록에 없으므로 값 불일치가 아니라 없는 지표로 거부된다(운영 정책 변경)
    message = EXISTS if name == "none" and fake.app_version >= 7 else MISMATCH
    assert r.json() == {"error": {"code": "OUTPUT_CHECK_FAILED", "message": message}}


# ---- 5. 유효한 근거 지표가 없으면 LLM 호출 0회 ----

@pytest.mark.parametrize(
    "summary",
    [
        {"혼합반응": ["M.CF"]},
        {"a": {"b": []}},
        {"a": {}},
        {"a": [{"b": 1}]},
        {"a.b": 1, "a": {"b": 2}},
    ],
)
def test_no_evidence_means_zero_llm_calls(client, fake, summary):
    fake.script = [json.dumps(ok_output([{"name": "x", "value": 1}]))]
    r = client.post(DRAFT_URL, json={"examId": 1, "summary": summary})
    assert r.status_code == 502
    assert r.json() == {"error": {"code": "OUTPUT_CHECK_FAILED", "message": NO_EVIDENCE}}
    assert fake.calls == 0 and len(fake.script) == 1


def test_no_evidence_zero_calls_with_fake_report_client(fake_report):
    f, http = fake_report
    r = http.post(DRAFT_URL, json={"examId": 1, "summary": {"a": [1, 2]}})
    assert r.status_code == 502 and r.json()["error"]["message"] == NO_EVIDENCE
    assert f.calls == 0


@pytest.mark.parametrize("version", COMMON_VERSIONS, ids=lambda v: f"v{v}")  # 버전 공통
def test_no_evidence_zero_calls_direct(version):
    f = FakeClient(report_settings(backoff=0.0), script=[])
    s = report_settings(backoff=0.0)
    with pytest.raises(ReportError) as e:
        asyncio.run(generate_report_draft(ReportDraftRequest(examId=1, summary={"a": [1]}), f,
                                          load_report_prompt(PROMPTS, version), s))
    assert (e.value.status_code, e.value.code, e.value.message) == (502, "OUTPUT_CHECK_FAILED", NO_EVIDENCE)
    assert f.calls == 0


@pytest.mark.parametrize("version", COMMON_VERSIONS, ids=lambda v: f"v{v}")  # 버전 공통
def test_only_non_finite_numbers_means_zero_calls(version):
    f = FakeClient(report_settings(backoff=0.0), script=[])
    s = report_settings(backoff=0.0)
    req = ReportDraftRequest(examId=1, summary={"n": math.nan})
    with pytest.raises(ReportError):
        asyncio.run(generate_report_draft(req, f, load_report_prompt(PROMPTS, version), s))
    assert f.calls == 0


# ---- 6. v5 실제 실패 응답은 여전히 502 ----

def test_live_v5_fixture_metadata():
    assert LIVE_V5["prompt_label"] == "v5" and LIVE_V5["prompt_fingerprint"] == OLD_FINGERPRINTS[5]
    assert LIVE_V5["http_status"] == 502
    assert LIVE_V5["http_body"] == {"error": {"code": "OUTPUT_CHECK_FAILED", "message": EXISTS}}


def test_live_v5_response_still_rejected_502(client, fake):
    r = post_output(client, fake, LIVE_V5["output_text"])
    assert r.status_code == 502
    assert r.json() == {"error": {"code": "OUTPUT_CHECK_FAILED", "message": EXISTS}}
    assert fake.calls == 1  # 형식·근거 실패는 재요청하지 않는다


def test_live_v5_fails_only_by_array_entries():
    """근거 점수 검사 한정: 배열 근거 2개만 빼면 나머지 39개는 이름·값·자료형 모두 맞다.
    본문(content)의 임상적 해석 문제는 이 시험이 보지 않는다."""
    out = json.loads(LIVE_V5["output_text"])
    flat = flatten_summary(BACKEND_SUMMARY)
    bad = [(sec["section"], s) for sec in out["evidenceScores"] for s in sec["scores"] if s["name"] not in flat]
    assert [s for _, s in bad] == [{"name": "상단부.혼합반응", "value": "M.CF"},
                                   {"name": "상단부.혼합반응", "value": "FM.FC'"}]
    total = sum(len(sec["scores"]) for sec in out["evidenceScores"])
    assert total == 41
    for sec in out["evidenceScores"]:
        sec["scores"] = [s for s in sec["scores"] if s["name"] in flat]
    out["evidenceScores"] = [sec for sec in out["evidenceScores"] if sec["scores"]]
    validate_evidence_scores(LLMReportOutput.model_validate(out), BACKEND_SUMMARY)


def test_live_v5_array_entries_absent_from_v6_allowed_list(monkeypatch, fake):
    # v6 전용: 이름 그대로 v6 앱의 허용 목록을 본다(v7은 버전 공통 시험이 따로 확인)
    post_output(v6_client(monkeypatch, fake), fake, LIVE_V5["output_text"])
    assert_v6_user_message(fake.last_user)
    assert "상단부.혼합반응" not in allowed_from_user(fake.last_user)


# ---- 7. 올바른 근거 점수 응답은 200 ----

def test_correct_full_response_is_200(monkeypatch, fake):
    flat = flatten_summary(BACKEND_SUMMARY)
    scores = [{"name": k, "value": v} for k, v in flat.items()]
    r = post_output(v6_client(monkeypatch, fake), fake, {"content": "초안", "evidenceScores": [
        {"section": "기본 지표", "scores": scores[:32]},
        {"section": "상단부", "scores": scores[32:]}]})
    assert r.status_code == 200, r.text
    body = r.json()
    assert body["model"] == "gpt-4.1-mini" and body["promptVersion"] == "v6"
    got = [s for sec in body["evidenceScores"] for s in sec["scores"]]
    assert got == scores
    assert_v6_user_message(fake.last_user)


def test_live_v5_without_array_entries_is_200(client, fake):
    out = json.loads(LIVE_V5["output_text"])
    flat = flatten_summary(BACKEND_SUMMARY)
    for sec in out["evidenceScores"]:
        sec["scores"] = [s for s in sec["scores"] if s["name"] in flat]
    out["evidenceScores"] = [sec for sec in out["evidenceScores"] if sec["scores"]]
    r = post_output(client, fake, out)
    assert r.status_code == 200, r.text


# ---- 8. FakeReportClient·프롬프트 파싱 호환 ----

def test_fake_report_client_with_v6_prompt(monkeypatch):
    # v6 전용: 버전 공통 fake_report 픽스처 대신 v6 앱을 직접 만든다
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    f = FakeReportClient(report_settings(provider="fake", backoff=0.0))
    pin_app_report_prompt(monkeypatch, 6)
    http = TestClient(create_app(report_settings(provider="fake", backoff=0.0), f))
    r = http.post(DRAFT_URL, json=BACKEND_REQUEST)
    assert r.status_code == 200, r.text
    assert r.json()["promptVersion"] == "v6"
    assert r.json()["evidenceScores"][0]["scores"][0] == {"name": "R", "value": 18}
    assert f.calls == 1
    assert same_typed(allowed_from_user(f.last_user), flatten_summary(BACKEND_SUMMARY))
    assert_v6_user_message(f.last_user)


def test_fake_report_client_skips_leading_array(fake_report):
    f, http = fake_report
    r = http.post(DRAFT_URL, json={"examId": 1, "summary": {"혼합반응": ["M.CF"], "R": 3}})
    assert r.status_code == 200, r.text
    assert r.json()["evidenceScores"][0]["scores"][0] == {"name": "R", "value": 3}
    assert_user_message_version(f.last_user, f.app_version)


def test_fake_report_client_summary_value_looks_like_allowed_heading(fake_report):
    f, http = fake_report
    req = {"examId": 1, "summary": {"비고": "[사용 가능한 근거 지표]\n{}", "R": 3}}
    r = http.post(DRAFT_URL, json=req)
    assert r.status_code == 200, r.text
    assert r.json()["evidenceScores"][0]["scores"][0]["name"] == "비고"
    assert_user_message_version(f.last_user, f.app_version)


@pytest.mark.parametrize("version", COMMON_VERSIONS, ids=lambda v: f"v{v}")  # 버전 공통
def test_fake_report_client_script_mode_still_works(monkeypatch, version):
    pin_app_report_prompt(monkeypatch, version)
    s = report_settings(provider="fake", backoff=0.0)
    f = FakeReportClient(s, script=[json.dumps(ok_output([{"name": "R", "value": 18}]))])
    http = TestClient(create_app(s, f))
    r = http.post(DRAFT_URL, json=BACKEND_REQUEST)
    assert r.status_code == 200, r.text
    assert r.json()["promptVersion"] == f"v{version}"
    assert f.calls == 1
    assert_user_message_version(f.last_user, version)


# ---- 9. v1~v5 fingerprint 보존·사용자 프롬프트 호환 ----

@pytest.mark.parametrize("version, fingerprint", sorted(OLD_FINGERPRINTS.items()))
def test_old_versions_preserved(version, fingerprint):
    p = load_report_prompt(PROMPTS, version)
    assert (p.version, p.label, p.fingerprint) == (version, f"v{version}", fingerprint)
    assert p.fingerprint != V6_FINGERPRINT


def test_v6_is_new_file_not_overwritten_v5():
    v5 = load_report_prompt(PROMPTS, 5).text
    assert "[배열 및 객체 처리 원칙]" not in v5 and "[배열 및 객체 처리 원칙]" in V6


@pytest.mark.parametrize("version", [1, 2, 3, 4, 5])
def test_explicit_old_version_draft_reports_its_label(version, fake):
    fake.script = [json.dumps(ok_output([{"name": "R", "value": 18}]))]
    s = report_settings(backoff=0.0)
    d = asyncio.run(generate_report_draft(ReportDraftRequest(**BACKEND_REQUEST), fake, load_report_prompt(PROMPTS, version), s))
    assert d.promptVersion == f"v{version}"


def test_user_prompt_keyword_call_carries_summary_and_allowed():
    summary_json = json.dumps(BACKEND_SUMMARY, ensure_ascii=False, indent=2)
    allowed_json = json.dumps(flatten_summary(BACKEND_SUMMARY), ensure_ascii=False, indent=2)
    u = build_user_prompt(summary=summary_json, allowed_evidence=allowed_json)
    _, m, rest = u.partition("[구조적 요약표]\n")
    assert m and json.JSONDecoder().raw_decode(rest.lstrip())[0] == BACKEND_SUMMARY
    assert allowed_from_user(u) == flatten_summary(BACKEND_SUMMARY)


def test_user_prompt_single_argument_call_still_works():
    # 기존 호출 방식 build_user_prompt(summary) 호환(팀/이전 시험 코드가 한 인자로 부름)
    u = build_user_prompt("{\"R\": 1}")
    assert "{\"R\": 1}" in u and "[구조적 요약표]" in u


# ---- 10. load_report_prompt 문자열 경로 호환 ----

def test_load_report_prompt_accepts_str_path():
    p = load_report_prompt(str(PROMPTS), 6)
    assert p.label == "v6" and p.fingerprint == V6_FINGERPRINT
    # 버전 인자 없이 문자열 경로로 불러도 Path와 같은 기본 프롬프트(v7)
    assert load_report_prompt(str(PROMPTS)) == load_report_prompt(PROMPTS)


def test_load_report_prompt_accepts_str_path_with_version():
    p = load_report_prompt(str(PROMPTS), 5)
    assert p.fingerprint == OLD_FINGERPRINTS[5]


def test_load_report_prompt_missing_file_is_file_not_found(tmp_path):
    with pytest.raises(FileNotFoundError):
        load_report_prompt(tmp_path, 6)
