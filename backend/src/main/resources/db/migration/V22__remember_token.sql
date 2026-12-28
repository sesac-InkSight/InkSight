-- 자동 로그인 토큰. 원본은 쿠키에만 있고 여기에는 해시만 둔다
create table remember_token (
    token_hash varchar(64)  not null,               -- SHA-256 해시(16진수)
    login_id   varchar(255) not null,               -- user.email
    expires_at datetime(6)  not null,
    primary key (token_hash),
    constraint fk_remember_token_user foreign key (login_id) references user (email) on delete cascade on update cascade
);
