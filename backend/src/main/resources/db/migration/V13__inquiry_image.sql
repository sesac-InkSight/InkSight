-- 문의에 첨부한 화면 캡처. 서버가 JPEG로 다시 저장한 것을 암호화해 둔다
create table inquiry_image (
    image_id   bigint     not null auto_increment,
    inquiry_id bigint     not null,
    data       mediumblob not null,
    primary key (image_id),
    constraint fk_inquiry_image_inquiry foreign key (inquiry_id) references inquiry (inquiry_id) on delete cascade
);
