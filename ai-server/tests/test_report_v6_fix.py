"""PR #31 v6 생산 코드 수정분 재검증.

- load_report_prompt: 문자열 경로·Path 둘 다
- build_user_prompt: 한 인자 호환, 버전별 사용자 메시지(v1~v4 = Git 333c039/cd78dc9, v5 = v5 검증 당시 원본)
- generate_report_draft: 시스템 프롬프트 버전 == 사용자 메시지 버전
- v6 허용 목록 누락 → ValueError
- NaN/Infinity/-Infinity → LLM 0회, 422 INVALID_SUMMARY

실제 API 호출 없음(FakeClient만 사용).
"""
import asyncio
import dataclasses
import json
import logging
import math
import os
import re
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from app.config import ROOT
from app.llm import FakeClient, RetryableLLMError
from app.report import ReportError, flatten_summary, generate_report_draft, report_settings
from app.report_main import create_app
from app.report_prompts import (
    MAX_REPORT_PROMPT_VERSION,
    REPORT_PROMPT_VERSION,
    build_user_prompt,
    load_report_prompt,
)
from app.report_schemas import ReportDraftRequest
from tests.report_profiles import PROFILE_NAMES, make_profile
from tests.test_report import BACKEND_REQUEST, BACKEND_SUMMARY, DRAFT_URL

PROMPTS = ROOT / "prompts"
FINGERPRINTS = {1: "219b7afc451f", 2: "2d14e8800af7", 3: "48659303843e",
                4: "4d98f9c908b7", 5: "7477b93c0e48", 6: "4d6565816faa",
                7: "304defc195d5", 12: "fbdc9a8bfd68", 16: "18e89d85fd94"}

# Git 333c039(cd78dc9와 동일)의 build_user_prompt 원문. v1~v4 시절 사용자 메시지.
GIT_V1_4_TEMPLATE = """
다음은 내담자의 로르샤흐 검사 구조적 요약표입니다.

[구조적 요약표]
{summary}

제공된 데이터를 바탕으로 보고서 초안을 작성하세요.
각 해석에 사용한 근거 점수를 함께 제시하세요.
"""

# report-v5 격리 검증 당시(Git 미커밋) build_user_prompt 원문
V5_TEMPLATE = """
다음은 내담자의 로르샤흐 검사 구조적 요약표입니다.

[구조적 요약표]
{summary}

[해석 기준 제공 상태]
현재 별도로 제공된 검증된 임상적 해석 기준은 없습니다.
지표의 의미나 임상적 판단 기준을 임의로 추측하지 마세요.
제공된 점수에 대한 객관적인 기술 중심으로 초안을 작성하고,
임상심리사의 추가 검토가 필요함을 명시하세요.

[근거 점수 작성 지침]
중첩 지표의 전체 경로는 반드시 name에 작성하세요.
section과 name에 지표 경로를 나누어 작성하지 마세요.
모든 근거 점수의 이름, 값, 자료형을 실제 요약표와
정확하게 일치시키세요.

제공된 데이터를 바탕으로 보고서 초안을 작성하세요.
본문에 사용한 근거 점수를 함께 제시하세요.
"""

OK = {"content": "초안. 임상심리사의 추가 검토가 필요합니다.",
      "evidenceScores": [{"section": "영역", "scores": [{"name": "R", "value": 18}]}]}


class CapturingClient(FakeClient):
    """system·user를 모두 기록하는 가짜 LLM."""

    def __init__(self, script=None):
        super().__init__(report_settings(backoff=0.0), script=script or [])
        self.systems, self.users = [], []

    async def complete(self, system, user, schema=None):
        self.systems.append(system)
        self.users.append(user)
        return await super().complete(system, user, schema)


def dumps(obj):
    return json.dumps(obj, ensure_ascii=False, indent=2)


@pytest.fixture(params=PROFILE_NAMES)
def profile(request, monkeypatch):
    """이전 기본값(v7 + gpt-4.1-mini)과 현재 기본값에서 각각 확인하는 공통 동작용."""
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    return make_profile(request.param, monkeypatch, BACKEND_SUMMARY, {"R": 18})


