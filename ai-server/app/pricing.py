"""모델 단가와 금액 계산. 부호화, 보고서, 보고서 평가가 함께 쓴다. 단가가 바뀌거나 모델을 바꾸면 여기만 고친다."""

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
        "output": 5.00,
    },
}


def calculate_cost(
    model: str,
    input_tokens: int,
    output_tokens: int,
    cached_tokens: int = 0,
) -> float | None:

    prices = MODEL_PRICES.get(model)

    if prices is None:
        return None

    normal_tokens = input_tokens - cached_tokens

    input_cost = (
        normal_tokens / 1_000_000 * prices["input"]
    )

    cached_cost = (
        cached_tokens / 1_000_000 * prices["cached_input"]
    )

    output_cost = (
        output_tokens / 1_000_000 * prices["output"]
    )

    return input_cost + cached_cost + output_cost
