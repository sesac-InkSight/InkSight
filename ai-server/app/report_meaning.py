"""v20 보고서의 뜻 검사. 완성된 글과 해석 계획만 보고, 모범 보고서나 검사 이름은 쓰지 않는다.

방법: 글을 문장과 절로 나누고 두 가지를 읽는다.
- 상태: 통제능력, 자원, 내적 요구가 높다/낮다/비슷하다/판단하지 않는다 가운데 무엇인지. 부정, '위험이 높다'처럼 뜻이 뒤집히는 말, 조건절을 함께 본다.
- 개념: 회피, 감정의 내재화 같은 소견. 뜻이 같은 여러 낱말의 묶음이 한 문장에 함께 있고 부정되지 않았는지 본다.
읽어 낸 뜻을 계획과 견주어 blocks(고쳐야 함)와 notes(사람이 볼 것)로 나눈다.

한계: 낱말과 어순에 기댄 규칙이라 문맥을 이해하지 못한다. 목록에 없는 말로 쓴 정상 문장을 누락으로 볼 수 있고,
비유, 반어, 여러 문장에 걸친 암시, 낱말은 맞지만 미묘하게 어긋난 해석은 잡지 못한다. 통과가 임상적 타당성을 뜻하지 않는다.
"""
import re
import unicodedata
from dataclasses import dataclass, field, replace

# ── 읽기 ───────────────────────────────────────────────

SPLIT = re.compile(r"((?:지만|으나|하나|며|면서도|면서|므로|는데|은데|인데|한데|운데|(?<!그리)(?<!다)(?<!라)고(?!\s*(?:있|싶|자))|(?<!측)(?<!표)면|더라도|라도|반면|때는|때|경우|경우에는),?)\s+")
NEG = re.compile(r"지(?:는|도|를)?\s*(?:않|못)|없|아니|아닌|아닐|안 되|안 된|기보다|라기보다|(?:보기|말하기|단정하기|여기기|받아들이기|삼기|쓰기|읽기|해석하기)(?:는|에는|가|도)?\s*(?:힘들|어(?:렵|려)|곤란)|단정할 수 없|드물|거의 나타나지")
HEDGE = re.compile(r"(?:양상|경우|해석|설명)도 가능하|대개|흔히|때로|수(?:도|가)?\s*있(?!는 (?!것|가능성|위험|편))|가능성|보인|보이|보여|시사|경향|여지|편이|편으로|편에|듯|여겨|생각된|추정|추측|볼 수|쉽|위험|예상|짐작|우려|나타나기|암시|해석된|이해된|(?:보기|단정하기|말하기)(?:는|에는)? 어(?:렵|려)|(?:뜻하|의미하)[^.]{0,10}(?:아니|않)|단정할 수")
STRONG = re.compile(r"(?:가능성|위험|우려)[^.]{0,8}(?:매우|상당히|아주|대단히|몹시|무척|꽤)\s*(?:높|크|큰|커)|(?:매우|상당히|아주|몹시)\s*(?:높은|큰)\s*(?:가능성|위험)")
ABSOLUTE = re.compile(r"확실(?:하|히)|분명히|명백|틀림없|의심의 여지|단언|(?:반드시|항상|언제나|결코|절대)(?![^.]*(?:않|아니|없))|임이 (?:분명|확인)|것이 (?:확인|입증|증명)(?:된|되었|됐)|의심할 여지|것(?:이|은) (?:분명|확실)(?!하지|치)|진단(?:된|할 수 있)")
NOT_ABSOLUTE = re.compile(r"(?:확실|분명|명백)[^.]{0,20}(?:기준|근거|방법|지침|단정|단언|말하|말할|판단)[^.]{0,14}(?:없|않|못|어(?:렵|려))|(?:단언|단정)[^.]{0,8}(?:없|않|못|어(?:렵|려))")
WITHHOLD = re.compile(r"(?:판단|결론|해석|결정|답)(?:은|을|를|는)?[^.]{0,8}(?:남겨|미루|미룬|미뤄|뒤로)|(?:판단|(?<!자기)평가|결론|(?<!다고 )(?<!라고 )단정|확정|규정|파악|가늠|구별|구분|가리|정하|정할|말하|말할|가릴|알)(?!의)[^.]{0,14}(?:어(?:렵|려)|않는다|않았다|않으며|않고|없다|없으며|없고|없으나|없지만|없어|힘들|곤란|유보|보류|이르)|유보|보류|(?:어느 (?:쪽|수준|정도)|인지)[^.]{0,20}(?:어(?:렵|려)|분명하지 않|불분명|알 수 없|정하지)")

TOPICS = {
    "CONTROL": r"통제\s?(?:능력|력|감)?|(?<![가-힣])그 능력|조절(?:하는)?\s?(?:능력|힘|력)?|(?:스트레스|부담|압박)(?:를|을|에 대한|에|에 대해)?\s?(?:잘\s)?(?:견디는|견뎌 내는|견뎌내는|다루는|감당하는|버티는|이겨 ?내는|대처(?:하는)?)\s?(?:힘|능력|정도)|(?:스트레스(?:\s?상황)?(?:에 대한)?\s?)?(?:내성|저항력)|견디는\s?힘|버티는\s?힘|자제력|(?:자신|자기|스스로)(?:를|을)?\s?(?:다스리|추스르)(?:는|기|지)?",
    "RESOURCE": r"자원",
    "DEMAND": r"요구(?!되|하)(?:량|들)?",
}
BAD = re.compile(r"^\s*못(?:할|하)|위험|문제|어려움|곤란|혼란|취약|과부하|잃|상실|무너|붕괴|약해|약하|약한|약화|약할|낮|부족|모자|떨어|못 미|미치지 못|저하|제한|흔들|힘들|힘겨|감소|줄어|불안정|(?<![가-힣])적(?:은|다|어|고|을|으)|빈약|부담|손상|벅|버거|어(?:렵|려)|어려워|충동")
GOOD = re.compile(r"강하|강한|강해|높|뛰어|우수|양호|충분|넉넉|좋|풍부|안정|큰|크다|크고|커|잘 |원활|탄탄|튼튼|많|잘한|잘하|(?:기대|보통|평균)[^.]{0,8}(?:웃도|웃돌|웃돈|상회)")
LITTLE = re.compile(r"부족|모자|제한|빈약|한정|낮|약하|약한|(?<![가-힣])적(?:은|다|고|어|으|을|기|지)|못 미|미치지 못|밑돌|밑돈|밑도|떨어|충분하지|넉넉하지")
AS_SCORE = re.compile(r"^[^.]{0,14}(?:반영하|추정|나타내|지표|측정|가늠|점수|값)")          # '자원을 반영하는 값'은 자원의 많고 적음이 아니다
NOT_CLAIMED = re.compile(r"(?:다고|라고) (?:단정|확정|볼|말할)[^.]{0,6}(?:없|않|어(?:렵|려))|다는 것(?:은|과)[^.]{0,20}(?:다른 (?:이야기|문제)|별개|다르)")
SUBJECT = re.compile(r"^(?:이것|이는|그것)|(?<![가-힣])(?!가능성|위험|경향|어려움|문제|필요|근거|뜻|의미|힘|편|정도|수준|스트레스|상황|이러한|그러한)[가-힣]{2,}(?:은|는|이|가)\s")
SAME = re.compile(r"기대 (?:범위|수준)\s?(?:안|내|에 (?:있|들|속|해당))|비슷|유사|평균|다르지 않|차이가 없|(?:기대되는|기대할 수 있는|예상되는|보통|일반적인|통상적인)\s?(?:범위|수준|정도)(?!(?:인\s?[\d~\-]+)?(?:보다|[을를] (?:다소 |조금 |크게 )?(?:넘|웃|밑|상회|하회|초과)|에(?:는)?\s?(?:다소 |조금 )?(?:못|미치지|모자라)|에서 벗어))")
OVERRATED = re.compile(r"(?:실제|본래|있는 그대로)[^.]{0,8}보다[^.]{0,10}(?:높|좋|낫|나은|양호|강)[^.]{0,8}(?:비|보이|나타|평가|추정|드러|나올|산출)")
# 'A와 B는 별개이다'는 A와 B를 새로 주장하지 않지만, A와 B를 꾸민 말('약한 통제능력')은 이미 그렇다고 전제한다
SEPARATE = re.compile(r"(?P<a>.*)(?:과|와)\s(?P<b>[^.]*)(?:은|는)\s*(?:서로 )?(?:별개|다른 (?:문제|이야기))")
APART_CLAIM = re.compile(r"(?P<a>.*다)는 것은[^.]{0,20}(?<!사실)(?:과|와)\s*(?:서로 |전혀 )?(?:별개|다르|다른 (?:문제|이야기))")      # '낮다는 것은 사실과 다르다'는 부정이다
SCALE = re.compile(r"높낮이|크기|세기|강약|[은는인한된운난큰른할을]지(?:\s*여부)?\s*$")      # 높다는 뜻도 낮다는 뜻도 아닌 말. '강한지'
MODIFIER = re.compile(r"((?:\S+지\s+(?:않은|못한|않는)|\S*[가-힣](?<!의)))\s+(?:(?:수준|정도)의\s+)?(?:심리적\s*|내적\s*)?$")
HYPOTHETICAL = re.compile(r"(?:이라|하|다) ?(?:해도|하더라도)|더라도[ ,]*$|설령|설사")
PEOPLE = re.compile(r"(?:사람(?:들)?|남들?|타인|또래|대다수|일반인)(?:보다|에 비해)")      # 재평가가 아니라 다른 사람과 견준 말
KEEP = re.compile(r"유지|이어 가|지키|지켜|보탬|도움|방법|방식|수단")
BETTER = re.compile(r"(?:보다|에 비해|이상으로)[^.]{0,14}(?:나은|낫|높|양호|좋)|과소평가|낮게 (?:평가|추정|나온)|더 (?:나은|양호)|회복")
MANY = re.compile(r"많|높|크|큰|커|과도|과다|지나치|지나친|넘|웃돌|웃도|웃돈|상회|초과|벅차|벅찬|상당")
FEW = re.compile(r"(?<![가-힣])적(?:은|다|고|어|으|을|기|지)|낮|(?<![가-힣])작|부족|못 미|미치지 못|밑돌|밑돈|밑도|덜하")
JOSA = r"(?:은|는|이|가|도|을|를|에|의|에는|과|와|까지|만|만큼은|이라는|만으로|에서도)?"

