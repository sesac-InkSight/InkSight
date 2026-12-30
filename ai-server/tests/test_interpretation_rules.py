from app.interpretation_rules import RuleResult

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
