-- exam_coding의 값을 그대로 옮겨 적는 칸이라 타입을 exam_coding에 맞춘다. 좁으면 긴 부호의 정확도 기록이 빠진다.
alter table ai_feedback modify column code varchar(255) not null;
alter table ai_feedback modify column ai_code varchar(255);
alter table ai_feedback modify column ai_model varchar(60);
alter table ai_feedback modify column prompt_version varchar(45);
