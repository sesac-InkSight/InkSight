"""Spring ↔ AI 서버 보고서 초안 요청·응답 형식과 LLM 출력 형식.

- 요청·응답 칸 이름(examId, summary / content, evidenceScores, model, promptVersion)은 기존 그대로 둔다.
- REPORT_OUTPUT_SCHEMA는 팀 LLM 호출(app/llm.py)의 구조화 출력(json_schema, strict)에 넘기는 형식이다.
  LLMReportOutput과 같은 칸을 가진다. 형식 검사는 여전히 LLMReportOutput으로 한다.
"""
from typing import Any

from pydantic import BaseModel, Field

from .schemas import Usage


class ReportDraftRequest(BaseModel):
    examId: int = Field(gt=0)
    summary: dict[str, Any] = Field(min_length=1)


class EvidenceScore(BaseModel):
    name: str
    value: Any


class EvidenceSection(BaseModel):
    section: str
    scores: list[EvidenceScore] = Field(min_length=1)


class LLMReportOutput(BaseModel):
    content: str
    evidenceScores: list[EvidenceSection] = Field(min_length=1)


class ReportDraftResponse(BaseModel):
    content: str
    evidenceScores: list[EvidenceSection] = Field(min_length=1)
    model: str
    promptVersion: str
    usage: Usage | None = None  # 쓴 토큰과 추정 금액


# OpenAI strict 구조화 출력은 모든 칸을 required로 두고 additionalProperties를 막아야 한다.
# value는 요약표 값(문자열·숫자·참거짓·null)을 그대로 옮기는 칸이라 네 가지 자료형을 모두 허용한다.
REPORT_OUTPUT_SCHEMA = {
    "type": "object",
    "additionalProperties": False,
    "required": ["content", "evidenceScores"],
    "properties": {
        "content": {"type": "string"},
        "evidenceScores": {
            "type": "array",
            "items": {
                "type": "object",
                "additionalProperties": False,
                "required": ["section", "scores"],
                "properties": {
                    "section": {"type": "string"},
                    "scores": {
                        "type": "array",
                        "items": {
                            "type": "object",
                            "additionalProperties": False,
                            "required": ["name", "value"],
                            "properties": {
                                "name": {"type": "string"},
                                "value": {"anyOf": [
                                    {"type": "string"},
                                    {"type": "number"},
                                    {"type": "boolean"},
                                    {"type": "null"},
                                ]},
                            },
                        },
                    },
                },
            },
        },
    },
}
