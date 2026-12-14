-- InkSight 첫 스키마. 엔티티(@Entity)에서 Hibernate가 만든 MySQL DDL을 정리했다.
-- 규칙: 이미 적용된 V 파일은 고치지 않는다. 표를 바꿀 때는 V2__설명.sql처럼 새 파일을 추가하고 엔티티도 함께 고친다.
-- 문자셋은 DB 기본값(utf8mb4)을 따른다: DB를 만들 때(README "MySQL 준비"), AWS RDS 파라미터 그룹에서 정한다.

create table users (
    user_id       bigint       not null auto_increment,
    login_id      varchar(45)  not null,
    password      varchar(255) not null,
    role          varchar(45)  not null,
    work          varchar(100),
    temp_password bit,
    enroll_at     datetime(6)  not null,
    primary key (user_id),
    constraint uk_users_login_id unique (login_id)
) engine=InnoDB;

create table file (
    file_id     bigint      not null auto_increment,
    client_code varchar(45) not null,
    client_name varchar(45),
    exam_date   date        not null,
    file_name   varchar(200),
    state       enum ('COMPLETE','ENCODING','EXAMINATION','REPORT','SUMMARY','WRITING') not null,
    created_at  datetime(6) not null,
    updated_at  datetime(6),
    primary key (file_id)
) engine=InnoDB;

-- 검사 반응. response·reason·area는 앱에서 AES-256으로 암호화해 저장한다
create table exam_coding (
    coding_id   bigint  not null auto_increment,
    exam_id     bigint  not null,
    card_no     integer not null,
    response_no integer not null,
    response    text    not null,
    reason      text,
    area        text,
    is_wide     bit,
    primary key (coding_id),
    constraint fk_exam_coding_file foreign key (exam_id) references file (file_id) on delete cascade
) engine=InnoDB;

create table notice (
    notice_id  bigint        not null auto_increment,
    title      varchar(200)  not null,
    text       varchar(4000) not null,
    priority   integer       not null,
    created_at datetime(6)   not null,
    updated_at datetime(6),
    primary key (notice_id)
) engine=InnoDB;

create table inquiry (
    inquiry_id  bigint       not null auto_increment,
    category    varchar(45)  not null,
    affiliation varchar(100) not null,
    target_func varchar(100),
    content     text         not null,
    state       enum ('IN_PROGRESS','RESOLVED','WAITING') not null,
    created_at  datetime(6)  not null,
    primary key (inquiry_id)
) engine=InnoDB;

create index idx_inquiry_category on inquiry (category);

-- AI 부호 제안 사용 기록(확정할 때마다 한 줄). 가린 원문은 암호화해 저장한다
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
) engine=InnoDB;

create index idx_ai_feedback_coding on ai_feedback (coding_id);
create index idx_ai_feedback_created on ai_feedback (created_at);
