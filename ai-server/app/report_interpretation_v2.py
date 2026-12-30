import json
from pathlib import Path

from app.interpretation_rules_v2 import (
    evaluate_rule_v2,
    evaluate_condition_v2,
    collect_rule_evidence,
    get_indicator_value,
    to_number,
    is_valid_control_value,
)


KNOWLEDGE_PATH = (
    Path(__file__).resolve().parent.parent
    / "report_knowledge"
    / "control_v2.json"
)


def load_control_knowledge_v2():
    data = json.loads(
        KNOWLEDGE_PATH.read_text(encoding="utf-8")
    )

    if data.get("schema_version") != "2.0":
        raise ValueError("Invalid knowledge schema")

    if data.get("cluster") != "control":
        raise ValueError("Invalid knowledge cluster")

    rules = data["rules"]

    expected_ids = {
        f"CONTROL_{number:03d}"
        for number in range(1, 27)
    }

    actual_ids = {
        rule["rule_id"] for rule in rules
    }

    if len(rules) != 26 or actual_ids != expected_ids:
        raise ValueError("Invalid control rule IDs")

    return data


def prepare_control_summary(summary):
    from copy import deepcopy

    prepared = deepcopy(summary)
    issues = []

    paths = (
        "core.EA",
        "core.EB.left",
        "core.EB.right",
    )

    values = [
        get_indicator_value(summary, path)
        for path in paths
    ]

    if all(
        is_valid_control_value(path, value)
        for path, value in zip(paths, values)
    ):
        ea, left, right = map(to_number, values)

        if ea != left + right:
            prepared["core"]["EA"] = None

            issues.append({
                "code": "EA_EB_MISMATCH",
                "paths": list(paths),
                "message": "EA와 EB 구성값의 합이 일치하지 않는다."
            })

    return prepared, issues


