-- 가입할 때 이용약관과 개인정보 수집·이용에 동의한 때. 이 칸이 생기기 전에 가입한 계정은 비어 있다
alter table user add column terms_agreed_at datetime(6);
