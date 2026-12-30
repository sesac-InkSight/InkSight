create table exam_report_judge (
    judge_id bigint auto_increment primary key,
    report_id bigint not null,
    evaluated_content longtext not null,
    content_hash char(64) not null,
    report_prompt_version varchar(45),
    status varchar(20) not null,
    clinical_score decimal(5,2),
    writing_score decimal(5,2),
    additional_review_required bit,
    critical_issue_count int,
    result longtext,
    error_code varchar(50),
    error_message longtext,
    judge_model varchar(60),
    judge_prompt_version varchar(45),
    judge_prompt_fingerprint varchar(12),
    input_tokens bigint,
    output_tokens bigint,
    estimated_cost_usd decimal(10,6),
    elapsed_seconds decimal(10,3),
    created_at datetime(6) not null default current_timestamp(6),

    constraint fk_report_judge_report
        foreign key (report_id)
        references exam_report(report_id)
        on delete cascade,

    constraint ck_report_judge_status
        check (status in ('SUCCEEDED', 'FAILED'))
);

create index idx_report_judge_report_created
    on exam_report_judge(report_id, created_at);