-- 사진 읽기 횟수. 서버를 다시 켜도 남도록 DB에 둔다(OcrQuota).
-- [이미지 분석] 한 번(batch)이 한 행이고, 계정의 행 수가 쓴 횟수다. account는 "account:이메일"이며 탈퇴하면 지운다.
create table ocr_usage (
    account    varchar(263) not null,
    batch      varchar(64)  not null,
    photos     int          not null,
    created_at datetime(6)  not null default current_timestamp(6),
    primary key (account, batch)
);