def profile_prompt(profile):
    """v7은 버전을 명시해 읽고, 현재 기본값은 버전 없이 읽는다."""
    return load_report_prompt(PROMPTS, 7) if profile.name == "v7" else load_report_prompt(PROMPTS)


def run(req, client, prompt, s=None):
    return asyncio.run(generate_report_draft(req, client, prompt, s or report_settings(backoff=0.0)))


# ---- 3. 문자열 경로 / Path 객체 ----

@pytest.mark.parametrize("version", [1, 2, 3, 4, 5, 6])
def test_str_and_path_load_same_prompt(version):
    a = load_report_prompt(PROMPTS, version)
    b = load_report_prompt(str(PROMPTS), version)
    assert isinstance(PROMPTS, Path)
    assert a == b and a.fingerprint == FINGERPRINTS[version] and a.version == version


def test_str_and_path_default_version_and_trailing_sep():
    dirs = [PROMPTS, str(PROMPTS), str(PROMPTS) + "/"]
    if os.name == "nt":  # "\\"는 Windows에서만 경로 구분자다
        dirs.append(str(PROMPTS).replace("/", "\\"))
    for d in dirs:
        p = load_report_prompt(d)
        assert (p.version, p.fingerprint) == (16, FINGERPRINTS[16])


def test_str_missing_dir_is_file_not_found(tmp_path):
    with pytest.raises(FileNotFoundError):
        load_report_prompt(str(tmp_path / "없음"))


def test_settings_with_str_prompts_dir_serves_http(profile):
    s = dataclasses.replace(report_settings(backoff=0.0), prompts_dir=str(PROMPTS))
    fake = CapturingClient([profile.output()])
    r = TestClient(create_app(s, fake)).post(DRAFT_URL, json={"examId": 34, "summary": profile.summary})
    assert r.status_code == 200, r.text
    assert r.json()["promptVersion"] == {"v7": "v7", "default": "v16"}[profile.name]
    assert fake.systems == [profile_prompt(profile).text]


# ---- 4·5. 시스템 프롬프트와 사용자 메시지 버전 일치, Git 이력 재현 ----

@pytest.mark.parametrize("version", [1, 2, 3, 4, 5, 6])
def test_draft_system_and_user_versions_match(version):
    fake = CapturingClient([json.dumps(OK, ensure_ascii=False)])
    prompt = load_report_prompt(PROMPTS, version)
    d = run(ReportDraftRequest(**BACKEND_REQUEST), fake, prompt)
    assert d.promptVersion == f"v{version}" and fake.calls == 1
    assert fake.systems == [prompt.text]
    summary_json = dumps(BACKEND_SUMMARY)
    if version <= 4:
        expected = GIT_V1_4_TEMPLATE.format(summary=summary_json)
    elif version == 5:
        expected = V5_TEMPLATE.format(summary=summary_json)
    else:
        expected = build_user_prompt(summary_json, dumps(flatten_summary(BACKEND_SUMMARY)), version=6)
    assert fake.users == [expected]
    # 다른 버전의 고유 문구가 섞이지 않는다
    user = fake.users[0]
    assert ("[사용 가능한 근거 지표]" in user) == (version == 6)
    assert ("[해석 기준 제공 상태]" in user) == (version >= 5)


SUMMARIES = [BACKEND_SUMMARY, {"R": 20}, {"a": {"b": "x"}, "n": None}, {"한글": "값 {중괄호}"}]


@pytest.mark.parametrize("summary", SUMMARIES)
@pytest.mark.parametrize("version", [1, 2, 3, 4])
def test_v1_to_v4_user_message_matches_git_history_bytes(version, summary):
    sj = dumps(summary)
    assert build_user_prompt(sj, version=version) == GIT_V1_4_TEMPLATE.format(summary=sj)
    # 허용 목록을 넘겨도 v1~v4 메시지는 바뀌지 않는다
    assert build_user_prompt(sj, dumps(flatten_summary(summary)), version=version) == GIT_V1_4_TEMPLATE.format(summary=sj)