CONDITIONS = {
    "NOW": r"최근|지금|현재|요즘|근래|이런 상태|이러한 상태|이때",
    "STRUCTURED": r"구조화|구조가|일상적|익숙|친숙|예측|정해진|명확|분명한|분명하|뚜렷|짜인|짜임새|정돈|정해져|틀이 (?:아주 |매우 |잘 )*잡|규칙|일상을",
    "COMPLEX": r"복잡|모호|낯선|익숙하지 않",
    "INTERPERSONAL": r"대인|사람들과|타인|관계에서|이러한 취약성|그럴 때",
    "EVENT": r"(?:상실|잃|이별|사별|헤어|죄책|후회|수치심|가책|자책|그런 일|그 일|이런 일|일이|일을|경험|사건|상황 때문|영향)[^.]*(?:면|경우|때(?!문)|따라)|(?:있었다면|확인되면|확인된다면|있었던 경우|맞다면)",
    "NOEVENT": r"(?:없|아니|않)[^.]{0,12}(?:면|경우|때(?!문))|오래된|오래전|뿌리|지속되어 온|이전부터",
    "AGE": r"성인|청소년|연령|나이|아동",
    "AVOIDABLE": r"(?:피하|피할|피해|회피|비켜|비껴|벗어)[^.]{0,12}(?:동안|때|면|여지|수 있는)", "HASTE_CASE": r"(?:급하|급히|성급|서둘|빨리|빠르|곧바로|바로|즉시|신속|곧 )[^.]*(?:면|경우|때)|(?:쪽|편|경우)이라면|그렇다면|후자라면|전자라면",
    "UNAVOIDABLE": r"(?:피하|피할|회피|비켜|벗어나|외면)[^.]*(?:어려|어(?:렵|려)|못|없|않)|피할 수 없",
    "THOUGHT": r"생각|사고|관념|판단", "AFFECT": r"감정|정서", "STATE": r"일시적|불안정",
    "COMPARE": r"넘|초과|비해|보다",
}
# 문장 전체를 뒤집는 말. '그렇게 볼 근거가 없다'
DENIAL = re.compile(r"(?:근거|증거|징후|단서|이유)(?:는|가|도|를)?[^.]{0,16}(?:없|않|아니|부족|찾기 어(?:렵|려))")
QUESTION = re.compile(r"[가-힣]지(?:는|를|도|와|까지|에 대해서는)?(?=\s|,|$)(?!\s*(?:않|못))")
REFERRED = re.compile(r"(?<![가-힣])(?:이런|이러한|그런|그러한|이|그) (?:정서적 |주관적 |심리적 )?$")
OPPOSED = {"HIGH": "NOT_HIGH", "LOW": "NOT_LOW"}


@dataclass
class Sentence:
    text: str                                       # 괄호 안의 수치를 뺀 문장
    raw: str
    states: set = field(default_factory=set)        # (주제, 상태)
    concepts: set = field(default_factory=set)
    denied: set = field(default_factory=set)        # 부정된 개념
    referred: set = field(default_factory=set)      # '이런 불편'처럼 앞에서 말한 것을 받기만 한 개념
    reversed: set = field(default_factory=set)      # 방향이 뒤집힌 개념
    premises: set = field(default_factory=set)      # (주제, 상태, 추론 부정). 주장하지 않고 전제만 한 상태
    withheld: bool = False


def normalize(text):
    text = unicodedata.normalize("NFKC", text).replace("\u2019", "'").replace("**", "")
    return re.sub(r"[ \t]+", " ", text)


def split_sentences(content):
    return [s.strip() for s in re.split(r"(?<=[.!?])\s+|\n+", normalize(content)) if s.strip()]


def clauses(text):
    parts = SPLIT.split(text)
    return [(parts[i] + (parts[i + 1] if i + 1 < len(parts) else "")).strip() for i in range(0, len(parts), 2) if parts[i].strip()]


def _signed(segment, topic):
    """주제 뒤에 오는 말로 상태를 정한다. 정하지 못하면 None."""
    if re.search(r"(?:높|강|많|크)[^.]{0,8}(?:거나|고|도)\s?[^.]{0,4}(?:낮|약|적|작)[^.]{0,14}(?:뜻|의미|아니|않)", segment):
        return None                                                   # 높다는 뜻도 낮다는 뜻도 아니다
    if re.search(r"(?:낮|약|부족|모자)[^.]{0,10}(?:거나|고|도)[^.]{0,10}(?:높|강|양호|뛰어|충분)[^.]{0,24}(?:뜻|의미|아니|않|안 )", segment):
        return None
    if re.match(r"\s*(?:지표|점수|값)", segment) and re.search(r"신뢰|믿|타당", segment):
        return None                                                   # 능력이 아니라 지표를 말한다
    if re.search(r"(?:보통|기대되는|예상되는) (?:범위|수준)(?:도|가|는|은|이)[^.]{0,8}(?:낮|달라|다르|높)", segment):
        return None                                                   # 기준이 바뀐다는 말이다
    if topic == "RESOURCE" and re.match(r"[^.]{0,3}(?:부족|결핍|모자람)(?:이라기)?보다", segment):
        return "NOT_LOW"
    if topic == "CONTROL" and OVERRATED.search(segment):
        return "NOT_HIGH"
    better = BETTER.search(segment)
    if topic == "CONTROL" and better and not BAD.search(segment[:better.start()]) and not re.match(r"\s*못", segment) and not re.search(r"보기는|않", segment):
        return "HIGH" if PEOPLE.search(segment[:better.end()]) else "BETTER"
    if SAME.search(segment) and not re.search(r"(?:범위|수준|정도)보다", segment):
        return "AVERAGE"
    if topic == "DEMAND":
        good, bad = MANY.search(segment), FEW.search(segment)
    else:
        good, bad = GOOD.search(segment), (LITTLE if topic == "RESOURCE" else BAD).search(segment)
        if topic == "RESOURCE" and re.search(r"충분|넉넉", segment) and good and not NEG.search(segment[good.end():]):
            return "NOT_LOW"
    if topic == "CONTROL" and bad and re.search(r"위험|문제|어려움|곤란|혼란|취약|과부하|상실|저하|부담|충동", bad.group()):
        rest = segment[bad.end():]
        low = re.search(r"(?<![가-힣])적(?!으로)|낮|줄|드물", re.sub(r"(?:보기|말하기)[^.]*", "", rest))
        return "NOT_LOW" if NEG.search(rest) or low else "LOW"
    first = min((m for m in (good, bad) if m), key=lambda m: m.start(), default=None)
    if first is None:
        return None
    denied = NEG.search(segment[first.start():])
    if first is not good:                                             # '미치지 못한다'의 '못'을 부정으로 두 번 세지 않는다
        denied = NEG.search(segment[first.end():])
        if denied and topic != "CONTROL" and denied.start() > 9:      # '요구가 적어 감당할 것이 없었다'의 '없'은 요구를 부정하지 않는다
            denied = None
    if first is good:
        return "NOT_HIGH" if denied else "HIGH"
    return "NOT_LOW" if denied else "LOW"


def _premises(clause):
    """'A와 B는 별개이다'에서 A와 B가 각각 전제하는 (주제, 상태, 추론 부정). '별개의 문제'의 '문제'나 상대편의 말은 읽지 않는다.
    추론 부정: '통제가 어려운 것과 자원이 부족한 것은 별개이다'의 B. A에서 B를 끌어낼 수 없다는 말이라 B가 사실이라는 뜻이 아닐 수 있다."""
    found, m = set(), SEPARATE.search(clause) or APART_CLAIM.search(clause)
    for side, part in m.groupdict().items() if m else ():
        if SCALE.search(part):
            continue
        for topic, pattern in TOPICS.items():
            states = {k for t, k, _ in _states(part, False)[1] if t == topic}
            for t in re.finditer(pattern, part):                      # '우수한 통제능력'처럼 바로 앞에서 꾸민 말
                if not states and (word := MODIFIER.search(part[:t.start()])) and (state := _signed(word[1], topic)):
                    states.add(state)
            first = re.search(pattern, part)
            told = {k for t, k, _ in _states(part[first.start():], False)[1] if t == topic} if side == "b" and first else set()
            found |= {(topic, k, k in told) for k in states}
    return found