def interpret_control_v2(summary):
    summary, consistency_issues = prepare_control_summary(
        summary
    )

    knowledge = load_control_knowledge_v2()

    rules = sorted(
        knowledge["rules"],
        key=lambda rule: (
            rule["step"], rule["rule_id"]
        ),
    )

    result = {
        "schema_version": "2.0",
        "cluster": "control",
        "hypothesis_status": "undetermined",
        "initial_hypothesis": None,
        "consistency_issues": consistency_issues,
        "active_hypothesis": None,
        "findings": [],
        "evaluations": [],
        "limitations": [
            issue["message"]
            + " 따라서 EA를 근거로 사용하는 해석을 제한한다."
            for issue in consistency_issues
        ],
        "stopped": False,
        "stopped_at_step": None,
        "clinical_review_status": "pending",
    }

    for step in range(1, 6):
        matched_rules = []

        for rule in rules:
            if rule["step"] != step:
                continue

            evaluation = evaluate_rule_v2(
                rule, summary
            )

            if (
                rule["rule_id"] == "CONTROL_012"
                and evaluation["matched"] is True
                and not is_valid_control_value(
                    "core.Adj D",
                    get_indicator_value(summary, "core.Adj D"),
                )
            ):
                evaluation["matched"] = None
                evaluation["status"] = "undetermined"
                evaluation["ea_only_support"] = True

                result["limitations"].append(
                    "EA와 EB 및 Lambda의 관계는 "
                    "EA의 신뢰성을 뒷받침하지만, "
                    "Adj D가 유효하지 않거나 누락되어 "
                    "해당 점수의 신뢰성은 판단하지 않는다."
                )

            if evaluation["status"] != "skipped":
                evaluation.update(
                    collect_rule_evidence(rule, summary)
                )

            evaluation["step"] = step
            result["evaluations"].append(evaluation)

            if evaluation["matched"] is True:
                matched_rules.append(rule)

        if step == 1:
            if len(matched_rules) == 1:
                rule = matched_rules[0]

                hypothesis = {
                    "rule_id": rule["rule_id"],
                    "interpretation": rule["interpretation"],
                    "limitations": list(
                        rule.get("limitations", [])
                    ),
                }

                result["initial_hypothesis"] = hypothesis
                result["active_hypothesis"] = hypothesis.copy()
                result["hypothesis_status"] = "provisional"

            elif len(matched_rules) > 1:
                result["limitations"].append(
                    "Conflicting initial hypotheses"
                )

            continue

        stop_rules = [
            rule for rule in matched_rules
            if rule.get("stop_cluster", False)
        ]

        if stop_rules:
            actions = {
                rule["action"] for rule in stop_rules
            }

            result["hypothesis_status"] = (
                "discarded"
                if "discard" in actions
                else "abandoned"
            )

            result["active_hypothesis"] = None
            result["findings"] = []

            if len(stop_rules) > 1:
                result["limitations"].append(
                    "Multiple stopping conditions matched."
                )

            result["stopped"] = True
            result["stopped_at_step"] = step

            for rule in stop_rules:
                result["findings"].append({
                    "rule_id": rule["rule_id"],
                    "step": step,
                    "action": rule["action"],
                    "interpretation": rule["interpretation"],
                    "limitations": rule.get(
                        "limitations", []
                    ),
                })

            break

        if step == 3:
            eb_paths = ("core.EB.left", "core.EB.right")

            zero_paths = [
                path for path in eb_paths
                if is_valid_control_value(
                    path, get_indicator_value(summary, path)
                )
                and to_number(
                    get_indicator_value(summary, path)
                ) == 0
            ]

            if zero_paths:
                result["limitations"].append(
                    "EB의 한쪽 구성값이 0이므로 EA와 Adj D의 "
                    "신뢰성에 상당한 제한이 있다."
                )

                if result["initial_hypothesis"] is not None:
                    result["hypothesis_status"] = "reassess"

        ea_only_support = any(
            item.get("ea_only_support", False)
            for item in result["evaluations"]
            if item["step"] == 3
        )

        if step == 3 and not matched_rules and not ea_only_support:
            if result["initial_hypothesis"] is not None:
                result["hypothesis_status"] = "reassess"

            result["limitations"].append(
                "No applicable step 3 rule established reliability."
            )

        actions = {
            rule.get("action")
            for rule in matched_rules
        }

        if "support" in actions and (
            "reassess" in actions
            or "defer" in actions
            or "revise" in actions
        ):
            result["hypothesis_status"] = "reassess"
            result["limitations"].append(
                f"Conflicting findings at step {step}"
            )

        elif "reassess" in actions or "defer" in actions:
            result["hypothesis_status"] = "reassess"

        elif "revise" in actions:
            result["hypothesis_status"] = "revised"

        elif "support" in actions:
            if (
                result["active_hypothesis"] is not None
                and result["hypothesis_status"]
                == "provisional"
            ):
                result["hypothesis_status"] = "supported"

        for rule in matched_rules:
            result["findings"].append({
                "rule_id": rule["rule_id"],
                "step": step,
                "action": rule.get("action"),
                "interpretation": rule["interpretation"],
                "limitations": rule.get(
                    "limitations", []
                ),
            })

    if result["hypothesis_status"] in {
        "reassess", "revised"
    }:
        result["active_hypothesis"] = None

    return result

def build_recent_control_context(
    status, findings, observed_evidence
):
    if status != "discarded":
        return None

    rule_ids = {
        finding["rule_id"]
        for finding in findings
    }

    if not rule_ids.intersection({
        "CONTROL_016", "CONTROL_017"
    }):
        return None

    if "CONTROL_015" in rule_ids:
        return None

    paths = (
        "core.L",
        "core.EA",
        "core.D",
    )

    if not all(
        path in observed_evidence
        for path in paths
    ):
        return None

    evidence = {
        path: observed_evidence[path]
        for path in paths
    }

    lambda_value = to_number(evidence["core.L"])
    ea = to_number(evidence["core.EA"])

    if not (lambda_value < 1 and ea > 5):
        return None

    d_value = to_number(evidence["core.D"])

    if d_value < 0:
        interpretation = (
            "최근의 자극 요구가 가용자원을 초과하여 "
            "심리적 과부하와 행동 조절의 어려움이 "
            "나타날 가능성이 있다."
        )
    else:
        interpretation = (
            "D 점수만으로 최근 통제능력의 회복이나 "
            "안정성을 확정하지 않는다."
        )

    return {
        "scope": "recent_control",
        "status": "eligible",
        "interpretation": interpretation,
        "source_printed_pages": [55, 56, 61],
        "evidence": evidence,
        "guidance": (
            "D를 최근 경험한 스트레스와 관련된 "
            "통제능력의 범위에서 해석한다."
        ),
        "limitations": [
            "폐기된 Adj D 기반 초기 가설을 복원하지 않는다.",
            "최근 스트레스의 구체적인 원인을 추정하지 않는다.",
            "D를 지속적인 통제능력이나 성격 특성으로 해석하지 않는다.",
        ],
        "clinical_review_status": "pending",
    }


