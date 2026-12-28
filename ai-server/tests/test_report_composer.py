"""서버 문장 조립(control_material="composed") 검증. 합성 자료만 쓰며 LLM과 외부 호출이 없다.

기대값은 『로르샤하 해석 입문』의 조건과 문장을 직접 적었다. 등록된 문장이 임상적으로 옳은지는 이 파일로 검증되지 않는다.
"""
import asyncio
import copy
import json
import random
import re

import pytest

from app import report_composer as RC
from app.config import ROOT
from app.report import LLMReportOutput, ReportError, generate_report_draft, report_settings, validate_v12_report_output
from app.report_arrangement import arrangement_input, arrangement_schema, parse_arrangement
from app.report_control_material_v4 import refine_control_context_v4
from app.report_interpretation_v2 import build_control_report_context_v2, prepare_report_context_v16
from app.report_prompts import load_report_prompt
from app.report_schemas import ReportDraftRequest
from tests.v12_support import make_summary, offline, set_path  # noqa: F401

CASES = {
    "avoidant": dict(left=5, right=.5, lam=1.67, r=24, eb_left=5, eb_right=1, es=6, adj_es=3, fm=1, sum_t=0),
    "low_ea": dict(adj_d="-3", d="-4", cdi=5, left=2, right=1.5, lam=.57, eb_left=6, eb_right=10, es=16, adj_es=12,
                   fm=4, sum_c=4, sum_v=1),
    "recent": dict(adj_d="-2", d="-4", cdi=4, left=5, right=2, lam=.29, r=27, eb_left=3, eb_right=15, es=18,
                   adj_es=13, fm=1, sum_c=7, sum_v=1, sum_t=2),
    "strength": dict(adj_d="+1", d="0", left=7, right=5.5, lam=.36, eb_left=4, eb_right=5, es=11, adj_es=8, sum_v=1),
    "stopped": dict(cdi=4, left=2, right=1, lam=1.83, r=15, eb_left=1, eb_right=2, es=3, adj_es=3, fm=0),
    "low_demand": dict(adj_d="+1", d="+1", left=3, right=3, lam=2.11, r=28, eb_left=1, eb_right=2, es=3, adj_es=2, fm=0),
    "coping": dict(cdi=4, left=5, right=1, lam=.06, r=18, eb_left=5, eb_right=2, es=7, adj_es=5, fm=2, sum_t=0),
}


def refine(summary):
    context = prepare_report_context_v16(build_control_report_context_v2(summary), summary)
    return refine_control_context_v4(context, summary)


def prepared(name):
    refined = refine(make_summary(**CASES[name]))
    return (*RC.build_units(refined), refined)


def written(name):
    findings, overall, refined = prepared(name)
    return RC.compose(RC.default_plan(findings, overall), findings, overall), findings, overall


def generate(summary, client=None, material="composed", version=16):
    return asyncio.run(generate_report_draft(
        ReportDraftRequest(examId=1, summary=summary), client, load_report_prompt(ROOT / "prompts", version),
        report_settings(provider="fake"), control_material=material))


def random_summary(rnd):
    c = rnd.choice
    s = make_summary(
        adj_d=c(["-3", "-2", "-1", "0", "+1", "+2"]), cdi=c([1, 4, 5]), left=c([0, 1, 2, 3, 4, 5, 7]),
        right=c([0, .5, 1, 1.5, 3, 3.5, 4, 5.5]), lam=c([.3, .98, .99, 1.0, 1.7]), d=c(["-4", "-2", "-1", "0", "+1"]),
        r=c([13, 15, 17, 25]), es=c([3, 6, 8, 12, 16]), adj_es=c([2, 4, 5, 7, 10, 13]), eb_left=c([1, 5, 8]),
        eb_right=c([1, 6, 10]), fm=c([0, 3, 6]), sum_c=c([0, 3]), sum_v=c([0, 1]), sum_t=c([0, 1, 2]))
    if rnd.random() < .3:
        set_path(s, c(["core.Adj D", "core.EA", "core.L", "core.R", "core.Adj es", "core.D", "core.es", "core.FM",
                       "specialIndices.CDI.score", "core.EB.left"]), c([None, "99"]))
    return s


