"""EB처럼 left·right로 묶인 지표는 "제외됨"이 아니라 값 두 개로 전달해야 한다."""
from app.report import flatten_summary, prepare_context_results


def test_grouped_indicator_is_passed_as_its_values():
    summary = {"core": {"EB": {"left": "2", "right": "3.0"}, "eb": {"left": 4, "right": None}}}
    context = [{"evidence": {"core.EB": summary["core"]["EB"], "core.eb": summary["core"]["eb"]}}]

    [out] = prepare_context_results(context, flatten_summary(summary, include_null=False))

    assert out["evidence"] == {"core.EB.left": "2", "core.EB.right": "3.0", "core.eb.left": 4}
    assert out["excluded_indicators"] == ["core.eb.right"]  # 값이 없는 쪽만 제외한다