@pytest.mark.parametrize("summary", SUMMARIES)
def test_v5_user_message_matches_v5_era_bytes(summary):
    sj = dumps(summary)
    assert build_user_prompt(sj, version=5) == V5_TEMPLATE.format(summary=sj)
    assert build_user_prompt(sj, dumps(flatten_summary(summary)), version=5) == V5_TEMPLATE.format(summary=sj)


def test_single_argument_call_is_v5_message():
    sj = dumps(BACKEND_SUMMARY)
    assert build_user_prompt(sj) == V5_TEMPLATE.format(summary=sj)


def test_two_argument_call_stays_v6_while_default_is_v16():
    # 호환성 정책: 한 인자 호출 = v5, 두 인자 호출 = v6. 기본 버전(v16)이 바뀌어도 두 인자 호출은 v6
    sj, aj = dumps(BACKEND_SUMMARY), dumps(flatten_summary(BACKEND_SUMMARY))
    assert REPORT_PROMPT_VERSION == 16
    assert build_user_prompt(sj, aj) == build_user_prompt(sj, aj, version=6)
    assert build_user_prompt(summary=sj, allowed_evidence=aj) == build_user_prompt(sj, aj, version=6)
    assert "[해석 규칙 판단 결과]" not in build_user_prompt(sj, aj)


def test_v6_user_message_keeps_draft_phrases():
    u = build_user_prompt("{}", "{}", version=6)
    assert "보고서 초안을 작성하세요." in u
    assert "근거 점수를 함께 제시하세요." in u


def _report_prompt_file_versions():
    """prompts/report-v{N}.md 파일의 버전 번호 목록(report-judge-v*.md 등은 제외)."""
    versions = []
    for path in PROMPTS.glob("report-v*.md"):
        m = re.fullmatch(r"report-v(\d+)\.md", path.name)
        if m:
            versions.append(int(m.group(1)))
    return sorted(versions)


def test_max_supported_version_matches_prompt_files():
    # 최대 지원 버전 상수가 실제 프롬프트 파일 구성과 어긋나면 아래 거부 테스트도 의미가 없어진다.
    assert type(MAX_REPORT_PROMPT_VERSION) is int
    assert _report_prompt_file_versions() == list(range(1, MAX_REPORT_PROMPT_VERSION + 1))
    assert not (PROMPTS / f"report-v{MAX_REPORT_PROMPT_VERSION + 1}.md").exists()
    assert 1 <= REPORT_PROMPT_VERSION <= MAX_REPORT_PROMPT_VERSION
    for version in range(1, MAX_REPORT_PROMPT_VERSION + 1):
        assert load_report_prompt(PROMPTS, version).version == version

    # 최대 지원 버전 자체는 '지원하지 않는 버전'으로 거부되지 않는다(필수 인자 검증 오류는 별개).
    try:
        build_user_prompt("{}", "{}", version=MAX_REPORT_PROMPT_VERSION,
                          rule_results="[]", context_results="[]", required_result="{}")
    except ValueError as e:
        assert "지원하지 않는 보고서 프롬프트 버전입니다" not in str(e)


# 지원하지 않는 버전만 넣는다. 최대 지원 버전 + 1은 상수에서 계산해 버전 추가 시 자동으로 따라간다.
# 지원 버전의 필수 인자 누락은 버전별 테스트(test_report_prompt_v7.py 등)에서 따로 확인한다.
@pytest.mark.parametrize("version", [MAX_REPORT_PROMPT_VERSION + 1, 99])
def test_unsupported_version_rejected(version):
    for kwargs in ({}, {"rule_results": "[]", "context_results": "[]"}):  # RAG 인자가 있어도 거부
        with pytest.raises(ValueError, match=f"지원하지 않는 보고서 프롬프트 버전입니다: {version}"):
            build_user_prompt("{}", "{}", version=version, **kwargs)


