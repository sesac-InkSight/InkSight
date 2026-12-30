"""모델 단가와 금액 계산. 부호화, 보고서, 보고서 평가가 함께 쓴다. 단가가 바뀌거나 모델을 바꾸면 여기만 고친다."""

from .schemas import Usage

# 100만 토큰당 달러
MODEL_PRICES = {
    "gpt-4.1-mini": {
        "input": 0.40,
        "cached_input": 0.10,
        "output": 1.60,
    },
    "gpt-6.1-terra": {
        "input": 1.00,
        "cached_input": 0.05,
        "cache_write": 1.25,  # 캐시에 저장한 입력(30분). 단가표에 따로 있는 모델만 적는다
        "output": 5.00,
    },
}


def calculate_cost(
    model: str,
    input_tokens: int,
    output_tokens: int,
    cached_tokens: int = 0,
    cache_write_tokens: int = 0,
) -> float | None:

    prices = MODEL_PRICES.get(model)

    if prices is None:
        return None

    normal_tokens = input_tokens - cached_tokens - cache_write_tokens

    input_cost = (
        normal_tokens / 1_000_000 * prices["input"]
    )

    cached_cost = (
        cached_tokens / 1_000_000 * prices["cached_input"]
    )

    write_cost = (
        cache_write_tokens / 1_000_000 * prices.get("cache_write", prices["input"])
    )

    output_cost = (
        output_tokens / 1_000_000 * prices["output"]
    )

    return input_cost + cached_cost + write_cost + output_cost


def usage_of(model: str, tokens: dict) -> Usage | None:
    """LLMResult.usage(input은 캐시에서 읽고 저장한 토큰을 뺀 수)를 응답에 싣는 모양으로 바꾼다. 쓴 토큰이 없으면 None."""
    if not tokens:
        return None
    cached = tokens.get("cache_read") or 0
    written = tokens.get("cache_write", 0)
    total = tokens.get("input", 0) + cached + written
    output = tokens.get("output", 0)
    return Usage(model=model, input_tokens=total, cached_tokens=cached, output_tokens=output,
                 cost_usd=calculate_cost(model, total, output, cached, written))
