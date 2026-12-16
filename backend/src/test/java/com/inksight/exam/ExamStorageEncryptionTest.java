package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.common.AppProperties;
import com.inksight.common.CryptoConverter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExamStorageEncryptionTest {
    private static final String KEY = "ZGV2LW9ubHktaW5rc2lnaHQta2V5LTMyYnl0ZXMhISE=";

    @TempDir
    Path tmp;

    private ExamStorage storage() {
        return new ExamStorage(new AppProperties(tmp.toString(), null, null, null, null), new CryptoConverter(KEY));
    }

    @Test
    void writesEncryptedAndReadsBack() throws Exception {
        ExamStorage s = storage();
        ExamDocument d = new ExamDocument();
        d.setClientCode("C-1");
        var reply = new ExamDocument.Response();
        reply.setResponse("보존할 반응");
        d.setResponses(java.util.List.of(reply));
        s.write("a.json", d);
        String raw = Files.readString(tmp.resolve("exams/a.json"), StandardCharsets.UTF_8);
        assertThat(raw).startsWith("enc:v1:").doesNotContain("보존할 반응").doesNotContain("clientName");
        assertThat(s.read("a.json").getResponses().getFirst().getResponse()).isEqualTo("보존할 반응");
    }

    @Test
    void encryptsLegacyPlainFilesAtStartupOnce() throws Exception {
        Files.createDirectories(tmp.resolve("exams"));
        Files.writeString(tmp.resolve("exams/old.json"), "{\"clientCode\":\"C-9\",\"clientName\":\"이름\",\"responses\":[]}");
        ExamStorage s = storage(); // 생성자 뒤 @PostConstruct는 Spring이 부르므로 직접 호출
        assertThat(s.read("old.json").getClientCode()).isEqualTo("C-9"); // 평문도 읽힌다
        assertThat(s.encryptPlainFiles()).isEqualTo(1);
        assertThat(Files.readString(tmp.resolve("exams/old.json"))).startsWith("enc:v1:").doesNotContain("이름");
        assertThat(s.read("old.json").getClientCode()).isEqualTo("C-9");
        assertThat(s.encryptPlainFiles()).isZero(); // 이미 암호화된 파일은 건드리지 않는다
    }

    @Test
    void bytesRoundTripAndPlainPassThrough() {
        CryptoConverter c = new CryptoConverter(KEY);
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
        byte[] enc = c.encryptBytes(jpeg);
        assertThat(c.isEncryptedBytes(enc)).isTrue();
        assertThat(enc).isNotEqualTo(jpeg);
        assertThat(c.decryptBytes(enc)).isEqualTo(jpeg);
        assertThat(c.decryptBytes(jpeg)).isEqualTo(jpeg); // 암호화 도입 전의 평문 사진
        enc[enc.length - 1] ^= 1; // 변조하면 복호화가 실패해야 한다
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> c.decryptBytes(enc));
    }
}