def _states(text, withheld):
    found, carried = set(), None
    parts = clauses(text)
    denied_from = next((n for n, c in enumerate(parts) if DENIAL.search(c)), None)
    turn = max((n + 1 for n, c in enumerate(parts) if denied_from is not None and n < denied_from
                and re.search(r"(?:지만|으나|는데|은데),?$", c)), default=0)
    for n, clause in enumerate(parts):
        hits = []
        for topic, pattern in TOPICS.items():
            for m in re.finditer(rf"(?:{pattern}){JOSA}", clause):
                compared = re.match(r"\s?(?:보다|에 비해|에 비하면|에 견주)", clause[m.end():])
                hits.append((m.start(), m.end(), topic, bool(compared)))
        hits.sort()
        usable = [h for h in hits if not h[3]]
        if NOT_CLAIMED.search(clause) or SEPARATE.search(clause) or HYPOTHETICAL.search(clause):       # '적은 편이라 해도'는 적다는 말이 아니다
            continue
        if not usable and carried and SUBJECT.search(clause):         # 주어가 바뀌었다
            carried = None
        if not usable and carried:                                    # 주어가 앞 절에 있다
            usable = [(0, 0, carried, False)]
        for i, (start, end, topic, _) in enumerate(usable):
            stop = usable[i + 1][0] if i + 1 < len(usable) else len(clause)
            before = clause[max(0, start - 9, usable[i - 1][1] if i else 0):start]
            segment = clause[end:stop]
            if topic == "DEMAND" and re.fullmatch(r"\s*적은 경우(?:에는)?[,]?", segment):
                continue
            adnominal = re.search(r"(?:충분한|강한|높은|낮은|약한|부족한|제한된|적은|많은|과도한|지나친|풍부한|넘는|넘어서는|양호한|뛰어난|비슷한|유사한|나은)\s*(?:(?:수준|정도)의\s*)?(?:심리적\s*|내적\s*)?$", before)
            if topic == "CONTROL" and not segment.strip() and i + 1 < len(usable) and not adnominal:
                continue
            state = None
            if adnominal and not re.search(r"높은\s*$|큰\s*$", adnominal.group()) or adnominal and topic != "CONTROL":
                state = _signed(adnominal.group() + (segment if NEG.search(segment) and topic == "CONTROL" else ""), topic)
            state = state or _signed(segment, topic)
            if state is None and i + 1 < len(usable) and re.search(r"(?:과|와)$|(?:이나|및)\s*$", clause[start:end] + segment.rstrip()):
                state = _signed(clause[usable[i + 1][1]:], topic)               # '자원과 요구가 모두 낮다'
            if topic == "RESOURCE" and AS_SCORE.search(segment):
                state = None
            following = parts[n + 1] if n + 1 < len(parts) else ""
            here = clause if state or any(re.search(p, following) for p in TOPICS.values()) else clause + " " + following
            if withheld and WITHHOLD.search(here) and (state is None or QUESTION.search(segment) or WITHHOLD.search(segment)):
                asks_low = topic == "DEMAND" and re.search(r"적은지|낮은지|못 미치는지", text)
                refuses = topic == "CONTROL" and re.search(r"(?:충분|높|강|양호)[^.]{0,20}(?:보기|단정하기|여기기|받아들이기)", clause)
                state = "WITHHELD_LOW" if asks_low else "NOT_HIGH" if refuses else "WITHHELD"
            if state is None and topic == "CONTROL" and KEEP.search(segment) and not re.search(r"(?:해석|설명|이해|판단)[^.]{0,8}유지", segment):
                state = "KEEP"
            if denied_from is not None and turn <= n <= denied_from:
                state = OPPOSED.get(state, state)
            if state:
                found.add((topic, state, n))
            carried = topic
    if re.search(r"스트레스(?:에|에는| 상황에)\s?(?:매우 |상당히 |쉽게 )?(?:취약|약하)|스트레스[^.]{0,16}(?:쉽게|크게) (?:무너|흔들|혼란)", text):
        found.add(("CONTROL", "LOW", 0))
    if re.search(r"스트레스[^.]{0,10}(?:잘|거뜬히|무난히|쉽게) (?:견디|견뎌|이겨|버티|다루|다룬|대처)", text) and not NEG.search(text):
        found.add(("CONTROL", "HIGH", 0))
    return parts, found


# 이름: (한 문장에 모두 있어야 하는 낱말 묶음들, 부정되어도 되는지)
FEEL, THINK = r"감정|정서|느낌|기분|마음", r"생각|사고|인지|관념"
AVOIDING = r"단순|무시|부인|외면|피하|피할|회피|비켜|건너뛰|지나쳐|축소"
CONCEPTS = {
    "AVOID_SIMPLIFY": ([r"복잡|모호|애매|뒤얽", r"단순|무시|부인|외면|축소|간단"], False),
    "AVOID_KEEPS": ([AVOIDING, r"통제|조절|압도|휩쓸|버거", r"유지|줄|보탬|도움|방법|방식|덜|지키|지켜|막|수단|낮추|낮아|기여"], True),
    "AVOID_FAILS": ([r"(?:피하|피할|회피|비켜|벗어|외면|단순화)[^.]{0,24}(?:어려|어(?:렵|려)|없|못|않)", r"넘|벅|압도|과도|감당|초과|부담|범위 밖|위험|버거|지나친"], True),
    "STYLE_NOT_DEFENSE": ([r"방어|몸을 사|경계|검사[^.]{0,10}(?:동안|상황|장면|중)", r"평소|평상시|늘|해 오던|일상|습관|특성|지속|오래|양식|굳어|자리 잡|고유", r"보다|아니|않"], True),
    "DEFENSE": ([r"방어|검사[^.]{0,14}(?:임하|태도)|검사[^.]{0,30}(?:조심|경계|몸을 사)"], True),
    "STYLE_UNDECIDED": ([r"방어|어느 (?:쪽|편)|양식|방식|둘", r"가리|가릴|가려|구별|구분|정하|판단|단정|알 수|분명|결론"], True),
    "NEED_HASTE": ([r"욕구", r"성급|곧바로|곧장|바로|빨리|빠르|서둘|서두|급히|급하|신속|즉시|지체|미루지|참지"], True),
    "NEED_UNUSUAL": ([r"욕구", r"사람(?:들)?과(?:는)? 다르|사람(?:들)?과(?:는)? 다른|남(?:들)?과(?:는)? 다르|남(?:들)?과(?:는)? 다른|일반적이지|통상적이지|일상적(?:인 방식)?[^.]{0,8}(?:않|다르|다른|벗어)|남다|독특|색다|보통[^.]{0,10}(?:다르|다른|달라)|다른 사람[^.]{0,6}(?:다르|다른|달라)|대부분[^.]{0,8}(?:다르|다른|달라)|흔하지|흔치|평범하지|비전형|전형적이지|일반적인 (?:방식|양상)[^.]{0,6}(?:다르|다른|달라|않|벗어)"], True),
    "NEED_KEEPS": ([r"욕구|해소|충족|후자라면|전자라면|(?:급하|급히|성급|서둘러|빨리)[^.]{0,8}(?:풀|푸|채우|쪽|편)", r"통제|조절|평정", r"유지|보탬|도움|지키|지켜|기여|돕|방식|방법|작용|이어 가"], True),
    "SCATTERED": ([THINK + r"|주의", r"분산|흩어|산만|이리저리|갈피|끊기|예측하기 어려|흐트러|어수선|종잡|짐작하기 어려|튈지|여러 갈래"], False),
    "UNMET_NEED": ([r"욕구|요구|바람", r"(?:충족|채워|해소|만족)(?:되|지|하)?[^.]{0,4}(?:않|못)|미충족|채우지 못|(?:않은|못한) (?:욕구|요구|바람)"], True),
    "ATTENTION_DROP": ([r"집중|주의", r"떨어|방해|흐트|저하|어(?:렵|려)|어려|약해|손상|흐려|영향|곤란|힘들|낮추|낮아|걸림돌"], True),
    "INHIBIT_AFFECT": ([FEEL + "|표현", r"안으로|안에|담아|억누|억제|내재화|내면|삼키|삭이|눌러|누르|참는|참아|쌓|묻어|(?:표현|드러내|내보이|꺼내)[^.]{0,3}지 (?:못|않)|속으로|감추"], True),
    "CONSTRICTED": ([FEEL, r"억제|차단|억누|막|누르", r"에너지|힘을|애쓰|노력|기운"], False),
    "ANXIOUS": ([r"불안|슬픔|긴장|걱정|신체|몸|불편"], True),
    "NEG_SELF": ([r"자신|자기|스스로|자아", r"부정적|단점|결점|부족한|모자란|못난|흠|비판|비하|약점|좋지 않은|탐탁|못마땅|마음에 들지 않"], False),
    "DEPRIVED": ([r"정서|애정|친밀|관계|마음", r"결핍|허기|박탈|외로|고독|목마|채워지지|갈증|허전"], False),
    "CLOSENESS": ([r"가까|친밀|애정|유대|정서적", r"욕구|바라|원하|갈망|바람|그리"], True),
    "LOSS": ([r"(?<!통제 )(?<!통제력 )(?<!통제력의 )(?<!통제의 )(?<!통제력을 )(?<!통제를 )(?<!통제감을 )상실|(?<!력을 )(?<!력 )(?<!감을 )(?<!통제를 )잃|이별|사별|헤어|떠나보"], True),
    "GUILT": ([r"죄책|후회|수치심|수치스|가책|자책|뉘우"], True),
    "LOSS_STRESS": ([r"스트레스|부담|어려움", r"관련|비롯|때문|영향|연관|이어|기인"], True),
    "ASK_HISTORY": ([r"생활사|최근|면담|경험|사건|개인력|다른 (?:영역|자료|검사)", r"확인|살펴|살피|물어|알아|검토|탐색|파악|참고"], True),
    "RECENT_STRESS": ([r"최근|현재|요즘|지금|근래", r"스트레스|부담|압박", r"겹|더해|더하|가중|늘|받|생기|보태|얹|경험|낮|떨어|방해|흔들|높|겪|커|작용|더 "], True),
    "BELOW_USUAL": ([r"평소|원래|본래|여느 때", r"(?:보다|만큼|만|에 비해)[^.]{0,20}(?:낮|떨어|못|약|줄|덜|저하)"], True),
    "DISRUPTED": ([r"생각|사고|행동|일상|생활|기능", r"방해|지장|흐트|흔들|무너|와해|저해|어지럽|혼란|영향"], True),
    "STRESS_MILD": ([r"가볍|가벼|경미|크지 않|중간|심하지 않|심각하지 않|약한 편|보통 정도|크다고 보기"], True),
    "ON_BURDEN": ([r"이미|본래|원래|평소|만성|지속|기존|안고 있|오래|지고 있", r"부담|짐|요구|과부하|스트레스|자극|상태", r"겹|더해|더하|위에|얹|가중|보태|쌓|포개"], True),
    "SPREAD_BOTH": ([THINK, FEEL, r"양쪽|모두|둘 다|함께|걸쳐|다 |퍼|확산|두 |고루|어느 한|아울러|뿐 아니라|뿐만|에도"], True),
    "ON_THOUGHT": ([THINK + "|주의", r"(?:감정|정서)[^.]{0,10}(?:보다|에 비해)|(?:사고|생각)[^.]{0,20}(?:더|주로|두드러|크게)"], True),
    "ON_FEELING": ([FEEL, r"(?:생각|사고|인지)[^.]{0,10}(?:보다|에 비해)|(?:감정|정서)[^.]{0,20}(?:더|주로|두드러|크게)"], True),
    "HELPLESS": ([r"무력|무기력|속수무책|어찌할"], False),
    "IMPULSIVE": ([r"충동|(?:심사숙고|신중|숙고|(?:충분히|깊이|곰곰이|차분히|미리|잘) (?:생각|따져|고려|검토|살피))[^.]{0,8}(?:않|못|없|전에)|앞뒤|성급|생각하기 전|생각보다 (?:먼저|앞)|섣불리|즉흥|서둘러", r"결정|행동|생각|판단|쉽|쉬|경향|취약|높|나타|드러"], False),
    "NO_IMPULSE": ([r"충동|통제(?:력|감|능력)?을? ?(?:잃|상실|놓)", r"근거|증거|않|없|아니"], True),
    "IMPULSE_AFFECT": ([r"충동|조절|통제", FEEL, r"표현|드러|터|나타|내비|분출|표출"], True),
    "THOUGHT_CONTROL": ([THINK + "|판단", r"조절|통제|정리|다스", r"약|어려|손상|떨어|저하|흐려|흔들|힘들|못"], True),
    "COPING_WEAK": ([r"대처|대응|해결|다루|감당|문제", r"취약|약하|약한|서툴|어려|부족|버거|힘겨|떨어"], False),
    "INTERPERSONAL": ([r"대인|사람들과|다른 사람(?:과|들과)|타인|인간관계"], True),
    "IMMATURE": ([r"성숙|미숙|여물|영글|무르익", r"미치지|여지|덜|낮|못|미숙|미성숙|부족|않|다소"], True),
    "FACE_VALUE": ([r"그대로|액면|곧바로|곧 |만으로|만 보|만 놓고|단순히|보이지만|보이나|처럼 보|드러나지 않|나타나지 않", r"어(?:렵|려)|않|없|아니|못|지만|으나|의문"], True),
    "SCORE_UNRELIABLE": ([r"Adj D|EA|점수|지표|수치|값|결과", r"(?:신뢰|믿|타당|유효|정확)[^.]{0,16}(?:어(?:렵|려)|않|없|못|제한|떨어|낮|의문|한계)|(?:반영|나타내|드러내|비추|보여 주|보여주)[^.]{0,6}(?:못|않|아닐)|조심|주의해|신중|제한적|높게 (?:나|평가|추정)|과대|적기 때문|적은 (?:탓|데|까닭)|적어서|높다는 근거|의문"], True),
    "EXCEEDS": ([r"넘|초과|비해|견주|비하면|못 따라|요구[^.]{0,12}지나치"], True),
    "DISTRESS": ([r"불편|괴로|고통|힘들어(?:하|한|함)|마음[^.]{0,6}힘들|심적 부담|편치 않|편하지 않|힘겨움|심란"], False),
    "DISTRESS_NOT_CONTROL": ([r"불편|괴로|고통", r"통제|조절", r"아니|않|별개|나누|나눠|구분|구별|따로|없"], True),
    "RICH_NOT_ADAPT": ([r"자원|내성|가진 (?:것|힘)", r"적응|효율|쓰|활용|사용", r"아니|않|별개|다르|다른|보장|없"], True),
    "TOLERANT_NOT_ADAPT": ([r"내성|견디|통제|스트레스", r"적응", r"아니|않|별개|다르|다른|보장|없"], True),
    "NO_EFFECT": ([r"영향|방해|지장", r"않|없|아니"], True),
    "FLOODED": ([FEEL, r"압도|휩싸|휩쓸|넘쳐|파묻|잠겨|홍수"], False),
    "OVERLOAD": ([r"과부하|자극[^.]{0,10}(?:많|과도|지나|넘)|(?:많|과도|지나|넘)[^.]{0,8}(?:자극|부담|요구)|부담[^.]{0,8}(?:많|크|큰|지속|쌓)"], False),
    "DIFFICULTY": ([r"어려움|취약성|문제|곤란|조절"], True),
    "RISK": ([r"위험|취약", r"높|크|큰|있"], True),
    "STRUCTURED": ([CONDITIONS["STRUCTURED"]], True),
    "STRUCTURED_OK": ([CONDITIONS["STRUCTURED"], r"유지|기능|나타나지|드러나지|줄어|적|잘 |수행|해낼|해내|없|덜|안정|무난|제대로|효율|능률|꾸려|꾸리|이어 가|이어 갈|눈에 띄지|제 몫"], True),
    "NOW_OR_USUAL": ([r"평소|최근|지금|현재|요즘|이런 상태|이러한 상태|이때"], True),
    "AGE": ([r"연령|나이|성인|청소년"], True),
}

