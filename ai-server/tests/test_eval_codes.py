"""eval/codes.py: 서비스(Spring CodeLine.format)와 워크북의 부호 표기를 모두 읽는다."""
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "eval"))
import codes  # noqa: E402


@pytest.mark.parametrize("code, loc, s, dq", [
    # 서비스 표기: 영역 번호, S, 발달질 순서
    ("D1o Mao A", "D", False, "o"),
    ("D2+ Ma.FCo (2) H,Cg P 3.0 COP GHR", "D", False, "+"),
    ("Dd99So F- A", "Dd", True, "o"),
    ("D12v/+ CFo Na", "D", False, "v/+"),
    ("DdSo F- A", "Dd", True, "o"),
    ("Wo Fo A P 1.0", "W", False, "o"),
    # 워크북 표기: 번호가 발달질 뒤
    ("D+1 Mao 2 H,Id P 3.0 COP,GHR", "D", False, "+"),
    ("D+ 1 Mao H", "D", False, "+"),
])
def test_reads_service_and_workbook_location(code, loc, s, dq):
    parsed = codes.parse(code)

    assert parsed and (parsed["loc"], parsed["s"], parsed["dq"]) == (loc, s, dq)


def test_diff_reports_changed_fields_for_numbered_location():
    assert codes.diff(codes.parse("D1o Fo A"), codes.parse("D1o Fu Bt")) == ["fq", "cont"]
