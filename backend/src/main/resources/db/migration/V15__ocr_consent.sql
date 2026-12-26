-- 사진 읽기 개인정보 수집에 동의한 때. 비어 있으면 아직 동의하지 않은 것이다. 탈퇴하면 계정 행과 함께 지워진다.
alter table user add column ocr_consent_at datetime(6);
