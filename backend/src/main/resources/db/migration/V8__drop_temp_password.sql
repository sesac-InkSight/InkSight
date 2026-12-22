-- 임시 비밀번호 방식을 쓰지 않아 칸을 지운다(비밀번호 찾기는 메일 링크)
alter table users drop column temp_password;