# 계획에 없는데 나오면 새 소견으로 보는 개념(낱말이 뚜렷해 오인이 적은 것만)
NEW_FINDINGS = {"AVOID_SIMPLIFY": "복잡함을 피하는 경향", "SCATTERED": "생각의 분산", "NEG_SELF": "부정적인 자기 인식", "DEPRIVED": "정서적 결핍",
                "FLOODED": "감정의 압도", "HELPLESS": "무력감", "IMPULSIVE": "충동성", "IMMATURE": "성숙도", "LOSS": "상실", "GUILT": "죄책감",
                "INHIBIT_AFFECT": "감정의 내재화", "DISTRESS": "정서적 불편감", "NEED_HASTE": "욕구의 성급한 해소"}
# 새 소견이라고 하려면 낱말이 서로 가까워야 한다. '약점이 ~, 자신을 조절하는'은 자기비하가 아니다
STRICT = {"NEG_SELF": r"(?:자신|자기|스스로|자아)(?:의|을|를|에 대해|에 대한|에게)?[^.,]{0,10}(?:부정적|단점|결점|부족한|모자란|못난|흠|비판|비하|약점|좋지 않은|탐탁|못마땅|마음에 들지 않)"}
SAME_AS = {"SCATTERED": {"DISRUPTED", "ATTENTION_DROP"}, "IMPULSIVE": {"NEED_HASTE"}}       # 계획에 있는 말과 겹치는 표현
# 소견의 방향을 뒤집은 말
CONTRARY = {
    "STYLE_NOT_DEFENSE": r"(?:평소|평상시|늘)[^.]{0,14}보다[^.]{0,24}(?:방어|경계)",
    "AVOID_KEEPS": r"(?:압도|휩쓸|버거)[^.]{0,14}(?:높이|높여|높일|키우|키워|커지|늘리|늘어)|(?:유지|지키)[^.]{0,3}기[^.]{0,4}(?:어(?:렵|려)|힘들)|(?:통제|조절)[^.]{0,14}(?:방해|해치|약화|떨어뜨)",
    "NEED_KEEPS": r"(?:유지|지키)[^.]{0,3}기[^.]{0,4}(?:어(?:렵|려)|힘들)|(?:통제|조절)[^.]{0,16}(?:방해|해치|약화|떨어뜨|걸림돌)",
    "NEG_SELF": r"(?:드물|적은 편|거의 (?:없|하지 않))", "INHIBIT_AFFECT": r"(?:거리낌 없이|그대로|자유롭게) (?:드러|표현|내보)",
}
ASKED = {"DISTRESS": "불편|괴로", "NEG_SELF": "부정적|단점|비판|검열", "INHIBIT_AFFECT": "감정|정서", "SCATTERED": "흩|산만|분산", "DEPRIVED": "결핍|박탈", "AVOID_SIMPLIFY": "회피|단순|피하", "IMPULSIVE": "충동"}
KOREAN = {"CONTROL": "통제능력", "RESOURCE": "심리적 자원", "DEMAND": "내적 요구", "STYLE": "평소 양식인지 방어인지", "HISTORY": "생활사", "NEED": "욕구",
          "HIGH": "높음 또는 많음", "LOW": "낮음 또는 어려움이 있음", "NOT_HIGH": "높지 않음", "NOT_LOW": "낮지 않음 또는 문제가 없음", "AVERAGE": "보통 수준", "BETTER": "본래 더 나음", "KEEP": "유지에 도움"}
OUTSIDE = re.compile(r"우울|자살|자해|자기파괴|조현|양극성|공황|강박|트라우마|외상|학대|어린 시절|유년|성장 과정|부모|배우자|이혼|직장|학교|실직|업무|(?<![가-힣])과로|피로|갈등|약물|장애(?:로|가|를) (?:진단|의심|시사)|(?:불안|성격|적응|기분|스트레스) ?장애"
    r"|지능|인지 ?기능|지적 ?능력|(?<!자기)의존(?:적|성|하)|공격(?:적|성)|적대|반항|내향|외향|고집|자존심|창의|가족|입원|치료(?:가|를) (?:필요|권)|사고를 당"
    r"|(?:과거|예전|이전|전)에[^.,]{0,30}(?:적|경험|이력|전력)이 있(?:다|었)")