def check_against_textbook(s, content):
    """등록표나 단위를 거치지 않고 요약표의 숫자와 본문만 견준다."""
    core = s["core"]
    for label, value in re.findall(r"[(,] ?(Adj D|Adj es|EA|Lambda|D|FM|SumC'|SumV|SumT|R|CDI)=([^,)]+)", content):
        raw = s["specialIndices"]["CDI"]["score"] if label == "CDI" else core["L" if label == "Lambda" else label]
        assert str(raw) == value, label
    for label, left, right in re.findall(r"(EB|eb)=([\d.]+):([\d.]+)", content):
        assert (str(core[label]["left"]), str(core[label]["right"])) == (left, right)
    stopped = "EA와 Adj D를 근거로 통제능력을 평가하지 않는다" in content
    for key, phrase in (("SumV", "자신의 부정적인 면을 자주 들여다보며"), ("SumT", "가까운 관계를 바라는 욕구"),
                        ("SumC'", "안으로 담아 두고 있는")):
        limit = {"SumV": 0, "SumT": 1, "SumC'": 2}[key]
        shown = content.count(phrase)
        assert shown <= 1 and (not shown or core[key] > limit)
        # EB 한쪽이 0이거나 평가가 중단되면 규칙 엔진이 5단계를 보지 않을 수 있다
        if core[key] > limit and not stopped and all(str(core["EB"][k]) not in ("0", "None", "99") for k in ("left", "right")):
            assert shown == 1, key
    if "최근에는 상황과 관련된" in content:
        assert float(core["D"]) < float(core["Adj D"]) and float(core["es"]) - float(core["Adj es"]) >= 2


# ── 모든 조건에서 빠짐없이 조립된다 ─────────────────────────────

@pytest.mark.parametrize("seed", range(8))
def test_everything_the_engine_found_is_in_the_text(seed):
    rnd, done = random.Random(seed), 0
    while done < 60:
        s = random_summary(rnd)
        refined = refine(s)
        findings, overall = RC.build_units(refined)
        content, body, internal, by = RC.compose_control_report(refined)
        assert by == "server" and RC.verify(content, findings, overall) == []
        # refined4가 준 소견과 제한의 수가 단위의 수와 같다
        given = [refined[k] for k in ("active_hypothesis", "qualified_hypothesis", "recent_control") if refined[k]]
        given += [*refined["findings"], *refined["independent_findings"]]
        assert len(findings) == len(given)
        limits = [x for u in findings for x in u.limits] + overall
        assert len(limits) == len(refined["limitations"]) + sum(len(g["limitations"]) for g in given)
        plain = re.sub(r"\([^()]*=[^()]*\)", "", content)
        for unit in (*findings, *limits):
            assert plain.count(unit.sentences[0].text) == 1 and unit.required
            assert unit.applies_when and unit.certainty and unit.source
        assert {**body, **internal} == {**refined["required_evidence"], **refined["internal_evidence"]}
        assert not re.search(r"다만 [^.]*(\.\d[^.]*)*\. 다만 ", content), content
        check_against_textbook(s, content)
        done += 1


def test_unregistered_text_stops_instead_of_disappearing():
    refined = refine(make_summary(**CASES["recent"]))
    changed = copy.deepcopy(refined)
    changed["findings"][0]["interpretation"] += " 새로 생긴 문장이다."
    with pytest.raises(RC.ComposeError):
        RC.build_units(changed)
    changed = copy.deepcopy(refined)
    changed["limitations"].append({"text": "새로 생긴 제한이다.", "evidence": {}})
    with pytest.raises(RC.ComposeError):
        RC.build_units(changed)
    changed = copy.deepcopy(refined)
    changed["findings"][0]["rule_id"] = "CONTROL_099"
    with pytest.raises(RC.ComposeError):
        RC.build_units(changed)


# ── 확신 수준, 범위, 연결어 ─────────────────────────────────

