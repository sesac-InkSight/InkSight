-- 구조적 요약표 테이블
create table exam_summary (
    summary_id      bigint  not null auto_increment,
    exam_id         bigint  not null unique,
    location        text    not null,
    fq              text    not null,
    determinants    text    not null,
    contents        text    not null,
    approach        text    not null,
    special_scores  text    not null,
    core            text    not null,
    ideation        text    not null,
    affect          text    not null,
    mediation       text    not null,
    processing      text    not null,
    interpersonal   text    not null,
    self_perception text    not null,
    special_indices text    not null,
    primary key (summary_id),
    constraint fk_exam_summary_exam foreign key (exam_id) references file (file_id) on delete cascade
);
