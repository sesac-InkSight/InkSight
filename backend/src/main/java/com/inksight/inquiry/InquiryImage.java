package com.inksight.inquiry;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 문의에 첨부한 이미지(암호화한 JPEG). 목록에서 내용까지 읽지 않도록 문의와는 번호로만 잇는다 */
@Entity
@Table(name = "inquiry_image")
@Getter
@NoArgsConstructor
public class InquiryImage {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "image_id")
    private Long id;

    @Column(name = "inquiry_id", nullable = false)
    private Long inquiryId;

    @Lob
    @Column(name = "data", nullable = false, columnDefinition = "mediumblob")
    private byte[] data;

    InquiryImage(Long inquiryId, byte[] data) {
        this.inquiryId = inquiryId;
        this.data = data;
    }
}