@pytest.mark.parametrize("name,rule_id,levels", [
    ("recent", "CONTROL_005", ["분명", "가능"]), ("low_ea", "CONTROL_005", ["가능", "가능"]),
    ("low_ea", "CONTROL_011", ["가능"]), ("recent", "CONTROL_030", ["추정", "분명"][:1]),
    ("recent", "CONTROL_021", ["추정"]), ("recent", "CONTROL_024", ["추정", "가능"]),
    ("recent", "CONTROL_026", ["추정", "가능"]), ("avoidant", "CONTROL_029", ["추정", "가능", "가능"]),
])
def test_certainty_levels(name, rule_id, levels):
    unit = next(u for u in prepared(name)[0] if u.id == rule_id)
    assert unit.certainty == levels


def test_reworded_sentence_with_another_certainty_is_refused(monkeypatch, tmp_path):
    data = json.loads(RC.SENTENCES_PATH.read_text(encoding="utf-8"))
    entry = next(e for e in data["findings"] if e["rule_id"] == "CONTROL_011")
    entry["sentences"] = ["활용할 수 있는 심리적 자원이 매우 부족한 것으로 보인다"]
    path = tmp_path / "s.json"
    path.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
    monkeypatch.setattr(RC, "SENTENCES_PATH", path)
    with pytest.raises(ValueError, match="Certainty changed"):
        RC.load_sentences.__wrapped__()


def test_connectives_never_mean_cause():
    words = [v["text"] for v in RC.load_sentences()["connectives"].values()]
    assert not [w for w in words if re.search("때문|따라서|그래서|그 결과|이로 인해|영향|그러므로", w)]


def test_recent_and_usual_are_separated():
    content = written("recent")[0]
    usual, recent = content.index("위험이 매우 높다"), content.index("이러한 평소의 취약성에 더해 최근에는")
    assert usual < recent
    content = written("strength")[0]
    assert "\n\n한편 최근에는" in content and "취약성에 더해" not in content


def test_reliability_limit_names_its_scope():
    content = written("low_ea")[0]
    assert "기능할 수 있다(Adj D=-3). EA가 낮아 Adj D를 신뢰하기 어려우므로, Adj D에 근거한 통제능력 해석은" in content
    assert "자원이 적어" not in content and "평가 결과가" not in content


# ── 결함을 넣은 본문 ────────────────────────────────────────

def rejected(content, findings, overall):
    return RC.verify(content, findings, overall)


@pytest.mark.parametrize("name", CASES)
def test_deleting_any_finding_or_limit_is_caught(name):
    content, findings, overall = written(name)
    for unit in (*findings, *(x for u in findings for x in u.limits), *overall):
        for sentence in unit.sentences:
            start = content.index(sentence.text)
            end = re.compile(r"\.(?=\s|$)").search(content, start).end()
            assert rejected((content[:start] + content[end:]).strip(), findings, overall), sentence.text


@pytest.mark.parametrize("name", CASES)
def test_values_alone_never_count_as_a_finding(name):
    content, findings, overall = written(name)
    values = re.findall(r"\(([^()]*=[^()]*)\)", content)
    bare = " ".join(f"검사에서 {v}로 나타났다." for v in values)
    assert rejected(bare, findings, overall)
    for unit in findings:                        # 한 소견만 값으로 바꾼 경우(P1에서 실제로 나온 모양)
        for sentence in unit.sentences:
            if sentence.paths:
                assert rejected(content.replace(sentence.text, "검사에서 다음 값이 나타났다", 1), findings, overall)


SWAPS = [("위험이 매우 높다", "위험이 거의 없다"), ("위험이 매우 높다", "위험이 있을 수 있다"),
         ("있을 가능성이 있다", "있다"), ("것으로 보인다", "것이 분명하다"), ("수 있다", "수 없다"), ("수 있다", "것이다"),
         ("판단하기 어렵다", "낮다"), ("보통보다 많고", "보통보다 적고"), ("Adj D가 실제", "평가 결과가 실제"),
         ("EA가 낮아", "심리적 자원이 적어"), ("최근에는 ", ""), ("다만 매우 구조화되고 일상적인 환경에서는 ", ""),
         ("때로는 ", ""), ("취약한 편이다", "매우 취약하다"), ("연령 정보가 없는 지금은 정하기 어렵다", "충분하다")]


@pytest.mark.parametrize("old,new", SWAPS)
def test_changed_meaning_strength_or_scope_is_caught(old, new):
    tried = 0
    for name in CASES:
        content, findings, overall = written(name)
        for match in re.finditer(re.escape(old), content):
            tried += 1
            assert rejected(content[:match.start()] + new + content[match.end():], findings, overall)
    assert tried or old == "때로는 "