def test_version_is_keyword_only():
    with pytest.raises(TypeError):
        build_user_prompt("{}", "{}", 6)  # type: ignore[misc]


# ---- 6. v6 허용 목록 누락 ----

def test_v6_without_allowed_list_raises():
    with pytest.raises(ValueError, match="허용 목록"):
        build_user_prompt("{}", version=6)
    with pytest.raises(ValueError, match="허용 목록"):
        build_user_prompt(summary="{}", allowed_evidence=None, version=6)


def test_v6_draft_always_passes_allowed_list():
    fake = CapturingClient([json.dumps(OK, ensure_ascii=False)])
    run(ReportDraftRequest(**BACKEND_REQUEST), fake, load_report_prompt(PROMPTS, 6))
    _, m, rest = fake.users[0].partition("[사용 가능한 근거 지표]\n")
    assert m and json.JSONDecoder().raw_decode(rest.lstrip())[0] == flatten_summary(BACKEND_SUMMARY)


# ---- 7·8. NaN / Infinity / -Infinity ----

NON_FINITE = [math.nan, math.inf, -math.inf]
INVALID_BODY = {"error": {"code": "INVALID_SUMMARY", "message": "요약표에 올바르지 않은 JSON 값이 포함되어 있습니다."}}


def placements(bad):
    """유효 근거(R)가 함께 있어 '근거 없음' 분기로 빠지지 않는 배치."""
    return {
        "top": {"R": 18, "bad": bad},
        "nested": {"R": 18, "a": {"b": {"c": bad}}},
        "array": {"R": 18, "arr": [1, bad, 3]},
        "array_in_nested": {"R": 18, "a": {"arr": [bad]}},
        "object_in_array": {"R": 18, "arr": [{"x": bad}]},
    }


CASES = [(name, bad) for bad in NON_FINITE for name in placements(bad)]


def ids(case):
    name, bad = case
    return f"{name}-{bad}"


@pytest.fixture
def http(profile):
    fake = CapturingClient([json.dumps(OK, ensure_ascii=False)] * 3)
    return TestClient(create_app(report_settings(backoff=0.0), fake)), fake


@pytest.mark.parametrize("case", CASES, ids=ids)
def test_non_finite_rejected_directly_without_llm_call(case, profile):
    name, bad = case
    fake = CapturingClient([json.dumps(OK, ensure_ascii=False)])
    with pytest.raises(ReportError) as e:
        run(ReportDraftRequest(examId=1, summary=placements(bad)[name]), fake, profile_prompt(profile))
    assert (e.value.status_code, e.value.code) == (422, "INVALID_SUMMARY")
    assert fake.calls == 0 and fake.users == []


@pytest.mark.parametrize("case", CASES, ids=ids)
def test_non_finite_rejected_over_http_raw_json(http, case, caplog):
    client, fake = http
    name, bad = case
    caplog.set_level(logging.DEBUG)
    # 표준 JSON에 없는 NaN/Infinity/-Infinity 토큰을 그대로 보낸다(Python json.loads는 받아들임)
    raw = json.dumps({"examId": 7, "summary": placements(bad)[name]}, ensure_ascii=False, allow_nan=True)
    assert ("NaN" in raw) or ("Infinity" in raw)
    r = client.post(DRAFT_URL, content=raw.encode("utf-8"), headers={"Content-Type": "application/json"})
    assert r.status_code == 422, r.text
    assert r.json() == INVALID_BODY
    assert fake.calls == 0
    assert "usage" not in caplog.text.lower() and "cost" not in caplog.text.lower()


@pytest.mark.parametrize("bad", NON_FINITE)
def test_non_finite_with_every_backend_value_still_rejected(http, bad):
    client, fake = http
    summary = json.loads(json.dumps(BACKEND_SUMMARY))
    summary["추가"] = {"깊이": [bad]}
    raw = json.dumps({"examId": 7, "summary": summary}, ensure_ascii=False)
    r = client.post(DRAFT_URL, content=raw.encode("utf-8"), headers={"Content-Type": "application/json"})
    assert r.status_code == 422 and r.json()["error"]["code"] == "INVALID_SUMMARY"
    assert fake.calls == 0


