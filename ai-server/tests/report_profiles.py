"""공통 API 계약 시험을 이전 기본값(v7 + gpt-4.1-mini)과 현재 기본값에서 함께 돌리는 도구(시험 전용).

- "v7": 버전·모델을 명시해 고정한다. 요약표는 각 시험 파일이 원래 쓰던 것을 그대로 받는다.
- "default": 아무것도 고정하지 않는다. 운영 코드의 기본값이 그대로 쓰이고, 기대값(v16, gpt-6.1-terra)은 여기 적는다.
  v12 이상은 요약표에서 통제 영역 근거를 찾지 못하면 LLM을 부르기 전에 멈추므로, 백엔드와 같은 중첩 구조의 합성 요약표를 쓴다.
  v15 이상은 필수 근거의 실제 수치가 본문에 없으면 거부하므로, 응답 본문에 수치 문장을 붙인다(body).
"""
import json
from dataclasses import dataclass

from tests.report_prompt_pin import LEGACY_REPORT_MODEL, LEGACY_REPORT_VERSION, pin_legacy_report_defaults
from tests.v12_support import LABELS, make_summary

DEFAULT_VERSION = 16
DEFAULT_MODEL = "gpt-6.1-terra"
PROFILE_NAMES = ["v7", "default"]

# make_summary(adj_d="-1", fm=6)에서 v16이 요구하는 근거 전부. 엔진 계산값을 쓰지 않고 직접 적는다.
DEFAULT_EVIDENCE = {
    "core.Adj D": "-1", "core.EA": "6.5", "core.EB.left": "3", "core.EB.right": "3.5", "core.L": 0.5, "core.FM": 6,
}


@dataclass(frozen=True)
class Profile:
    name: str
    label: str
    model: str
    summary: dict
    evidence: dict

    def body(self, content: str) -> str:
        """앱이 돌려줘야 하는 보고서 본문. 현재 기본값은 필수 근거의 실제 수치를 모두 적는다."""
        if self.name == "v7":
            return content
        return " ".join([content, *(f"{LABELS[k]}은 {v}이다." for k, v in self.evidence.items())])

    def output(self, content="테스트용 AI 보고서입니다.", section="통제", **changed) -> str:
        """이 요약표에 맞는 LLM 응답. changed로 지표 값을 바꾸면 잘못된 응답이 된다(키의 '.'은 '__')."""
        scores = {**self.evidence, **{k.replace("__", "."): v for k, v in changed.items()}}
        return json.dumps({"content": self.body(content), "evidenceScores": [
            {"section": section, "scores": [{"name": k, "value": v} for k, v in scores.items()]}]}, ensure_ascii=False)


def make_profile(name, monkeypatch, legacy_summary, legacy_evidence, extra=None) -> Profile:
    """extra: 현재 기본값용 요약표에 더할 섹션(예: 로그 노출 확인용 표식)."""
    if name == "v7":
        pin_legacy_report_defaults(monkeypatch)
        return Profile(name, f"v{LEGACY_REPORT_VERSION}", LEGACY_REPORT_MODEL, legacy_summary, legacy_evidence)
    summary = {**make_summary(adj_d="-1", fm=6), **(extra or {})}
    return Profile(name, f"v{DEFAULT_VERSION}", DEFAULT_MODEL, summary, DEFAULT_EVIDENCE)