@pytest.mark.parametrize("change", [
    lambda c: c.replace("이와 함께 대부분의", "이로 인해 대부분의"),
    lambda c: c.replace("또한 정서적인", "그 결과 정서적인"),
    lambda c: c.replace("이러한 평소의 취약성에 더해", "이러한 평소의 취약성 때문에"),
    lambda c: c.replace("내담자는 스트레스를", "우울한 내담자는 스트레스를"),
    lambda c: c + " 전문적인 치료가 필요하다.", lambda c: c + "\n\n종합하면 통제력이 낮다.", lambda c: c + "\n\n",
    lambda c: c.replace("D=-4", "D=-3"), lambda c: c.replace("(D=-4)", ""), lambda c: c.replace("SumV=1", "SumT=2"),
    lambda c: c + " " + c.split(". ")[0] + ".",
    lambda c: re.sub(r"^(.*?\(Adj D=-2\)\.) 이러한 평소의 취약성에 더해 (.*?\(D=-4\)\.)", r"\2 \1", c),     # 최근 상황이 먼저 나옴
])
def test_other_defects_are_caught(change):
    content, findings, overall = written("recent")
    assert change(content) != content and rejected(change(content), findings, overall)


def test_limit_moved_away_from_its_finding_is_caught():
    content, findings, overall = written("strength")
    limit = "다만 자원이 풍부하다는 것이 곧 잘 적응하고 있거나 그 자원을 효율적으로 쓰고 있다는 뜻은 아니다."
    assert content.count(limit) == 1
    assert rejected(content.replace(" " + limit, "") + " " + limit, findings, overall)


def test_old_checks_accept_what_the_new_check_rejects():
    """기존 검증기는 값만 보기 때문에 소견이 없어도 통과시킨다. 새 확인이 필요한 까닭이다."""
    content, findings, overall = written("recent")
    refined = prepared("recent")[2]
    _, body, _, _ = RC.compose_control_report(refined)
    bare = " ".join(re.findall(r"\([^()]*=[^()]*\)", content))
    output = LLMReportOutput(content=bare, evidenceScores=[
        {"section": "통제", "scores": [{"name": k, "value": v} for k, v in body.items()]}])
    validate_v12_report_output(output, body, {**refined, "required_evidence": body}, require_all=True)
    assert rejected(bare, findings, overall)


# ── LLM이 배치를 고를 때 ─────────────────────────────────────

def test_only_ids_and_listed_connectives_can_be_chosen():
    findings, overall, _ = prepared("avoidant")
    item = arrangement_schema(findings, overall)["properties"]["paragraphs"]["items"]["items"]
    assert set(item["properties"]) == {"id", "connective"} and not item["additionalProperties"]
    given = json.loads(arrangement_input(findings, overall))
    assert {u["id"] for u in given["units"]} == {u.id for u in (*findings, *overall)}
    assert not re.search(r"core\.|=\d", json.dumps(given, ensure_ascii=False))       # 점수를 주지 않는다


def test_a_valid_arrangement_changes_only_the_layout():
    findings, overall, refined = prepared("recent")
    plan = {"paragraphs": [[{"id": i, "connective": "none"}] for i in (
        "CONTROL_005", "CONTROL_030", "CONTROL_026", "CONTROL_023", "CONTROL_025", "CONTROL_024", "CONTROL_021", "CONTROL_027")]}
    content, _, _, by = RC.compose_control_report(refined, parse_arrangement(json.dumps(plan)))
    assert by == "llm" and len(content.split("\n\n")) == 8
    default = RC.compose_control_report(refined)[0]
    for unit in findings:
        for sentence in unit.sentences:
            assert sentence.text in content and sentence.text in default


def bad(plan, kind):
    plan = copy.deepcopy(plan)
    first = plan["paragraphs"][0]
    if kind == "missing":
        first.pop()
    elif kind == "duplicate":
        first.append(dict(first[0]))
    elif kind == "unknown":
        first[0]["id"] = "CONTROL_099"
    elif kind == "text":
        first[0]["text"] = "내담자는 안정적이다."
    elif kind == "connective":
        first[1]["connective"] = "이로 인해"
    elif kind == "not_allowed":
        first[0]["connective"] = "also"
    elif kind == "recent_first":
        first.reverse()
    elif kind == "empty":
        plan = {"paragraphs": []}
    elif kind == "not_a_plan":
        plan = {"content": "내담자는 안정적이다."}
    return plan


