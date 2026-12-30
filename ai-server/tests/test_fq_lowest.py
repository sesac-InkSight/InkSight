"""v12 fq_lowest: 대상이 여럿이면 가장 낮은 형태질을 쓴다(중심 대상의 표 값이 더 낮은 값을 덮지 않는다). LLM은 부르지 않는다."""
import asyncio
import json
from pathlib import Path
from types import SimpleNamespace

import pytest

from app import coding
from app.prompts import load_prompt
from app.schemas import FqEntry, Location, SuggestRequest

ROOT = Path(__file__).resolve().parents[1]
PRIVATE = ROOT.parent / "private-data"


def suggest(version, table_fq, model_fq):
    req = SuggestRequest(exam_id=1, response_no=1, card_no=5, response="박쥐", reason="날개가 있어요",
                         location=Location(code="W", space_candidate=False, uncertain=False),
                         fq_table=[FqEntry(item="박쥐", fq=table_fq)])
    answer = {"evidence": "", "dq": "o", "det": ["F"], "fq_item": "박쥐", "fq": model_fq, "pair": False,
              "cont": ["A"], "p": False, "z": "ZW", "sp": [], "s": False, "uncertain": [], "alternatives": [],
              "confidence": 0.8}

    async def complete(*args):
        return SimpleNamespace(text=json.dumps(answer), usage={})

    out, _, _ = asyncio.run(coding.suggest_raw(req, SimpleNamespace(complete=complete),
                                               load_prompt(ROOT / "prompts", PRIVATE, version),
                                               SimpleNamespace(backoff=0, max_attempts=1, budget=60)))
    return out["fq"]


@pytest.mark.parametrize("table_fq, model_fq, expected", [
    ("o", "-", "-"),   # 다른 대상이 더 나쁘다
    ("o", "u", "u"),
    ("u", "-", "-"),
    ("u", "o", "u"),   # 표가 더 낮으면 표
    ("-", "u", "-"),
    ("o", "+", "+"),   # 정교한 o
    ("u", "+", "u"),
    ("o", "none", "o"),
])
def test_v12_uses_the_lowest_form_quality(table_fq, model_fq, expected):
    assert suggest(12, table_fq, model_fq) == expected


def test_v7_still_uses_the_table_value():
    assert suggest(7, "o", "-") == "o"  # 옛 버전은 그대로 다시 평가할 수 있어야 한다
