-- 검사 기록(반응)을 고칠 때마다 1씩 늘어나는 번호. 두 탭에서 같은 검사를 열어 나중에 저장한 쪽이
-- 먼저 저장한 쪽을 조용히 덮어쓰는 일을 막는다(낙관적 잠금: 화면이 받은 번호와 같을 때만 저장한다)
alter table file add column record_version bigint not null default 0;