@pytest.mark.parametrize("kind", ["missing", "duplicate", "unknown", "text", "connective", "not_allowed", "recent_first",
                                  "empty", "not_a_plan"])
def test_bad_arrangement_falls_back_to_the_server(kind):
    findings, overall, refined = prepared("recent")
    plan = bad(RC.default_plan(findings, overall), kind)
    assert RC.check_plan(plan, findings, overall)
    content, _, _, by = RC.compose_control_report(refined, plan)
    assert by == "server" and content == RC.compose_control_report(refined)[0]


@pytest.mark.parametrize("text", ["", "아님", "[]", "null", "3", None])
def test_unreadable_arrangement_falls_back(text):
    refined = prepared("recent")[2]
    assert RC.compose_control_report(refined, parse_arrangement(text))[3] == "server"


def test_returned_ids_are_not_proof(monkeypatch):
    """계획에는 모든 ID가 있는데 본문에서 소견이 빠지면 통과시키지 않는다."""
    refined = prepared("recent")[2]
    findings, overall = RC.build_units(refined)
    plan = RC.default_plan(findings, overall)
    assert RC.check_plan(plan, findings, overall) == []
    original = RC.compose
    monkeypatch.setattr(RC, "compose", lambda *a: "\n\n".join(original(*a).split("\n\n")[:-1]))
    with pytest.raises(RC.ComposeError, match="CONTROL_023"):
        RC.compose_control_report(refined, plan)


# ── 응답 계약 ──────────────────────────────────────────

@pytest.mark.parametrize("name", CASES)
def test_response_contract(name):
    summary = make_summary(**CASES[name])
    before = copy.deepcopy(summary)
    response = generate(summary)                 # client가 None이어도 된다
    assert set(response.model_dump()) == {
        "content", "evidenceScores", "model", "promptVersion", "usage"
    }
    assert response.usage is None
    assert summary == before
    assert 0 < len(response.model) <= 60 and 0 < len(response.promptVersion) <= 45      # DB 칸의 길이
    keys = [(s.section, x.name) for s in response.evidenceScores for x in s.scores]
    assert len(keys) == len(set(keys))
    for section in response.evidenceScores:
        for score in section.scores:
            node = summary
            for part in score.name.split("."):
                node = node[part]
            assert score.value == node and type(score.value) is type(node)


def test_failure_gives_an_error_not_a_partial_report(monkeypatch):
    monkeypatch.setattr(RC, "compose", lambda *a: "내담자는 안정적이다.")
    with pytest.raises(ReportError) as error:
        generate(make_summary(**CASES["recent"]))
    assert error.value.status_code == 500


def test_needs_prompt_v16_like_the_other_candidates():
    with pytest.raises(ValueError):
        generate(make_summary(), version=15)


def test_api_runs_without_a_key(monkeypatch):
    from fastapi import FastAPI
    from fastapi.testclient import TestClient
    from app import report, report_api

    def refuse(*_):
        raise AssertionError("LLM 클라이언트를 만들었다")

    monkeypatch.setattr(report, "make_report_client", refuse)
    monkeypatch.setenv(report_api.CONTROL_MATERIAL_ENV, "composed")
    app = FastAPI()
    app.include_router(report_api.create_report_router())
    reply = TestClient(app).post(report_api.DRAFT_PATH, json={"examId": 1, "summary": make_summary(**CASES["recent"])})
    assert reply.status_code == 200, reply.text
    assert reply.json()["promptVersion"] == RC.COMPOSER_VERSION and reply.json()["model"] == RC.COMPOSER_MODEL


def test_judge_refuses_this_version():
    from pydantic import ValidationError
    from app.report_judge_api import ReportJudgeRequest
    with pytest.raises(ValidationError):
        ReportJudgeRequest(examId=1, summary={"core": {}}, content="글", basis={"a": "1"}, reportVersion=RC.COMPOSER_VERSION)