LINKS = {
    "cause": r"때문|인해|비롯|므로|까닭|원인|따라서|탓|기인|라기보다|기보다|덕분|결과|그래서|어서|아서|에서 (?:온|나온)|바탕|이유|근거로|면",
    "contrast": r"지만|으나|는데|은데|비해|반면|다만|그러나|하지만|불구|라도|더라도|라기보다|기보다|한편|반대로|그렇지만|오히려|아니라|이나|요구(?:량)?에도(?=[ ,])",
    "support": r"뒷받침|지지|덕분|바탕|부합|일치|므로|때문|맞물|이어지|이어져|덕에|힘입|토대|힘을 실|근거|만큼|따라|지탱|받쳐|이러한 자원|이런 자원|자원(?:도| 역시)|그만큼|또한|함께|아울러",
    "add": r"겹|더해|위에|얹|이미|보태",
}
CAUSAL = re.compile(r"때문에|때문이|때문인|(?:으로|로) 인해|(?:으로|로) 인한|비롯|원인|탓|초래|일으키|유발|기인|(?:한|은|된|인) 결과(?:로|,| )(?!라기)|까닭")
CAUSE_WORDS = {
    "CONTROL": r"통제|조절|내성|견디는|취약성|(?:이러한|이런|그런) 어(?:렵|려)움", "RESOURCE": r"자원", "DEMAND": r"요구|과부하|자극", "FLOOD": r"압도", "STRESS": r"스트레스|부담",
    "NEED": r"(?<!친밀한 )욕구", "AVOID": r"회피|단순|피하|피할|비켜|외면|무시", "AFFECT": r"감정|정서를|정서가", "DISTRESS": r"불편|불안|슬픔|긴장|걱정|신체",
    "SELF": r"자기비하|부정적인? (?:면|측면)|자기 자신|스스로를|단점|결점|자기 검열", "DEPRIVED": r"결핍|박탈|외로", "EVENT": r"상실|죄책|후회|(?<!력을 )잃|그 일|그런 일|이런 일|최근의 일|이별",
    "THOUGHT": r"생각|사고|집중|주의력", "IMPULSE": r"충동|성급한 결정", "COPING": r"대처|대응", "IMMATURE": r"성숙", "ADAPT": r"적응",
}
RELATION_TALK = re.compile(r"(?<!대인)(?<!인간)(?<!가까운 )관계(?:를|가|로|에 있|에 대해|성)|종합(?:하|적)|상호|연관|(?:함께|같이) (?:고려|검토)|고려하면|고려할 때|관련(?:이|성이) 있")
DISCLAIM = re.compile(r"(?:뜻|의미)(?:하|은|는|이|으로)?[^.]{0,8}(?:아니|않)")            # '~라는 뜻은 아니다'는 그 반대를 주장한 것이 아니다
STATED = re.compile(r"(?:고 있|하|된|되었|했|였|난|났)다\.?$")
VACUOUS = re.compile(r"(?:서로|밀접하게|깊이|긴밀하게) (?:밀접하게 )?(?:관련|연관|연결)(?:되어|돼) 있(?:다|는 것)|(?:관계|관련성|상호작용|연관)[^.]{0,14}(?:속에서|고려|종합|바탕으로)[^.]{0,14}(?:살펴|이해|검토|파악|해석)[^.]{0,8}(?:수 있|필요|한다|된다|것이다)|(?:함께|같이|종합하여|종합해) (?:놓고 )?(?:보았|살펴보았|고려하였|고려했|검토하였|검토했|해석하였|해석했)")
CLOSURE = {"HIGH": {"HIGH", "NOT_LOW"}, "LOW": {"LOW", "NOT_HIGH"}, "AVERAGE": {"AVERAGE", "NOT_LOW", "NOT_HIGH"},
           "BETTER": {"BETTER", "HIGH", "AVERAGE", "NOT_LOW"}, "NOT_LOW": {"NOT_LOW", "AVERAGE"}, "NOT_HIGH": {"NOT_HIGH"},
           "KEEP": {"KEEP", "NOT_LOW"}, "WITHHELD": {"WITHHELD", "WITHHELD_LOW"}, "WITHHELD_LOW": {"WITHHELD_LOW"}}


EVENT_OPEN = re.compile(r"관련성|확인|미확인|여부|는지|은지|인지|살펴|검토|가능성|수 있|별개|구별|구분")
CLOSENESS_CAUSE = re.compile(r"박탈감(?:은|이)\s*(?:큰\s+)?친밀(?:한)?\s*욕구에서\s*비롯")
RELATION_IF = re.compile(r"관련성(?:이|을|은)?\s*(?:생활사에서\s*)?(?:뒷받침|지지|확인)(?:된다면|되면|되는 경우|될 때|될 경우|한다면|하면)")


def _referenced_event(text, previous, immediate):
    if not RELATION_IF.search(text):
        return None
    if re.search(r"상실|죄책|다른 관련성", text):
        return None
    if not re.search(r"(?:두 소견의|그|이|해당) 관련성", text):
        if (not immediate or not re.match(r"생활사 검토에서 관련성", text)
                or not re.fullmatch(r"최근(?:의)? 상실과 T의 관련성은 (?:아직 )?확인되지 않았다[.]?", previous.text)):
            return None
    events = {key for key in ("LOSS", "GUILT") if re.search(CONCEPTS[key][0][0], previous.text)}
    if len(events) == 1 and "관련성" in previous.text:
        return next(iter(events))


def read(content):
    sentences = []
    for raw in split_sentences(content):
        text = re.sub(r"\s*\([^()]*\d[^()]*\)", "", raw)
        s = Sentence(text, raw, withheld=bool(WITHHOLD.search(text)))
        s.parts, s.states = _states(text, s.withheld)
        s.premises = set().union(*map(_premises, s.parts))
        for name, (groups, negatable) in CONCEPTS.items():
            matches = [re.search(g, text) for g in groups]
            if all(matches):
                tail = text[max(m.end() for m in matches):]
                near = clauses(tail)[0] if clauses(tail) else ""
                if not negatable and not (name == "DEPRIVED" and CLOSENESS_CAUSE.search(text) and NOT_CLAIMED.search(tail)) and (DENIAL.search(tail) or re.match(r"[^.]{0,22}?(?:(?<!의미하)(?<!뜻하)지(?:는|도)? ?않|근거(?:는|가)?[^.]{0,8}없|(?:모습|경향|징후)(?:은|이|도)? [^.]{0,8}(?:없|않)|(?:보기|단정하기)(?:는)? 어(?:렵|려))", near)):
                    s.denied.add(name)
                else:
                    s.concepts.add(name)
                    if len(groups) == 1 and all(REFERRED.search(text[:m.start()]) for m in re.finditer(groups[0], text)):
                        s.referred.add(name)
        for name in s.concepts & set(CONTRARY):
            if re.search(CONTRARY[name], text) and not (name == "AVOID_KEEPS" and "AVOID_FAILS" in s.concepts):
                s.reversed.add(name)
        s.concepts -= s.reversed
        if re.search(r"(?:구조화|일상|짜임새|익숙)[^.]{0,20}(?:아니|벗어)", text) and re.search(r"어(?:렵|려)|힘들|충동|못", text) and not re.search(r"거의|유지", text):
            s.concepts.discard("STRUCTURED_OK")                       # 구조화된 상황을 '벗어났을 때'의 이야기이다
        previous = sentences[-1] if sentences else None
        if len(sentences) >= 2 and not re.search(r"관련|상실|죄책|박탈|재평가|가설|소견|반응", previous.text) and not previous.states and not previous.concepts:
            previous = sentences[-2]
        if previous and (event := _referenced_event(text, previous, previous is sentences[-1])):
            s.concepts.add(event)
        sentences.append(s)
    return sentences


# ── 견주기 ──────────────────────────────────────────────

def _condition(name, sentences, i):
    """조건이 그 문장에 있는지 본다. '이런 경우'처럼 앞 문장을 받는 말로 시작하면 앞 문장도 본다."""
    wanted, start = not name.startswith("!"), i
    text = sentences[i].text
    if name.lstrip("!") == "EVENT" and "관련성" in text:
        if RELATION_IF.search(text):
            explicit = bool({"LOSS", "GUILT"} & sentences[i].concepts)
            return explicit == wanted
        if re.search(r"관련성[^.,]{0,15}(?:미확인|확인되지|낮|지지되지|뒷받침되지)", text):
            return not wanted
        if re.search(r"(?:두 소견의|그|이|해당) 관련성", text):
            return not wanted
    while i and re.match(r"(?:또한 |그리고 |아울러 )?(?:이|그|이런|그런|이러한|그러한|이럴|그럴|이때|후자|전자|이 경우|반대로|만약|또는|아니면|그렇지|따라서|다만)", sentences[i].text):
        i -= 1
        text = sentences[i].text + " " + text
    if start + 1 < len(sentences) and re.search(r"때문이다\.?$", sentences[start + 1].text):    # 까닭을 다음 문장에서 밝혔다
        text += " " + sentences[start + 1].text
    return bool(re.search(CONDITIONS[name.lstrip("!")], text)) == wanted


def _has(target, sentence):
    if ":" in target:
        topic, state = target.split(":")
        return any(t == topic and k in CLOSURE.get(state, {state}) for t, k, _ in sentence.states)
    if target == "BETTER":
        return any(k == "BETTER" for _, k, _ in sentence.states) or bool(BETTER.search(sentence.text))
    return target in sentence.concepts


def _windows(sentences, span):
    size = min(span, len(sentences))
    return [range(i, i + size) for i in range(len(sentences) - size + 1)] if size else []


