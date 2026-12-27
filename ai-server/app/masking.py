"""실명·기관명·연락처 가리기. LLM에 보내기 전과 정확도 기록 저장용 원문에 쓴다.

자동 탐지는 완벽하지 않다(한국어 이름이 "나비", "하늘" 같은 일반 낱말과 겹친다).
그래서 정답 세트나 few-shot에 넣기 직전에 사람이 한 번 더 확인한다(부호 추천 Agent 3-6).
패턴 목록은 미정(9장 8번)이라 아래는 첫 버전이다. 바꾸면 tests/test_masking.py도 고친다.
"""
import re

_RRN = re.compile(r"\b\d{6}\s?-\s?[1-4]\d{6}\b")
# @ 뒤를 선택으로 둬서 글자 덩어리를 한 번만 훑는다. 필수로 두면 긴 덩어리에서 글자마다 다시 훑어 몇 초씩 걸린다
_EMAIL = re.compile(r"[\w.+-]+(@[\w-]+(?:\.[\w-]+)+)?")
_PHONE = re.compile(r"(?<!\d)(0\d{1,2})[-.\s]?\d{3,4}[-.\s]?\d{4}(?!\d)")
# 호칭 앞 이름: "김민수 선생님", "민수씨", "지영 님"
# "씨"는 띄어 쓰면 "수박 씨"처럼 씨앗과 겹쳐 붙여 쓴 것만, "군·양"은 "양"(동물)과 겹쳐 넣지 않는다.
# 호칭 뒤에는 조사만 올 수 있다("민수씨가"는 가리고 "작은씨앗"은 두지 않음).
_HONORIFICS = r"(\s?)(선생님|선생|교수님|원장님|과장님|님)|()(씨)"
_PARTICLE = r"(?=[이가은는을를의도와과께에한랑만]|[^가-힣]|$)"
_NAME = re.compile(rf"(?<![가-힣])([가-힣]{{2,4}}?)(?:{_HONORIFICS}){_PARTICLE}")
# 기관명: 붙여 쓴 고유 이름 + 기관 낱말. "학교"처럼 앞말 없이 쓰면 가리지 않는다
_ORG_WORDS = "초등학교|중학교|고등학교|대학교|대학원|학교|유치원|어린이집|병원|의원|센터|회사|은행|교회|성당"
_ORG = re.compile(rf"(?<![가-힣A-Za-z])[가-힣A-Za-z]{{1,15}}?(?:{_ORG_WORDS})(?=[이가은는을를의도와과에서로랑만]|[^가-힣]|$)")
# 이름으로 오인하기 쉬운 일반 낱말(호칭 앞에 와도 가리지 않음)
_NOT_NAMES = {"선생", "아저씨", "아가씨", "아드님", "할아버지", "할머니", "아주머니", "아버지", "어머니", "형님",
              "그분", "저분", "이분", "사람", "여자", "남자", "아이", "친구", "교수", "원장", "과장", "의사", "간호사",
              "부모님", "사모님", "고객님", "손님", "하느님", "하나님", "부처님", "임금님", "왕자님", "공주님",
              # 반응에 자주 나오는 대상(씨앗, 상상 속 존재, 동물, 직분). 지워지면 AI가 무엇을 봤는지 모른다
              # shortcut: 목록에 없는 말은 여전히 가려진다. 평가·실사용에서 보이면 더한다
              "민들레", "호박", "복숭아", "수박", "해바라기", "사과", "포도", "참외", "단풍", "살구", "자두", "앵두",
              "체리", "옥수수", "봉숭아", "코스모스", "마음",
              "도깨비", "용왕", "산타", "산신령", "신령", "선녀", "요정", "천사", "악마", "귀신", "마녀", "마법사",
              "여왕", "왕비", "여신", "장군", "대감",
              "토끼", "호랑이", "사자", "여우", "거북", "두꺼비", "고양이", "강아지",
              "목사", "신부", "수녀", "무당"}


def _name(m: re.Match) -> str:
    name = m.group(1)
    space = m.group(2) or m.group(4) or ""
    hon = m.group(3) or m.group(5)
    if name in _NOT_NAMES or name + hon in _NOT_NAMES:
        return m.group(0)
    return f"[이름]{space}{hon}"
