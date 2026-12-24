-- 부호화 결과를 검사 JSON 파일 대신 exam_coding에 저장한다(#84). 반응 하나의 부호가 그 반응의 행에 들어간다.
-- confirmed가 빈칸이면 아직 분석하지 않은 반응이다.
-- evidence, rule_issue_list, response_masked, reason_masked에는 내담자의 말이 들어갈 수 있어 앱이 암호화해서 저장한다.
alter table exam_coding add column (
    code               varchar(255),  -- 현재 부호(임상심리사가 고친 값 포함)
    ai_code            varchar(255),  -- AI가 제안한 부호(고치기 전 그대로)
    confidence         float(53),     -- AI 확신도 0~1
    evidence           text,          -- 부호의 근거가 된 표현
    confirmed          bit,           -- 임상심리사가 확정했는지
    status             varchar(20),   -- 확정 대기, 확신 낮음, 규칙 불일치, 확인 필요, AI 제안 없음, 확정
    rule_issue_list    text,          -- 규칙 불일치 내용 JSON 배열
    uncertain_fields   text,          -- AI가 "확인 필요"로 표시한 칸 이름 JSON 배열
    alternatives       text,          -- 확인 필요 칸의 대안 값 JSON 배열
    location           varchar(10),   -- 프로그램이 판정한 반응영역
    area_codes         text,          -- 영역 번호 JSON 배열
    space_candidate    bit,           -- 흰 공간(S) 후보인지
    location_uncertain bit,           -- 반응영역을 사람이 확인해야 하는지
    ai_model           varchar(60),
    prompt_version     varchar(45),
    response_masked    text,          -- 실명 등을 가린 반응
    reason_masked      text           -- 실명 등을 가린 질문 단계
);