@pytest.mark.parametrize("bad", NON_FINITE)
def test_only_non_finite_summary_rejected_without_llm_call(http, bad):
    # 근거로 쓸 값이 하나도 없음 → 어떤 오류든 유료 호출 0회여야 한다(현재 코드는 근거 없음 502가 먼저)
    client, fake = http
    raw = json.dumps({"examId": 7, "summary": {"n": bad}})
    r = client.post(DRAFT_URL, content=raw.encode("utf-8"), headers={"Content-Type": "application/json"})
    assert r.status_code in (422, 502)
    assert set(r.json()) == {"error"} and set(r.json()["error"]) == {"code", "message"}
    assert fake.calls == 0


# 요약표의 아무 지표나 근거로 쓸 수 있는 것은 v11까지다. v7을 명시해 확인한다
@pytest.mark.parametrize("profile", ["v7"], indirect=True)
@pytest.mark.parametrize("text", ["NaN", "Infinity", "-Infinity"])
def test_string_nan_is_ordinary_value(http, text):
    client, fake = http
    fake.script = [json.dumps({"content": "초안", "evidenceScores": [
        {"section": "s", "scores": [{"name": "x", "value": text}]}]}, ensure_ascii=False)]
    r = client.post(DRAFT_URL, json={"examId": 7, "summary": {"x": text}})
    assert r.status_code == 200, r.text
    assert fake.calls == 1


def test_invalid_summary_does_not_leak_summary(http, caplog):
    client, fake = http
    caplog.set_level(logging.DEBUG)
    secret = "SECRET-SUMMARY-77"
    raw = json.dumps({"examId": 7, "summary": {"R": 18, secret: math.nan}})
    r = client.post(DRAFT_URL, content=raw.encode("utf-8"), headers={"Content-Type": "application/json"})
    assert r.status_code == 422 and secret not in r.text and secret not in caplog.text
    assert fake.calls == 0


def test_invalid_summary_shape_matches_pydantic_invalid_summary(http):
    # Spring은 422 본문을 {"error":{"code","message"}} 한 형식으로만 받는다
    client, _ = http
    a = client.post(DRAFT_URL, json={"examId": 7, "summary": "문자열"})
    b = client.post(DRAFT_URL, content=b'{"examId": 7, "summary": {"R": 1, "x": NaN}}',
                    headers={"Content-Type": "application/json"})
    assert a.status_code == b.status_code == 422
    for body in (a.json(), b.json()):
        assert set(body) == {"error"} and set(body["error"]) == {"code", "message"}
        assert body["error"]["code"] == "INVALID_SUMMARY"


# ---- 9. 회귀: 재시도·근거 검사는 그대로 ----

def test_retry_still_works_after_fix(profile):
    fake = CapturingClient([RetryableLLMError("일시 오류"), profile.output()])
    d = run(ReportDraftRequest(examId=34, summary=profile.summary), fake, profile_prompt(profile))
    assert fake.calls == 2 and d.promptVersion == {"v7": "v7", "default": "v16"}[profile.name]
    assert fake.users[0] == fake.users[1] and fake.systems[0] == fake.systems[1]


def test_evidence_check_still_rejects_unknown_name(profile):
    bad = {"content": "초안", "evidenceScores": [{"section": "s", "scores": [{"name": "없는지표", "value": 1}]}]}
    fake = CapturingClient([json.dumps(bad, ensure_ascii=False)])
    with pytest.raises(ReportError) as e:
        run(ReportDraftRequest(examId=34, summary=profile.summary), fake, profile_prompt(profile))
    assert (e.value.status_code, e.value.code) == (502, "OUTPUT_CHECK_FAILED") and fake.calls == 1
