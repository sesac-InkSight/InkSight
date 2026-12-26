"""eval/rescore.py: 저장된 답은 프로그램 규칙을 적용하기 전 값으로 되돌린 뒤 다시 채점한다(version_table.py도 같이 쓴다)."""
import sys
from pathlib import Path
from types import SimpleNamespace

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "eval"))
import rescore  # noqa: E402


def test_saved_answer_goes_back_to_the_models_fq():
    row = {"pred": {"fq": "o", "p": True, "z": None}, "fq_source": "table", "fq_ai": "u", "fq_item": 2,
           "p_source": "list", "p_ai": False, "confidence": 0.7}
    prompt = SimpleNamespace(fq_table=False, popular_list=True)  # 규칙을 다시 적용하지 않는 설정

    out = rescore.reapply(row, rescore.ITEMS[0], prompt)

    assert out == {"fq": "u", "p": True, "z": "none", "fq_item": 2, "confidence": 0.7}
