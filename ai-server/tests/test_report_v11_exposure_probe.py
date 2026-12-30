"""v11 출력 검증의 내부 정보 노출 차단 우회·오탐 및 개발용 가짜 클라이언트 점검.

이 파일의 테스트는 '운영 코드가 이렇게 동작해야 한다'는 기대 동작을 단언한다.
작성 시점(report.py SHA-256 b179640e...)에는 실패하는 테스트가 있으며, 각 실패는 결함 보고서의
재현 사례다. 통과시키기 위해 단언을 완화하거나 skip/xfail로 바꾸지 않는다.

- 운영 코드는 읽기 전용, LLM은 FakeClient/FakeReportClient, 외부 네트워크 차단.
"""

from __future__ import annotations

import asyncio
import json
import socket
from pathlib import Path

import pytest

import app.report_retriever as report_retriever
from app.config import ROOT
from app.report import (
    FakeReportClient,
    ReportError,
    generate_report_draft,
    report_settings,
    validate_v11_report_output,
)
from app.report_prompts import load_report_prompt
from app.report_schemas import LLMReportOutput, ReportDraftRequest

SYNTHETIC = Path(__file__).resolve().parent / "data" / "synthetic_structural_summary_sections.json"

REQUIRED = {
    "core.EA": "3.5",
    "core.Adj D": "-3",
    "core.EB.left": "2",
    "core.EB.right": "1.5",
    "core.L": 0.57,
    "core.R": 22,
}
AVAILABLE = {**REQUIRED, "specialIndices.CDI.score": 5}
REQUIRED_RESULT = {"required_evidence": REQUIRED, "unavailable_paths": []}
BASE = "EA는 3.5, Adj D는 -3입니다. 임상심리사의 추가 검토가 필요합니다."


@pytest.fixture(autouse=True)
def _offline(monkeypatch):
    original_connect = socket.socket.connect

    def guarded_connect(self, address, *args, **kwargs):
        host = address[0] if isinstance(address, tuple) else address
        if host not in ("127.0.0.1", "::1", "localhost"):
            raise RuntimeError(f"외부 네트워크 접속 차단: {host}")
        return original_connect(self, address, *args, **kwargs)

    monkeypatch.setattr(socket.socket, "connect", guarded_connect)

    async def no_embedding(*args, **kwargs):
        raise AssertionError("임베딩 API 호출")

    monkeypatch.setattr(report_retriever, "embed_texts", no_embedding)
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)


def make_output(content: str = BASE, section: str = "통제와 스트레스 내성") -> LLMReportOutput:
    return LLMReportOutput.model_validate({
        "content": content,
        "evidenceScores": [{
            "section": section,
            "scores": [{"name": k, "value": v} for k, v in REQUIRED.items()],
        }],
    })


def is_blocked(out: LLMReportOutput) -> bool:
    try:
        validate_v11_report_output(out, AVAILABLE, REQUIRED_RESULT)
    except ReportError as e:
        assert e.code == "OUTPUT_CHECK_FAILED"
        return True
    return False


def test_probe_baseline_normal_output_passes():
    assert not is_blocked(make_output())


# --- 결함 1: evidenceScores[].section(사용자 응답에 그대로 노출)은 노출 검사를 받지 않는다 ---

@pytest.mark.parametrize(
    "section",
    ["core.EA", "CONTROL_CONTEXT_002", "CONTROL_001 근거", "unavailable_paths", "required_evidence"],
)
def test_probe_internal_info_in_section_name_blocked(section):
    assert is_blocked(make_output(section=section))


# --- 결함 2: 내부 지표 경로의 대소문자·공백·유니코드 변형 우회 ---

@pytest.mark.parametrize(
    "mention",
    ["CORE.EA", "Core.Adj D", "core.adj d", "core.Adj\u00a0D", "core.Adj  D", "core. EA",
     "core\uff0eEA", "core.\u200bEA"],
    ids=["upper", "title", "lower", "nbsp", "double_space", "space_after_dot", "fullwidth_dot", "zwsp"],
)
def test_probe_internal_path_variants_blocked(mention):
    assert is_blocked(make_output(BASE + f" {mention} 값을 확인했습니다."))


# --- 결함 3: 내부 ID의 구분자 변형 우회 ---

@pytest.mark.parametrize(
    "identifier",
    ["CONTROL\\_001", "CONTROL\\_CONTEXT\\_001", "CONTROL-CONTEXT-001", "CONTROL CONTEXT 001", "CONTROL-001"],
    ids=["md_escape", "md_escape_context", "hyphen", "space", "hyphen_rule"],
)
def test_probe_internal_identifier_variants_blocked(identifier):
    assert is_blocked(make_output(BASE + f" ({identifier})"))


# --- 결함 4: 내부 필드명 대소문자 변형 및 목록에 없는 내부 필드명 ---

@pytest.mark.parametrize(
    "field",
    ["Matched", "MATCHED", "Review_Required", "KNOWLEDGE_ID", "Unavailable_Paths",
     "retrieval_method", "hybrid_context", "semantic_context", "interpretation_plan",
     "required_result", "allowed_evidence", "on_matched", "on_not_matched", "on_unknown"],
)
def test_probe_internal_field_variants_blocked(field):
    assert is_blocked(make_output(BASE + f" {field} 항목을 참고했습니다."))


# --- 결함 5(오탐): 일반 영어 단어 matched가 포함된 정상 문장이 차단된다 ---

def test_probe_plain_english_word_matched_allowed():
    content = BASE + " 반응 내용은 카드 형태와 잘 맞았습니다(well matched to the blot)."
    assert not is_blocked(make_output(content))


# --- 결함 6: 개발용 provider=fake(FakeReportClient)가 v11에서 항상 실패한다 ---

def test_probe_fake_report_client_supports_v11():
    s = report_settings(provider="fake", backoff=0.0)
    client = FakeReportClient(s)
    summary = json.loads(SYNTHETIC.read_text(encoding="utf-8"))
    prompt = load_report_prompt(ROOT / "prompts", 11)
    result = asyncio.run(
        generate_report_draft(ReportDraftRequest(examId=1, summary=summary), client, prompt, s)
    )
    assert result.promptVersion == "v11"
