alter table exam drop foreign key fk_exam_user;
alter table exam_coding drop foreign key fk_exam_coding_exam;
alter table exam_summary drop foreign key fk_exam_summary_exam;
alter table ai_feedback drop foreign key fk_ai_feedback_user;
alter table notice drop foreign key fk_notice_user;
alter table inquiry drop foreign key fk_inquiry_user;

alter table exam add constraint fk_exam_user foreign key (user_id) references user (user_id) on delete cascade;
alter table exam_coding add constraint fk_exam_coding_exam foreign key (exam_id) references exam (exam_id) on delete cascade;
alter table exam_summary add constraint fk_exam_summary_exam foreign key (exam_id) references exam (exam_id) on delete cascade;

alter table ai_feedback add constraint fk_ai_feedback_user foreign key (user_id) references user (user_id) on delete set NULL;
alter table notice add constraint fk_notice_user foreign key (user_id) references user (user_id) on delete set NULL;
alter table inquiry add constraint fk_inquiry_user foreign key (user_id) references user (user_id) on delete set NULL;
