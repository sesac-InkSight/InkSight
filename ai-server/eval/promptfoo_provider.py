"""Promptfoo용 제공자: 정답 세트 문항 ID를 받아 서비스와 같은 코드로 부호를 제안한다.

promptfooconfig.yaml의 providers에서 config로 회사·모델·프롬프트 버전을 바꿔 여러 개를 한 번에 비교한다.
출력은 정답 세트 형식(JSON)이고, 채점은 private-data/gold/promptfoo_assert.py가 한다.
"""
import asyncio
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

from app import coding  # noqa: E402
from app.config import load_settings  # noqa: E402
from app.llm import FatalLLMError, make_client  # noqa: E402
from app.prompts import load_prompt  # noqa: E402
from run_gold import load_gold, to_pred, to_request  # noqa: E402

_cache = {}
# Promptfoo는 이 파일을 한 프로세스에서 계속 부른다. 호출마다 asyncio.run()으로 새 루프를 만들면,
# 캐시해 둔 LLM 클라이언트의 연결이 닫힌 옛 루프에 묶여 "Event loop is closed" 오류가 난다. 루프 하나를 계속 쓴다.
_loop = asyncio.new_event_loop()


def _setup(cfg):
    key = (cfg.get("provider"), cfg.get("model"), cfg.get("prompt_version"), cfg.get("effort"))
    if key not in _cache:
        over = {"provider": cfg.get("provider"), "prompt_version": int(cfg.get("prompt_version", 1))}
        if cfg.get("model"):
            over["model"] = cfg["model"]
        if cfg.get("effort") is not None:
            over["effort"] = cfg["effort"]
        s = load_settings(**over)
        _, items = load_gold(s)
        _cache[key] = (s, load_prompt(s.prompts_dir, s.private_data_dir, s.prompt_version), make_client(s),
                       {it["id"]: it for it in items})
    return _cache[key]


def call_api(prompt, options, context):
    try:
        s, p, client, items = _setup(options.get("config", {}))
    except FatalLLMError as e:
        return {"error": str(e)}
    it = items[context["vars"]["id"]]
    tr = coding.Trace()
    try:
        out, _, _ = _loop.run_until_complete(coding.suggest_raw(to_request(it), client, p, s, tr))
    except coding.SuggestFailed as e:
        return {"error": f"부호 제안 실패: {e}"}
    u = tr.usage
    return {
        # 채점은 항목 칸만 본다. 근거·다시 묻기 여부는 화면에서 나란히 보려고 함께 넣는다
        "output": json.dumps({**to_pred(out), "confidence": out["confidence"], "evidence": out["evidence"],
                              "rechecked": tr.rechecked, "rule_issues": tr.issues}, ensure_ascii=False),
        "tokenUsage": {"prompt": u.get("input", 0) + u.get("cache_read", 0) + u.get("cache_write", 0),
                       "completion": u.get("output", 0), "cached": u.get("cache_read", 0),
                       "total": sum(u.values())},
        "metadata": {"prompt_fingerprint": p.fingerprint, "attempts": tr.attempts, "rechecked": tr.rechecked,
                     "rule_issues_first": tr.issues_first},
    }