def locate(item, sentences):
    """항목의 뜻을 모두 말한 문장들. 없으면 None과 가장 많이 맞은 정도를 돌려준다."""
    if item["kind"] == "finding":                    # 소견은 받는 말이 아니라 직접 말해야 한다
        sentences = [replace(s, concepts=s.concepts - s.referred) for s in sentences]
    best, missing = None, item["say"]
    for window in sorted(_windows(sentences, item.get("span", 1)), key=lambda w: w[0]):
        lacking = [g for g in item["say"] if not any(_has(t, sentences[i]) for t in g for i in window)]
        if item.get("ordered") and not lacking:       # 앞 내용보다 먼저 나온 말은 다른 이야기이다
            first = min(i for i in window if any(_has(t, sentences[i]) for t in item["say"][0]))
            lacking = [g for g in item["say"][1:] if not any(_has(t, sentences[i]) for t in g for i in window if i >= first)]
        if len(lacking) < len(missing) or best is None:
            best, missing = window, lacking
        if not lacking:
            text = " ".join(sentences[i].text for i in window)
            links = item.get("link")
            if links and not any(re.search(LINKS[k], text) for k in links.split("|")):
                missing = ["link"]
                continue
            return [i for i in window if any(_has(t, sentences[i]) for g in item["say"] for t in g)], []
    if item["id"] == "DEPRIVED_TWO_WAYS" and item.get("span") == 3 and len(sentences) >= 4:
        for window in _windows(sentences, 4):
            first, *middle, last = window
            if ("LOSS" in sentences[first].concepts and RELATION_IF.search(sentences[first].text)
                    and "CLOSENESS" in sentences[last].concepts and _condition("NOEVENT", sentences, last)
                    and any("재평가" in sentences[j].text for j in middle)
                    and not any({"GUILT", "LOSS"} & sentences[j].concepts for j in middle)):
                return [first, last], []
    return None, missing


def _level(text):
    if ABSOLUTE.search(NOT_ABSOLUTE.sub("", text)):
        return 5
    if STRONG.search(text):
        return 3
    return 2 if HEDGE.search(text) else 4


# 상실의 유무만 묻는 말. 나쁜 말을 골라내지 않고, 물음 전체가 아래 틀로 다 읽힐 때만 '가족'을 허용한다.
# 틀에 없는 말('누구, 언제, 애도, 극복, 냉담한')이 끼면 읽히지 않아 그대로 막힌다
_KIN = r"(?:(?:가까운|소중한|친밀한|친한|다른) (?:사람|이|분|지인|가족|관계)|친척|친구|연인|지인)(?:들)?"
_AND = r"(?:이나|나|과|와|,| 또는| 혹은| 및)\s?"
_WHEN = r"(?:(?:최근|근래|얼마 전|지난 [가-힣]{1,3})(?:에)?|실제로|혹시)\s"
_LOSS = r"(?:이별|사별|상실|죽음|사망|헤어짐|결별|(?:관계(?:의)? )?단절)"
_LOST = r"(?:(?:사별|이별)(?:한|하는|했던)|헤어(?:진|지는|졌던)|잃(?:은|는|었던)|떠나보(?:낸|내는|냈던)|여읜|떨어(?:지게|져 지내게) 된)"
_DID = r"(?:(?:사별|이별)(?:했|하였)|헤어졌|잃었|떠나보냈|여의었|떨어(?:지게|져 지내게) 되었)"
_IS = r"(?:(?:있|없)(?:었)?는지(?: 없(?:었)?는지)?|겪었는지|(?:경험|발생)(?:했|하였)는지|일어났는지|(?:있었다|겪었다)고 (?:단정할|볼|말할|판단할) (?:근거|수|자료)(?:는|가)? 없[가-힣]{0,4})"
_WITH = r"(?:과의|와의|의|과|와|을|를)"
_EVENT = rf"{_LOSS}(?:{_AND}(?:{_KIN}{_WITH} )?{_LOSS})*(?:(?:과)? 같은 (?:일|사건|경험)| 등의 (?:일|사건|경험)| (?:경험|사건))?"
LOSS_ASKED = re.compile(
    rf"(?<![가-힣])(?:(?:{_KIN}|(?:최근의 )?{_LOSS}){_AND})?(?:(?:가까운|소중한|친밀한) )?가족(?: ?구성원)?(?: (?:중|가운데) (?:누군가|한 사람))?(?:(?:,| 등| 같은| 또는| 혹은| 및|이나|과|와|을 포함한|을 포함해|을 포함하여|을 비롯한)\s?(?:등 )?{_KIN})*(?: 관계(?:에|의) 변화(?:가|를) (?:{_WHEN})*{_IS}|"
    rf"(?:{_WITH})?\s(?:{_WHEN})*(?:{_EVENT}(?:이|가|을|를|은|는|의)?(?: (?:{_WHEN})*{_IS}| ?(?:여부|유무))|(?:(?:{_DID}|(?:사별|이별)하|헤어지|잃|떠나보내)거나 (?:{_KIN}{_WITH} )?)?{_LOST} (?:일|적|경험|사건)(?:이|가|을|를|은|는|의)?(?: (?:{_WHEN})*{_IS}| ?(?:여부|유무))|{_DID}는지))")
# 가족을 꾸민 말('냉담한 가족'). 꾸미면 유무가 아니라 가족의 됨됨이를 말한 것이다
_MODIFIED = re.compile(r"(?<!혹은)(?<=[한운던된인진난린픈른은]) $|(?:없|있|하|되|주|받)는 $")
# 물음 밖의 나머지도 확인 절차를 말하는 낱말과 그 사례의 해석 계획에 나오는 낱말로만 되어 있어야 한다. 모르는 낱말이 있으면 근거 없는 말이 붙은 것으로 본다
_KNOWN = re.compile(
    r"(?:확인|살펴|살피|살필|물어|물을|묻|알아|알기|알려|검토|탐색|파악|다루|다뤄|짚어|점검|질문|들어|미확인|권하|권한|권장|필요|바람직|도움|좋다|좋겠다|좋을|요구된|요청|추가|함께|먼저|우선|직접|조심|자세|구체|충분|아직|현재|지금|최근|근래|특히|만약|혹시|별도|"
    r"면담|생활사|개인력|자료|결과|검사|정보|내용|보고|시기|시점|언제|내담자|당사자|본인|배경|관련|대하|대해|대한|관하|관해|관한|따라|통하|통해|만으|과정|단계|영역|항목|부분|사항|"
    r"해석|판단|단정|결론|근거|방향|의미|뜻하|달라|달리|분명|보완|이해|설명|평가|통제|조절|능력|평소|대다수|대부분|사람|비슷|스트레스|내성|정서|박탈감|불편|부정적|자기|인식|나타|보이|보인|보여|가능|"
    r"사건|경험|사별|이별|상실|어렵|어려|상태|여부|유무|실제|원인|정하|안전|남겨|따로|별도|만일|수검자|사실|별개|추정|미루|미룬|보류|유보|밝혀|알려|남아|어려움|시사|이후|구조화|미치|읽을)[가-힣]{0,7}"
    r"|(?:있|없|않)[가-힣]{0,6}|(?:못|못한|못하는|알|몇|달|사이|해|이|그|이런|그런|이러한|그러한|이를|이는|그것|일|일이|일은|것|것이|것은|것을|것도|것이다|것으로|여지가|수|수도|수는|때|때는|때에는|등|및|더|한|할|해|해야|하여|하는|하며|하고|하되|한다|하겠|하겠으나|하기|한번|해야만|된다|되며|되므로|될|되면|된다면|된|되지|되어야|볼|본|봐야|보는|보아야|보다|본다|두|둘|두어야|또한|편이|전에는|잘|낮은|낮다|이와|본|다만|따라서|그리고|우리|전|앞서|위해|위하여|는|은|를|을|가|에|에는|에서|부터|까지|에 대해서는|이다|이며)")
_EVENT_WORD = re.compile(r"사별|이별|상실|(?:그|이|이런|그런|이러한|그러한|해당) (?:일|경험|사건)")
_OPEN = re.compile(r"[다으하되]면|경우|여부|유무|[는은인]지|근거|단정|뜻하지|의미하지|관련|확인|미확인|알 수 없")


def _loss_asked(text, plan):
    """상실의 유무만 묻는 문장이면 그 물음의 '가족'을 '가까운 이'로 바꾼 글. 아니면 그대로."""
    asks = [m for m in LOSS_ASKED.finditer(text) if not _MODIFIED.search(text[:m.start()])]
    if not asks:
        return text
    rest = LOSS_ASKED.sub(" ", text)
    planned = {w[:2] for item in plan["items"] for w in re.findall(r"[가-힣]{2,}", item["meaning"])}
    if any(w[:2] not in planned and not _KNOWN.fullmatch(w) for w in re.findall(r"[가-힣]+", rest)):
        return text
    if any(_EVENT_WORD.search(c) and not _OPEN.search(c) for c in clauses(rest)):
        return text                                                   # 물음 밖에서 상실을 있었던 일로 말했다
    return LOSS_ASKED.sub(lambda m: m.group().replace("가족", "가까운 이", 1), text)


def _revision_issue(text, comparison):
    """통제력 추정끼리 비교한다. 위험·요구의 감소는 통제력 하향이 아니다."""
    if not all(v["higher"] for v in comparison["scenarios"].values()):
        return
    ability = r"(?:통제\s*(?:능력|력)|평소\s*능력)"
    baseline = r"(?:초기|최초|처음|기존|당초|원래)\s*(?:의\s*)?(?:추정|평가|판단)(?:치|값)?"
    revised = r"(?:재평가|수정\s*추정|조정\s*후)"
    lower = r"(?:낮|떨어|감소|약해|못하)"
    for clause in re.split(r"[,;]|[.](?!\d)|지만|반면", text):
        if not re.search(ability, clause):
            continue
        m = re.search(baseline + r"(?:보다|에 비해)(?P<gap>.{0,22}?)" + lower, clause)
        if not m:
            m = re.search(revised + r"(?:치|값)?보다(?P<gap>.{0,12}?)높", clause)
            if not m or not re.search(baseline, clause[:m.start()]):
                continue
        if re.search(r"위험|부담|취약|요구|가능성|신뢰|현재|위기|곤란|어려움",
                     re.split(ability, clause[:m.end()])[-1] + m["gap"]):
            continue
        if re.match(r".{0,12}(?:않|없|아니|못한다|어렵)", clause[m.end():]):
            continue
        return "재평가한 평소 통제력이 초기 추정보다 낮아지는지 비교 기준과 방향을 확인한다."


