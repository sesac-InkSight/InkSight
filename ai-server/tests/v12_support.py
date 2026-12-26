"""보고서 v12·Judge v3 독립 검증용 공통 도구(합성 자료만 사용, 외부 호출 없음)."""
import json
import socket

import pytest

from app.llm import LLMClient, LLMResult

LABELS = {
    "core.Adj D": "Adj D", "core.EA": "EA", "core.EB.left": "EB의 M", "core.EB.right": "EB의 WSumC",
    "core.L": "Lambda", "core.R": "R", "core.Adj es": "Adj es", "core.D": "D", "core.es": "es",
    "core.eb.left": "eb 왼쪽", "core.eb.right": "eb 오른쪽", "core.FM": "FM", "core.SumC'": "SumC'",
    "core.SumV": "SumV", "core.SumT": "SumT", "specialIndices.CDI.score": "CDI",
}


@pytest.fixture(autouse=True)
def offline(monkeypatch):
    """루프백 밖의 소켓 연결을 막는다(asyncio 내부 socketpair는 루프백이라 허용)."""
    original = socket.socket.connect

    def connect(self, address):
        if isinstance(address, tuple) and address[0] not in {"127.0.0.1", "::1", "localhost"}:
            raise RuntimeError(f"외부 연결 금지: {address!r}")
        return original(self, address)

    monkeypatch.setattr(socket.socket, "connect", connect)


def num(value):
    """백엔드 fmt()와 같은 표기: 정수면 소수점 없이."""
    return str(int(value)) if float(value).is_integer() else str(value)


def make_summary(adj_d="0", cdi=2, left=3, right=3.5, lam=0.5, ea=None, d="0", r=22, es=8, adj_es=7,
                 eb_left=5, eb_right=3, fm=3, sum_c=1, sum_v=0, sum_t=1):
    """백엔드 StructuralSummaryCalculator의 자료형을 따른 요약표. 기본값은 5단계 규칙이 하나도 충족되지 않는다."""
    return {
        "core": {
            "R": r, "L": lam, "EB": {"left": num(left), "right": num(right)},
            "EA": num(left + right) if ea is None else ea,
            "EBPer": "N/A", "eb": {"left": eb_left, "right": eb_right}, "es": es, "D": d,
            "Adj es": adj_es, "Adj D": adj_d, "FM": fm, "m": 2, "SumC'": sum_c, "SumT": sum_t,
            "SumV": sum_v, "SumY": 1,
        },
        "specialIndices": {"CDI": {"score": cdi, "positive": cdi is not None and cdi == 4, "met": []}},
        "affect": {"Afr": 0.777123},
    }


def set_path(summary, path, value):
    *parents, last = path.split(".")
    node = summary
    for key in parents:
        node = node[key]
    node[last] = value
    return summary


class StubClient(LLMClient):
    """정해진 응답을 돌려주고 받은 프롬프트를 보관한다. reply는 문자열 또는 user→문자열 함수."""

    def __init__(self, reply, model="stub-model", usage=None):
        self.reply, self.model, self.usage = reply, model, usage or {}
        self.calls = []

    async def complete(self, system, user, schema=None):
        self.calls.append((system, user, schema))
        text = self.reply(user) if callable(self.reply) else self.reply
        return LLMResult(text, dict(self.usage))


def section_json(user, marker):
    return json.JSONDecoder().raw_decode(user.split(marker + "\n", 1)[1].lstrip())[0]


def dumps(value):
    return json.dumps(value, ensure_ascii=False)
