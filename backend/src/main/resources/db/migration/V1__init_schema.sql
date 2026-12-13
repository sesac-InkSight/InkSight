-- 초기 스키마. H2(MODE=MySQL)와 MySQL에서 같은 문장으로 돌아가게 썼다.
-- 스키마를 바꿀 때는 이 파일을 고치지 말고 V2__설명.sql처럼 새 파일을 추가한다(이미 적용된 파일은 고치면 오류가 난다).

-- 계정(테이블 정의서의 USER). USER는 예약어라 users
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
);

-- 검사 파일 메타데이터. 검사 내용(JSON)은 파일로 둔다.
create table file (
    file_id     bigint       not null auto_increment,
    client_code varchar(45)  not null,
    client_name varchar(45),
    exam_date   date         not null,
    state       enum ('COMPLETE','ENCODING','EXAMINATION','REPORT','SUMMARY','WRITING') not null,
    file_name   varchar(200),
    created_at  datetime(6)  not null,
    updated_at  datetime(6),
    primary key (file_id)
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
    is_wide     bit,
    primary key (coding_id),
    constraint fk_exam_coding_exam foreign key (exam_id) references file (file_id) on delete cascade
);

-- 문의 사항
create table inquiry (
    inquiry_id  bigint       not null auto_increment,
    content     text         not null,
    category    varchar(45)  not null,
    target_func varchar(100),
    affiliation varchar(100) not null,
    state       enum ('IN_PROGRESS','RESOLVED','WAITING') not null,
    created_at  datetime(6)  not null,
    primary key (inquiry_id)
);
create index idx_inquiry_category on inquiry (category);

-- 공지 사항
create table notice (
    notice_id  bigint        not null auto_increment,
    title      varchar(200)  not null,
    text       varchar(4000) not null,
    priority   integer       not null,
    created_at datetime(6)   not null,
    updated_at datetime(6),
    primary key (notice_id)
);
