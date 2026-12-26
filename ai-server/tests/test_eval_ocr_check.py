"""eval/check_openai_ocr.py: AI 답의 모양이 틀려도 죽지 않고 무엇이 틀렸는지 알려 준다. 호출은 하지 않는다."""
import asyncio
import sys
from pathlib import Path
from types import SimpleNamespace

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "eval"))
import check_openai_ocr as ocr_check  # noqa: E402


@pytest.mark.parametrize("answer", [
    '{"cards": null}',
    '{"cards": 3}',
    '{"cards": [{"cardNo": 1, "responses": 5}]}',
    '{"cards": [{"cardNo": 1, "responses": ["박쥐"]}]}',
])
def test_wrong_shape_is_reported_instead_of_crashing(answer, capsys):
    async def read_image(*args):
        return SimpleNamespace(text=answer, usage={})

    code = asyncio.run(ocr_check.check(b"", SimpleNamespace(ocr_model="m", read_image=read_image)))

    assert code == 2
    assert "서비스가 기대하는 모양과 다릅니다" in capsys.readouterr().out
