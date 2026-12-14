-- AI 부호 제안 사용 기록(AI_FEEDBACK). 반응 하나를 확정할 때마다 한 줄 쌓는다. 가린 원문은 앱이 암호화해서 저장한다.
-- 검사가 지워져도 기록은 남기려고 FK를 걸지 않는다. H2(MODE=MySQL)와 MySQL에서 같은 문장으로 돌아가게 썼다.
create table ai_feedback (
    feedback_id     bigint       not null auto_increment,
    exam_id         bigint       not null,
    coding_id       bigint,
    user_id         bigint,
    card_no         integer      not null,
    response_no     integer      not null,
    code            varchar(100) not null,
    ai_code         varchar(100),
    rule_issues     integer      not null,
    rule_issue_list text,
    ai_model        varchar(45),
    prompt_version  integer,
    confidence      float(53),
    is_modified     bit          not null,
    response_masked text,
    reason_masked   text,
    created_at      datetime(6)  not null,
    primary key (feedback_id)
);
create index idx_ai_feedback_coding on ai_feedback (coding_id);
create index idx_ai_feedback_created on ai_feedback (created_at);
