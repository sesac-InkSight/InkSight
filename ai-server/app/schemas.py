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
    # v5: 표에 방향 기호가 붙은 항목. v = 카드를 거꾸로, < > = 옆으로 돌렸을 때만 해당. 없으면 바로 본 위치
    rot: str | None = Field(None, pattern=r"^(<|>|v)$")


class PopularEntry(BaseModel):
    """v5: 표시한 영역에 해당하는 평범반응 목록 한 줄(카드 표). 모델은 번호만 고르고 P는 프로그램이 정한다"""
    description: str = Field(max_length=300, description="예: W를 박쥐 또는 나비로 지각한 반응")
    contents: list[str] = Field(default_factory=list, max_length=10)
    # 12-12: 대상 이름까지 맞아야 P인 평범반응(카드 I·V 박쥐·나비, VI 피부 등, X 거미·게)의 이름들.
    # 비어 있으면 내용 기호만 본다(카드 II·VIII처럼 '동물'이면 되는 것, 인간 평범반응)
    names: list[str] = Field(default_factory=list, max_length=10)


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
    # v5부터 쓰는 선택 칸. 표시한 영역의 평범반응 목록과, 프로그램이 반응영역을 판정하며 남긴 메모
    # (예: "1번 표시: D3 경계에 걸쳐 있음"). 메모에는 반응 원문이 없다
    populars: list[PopularEntry] = Field(default_factory=list, max_length=20)
    location_notes: list[str] = Field(default_factory=list, max_length=10)


class Alternative(BaseModel):
    field: str
    value: str


class Usage(BaseModel):
    """요청 1건에 쓴 토큰(다시 요청한 것까지 더함)과 추정 금액. 응답을 받지 못한 요청은 토큰 수를 알 수 없어 빠진다"""
    model: str
    input_tokens: int  # 캐시에서 읽은 토큰도 포함
    cached_tokens: int
    output_tokens: int
    cost_usd: float | None = None  # 단가를 모르는 모델이면 null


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
    # 고른 평범반응 설명(없으면 null). p_source가 "list"(v5, 모델이 번호를 고름)나 "table"(12-12, 표와 반응내용으로
    # 프로그램이 정함)이면 Spring이 글자 맞추기로 다시 보지 않는다. "ai"면 모델이 정한 값
    p_item: str | None = None
    p_source: str = "ai"
    usage: Usage | None = None


class ErrorBody(BaseModel):
    message: str
    ai_called: bool | None = None  # False면 AI를 부르기 전에 거절한 것(사진 읽기·불러오기)
    usage: Usage | None = None  # 실패했어도 이미 쓴 토큰(부호 제안)


class OcrResponse(BaseModel):
    """POST /ocr/read 응답. 요청 본문은 JPEG 바이트 그대로(Content-Type: image/jpeg)"""
    raw_text: str = Field(description="모델이 돌려준 글. JSON이어야 하며 형식 검사는 Spring이 한다")
    model: str
    input_tokens: int = 0
    output_tokens: int = 0
    usage: Usage | None = None
