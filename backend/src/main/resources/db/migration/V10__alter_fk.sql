alter table exam drop foreign key fk_exam_user;
alter table exam_coding drop foreign key fk_exam_coding_exam;
alter table exam_summary drop foreign key fk_exam_summary_exam;

alter table exam add constraint fk_exam_user foreign key (user_id) references user (user_id) on delete cascade;
alter table exam_coding add constraint fk_exam_coding_exam foreign key (exam_id) references exam (exam_id) on delete cascade;
alter table exam_summary add constraint fk_exam_summary_exam foreign key (exam_id) references exam (exam_id) on delete cascade;