# 고유 이름 없이 종류만 가리키는 말
_GENERIC_ORGS = {"초등학교", "중학교", "고등학교", "대학교", "대학원", "어린이집", "유치원",
                 "국회의원", "시의원", "도의원", "구의원", "동물병원", "종합병원", "정신병원", "대학병원", "한의원",
                 "보험회사", "주식회사", "서비스센터", "우주센터"}


def mask(text: str | None) -> str | None:
    if not text:
        return text
    text = _RRN.sub("[번호]", text)
    text = _EMAIL.sub(lambda m: "[연락처]" if m.group(1) else m.group(0), text)
    text = _PHONE.sub("[연락처]", text)
    text = _ORG.sub(lambda m: m.group(0) if m.group(0) in _GENERIC_ORGS else "[기관]", text)
    text = _NAME.sub(_name, text)
    return text


# ── 불러온 문서 ──
# 호칭 없는 이름은 일반 낱말("나비", "정원")과 구분할 수 없어, "이름:"처럼 이름을 적는 칸 옆에서만 찾는다.
# shortcut: 칸 이름 없이 본문에만 적힌 이름은 가리지 못한다. 그런 양식이 실제로 있으면 이름을 직접 입력받는다
_NAME_LABEL = re.compile(r"^\s*(?:(이름|성명|성함|(?:내담자|수검자|피검자|환자|검사자|평가자|보호자|의뢰인|의뢰자|작성자|상담자|담당자)\s?명)"
                         r"|(내담자|수검자|피검자|환자|검사자|평가자|보호자|의뢰인|의뢰자|작성자|상담자|담당자))(?![가-힣])\s*[:：]?\s*(.*)$")
_SURNAMES = set("김이박최정강조윤장임한오서신권황안송류유전홍고문양손배백허남심노하곽성차주우구민진나지엄채원천방공현함변염여추도소석선설마길연위표명기반라왕금옥육인맹제모탁국어은편용")
_DOUBLE_SURNAMES = ("남궁", "황보", "선우", "제갈", "사공", "서문", "독고")
# 이름 칸 옆에 올 수 있는 다른 칸 이름
_HEADERS = {"나이", "성별", "연령", "생년월일", "소속", "번호", "직업", "학력", "주소", "연락처", "검사일", "반응", "질문"}


def _person(value: str, shortest: int) -> str | None:
    """칸 값의 앞부분이 사람 이름처럼 생겼으면 그 이름(띄어 쓴 그대로)."""
    head = re.split(r"[(,/·\[]|\d|\s{2,}", value.strip(), maxsplit=1)[0].strip()
    name = head.replace(" ", "")
    spaced = " " in head and not all(len(part) == 1 for part in head.split())
    longest = 5 if name.startswith(_DOUBLE_SURNAMES) else 4
    if (spaced or not re.fullmatch(r"[가-힣]+", name) or not shortest <= len(name) <= longest
            or name[0] not in _SURNAMES and not name.startswith(_DOUBLE_SURNAMES)
            or name in _NOT_NAMES or name in _HEADERS):
        return None
    return head


def _labelled_names(text: str) -> set[str]:
    rows = [line.split("|") for line in text.split("\n")]
    names = set()
    for i, cells in enumerate(rows):
        for j, cell in enumerate(cells):
            m = _NAME_LABEL.match(cell)
            if not m:
                continue
            explicit, role, value = m.groups()
            # "수검자: 나비"처럼 말하는 사람 표시로도 쓰는 칸은 세 글자 이상만 이름으로 본다
            shortest = 2 if explicit else 3
            if not value.strip():
                after = cells[j + 1].strip() if j + 1 < len(cells) else ""
                if after and after not in _HEADERS and not _NAME_LABEL.match(after):
                    value = after  # 오른쪽 칸
                elif i + 1 < len(rows) and j < len(rows[i + 1]):
                    value = rows[i + 1][j]  # 머리글 아래 칸
            name = _person(value, shortest)
            if name:
                names.add(name)
    return names


def mask_document(text: str) -> str:
    """불러온 문서 전체를 가린다. 이름 칸에서 찾은 이름은 문서 어디에 있든 가린 뒤 mask를 적용한다."""
    for name in sorted(_labelled_names(text), key=len, reverse=True):
        text = re.sub(rf"(?<![가-힣]){re.escape(name)}{_PARTICLE}", "[이름]", text, flags=re.MULTILINE)
    return mask(text)
