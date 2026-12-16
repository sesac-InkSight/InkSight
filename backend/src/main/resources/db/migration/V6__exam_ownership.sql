-- 담당자가 아직 확인되지 않은 검사는 원래 번호와 종속 행을 보류 테이블에 둔다.
alter table file rename to exam_pending;
alter table exam_pending rename column file_id to exam_id;
alter table exam_pending rename column file_name to storage_name;
alter table exam_pending drop column client_name;
alter table exam_pending drop column exam_date;
alter table exam_coding rename to exam_pending_coding;
alter table ocr_job rename to exam_pending_ocr;

create table exam (
    exam_id     bigint       not null auto_increment,
    state       varchar(20)  not null default 'WRITING',
    created_at  datetime(6)  not null default current_timestamp(6),
    updated_at  datetime(6)  default current_timestamp(6),
    user_id     bigint       not null,
    client_code varchar(45),
    file_name   varchar(100),
    record_version bigint    not null default 0,
    primary key (exam_id),
    constraint fk_exam_user foreign key (user_id) references users (user_id) on delete cascade
);
create index idx_exam_user_created on exam (user_id, created_at, exam_id);

create table exam_coding (
    coding_id   bigint  not null auto_increment,
    exam_id     bigint  not null,
    card_no     integer not null,
    response_no integer not null,
    response    text    not null,
    reason      text,
    area        text,
    is_wide     bit,
    rotation    varchar(2),
    primary key (coding_id),
    constraint fk_exam_coding_owned_exam foreign key (exam_id) references exam (exam_id) on delete cascade
);

create table ocr_job (
    ocr_id        bigint       not null auto_increment,
    exam_id       bigint       not null,
    image_path    varchar(300) not null,
    status        varchar(20)  not null,
    raw_result    text,
    error         varchar(500),
    model         varchar(60),
    input_tokens  bigint,
    output_tokens bigint,
    created_at    datetime(6)  not null,
    updated_at    datetime(6),
    primary key (ocr_id),
    constraint fk_ocr_job_owned_exam foreign key (exam_id) references exam (exam_id) on delete cascade
);
create index idx_ocr_job_owned_exam on ocr_job (exam_id);
