from app.interpretation_rules import RuleResult, evaluate_control_001

def test_rule_result_creation():
    result = RuleResult(
        rule_id="TEST_001",
        cluster="정동",
        matched=True,
        interpretation="테스트용 해석 결과",
        evidence={"A": 7},
        review_required=False,
        source="테스트용 출처",
        rule_version="v1",
        verification_status="unverified",
    )

    assert result.rule_id == "TEST_001"
    assert result.cluster == "정동"
    assert result.matched is True
    assert result.interpretation == "테스트용 해석 결과"
    assert result.evidence == {"A": 7}
    assert result.review_required is False
    assert result.source == "테스트용 출처"
    assert result.rule_version == "v1"
    assert result.verification_status == "unverified"

def test_rule_result_not_matched():
    result = RuleResult(
        rule_id="TEST_002",
        cluster="정동",
        matched=False,
        interpretation=None,
        evidence={"A": 3},
        review_required=False,
        source="테스트용 출처",
        rule_version="v1",
        verification_status="unverified",
    )

    assert result.matched is False
    assert result.interpretation is None
    assert result.evidence == {"A": 3}
    assert result.review_required is False

def test_rule_result_undetermined():
    result = RuleResult(
        rule_id="TEST_003",
        cluster="정동",
        matched=None,
        interpretation=None,
        evidence={},
        review_required=True,
        source="테스트용 출처",
        rule_version="v1",
        verification_status="unverified",
    )

    assert result.matched is None
    assert result.interpretation is None
    assert result.evidence == {}
    assert result.review_required is True

def test_control_001_matched():
    result = evaluate_control_001(
        adj_d=0,
        cdi=3,
    )

    assert result.matched is True
    assert result.rule_id == "CONTROL_001"
    assert result.cluster == "통제와 스트레스 내성"
    assert result.interpretation == (
        "통제능력과 스트레스 내성이 "
        "대부분의 사람들과 유사할 가능성이 있다."
    )
    assert result.evidence == {"Adj D": 0, "CDI": 3}
    assert result.review_required is False
    assert result.source == "로르샤하 해석 입문 48~49쪽"
    assert result.rule_version == "v1"
    assert result.verification_status == "unverified"

def test_control_001_not_matched():
    result = evaluate_control_001(
        adj_d=0,
        cdi=4,
    )

    assert result.matched is False
    assert result.interpretation is None
    assert result.evidence == {"Adj D": 0, "CDI": 4}
    assert result.review_required is False