def build_control_report_context_v2(summary):
    result = interpret_control_v2(summary)
    summary, _ = prepare_control_summary(summary)

    evaluations = {
        item["rule_id"]: item
        for item in result["evaluations"]
    }

    status = result["hypothesis_status"]

    unresolved_stop_rules = [
        rule_id
        for rule_id in (
            "CONTROL_015",
            "CONTROL_016",
            "CONTROL_017",
        )
        if rule_id in evaluations
        and evaluations[rule_id]["matched"] is None
    ]

    active_hypothesis = result["active_hypothesis"]
    limitations = list(result["limitations"])

    if unresolved_stop_rules and not result["stopped"]:
        status = "undetermined"
        active_hypothesis = None

        limitations.append(
            "통제능력 평가의 중단 조건을 판정할 "
            "일부 지표가 유효하지 않거나 누락되었다."
        )

    findings = [
        item.copy()
        for item in result["findings"]
    ]

    independent_findings = []

    if unresolved_stop_rules and not result["stopped"]:
        independent_findings = [
            item.copy()
            for item in findings
            if item["step"] == 5
            and item["action"] == "supplement"
        ]

        findings = []

        for finding in independent_findings:
            finding["scope"] = "indicator_only"
            finding["limitations"] = list(
                finding.get("limitations", [])
            ) + [
                "독립적인 개별 지표의 해석 범위로 제한한다.",
                "통제능력에 관한 종합 가설의 근거로 사용하지 않는다.",
            ]

    if active_hypothesis is not None:
        active_hypothesis = active_hypothesis.copy()

        evaluation = evaluations[
            active_hypothesis["rule_id"]
        ]

        active_hypothesis["evidence"] = (
            evaluation.get("evidence", {})
        )

    observed_paths = (
        "core.Adj D",
        "core.EA",
        "core.EB.left",
        "core.EB.right",
        "core.L",
        "core.R",
        "core.Adj es",
        "core.D",
        "core.es",
        "core.eb.left",
        "core.eb.right",
        "core.FM",
        "core.SumC'",
        "core.SumV",
        "core.SumT",
        "specialIndices.CDI.score",
    )

    observed_evidence = {}
    unavailable_paths = []

    for evidence_path in observed_paths:
        value = get_indicator_value(
            summary, evidence_path
        )

        if is_valid_control_value(evidence_path, value):
            observed_evidence[evidence_path] = value
        else:
            unavailable_paths.append(evidence_path)

    required_evidence = {}
    qualified_hypothesis = None

    if (
        not result["stopped"]
        and not unresolved_stop_rules
        and evaluations.get(
            "CONTROL_012", {}
        ).get("ea_only_support", False)
    ):
        for path in (
            "core.EA",
            "core.EB.left",
            "core.EB.right",
            "core.L",
        ):
            if path in observed_evidence:
                required_evidence[path] = observed_evidence[path]

    matched_ids = {
        finding["rule_id"] for finding in findings
    }

    if (
        status == "reassess"
        and not result["stopped"]
        and not unresolved_stop_rules
        and "CONTROL_013" in matched_ids
        and result["initial_hypothesis"] is not None
    ):
        initial = result["initial_hypothesis"]
        evaluation = evaluations[initial["rule_id"]]
        evidence = evaluation.get("evidence", {})

        if evidence and all(
            name in observed_evidence
            and observed_evidence[name] == value
            for name, value in evidence.items()
        ):
            qualified_hypothesis = {
                "scope": "conditional_hypothesis",
                "rule_id": initial["rule_id"],
                "interpretation": initial["interpretation"],
                "evidence": dict(evidence),
                "limitations": list(
                    initial.get("limitations", [])
                ) + [
                    "Adj D reliability remains uncertain.",
                    "Do not present this hypothesis as an established finding.",
                    "Do not infer actual past behavior from the score.",
                ],
            }

            required_evidence.update(evidence)

    if active_hypothesis is not None:
        required_evidence.update(
            active_hypothesis["evidence"]
        )

    for finding in findings:
        evaluation = evaluations[finding["rule_id"]]

        finding["evidence"] = evaluation.get(
            "evidence", {}
        )

        required_evidence.update(
            finding["evidence"]
        )

    if status in {"reassess", "revised"}:
        for evidence_path in (
            "core.Adj D",
            "core.EA",
            "core.EB.left",
            "core.EB.right",
            "core.L",
            "core.R",
            "core.Adj es",
        ):
            if evidence_path in observed_evidence:
                required_evidence[evidence_path] = (
                    observed_evidence[evidence_path]
                )

    # Explain the relationship behind the matched reassessment rule.
    if (
        status == "reassess"
        and not result["stopped"]
        and not unresolved_stop_rules
        and "CONTROL_013" in matched_ids
    ):
        for finding in findings:
            if finding["rule_id"] == "CONTROL_013":
                finding["interpretation"] = (
                    "EB의 두 항이 모두 0보다 크고 "
                    "EA가 4.0 미만이며 Lambda가 0.99 미만이므로 "
                    "EA는 신뢰할 수 있는 자원량 지표로 해석한다. "
                    "그러나 이러한 EA의 신뢰성이 Adj D의 "
                    "타당성까지 보장하는 것은 아니므로 "
                    "Adj D에 근거한 통제능력 가설은 제한적으로 유지한다."
                )

                finding["limitations"] = list(
                    finding.get("limitations", [])
                )

                if "core.Adj es" in required_evidence:
                    finding["evidence"]["core.Adj es"] = (
                        required_evidence["core.Adj es"]
                    )
                    finding["limitations"].append(
                        "Adj es는 Adj D가 통제능력을 과대 또는 "
                        "과소평가하는지 검토하는 지표이다. "
                        "연령 정보가 없어 기대 범위와 비교하지 않으며 "
                        "Adj es의 수치만으로 초기 가설을 확정하거나 "
                        "과대평가 또는 과소평가 여부를 단정하지 않는다."
                    )

                if "core.R" in required_evidence:
                    finding["evidence"]["core.R"] = (
                        required_evidence["core.R"]
                    )
                    finding["limitations"].append(
                        "R은 낮은 EA와 높은 Lambda가 함께 나타날 때 "
                        "통제능력 평가의 타당성을 검토하는 보조 지표이다. "
                        "현재 Lambda는 높은 Lambda에 해당하는 "
                        "평가 중단 조건을 충족하지 않는다. "
                        "R만으로 Adj D의 신뢰성을 확보할 수는 없다."
                    )

        limitations.append(
            "내담자의 연령 정보가 제공되지 않았으므로 "
            "EA와 Adj es에 연령별 규준을 적용하지 않았다. "
            "규준에 따른 자원량과 스트레스 수준의 판단은 제한하되 "
            "연령과 무관하게 적용 가능한 지표 간 관계는 해석한다."
        )

    for finding in independent_findings:
        evaluation = evaluations[finding["rule_id"]]

        finding["evidence"] = evaluation.get(
            "evidence", {}
        )

        required_evidence.update(
            finding["evidence"]
        )

    recent_control = build_recent_control_context(
        status,
        findings,
        observed_evidence,
    )

    if recent_control is not None:
        required_evidence.update(
            recent_control["evidence"]
        )

    return {
        "schema_version": "2.0",
        "cluster": "control",
        "hypothesis_status": status,
        "recent_control": recent_control,
        "qualified_hypothesis": qualified_hypothesis,
        "independent_findings": independent_findings,
        "active_hypothesis": active_hypothesis,
        "findings": findings,
        "required_evidence": required_evidence,
        "observed_evidence": observed_evidence,
        "consistency_issues": result["consistency_issues"],
        "unavailable_paths": unavailable_paths,
        "limitations": limitations,
        "stopped": result["stopped"],
        "clinical_review_status": "pending",
    }


