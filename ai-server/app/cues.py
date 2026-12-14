"""결정인 단서 찾기 (v5~, 프롬프트 옵션 cues).

수검자의 말에서 결정인 단서가 될 낱말을 찾아 "후보"로 보여 준다. 최종 판단은 모델이 한다.
- 낱말 목록은 채점 규칙 요약(private-data/rules/coding-rules.md 3장)의 일반 기준으로 만들었다.
  정답 세트를 보고 맞춘 것이 아니다(평가가 부풀지 않게).
- 질문 단계의 검사자 말("검:")은 보지 않는다. 검사자가 "색 때문인가요?"라고 물어도 수검자가 말하지 않았으면 단서가 아니다.
- 색 낱말이 "빨간 부분이 눈"처럼 위치만 가리키면 결정인이 아니다. 뒤에 부분·쪽·곳이 붙으면 그렇게 표시한다.
- 반응 원문은 가린 뒤의 글로 찾는다. 결과는 LLM 입력에만 쓰고 저장하거나 기록하지 않는다.
"""
import re
from dataclasses import dataclass

CHROMATIC_CARDS = {"II", "III", "VIII", "IX", "X"}


@dataclass(frozen=True)
class Category:
    label: str
    stems: tuple[str, ...]
    location_check: bool = False  # 위치를 가리키는 말일 수 있는지 살핀다


CATEGORIES = (
    Category("움직임·자세(M·FM·m 후보)", (
        "하고 있", "하는 중", "들고", "들어 올", "쳐들", "날고", "날아", "펴고", "펼치", "펼친", "뛰", "달리",
        "걷", "걸어", "기어", "춤", "앉아", "앉은", "서 있", "서서", "누워", "엎드", "매달", "늘어져", "늘어진",
        "떨어지", "떨어진", "흘러", "흐르", "터지", "터진", "폭발", "불타", "타오르", "휘날", "날리", "싸우",
        "잡고", "붙잡", "들여다", "쳐다", "바라보", "보고 있", "웃고", "웃는", "울고", "우는", "소리치",
        "말하", "이야기하", "노래", "흔들", "기대", "올라가", "내려가", "헤엄", "떠 있", "떠다니", "돌고",
        "움직", "뻗", "벌리", "벌린", "도망", "쫓", "먹고", "마시", "안고", "껴안", "밀고", "당기", "뿜",
        "튀어", "솟", "구부", "숙이", "인사", "생각하", "화난", "슬퍼", "기뻐", "무서워", "놀란",
    )),
    Category("유채색(FC·CF·C·Cn 후보)", (
        "빨간", "빨갛", "빨강", "붉", "분홍", "핑크", "주황", "노란", "노랗", "노랑", "초록", "녹색", "연두",
        "파란", "파랗", "파랑", "푸른", "하늘색", "남색", "보라", "자주", "갈색", "밤색", "살구색",
    ), location_check=True),
    Category("색을 말함(색채 결정인 후보)", ("색깔", "색이", "색 때문", "색감", "알록달록", "색칠", "물감", "색을"),
             location_check=True),
    Category("무채색(FC'·C'F·C' 후보)", ("검은", "검정", "까만", "까맣", "새까", "시커", "흰", "하얀", "하얗",
                                    "회색", "잿빛", "은색", "은빛"), location_check=True),
    Category("밝기·명암(FY·YF·Y 후보)", ("명암", "진하고", "진한", "연한", "옅은", "엷은", "밝은", "밝고",
                                  "어두운", "어둡", "그림자", "음영", "흐릿", "희미", "뿌옇", "얼룩", "번진", "번져",
                                  "투명")),
    Category("질감·촉감(FT·TF·T 후보)", ("털", "복슬", "보송", "보들", "부드러", "거칠", "매끄", "매끈", "촉감",
                                  "감촉", "만지", "만져", "푹신", "폭신", "모피", "질감", "딱딱", "끈적", "축축",
                                  "까칠")),
    Category("깊이·원근(FV·VF·V·FD 후보)", ("깊", "움푹", "패인", "파인", "들어간", "튀어나", "볼록", "오목",
                                     "입체", "원근", "멀리", "가까이", "뒤에 있", "앞에 있", "뒤로", "내려다",
                                     "올려다", "위에서 본", "안쪽")),
    Category("반사(Fr·rF 후보)", ("비친", "비춰", "비추", "비쳐", "반사", "거울", "데칼코마니")),
)

_LOCATION_AFTER = re.compile(r"^\S*\s?(부분|쪽|곳|데가|데는|데)")
_SPEAKER = re.compile(r"(검|수)\s*[:：]")
MAX_PER_CATEGORY = 3


def testee_text(response: str, reason: str | None) -> str:
    """반응 + 질문 단계에서 수검자의 말만. "검:"/"수:" 표시가 없으면 질문 단계 전체를 수검자 말로 본다."""
    parts = [response or ""]
    text = reason or ""
    marks = list(_SPEAKER.finditer(text))
    if not marks:
        parts.append(text)
    else:
        if marks[0].start() > 0:
            parts.append(text[:marks[0].start()])
        for i, m in enumerate(marks):
            end = marks[i + 1].start() if i + 1 < len(marks) else len(text)
            if m.group(1) == "수":
                parts.append(text[m.end():end])
    return "\n".join(p.strip() for p in parts if p.strip())


def find(card: str, response: str, reason: str | None) -> list[tuple[str, list[str]]]:
    """[(분류 이름, ["'빨간 부분이'(위치를 가리킨 말일 수 있음)", ...]), ...]. 찾은 분류만."""
    text = testee_text(response, reason)
    found = []
    for cat in CATEGORIES:
        hits, seen = [], set()
        for stem in cat.stems:
            for m in re.finditer(re.escape(stem), text):
                start, end = m.start(), m.end()
                # 낱말 덩어리 하나를 보여 준다: 앞 낱말 시작부터 뒤 공백 하나 너머까지
                left = text.rfind(" ", 0, start) + 1
                right_m = re.search(r"\s\S*", text[end:])
                right = end + (right_m.end() if right_m else len(text) - end)
                snippet = text[left:right].strip().replace("\n", " ")[:24]
                if snippet in seen:
                    continue
                seen.add(snippet)
                note = ""
                if cat.location_check and _LOCATION_AFTER.match(text[end:end + 8]):
                    note = "(위치를 가리킨 말일 수 있음)"
                hits.append(f"'{snippet}'{note}")
                if len(hits) >= MAX_PER_CATEGORY:
                    break
            if len(hits) >= MAX_PER_CATEGORY:
                break
        if hits:
            label = cat.label
            if label.startswith("유채색") and card not in CHROMATIC_CARDS:
                label = "유채색 이름(무채색 카드라 CP 후보)"
            found.append((label, hits))
    return found


def render(card: str, response: str, reason: str | None) -> str:
    found = find(card, response, reason)
    head = "결정인 단서(프로그램이 수검자 말에서 찾은 낱말. 참고용이며 틀릴 수 있음):"
    if not found:
        return head + "\n(찾은 낱말 없음)"
    return "\n".join([head, *[f"- {label}: {', '.join(hits)}" for label, hits in found]])
