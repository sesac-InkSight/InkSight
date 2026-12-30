-- #97: 보고서 저장 방식을 JSON 파일에서 DB로 전환한다.
-- 검사 하나당 보고서 하나를 저장한다.
-- ai_draft, text, basis는 애플리케이션에서 암호화한다.

create table exam_report (
    report_id       bigint auto_increment primary key,
    exam_id         bigint not null,
    ai_draft        longtext,
    text            longtext,
    basis           longtext,
    confirmed       bit not null default 0,
    ai_model        varchar(60),
    prompt_version  varchar(45),
    created_at      datetime(6) not null default current_timestamp(6),
    updated_at      datetime(6) not null default current_timestamp(6),

    constraint uk_exam_report_exam unique (exam_id),
    constraint fk_exam_report_exam
        foreign key (exam_id)
        references exam(exam_id)
        on delete cascade
);