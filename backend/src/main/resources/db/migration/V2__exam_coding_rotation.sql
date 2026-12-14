-- 결과지 반응의 카드 방향(v5 AI 부호 제안에 씀). null = 바로 봄, '<' '>' = 옆으로, 'v' = 거꾸로
alter table exam_coding add column rotation varchar(2);
