from decimal import Decimal, InvalidOperation

from app.interpretation_rules import (
    get_indicator_value,
    normalize_indicator,
)


def to_number(value):
    if isinstance(value, bool):
        return None

    if not isinstance(value, (int, float, str, Decimal)):
        return None

    try:
        result = Decimal(str(value).strip())
        return result if result.is_finite() else None
    except (InvalidOperation, ValueError):
        return None


def compare_values(left, operator, right):
    if left is None or right is None:
        return None

    if operator == "in":
        if not isinstance(right, list):
            raise ValueError("in requires a list")

        results = [
            compare_values(left, "eq", item)
            for item in right
        ]
        return combine_results("or", results)

    if operator not in {"eq", "ne", "gt", "ge", "lt", "le"}:
        raise ValueError(f"Unsupported operator: {operator}")

    if isinstance(left, bool) or isinstance(right, bool):
        if type(left) is not type(right):
            return None
        if operator == "eq":
            return left == right
        if operator == "ne":
            return left != right
        return None

    left_number = to_number(left)
    right_number = to_number(right)

    if left_number is not None and right_number is not None:
        left, right = left_number, right_number
    elif operator in {"eq", "ne"}:
        if left_number is not None or right_number is not None:
            return None
        if not isinstance(left, str) or not isinstance(right, str):
            return None
        if left.strip() in {"", "-", "N/A"}:
            return None
    else:
        return None

    if operator == "eq":
        return left == right
    if operator == "ne":
        return left != right
    if operator == "gt":
        return left > right
    if operator == "ge":
        return left >= right
    if operator == "lt":
        return left < right
    if operator == "le":
        return left <= right


def combine_results(operator, results):
    if not results:
        raise ValueError("Empty condition group")

    if operator == "and":
        if any(result is False for result in results):
            return False
        if any(result is None for result in results):
            return None
        return True

    if operator == "or":
        if any(result is True for result in results):
            return True
        if any(result is None for result in results):
            return None
        return False

    raise ValueError(f"Unsupported group: {operator}")


def is_valid_control_value(path, value):
    if path.startswith(("normative.", "assessment.")):
        return False

    number = to_number(value)

    if number is None:
        return False

    is_integer = number == number.to_integral_value()

    if path in {"core.Adj D", "core.D"}:
        return is_integer

    if path == "specialIndices.CDI.score":
        return is_integer and 0 <= number <= 5

    if path in {
        "core.R", "core.FM", "core.SumC'",
        "core.SumV", "core.SumT",
        "core.eb.left", "core.EB.left",
        "core.es", "core.Adj es"
    }:
        return is_integer and number >= 0

    if path in {
        "core.EA", "core.EB.right",
        "core.eb.right"
    }:
        return (
            number >= 0
            and number * 2
            == (number * 2).to_integral_value()
        )

    if path == "core.L":
        return number >= 0

    return False


def evaluate_condition_v2(condition, summary):
    operator = condition["operator"]

    if "items" in condition:
        return combine_results(
            operator,
            [
                evaluate_condition_v2(item, summary)
                for item in condition["items"]
            ],
        )

    left = get_indicator_value(
        summary, condition["path"]
    )

    if not is_valid_control_value(
        condition["path"], left
    ):
        return None

    left = to_number(left)

    if left is None:
        return None

    value_type = condition.get("value_type")

    if value_type in {
        "signed_integer_string",
        "integer",
    }:
        if left != left.to_integral_value():
            return None

        left = int(left)

    elif value_type in {
        None,
        "decimal_string",
        "decimal",
    }:
        pass

    else:
        raise ValueError(
            f"Unsupported value type: {value_type}"
        )

    if "min" in condition:
        result = compare_values(left, "ge", condition["min"])
        if result is not True:
            return None

    if "max" in condition:
        result = compare_values(left, "le", condition["max"])
        if result is not True:
            return None

    if "value_path" in condition:
        right = get_indicator_value(
            summary, condition["value_path"]
        )
        if not is_valid_control_value(
            condition["value_path"], right
        ):
            return None
    else:
        right = condition["value"]

    return compare_values(left, operator, right)


def evaluate_rule_v2(rule, summary):
    if (
        rule.get("requires_age", False)
        or rule.get("automatic_application") is False
    ):
        return {
            "rule_id": rule["rule_id"],
            "matched": None,
            "status": "skipped",
            "reason": "age_dependent_rule",
        }

    matched = evaluate_condition_v2(
        rule["conditions"], summary
    )

    return {
        "rule_id": rule["rule_id"],
        "matched": matched,
        "status": (
            "matched" if matched is True
            else "not_matched" if matched is False
            else "undetermined"
        ),
    }

def collect_condition_paths(condition):
    paths = set()

    if "items" in condition:
        for item in condition["items"]:
            paths.update(collect_condition_paths(item))
    else:
        for key in ("path", "value_path"):
            path = condition.get(key)
            if path and not path.startswith(
                ("normative.", "assessment.")
            ):
                paths.add(path)

    return paths


def collect_rule_evidence(rule, summary):
    paths = collect_condition_paths(
        rule["conditions"]
    )

    evidence = {}
    unavailable = []

    for path in sorted(paths):
        value = get_indicator_value(summary, path)

        if not is_valid_control_value(path, value):
            unavailable.append(path)
        else:
            evidence[path] = value

    return {
        "evidence": evidence,
        "unavailable_paths": unavailable,
    }