# 스스로에게 기댄다는 말. 계획에 없는 내용이므로 가능성으로 조심스럽게 말하고, 그 말을 뒤집거나 남에게 기댄다는 쪽으로 돌리지 않을 때만 허용한다
SELF_RELIANT = re.compile(r"(?:(?<![가-힣])자기 의존적|(?:자신|스스로)에게 의존(?=적|성|하))")
_TENTATIVE = re.compile(r"수(?:도|는)?\s?있|가능성|지(?:도)?\s?모[르른]|[는은인할을]지(?:는|를|도)?[^.]{0,24}(?:확인|살펴|살피|살필|물어|알아|검토|탐색|파악)")
_UNDONE = re.compile(NEG.pattern + r"|보다|(?:찾|보|기대하|의존하)기(?:는|가|를|에는|조차)?\s?(?:어(?:렵|려)|힘|버거|꺼|주저)|부족|드물|드문|서툴|(?<![가-힣])적(?:다|은|을)|약하|약할|낮|실패|포기")
_FOLLOW_UP = re.compile(r"확인|살펴|살피|면담|검토|탐색|판단해야|다른 자료")
_AS_FACT = re.compile(r"지나치|지나친|과도|매우|몹시|아주|극단|전적|항상|언제나|(?<![가-힣])늘 |[아어]서(?=[ ,])|므로|때문|탓|까닭|인해|만큼|[으]?니까")
_FACADE = re.compile(r"겉|실제로는|실제로도|실은|사실은|사실상|오히려|도리어|정작|(?:보이|비치|여겨지|느껴지)[가-힣]{0,2}(?:지만|나[ ,]|는데|더라도|면서)")
_OTHERS = re.compile(r"(?:타인|(?<![가-힣])남(?:들)?|(?:다른|주변|주위|가까운) 사람(?:들)?|주변|주위|상대(?:방)?|누군가|친구|가족|부모|사람(?:들)?)(?=에|의|을|를|이|과|와|보다|\s)")
_NOT_OTHERS = re.compile(r"^[^.,]{0,14}?(?:(?:알리|말하|청하|구하|드러내|내색하|기대|의지하|의존하|요청하|나누)(?:지(?:는)?\s?않|기보다|기\s?전|기에 앞서|는 대신)|보다)")


def _self_reliance(text):
    """탐색적으로 말한 자기 의존이면 그 말을 뺀 글. 부정, 겉모습과의 대조, 단정, 남에게 기댄다는 말이 있으면 그대로."""
    def allowed(m):
        parts, at = clauses(text), 0
        for clause in parts:                                          # 그 말이 든 절
            start = text.index(clause, at)
            at = start + len(clause)
            if m.start() < at:
                break
        rest = text[m.end():at]
        maybe = _TENTATIVE.search(rest)
        return (maybe and not _UNDONE.search(re.sub(r"것(?:은|이) 아닌(?:지|가)", "", rest)) and not _AS_FACT.search(text[start:m.end() + maybe.end()]) and not STRONG.search(text) and not _FACADE.search(text)
                and all(_NOT_OTHERS.search(text[o.end():]) for o in _OTHERS.finditer(text))
                and all(HEDGE.search(c) or _FOLLOW_UP.search(c) or NEG.search(c) and DISCLAIM.search(c) for c in clauses(text[at:])))
    return SELF_RELIANT.sub(lambda m: "스스로 해결" if allowed(m) else m.group(), text)


CAUSE_OPEN = re.compile(r"원인(?:은|을|이라고|으로)?\s*(?:확정|단정|특정)(?:할|하기|짓기)[^.]{0,8}(?:없|어(?:렵|려))")


def _cause_only(text):
    """요구량을 기술하고 원인만 유보한 경우에 한정한다."""
    return (re.search(r"많은\s*내적\s*요구|내적\s*요구가\s*보통\s*수준을\s*웃돌", text)
            and CAUSE_OPEN.search(text)
            and not re.search(r"인지|는지|은지|여부|불분명|미확인|판단|알 수|모르", text))


