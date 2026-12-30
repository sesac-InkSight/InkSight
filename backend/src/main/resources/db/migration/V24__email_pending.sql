-- 가입 인증 메일의 링크를 아직 누르지 않아 로그인할 수 없는 계정인지. 이미 가입한 계정은 그대로 쓴다
alter table user add column email_pending boolean not null default false;
