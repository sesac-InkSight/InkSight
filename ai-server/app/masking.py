"""실명·기관명·연락처 가리기. LLM에 보내기 전과 정확도 기록 저장용 원문에 쓴다.

자동 탐지는 완벽하지 않다(한국어 이름이 "나비", "하늘" 같은 일반 낱말과 겹친다).
그래서 정답 세트나 few-shot에 넣기 직전에 사람이 한 번 더 확인한다(부호 추천 Agent 3-6).
패턴 목록은 미정(9장 8번)이라 아래는 첫 버전이다. 바꾸면 tests/test_masking.py도 고친다.
"""
import re

_RRN = re.compile(r"\b\d{6}\s?-\s?[1-4]\d{6}\b")
_EMAIL = re.compile(r"[\w.+-]+@[\w-]+(\.[\w-]+)+")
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
              "부모님", "사모님", "고객님", "손님", "하느님", "하나님", "부처님", "임금님", "왕자님", "공주님"}


def _name(m: re.Match) -> str:
    name = m.group(1)
    space = m.group(2) or m.group(4) or ""
    hon = m.group(3) or m.group(5)
    if name in _NOT_NAMES or name + hon in _NOT_NAMES:
        return m.group(0)
    return f"[이름]{space}{hon}"
_GENERIC_ORGS = {"초등학교", "중학교", "고등학교", "대학교", "대학원", "어린이집", "유치원"}


def mask(text: str | None) -> str | None:
    if not text:
        return text
    text = _RRN.sub("[번호]", text)
    text = _EMAIL.sub("[연락처]", text)
    text = _PHONE.sub("[연락처]", text)
    text = _ORG.sub(lambda m: m.group(0) if m.group(0) in _GENERIC_ORGS else "[기관]", text)
    text = _NAME.sub(_name, text)
    return text
