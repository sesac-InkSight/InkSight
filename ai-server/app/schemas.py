"""Spring ↔ AI 서버 요청·응답 형식 (노션 API 명세서 "AI 서버 부호 제안 요청")."""
from pydantic import BaseModel, Field


class Location(BaseModel):
    code: str | None = Field(None, description="프로그램이 정한 반응영역 W, D, Dd. 못 정했으면 null")
    area_codes: list[str] = Field(default_factory=list, description='영역 번호. 예: ["D1"]')
    space_candidate: bool = Field(description="흰 부분(S) 후보인지")
    uncertain: bool = Field(description="반응영역을 정하지 못했는지(확인 필요)")


class FqEntry(BaseModel):
    item: str = Field(max_length=200, description="형태질 표 A의 항목 이름")
    fq: str = Field(pattern=r"^(o|u|-)$", description="그 항목의 형태질")


class SuggestRequest(BaseModel):
    exam_id: int = Field(description="결과를 맞추는 용도. LLM에는 보내지 않는다")
    response_no: int
    card_no: int = Field(ge=1, le=10)
    response: str = Field(min_length=1, max_length=2000, description="반응 원문(가리기 전)")
    reason: str | None = Field(None, max_length=10000, description="질문 단계 원문(가리기 전)")
    location: Location
    # 명세서에 없는 선택 칸. 정답 세트처럼 카드를 돌려 본 방향(<, >, V)이 있을 때만 쓴다
    rotation: str | None = Field(None, max_length=2)
    # v4부터 쓰는 선택 칸. 표시한 영역의 형태질 표 A 항목. 모델은 항목 이름만 보고 반응에 맞는 것을 고르고,
    # 형태질 값은 프로그램이 이 목록에서 꺼낸다(형태질은 표로 정해지는 값이므로)
    fq_table: list[FqEntry] = Field(default_factory=list, max_length=500)


class Alternative(BaseModel):
    field: str
    value: str


class SuggestResponse(BaseModel):
    exam_id: int
    response_no: int
    dq: str
    determinants: list[str]
    fq: str
    pair: bool
    contents: list[str]
    popular: bool
    z_activity: str | None
    specials: list[str]
    space: bool
    evidence: str
    confidence: float
    response_masked: str
    reason_masked: str | None
    ai_model: str
    prompt_version: int
    # v4부터: 형태질을 정한 표 항목(없으면 null), 확인이 필요한 칸, 칸별 대안 하나
    fq_item: str | None = None
    uncertain_fields: list[str] = Field(default_factory=list)
    alternatives: list[Alternative] = Field(default_factory=list)


class ErrorBody(BaseModel):
    message: str
