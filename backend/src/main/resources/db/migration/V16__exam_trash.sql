-- 삭제한 검사는 30일 동안 휴지통에 둔다. 비어 있으면 지우지 않은 검사다.
alter table exam add column deleted_at datetime(6);
