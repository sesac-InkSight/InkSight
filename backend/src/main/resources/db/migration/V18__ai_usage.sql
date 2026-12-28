-- AI 사용량(#164). AI 요청 한 번이 한 줄이다(부호화는 검사 한 건 분석이 한 줄).
-- 검사나 계정을 지워도 이미 쓴 금액은 남아야 하므로 FK를 걸지 않는다. 반응 내용, 내담자 이름과 코드는 넣지 않는다.
create table ai_usage (
    usage_id       bigint      not null auto_increment,
    feature        varchar(20) not null,            -- CODING(부호화), REPORT(보고서), JUDGE(보고서 평가), OCR(사진 읽기·불러오기)
    exam_id        bigint,
    user_id        bigint,                          -- 요청한 사람
    status         varchar(20) not null,            -- SUCCEEDED, PARTIAL(일부 반응 실패), FAILED
    total_count    integer     not null,            -- 요청한 반응 수. 부호화가 아니면 1
    failed_count   integer     not null,            -- 그중 AI 제안을 받지 못한 수
    error_code     varchar(30),
    ai_model       varchar(60),
    prompt_version varchar(45),
    input_tokens   bigint      not null default 0,  -- 캐시에서 읽은 토큰도 포함
    cached_tokens  bigint      not null default 0,
    output_tokens  bigint      not null default 0,
    cost_usd       decimal(12, 6),                  -- 추정 금액. 단가를 모르면 비운다
    elapsed_ms     bigint      not null,
    created_at     datetime(6) not null default current_timestamp(6),
    primary key (usage_id)
);
create index idx_ai_usage_created on ai_usage (created_at);

-- 쓸 수 있는 금액. 고칠 때마다 한 줄이 쌓이고 마지막 줄을 쓴다(언제 누가 바꿨는지 남는다).
-- 남은 금액 = available_usd - created_at 뒤에 ai_usage에 쌓인 금액
create table ai_budget (
    budget_id     bigint         not null auto_increment,
    available_usd decimal(10, 2) not null, -- 입력한 때에 쓸 수 있던 금액(달러)
    user_id       bigint,                  -- 고친 관리자. 처음 값은 빈칸
    created_at    datetime(6)    not null default current_timestamp(6),
    primary key (budget_id)
);
insert into ai_budget (available_usd, created_at) values (11.25, '2026-12-28 14:00:00');
