-- 검사지 사진 읽기(OCR) 작업. 사진은 파일로 두고 경로만 저장한다.
-- raw_result에는 AI가 돌려준 원본 JSON을 암호화해서 그대로 둔다(초안이며 사람이 확인하기 전에는 검사 기록이 아니다).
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
    constraint fk_ocr_job_exam foreign key (exam_id) references file (file_id) on delete cascade
);
create index idx_ocr_job_exam on ocr_job (exam_id);