def prepare_report_context_v15(context):
    """Prepare a report-writing view without changing clinical decisions."""
    from copy import deepcopy

    prepared = deepcopy(context)
    qualified = prepared.get("qualified_hypothesis")

    if qualified and qualified.get("rule_id") == "CONTROL_005":
        qualified["interpretation"] = (
            "스트레스가 증가하는 상황에서 심리적 과부하와 "
            "행동 조절의 어려움을 경험할 가능성이 시사된다."
        )

        redundant = {
            "후속 단계에서 가설의 타당성을 검토한다.",
            "Do not infer actual past behavior from the score.",
        }

        qualified["limitations"] = [
            item for item in qualified.get("limitations", [])
            if item not in redundant
        ]

    for finding in prepared.get("findings", []):
        if finding.get("rule_id") == "CONTROL_013":
            finding["limitations"] = [
                item for item in finding.get("limitations", [])
                if item != "4단계와 5단계의 검토를 통해 초기 가설을 재평가한다."
            ]

    prepared.pop("observed_evidence", None)

    return prepared



def explain_reassessment_v16(context, summary):
    """Explain evaluation limits without adding clinical findings."""
    if context.get("hypothesis_status") != "reassess":
        return

    if context.get("stopped"):
        return

    if context.get("qualified_hypothesis") is not None:
        return

    result = interpret_control_v2(summary)

    if result.get("initial_hypothesis") is None:
        return

    evaluations = {
        item["rule_id"]: item
        for item in result["evaluations"]
    }

    support = evaluations.get("CONTROL_012", {})
    age_rule = evaluations.get("CONTROL_014", {})

    limitations = context["limitations"]

    if support.get("status") == "not_matched":
        limitations.append(
            "EA와 EB 및 Lambda의 관계가 초기 통제능력 "
            "가설의 신뢰성을 지지하는 조건을 충족하지 않았다. "
            "이는 초기 가설이 틀렸다는 판정이 아니다."
        )

    elif support.get("status") == "undetermined":
        limitations.append(
            "EA와 EB 및 Lambda를 통한 신뢰성 평가가 "
            "확정되지 않아 초기 가설의 판단을 유보한다."
        )

    age_rule_definition = next(
        rule
        for rule in load_control_knowledge_v2()["rules"]
        if rule["rule_id"] == "CONTROL_014"
    )

    age_independent_conditions = [
        condition
        for condition in age_rule_definition["conditions"]["items"]
        if condition.get("operator") != "or"
    ]

    age_independent_match = evaluate_condition_v2(
        {
            "operator": "and",
            "items": age_independent_conditions,
        },
        summary,
    )

    if (
        age_rule.get("status") == "skipped"
        and age_rule.get("reason") == "age_dependent_rule"
        and age_independent_match is True
    ):
        limitations.append(
            "연령 정보가 없어 연령 의존적 재평가 규칙을 "
            "적용하지 않았다. 해당 규칙의 임상 해석은 "
            "확정하거나 추정하지 않는다."
        )

    required = context["required_evidence"]

    if "core.Adj es" in required:
        limitations.append(
            "Adj es는 Adj D의 과대평가 또는 과소평가 "
            "가능성을 검토하는 지표이나, 연령별 기대 "
            "범위와 비교하지 않았으므로 방향을 단정하지 않는다."
        )

    if "core.R" in required:
        limitations.append(
            "R은 통제능력 평가의 타당성을 검토하는 "
            "보조 지표이며, R만으로 Adj D의 신뢰성을 "
            "확정할 수 없다."
        )

    limitations.append(
        "관련 지표의 관계와 판단 유보 이유를 설명하되 "
        "보류된 초기 가설을 임상 소견으로 복원하지 않는다."
    )


def prepare_report_context_v16(context, summary=None):
    """Distinguish discarded hypotheses from valid replacement findings."""
    prepared = prepare_report_context_v15(context)

    if summary is not None:
        explain_reassessment_v16(prepared, summary)

    if prepared.get("hypothesis_status") == "discarded":
        prepared["discarded_hypothesis"] = {
            "scope": "Adj D 기반 초기 통제능력 가설",
            "reportable": False,
        }

        for finding in prepared.get("findings", []):
            if (
                finding.get("rule_id") in {"CONTROL_016", "CONTROL_017"}
                and finding.get("action") == "discard"
            ):
                finding["hypothesis_action"] = finding.pop("action")
                finding["finding_role"] = "replacement"
                finding["required_in_report"] = True

    return prepared
