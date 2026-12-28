-- 없앤 사진 읽기(OCR)·문서 불러오기의 데이터와 구조를 지운다. 되돌릴 수 없다.
drop table ocr_job;
drop table ocr_usage;
alter table user drop column ocr_consent_at;
delete from ai_usage where feature = 'OCR';
