-- 전체 스키마(테이블 정의서 기준, 12-22에 V1~V7을 하나로 합침). H2(MODE=MySQL)와 MySQL에서 같은 문장으로 돌아가게 썼다.
-- 스키마를 바꿀 때는 이 파일을 고치지 말고 V2__설명.sql처럼 새 파일을 추가한다(이미 적용된 파일은 고치면 오류가 난다).
-- 표·칸 이름은 모두 소문자로 쓴다. Linux의 MySQL(RDS)은 표 이름의 대소문자를 구분한다.

-- 이용자(테이블 정의서의 USER). user는 H2에서 예약어라 application.yml의 connection-init-sql로 허용한다(MySQL은 그냥 쓸 수 있다)
create table user (
    user_id       bigint       not null auto_increment,
    email         varchar(255) not null,               -- 임상심리사는 이메일, 관리자는 아이디
    password      varchar(255) not null,               -- bcrypt 해시
    role          varchar(20)  not null default 'USER', -- USER, ADMIN
    work          varchar(100),                        -- 소속 병원
    temp_password bit,                                 -- 임시 비밀번호로 바뀐 상태
    enroll_at     datetime(6)  not null default current_timestamp(6),
    primary key (user_id),
    constraint uk_user_email unique (email)
);

-- 검사 목록(테이블 정의서의 EXAM). 메타데이터만 두고 검사 내용(JSON)은 파일로 둔다.
create table exam (
    exam_id        bigint      not null auto_increment,
    user_id        bigint,                              -- 담당 임상심리사. 모르면 빈칸. 검사가 있는 이용자는 지울 수 없다
    client_code    varchar(45) not null,
    client_name    varchar(45),
    exam_date      date        not null,
    state          varchar(20) not null default 'WRITING', -- WRITING, EXAMINATION, ENCODING, SUMMARY, REPORT, COMPLETE
    file_name      varchar(200),
    record_version bigint      not null default 0,      -- 반응을 고칠 때마다 1씩 는다. 두 탭의 덮어쓰기를 막는다(낙관적 잠금)
    created_at     datetime(6) not null default current_timestamp(6),
    updated_at     datetime(6) default current_timestamp(6),
    primary key (exam_id),
    constraint fk_exam_user foreign key (user_id) references user (user_id)
);

-- 검사지/부호화(테이블 정의서의 EXAM_CODING). response, reason, area는 앱이 암호화해서 저장한다(암호문이 길어 TEXT).
create table exam_coding (
    coding_id   bigint  not null auto_increment,
    exam_id     bigint  not null,
    card_no     integer not null,
    response_no integer not null,
    response    text    not null,
    reason      text,
    area        text,
    is_wide     bit default false,
    rotation    varchar(2),                             -- 카드 방향. null = 바로 봄, '<' '>' = 옆으로, 'v' = 거꾸로
    primary key (coding_id),
    constraint fk_exam_coding_exam foreign key (exam_id) references exam (exam_id) on delete cascade
);

-- 구조적 요약표(테이블 정의서의 EXAM_SUMMARY)
create table exam_summary (
    summary_id      bigint not null auto_increment,
    exam_id         bigint not null unique,
    location        text   not null,
    fq              text   not null,
    determinants    text   not null,
    contents        text   not null,
    approach        text   not null,
    special_scores  text   not null,
    core            text   not null,
    ideation        text   not null,
    affect          text   not null,
    mediation       text   not null,
    processing      text   not null,
    interpersonal   text   not null,
    self_perception text   not null,
    special_indices text   not null,
    note            text,
    primary key (summary_id),
    constraint fk_exam_summary_exam foreign key (exam_id) references exam (exam_id) on delete cascade
);

-- AI 부호 제안 사용 기록(테이블 정의서의 AI_FEEDBACK). 반응 하나를 확정할 때마다 한 줄 쌓는다. 가린 원문은 앱이 암호화해서 저장한다.
-- 검사가 지워져도 기록은 남기려고 exam_id, coding_id에는 FK를 걸지 않는다.
create table ai_feedback (
    feedback_id      bigint       not null auto_increment,
    exam_id          bigint       not null,
    coding_id        bigint,
    user_id          bigint,                            -- 확정한 사람
    card_no          integer      not null,
    response_no      integer      not null,
    code             varchar(100) not null,
    ai_code          varchar(100),
    rule_issues      integer      not null,
    rule_issue_list  text,
    uncertain_fields text,                              -- AI가 "확인 필요"로 표시한 칸 이름 JSON 배열
    ai_model         varchar(45),
    prompt_version   integer,
    confidence       float(53),
    is_modified      bit          not null default false,
    response_masked  text,
    reason_masked    text,
    created_at       datetime(6)  not null,
    primary key (feedback_id),
    constraint fk_ai_feedback_user foreign key (user_id) references user (user_id)
);
create index idx_ai_feedback_coding on ai_feedback (coding_id);
create index idx_ai_feedback_created on ai_feedback (created_at);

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
    constraint fk_ocr_job_exam foreign key (exam_id) references exam (exam_id) on delete cascade
);
create index idx_ocr_job_exam on ocr_job (exam_id);

-- 공지 사항(테이블 정의서의 NOTICE)
create table notice (
    notice_id  bigint       not null auto_increment,
    title      varchar(200) not null,
    content    text         not null,
    priority   integer      not null default 2, -- 1 긴급, 2 중요, 3 일반, 4 참고
    user_id    bigint,                                  -- 작성자
    created_at datetime(6)  not null default current_timestamp(6),
    updated_at datetime(6) default current_timestamp(6),
    primary key (notice_id),
    constraint fk_notice_user foreign key (user_id) references user (user_id)
);

-- 문의 사항(테이블 정의서의 INQUIRY)
create table inquiry (
    inquiry_id  bigint       not null auto_increment,
    content     text         not null,
    category    varchar(45)  not null default '기타',
    target_func varchar(100),
    user_id     bigint,                                 -- 작성자. 로그인하지 않았으면 빈칸
    affiliation varchar(100),                           -- 소속 병원. 비우면 화면에 "익명"
    state       varchar(20)  not null default 'WAITING', -- WAITING, IN_PROGRESS, RESOLVED
    created_at  datetime(6)  not null default current_timestamp(6),
    primary key (inquiry_id),
    constraint fk_inquiry_user foreign key (user_id) references user (user_id)
);
create index idx_inquiry_category on inquiry (category);