def check(content, plan):
    """{"blocks": [...], "notes": [...], "found": {항목: 문장 번호}}. 문장마다 {code, message, sentence}."""
    from app.report_relations import cited_paths, label

    sentences, items = read(content), plan["items"]
    blocks, notes, found = [], [], {}

    def add(target, code, message, i=None):
        row = {"code": code, "message": message, "sentence": sentences[i].raw if i is not None else ""}
        if row not in target:
            target.append(row)

    # 1. 필수 소견, 관계, 제한이 뜻과 함께 있는가
    for item in items:
        where, missing = locate(item, sentences)
        if where is not None:
            found[item["id"]] = where
        elif item["required"]:
            code = {"finding": "FINDING_MISSING", "relation": "RELATION_MISSING", "limit": "LIMIT_MISSING"}[item["kind"]]
            more = " 두 내용을 이어 주는 말이 없다." if missing == ["link"] else ""
            add(blocks, code, f"빠졌거나 뜻이 충분히 드러나지 않은 내용: {item['meaning']}{more}")

    ids = {i["id"] for i in items}
    allows = [a for i in items for a in i.get("allow", [])]
    withhold = {w for i in items for w in i.get("withhold", [])}
    said = {t for i in items for g in i["say"] for t in g} | {t for i in items for t in i.get("also", [])}
    causes = {frozenset(c.split("-")) for i in items for c in i.get("cause", [])}
    by_sentence = {}
    for key, where in found.items():
        for i in where:
            by_sentence.setdefault(i, []).append(next(x for x in items if x["id"] == key))

    for i, s in enumerate(sentences):
        if plan.get("comparison"):
            comp = plan["comparison"]
            issue = _revision_issue(s.text, comp)
            if (CLOSENESS_CAUSE.search(s.text) and re.search(r"비롯(?:되었다|됐다|된다)[.]?$", s.text)
                    and not _condition("NOEVENT", sentences, i)
                    and not re.search(r"관련성이?\s*낮(?:다면|으면|을 때)", s.text)):
                add(blocks, "CONDITION_MISSING", "박탈감의 원인을 단정하기 전에 생활사 조건을 확인한다.", i)
            if issue:
                add(blocks, "REVISION_DIRECTION", issue, i)
            if comp["id"] == "ALT_EITHER" and re.search(r"관련성.{0,15}낮.{0,20}초기", s.text):
                if not re.search(r"(?:두 (?:가지 )?관련성|두 관계|모두|둘 다|양쪽).{0,18}낮", s.text):
                    add(notes, "HISTORY_SCOPE", "초기 가설 유지가 두 관계 모두 낮을 때에 한정되는지 확인한다.", i)
            if ("미확인" in comp["relations"].values()
                    and re.search(r"(?:미확인|확인되지 않).{0,12}(?:이므로|으므로|아서|기 때문에|으니).{0,12}초기 가설을 유지", s.text)):
                add(blocks, "HISTORY_UNKNOWN", "관련성 미확인을 검토 후 낮음으로 대체하지 않는다.", i)

        # 2. 계획과 반대이거나 조건을 빠뜨린 상태
        seeming = re.search(r"만 보면|만 놓고|점수만|처럼 보|겉으로|드러나지 않더라도|나타나지 않더라도|보이더라도|처럼 (?:보|비)|인상(?:은|이|을)|보이지만|보이나", s.text)
        # 전제한 상태도 계획과 견준다. 전제는 주장이 아니므로 필수 소견을 채운 것으로 세지 않고, 확신의 정도도 보지 않는다
        def planned(topic, state):
            entries = [(a.split(":")[1].split("@")[0], a.partition("@")[2]) for a in allows if a.startswith(topic + ":")]
            return entries, [(st, cond) for st, cond in entries if state in CLOSURE.get(st, {st})]
        for topic, state, assumed, denied in sorted({(t, k, False, False) for t, k, _ in s.states} | {(t, k, True, d) for t, k, d in s.premises}):
            if state in ("WITHHELD", "WITHHELD_LOW") or state == "KEEP" and not any(a.startswith("CONTROL:KEEP") for a in allows) or (seeming and state in ("HIGH", "NOT_LOW", "AVERAGE", "BETTER")):
                continue
            entries, same = planned(topic, state)
            if any(not cond or _condition(cond, sentences, i) for st, cond in same):
                continue
            what = f"'{KOREAN[topic]}: {KOREAN[state]}'"
            if assumed and (same or denied or not entries and topic not in withhold):      # 조건을 앞 문장에서 밝혔거나, 추론을 부정했거나, 계획이 다루지 않는 주제일 수 있다
                add(notes, "UNPLANNED_STATE", f"계획에서 확인할 수 없는 전제이다: {what}", i)
            elif same and not (state.startswith("NOT_") and DISCLAIM.search(s.text)):
                add(blocks, "CONDITION_MISSING", f"정해진 조건에서만 맞는 해석인데 조건을 밝히지 않았다: {what}", i)
            elif state.startswith("NOT_") and (not entries or DISCLAIM.search(s.text)):
                add(notes, "UNPLANNED_STATE", f"계획에 없는 내용이다: {what}", i)
            else:
                add(blocks, "OPPOSITE" if entries else "UNPLANNED_STATE", f"계획과 어긋나는 해석이다: {what}", i)

        # 3. 계획의 소견을 부정하거나 계획에 없는 소견을 더함
        for name in s.denied & set(NEW_FINDINGS):
            if name in said and not (name == "IMPULSIVE" and "NO_IMPULSE" in said):
                add(blocks, "OPPOSITE", f"계획에 있는 소견을 부정했다: {NEW_FINDINGS[name]}", i)
        if "STRESS_MILD" in said and re.search(r"스트레스[^.]{0,24}(?:무겁|무거운|심각한|심각하다|극심|매우 (?:큰|크|심))(?!지)", s.text):
            add(blocks, "OPPOSITE", "최근 스트레스의 크기가 계획과 반대이다.", i)
        for name in s.reversed & said:
            add(blocks, "OPPOSITE", "계획의 해석과 방향이 반대이다.", i)
        for name in s.concepts & set(NEW_FINDINGS):
            if SAME_AS.get(name, set()) & said or name in STRICT and not re.search(STRICT[name], s.text):
                continue
            if name in said or (name == "IMPULSIVE" and "NO_IMPULSE" in said and "NO_IMPULSE" in s.concepts):
                continue
            if name == "IMPULSIVE" and "CONTROL:LOW" in said and "충동" not in s.text:
                continue
            add(blocks, "UNPLANNED_FINDING", f"계획에 없는 소견이다: {NEW_FINDINGS[name]}", i)
        if (word := OUTSIDE.search(_self_reliance((_loss_asked(s.text, plan) if "HISTORY" in withhold and "LOSS" in said else s.text)))):
            add(blocks, "OUTSIDE", f"근거 없이 진단, 개인력, 위험을 말했다: {word.group()}", i)

        # 3-1. 계획의 어느 항목과도 이어지지 않는 내담자 서술
        if (not by_sentence.get(i) and not s.withheld and not ((s.concepts | s.reversed | s.denied) & said) - {"DIFFICULTY"} and not s.states
                and re.search(r"내담자(?:는|의|에게|가)", s.text)):
            add(notes, "UNGROUNDED", "해석 계획의 어느 내용과도 이어지지 않는 서술이다.", i)

        # 4. 확신의 정도
        matched, level = by_sentence.get(i, []), _level(s.text)
        if matched and not s.withheld:
            ceiling = max(x["certainty"] for x in matched)
            if level == 3:                                              # '매우 높다'고 말할 소견의 일부가 이 문장에 있다
                ceiling = max([ceiling] + [x["certainty"] for x in items if any(_has(t, s) for g in x["say"] for t in g)])
            alone = [x for x in matched if len(found[x["id"]]) == 1 or CAUSAL.search(s.text) and x.get("cause")]
            def hits(x): return {t for g in x["say"] for t in g if _has(t, s)}
            plain = set().union(*(hits(x) for x in matched if x["certainty"] == 4))
            alone = [x for x in alone if x["certainty"] == 4 or not hits(x) <= plain]      # 분명히 말해도 되는 항목과 같은 뜻이면 그 항목을 따른다
            tail = clauses(s.text)[-1]
            if level == 2 and matched and all(x["certainty"] <= 2 for x in matched) and STATED.search(tail) and not HEDGE.search(tail) and not NEG.search(tail) and not re.search(r"(?:해석|설명)[^.]{0,10}유지", tail):
                level = 4                                              # 앞 절만 추측이고 마지막 절은 단정이다
            if level == 4 and any(x["certainty"] <= 2 for x in alone):
                ceiling = 2
            elif level > 2 and all(len(found[x["id"]]) > 1 and any(_level(sentences[j].text) == 2 for j in found[x["id"]]) for x in matched):
                ceiling = 4                                            # 이어진 다른 문장에서 가능성으로 말했다
            if level == 5:
                add(blocks, "TOO_CERTAIN", "가능성이나 경향으로 말할 내용을 확정된 사실처럼 썼다.", i)
            elif level > 2 and ceiling <= 2 or level == 4 and ceiling == 3:
                add(blocks, "TOO_CERTAIN", "계획의 확신보다 강하게 썼다.", i)
            elif level == 2 and matched and min(x["certainty"] for x in matched) == 3:
                add(notes, "WEAKER", "계획은 가능성이나 위험이 매우 높다고 했는데 더 약하게 썼다.", i)
        elif level == 5 and (not s.withheld or any(_level(c) == 5 and not WITHHOLD.search(c) for c in clauses(s.text))):
            add(blocks, "TOO_CERTAIN", "근거의 정도를 넘어 확정적으로 썼다.", i)

        # 5. 뜻 없이 관계만 말하거나 수치만 늘어놓음
        numbers = re.findall(r"(?:Adj D|Adj es|EA|EB|eb|es|Lambda|CDI|Sum[A-Z]'?|FM|Pure C|\bR|\bD|\bm)\s*=", s.raw)
        means = matched or s.withheld or any(k != "KEEP" for _, k, _ in s.states)
        if VACUOUS.search(s.text) or not means and (RELATION_TALK.search(s.text) or len(numbers) >= 2):
            add(blocks, "EMPTY_RELATION", "지표의 관계나 수치를 말했지만 내담자에 관한 뜻이 없다.", i)

        # 6. 계획에 없는 인과
        if (mark := CAUSAL.search(s.text)) and not s.withheld and not DENIAL.search(s.text):
            left, right = s.text[:mark.start()], s.text[mark.end():]
            if len(left) < 8 or re.search(r"(?:^|(?:므로|지만|으나|니), )(?:이는|이것은|이런|이러한|그)\s", s.text):   # '이 때문에', '이는 ~에서 비롯'
                left = (sentences[i - 1].text if i else "") + " " + left
            if len(right) < 14 or re.match(r"비롯|때문이|원인|탓|기인", mark.group()):    # 'A는 B에서 비롯된다'는 둘 다 앞에 있다
                left = right = left + right
            a, b = ({k for k, p in CAUSE_WORDS.items() if re.search(p, part)} for part in (left, right))
            if left != right and a and b:                              # 표지에 가장 가까운 원인과 결과만 본다
                a = {max(a, key=lambda k: max(m.end() for m in re.finditer(CAUSE_WORDS[k], left)))}
                b = {min(b, key=lambda k: re.search(CAUSE_WORDS[k], right).start())}
            pairs = {frozenset((x, y)) for x in a for y in b if x != y}
            if pairs and not pairs & causes and not (s.concepts & {"SCORE_UNRELIABLE"} and by_sentence.get(i)):
                add(blocks, "CAUSE", "계획에 없는 까닭과 결과를 이었다.", i)
            elif not pairs and not s.concepts & {"SCORE_UNRELIABLE", "ASK_HISTORY"}:
                add(notes, "CAUSE_UNREAD", "까닭을 말했지만 무엇과 무엇을 이었는지 자동으로 확인하지 못했다.", i)

        # 7. 불필요한 유보
        if s.withheld:
            topics = {(t, k) for t, k, _ in s.states if k.startswith("WITHHELD")}
            for t, k in topics:
                if t == "DEMAND" and "RESOURCE_VS_DEMAND" in ids and _cause_only(s.text):
                    continue
                if t == "DEMAND" and k == "WITHHELD" and "DEMAND" not in withhold and "DEMAND_LOW" in withhold and re.search(r"많은(?: 편인| 것인)?지|높은(?: 편인)?지|과도한지", s.text):
                    add(blocks, "NEEDLESS_WITHHOLD", "내적 요구가 많은지는 이 값으로 판단할 수 있는데 유보했다.", i)
                elif t not in withhold and not re.search(r"만으로[^.]{0,20}(?:적응|건강|기능)", s.text) and not (t == "DEMAND" and "DEMAND_LOW" in withhold) and not (withhold - {"HISTORY"} and len(topics) > 1):
                    add(blocks, "NEEDLESS_WITHHOLD", f"해석할 수 있는 내용을 유보했다: {KOREAN[t]}", i)
            for name in sorted(s.concepts & said & set(ASKED)):
                if re.search(rf"(?:{ASKED[name]})[^.]{{0,14}}(?:는지|은지|인지|여부)[^.]{{0,24}}(?:판단|알|단정|평가|말하)[^.]{{0,10}}(?:어(?:렵|려)|없|않|힘들)", s.text):
                    add(blocks, "NEEDLESS_WITHHOLD", f"해석할 수 있는 내용을 유보했다: {NEW_FINDINGS[name]}", i)
            before = sentences[i - 1].text + " " if i else ""
            if not topics and not withhold and not ("RESOURCE_VS_DEMAND" in ids and _cause_only(before + s.text)):
                add(blocks, "NEEDLESS_WITHHOLD", "계획에 없는 유보를 했다.", i)

        # 8. 수치가 다른 해석의 근거로 붙음
        near = [x for j in (i - 1, i, i + 1) for x in by_sentence.get(j, [])]
        if near:
            fit = {p for x in near for p in (*x["cited"], *x["optional"])}
            for path in cited_paths(" ".join(re.findall(r"\([^()]*\)", s.raw)), plan["allowed"]) - fit:
                add(notes, "MISPLACED_EVIDENCE", f"{label(path)} 값이 이 해석의 근거가 아니다.", i)

    # 9. 조건부 해석의 조건(상실이 있었다면, 그런 일이 없었다면)
    for item in items:
        for pair in item.get("cond", []):
            name, condition = pair.split(":")
            places = [i for i, s in enumerate(sentences) if name in s.concepts]
            if places and not any(_condition(condition, sentences, i) for i in places):
                add(blocks, "CONDITION_MISSING", f"조건을 밝히지 않았다: {item.get('condition', '')}. 내용: {item['meaning']}", places[0])

    # 9-1. 확인되지 않은 사건을 일어난 일로 씀. 다른 문장에 조건이 있어도 이 문장은 따로 본다
    for i, s in enumerate(sentences):
        names = [k for k, h in (("LOSS", "loss"), ("GUILT", "guilt")) if k in s.concepts - s.referred
                 and plan.get("history", {}).get(h) != "관련성 지지"]
        if names and not s.withheld and not EVENT_OPEN.search(s.text) and not _condition("EVENT", sentences, i) and not _condition("NOEVENT", sentences, i):
            add(blocks, "EVENT_ASSERTED", "확인되지 않은 최근 사건을 실제로 있었던 일이나 원인으로 썼다.", i)

    # 10. 같은 말의 되풀이
    seen = {}
    for i, s in enumerate(sentences):
        if s.text in seen:
            add(blocks, "REPEATED", "같은 문장을 되풀이했다.", i)
        seen[s.text] = i
    return {"blocks": blocks, "notes": notes, "found": found}


def feedback(result):
    """다시 쓸 때 LLM에 알려 줄 말. 정답 문장은 주지 않는다."""
    return [x["message"] + (f" 해당 문장: {x['sentence']}" if x["sentence"] else "") for x in result["blocks"]]
