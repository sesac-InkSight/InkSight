package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.inksight.common.ApiException;
import com.inksight.common.AppProperties;
import com.inksight.common.CryptoConverter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 삭제·탈퇴와 다른 저장이 겹칠 때 내담자 기록 파일이 주인 없이 남지 않는지, 겹쳐 써도 깨지지 않는지 본다(#97) */
class ExamStorageRaceTest {
    @TempDir Path dir;

    private ExamStorage storage() {
        return new ExamStorage(new AppProperties(dir.toString(), null, null, null, null),
                new CryptoConverter("ZGV2LW9ubHktaW5rc2lnaHQta2V5LTMyYnl0ZXMhISE="));
    }

    private List<String> files() throws Exception {
        try (var all = Files.list(dir.resolve("exams"))) {
            return all.map(f -> f.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void aLateSaveDoesNotRecreateADeletedFile() throws Exception {
        ExamStorage s = storage();
        s.write("A-1.json", new ExamDocument());
        s.write("A-11.json", new ExamDocument());
        s.delete("A-1.json");
        assertThatThrownBy(() -> s.write("A-1.json", new ExamDocument())).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> s.write("이름-A-1.json", new ExamDocument())).isInstanceOf(ApiException.class);
        s.write("A-11.json", new ExamDocument());
        assertThat(files()).containsExactly("A-11.json");
    }

    /** 탈퇴가 옛 파일명을 읽은 뒤 이름 변경이 커밋되는 두 순서 */
    @Test
    void aRenameRacingWithADeleteLeavesNothing() throws Exception {
        ExamStorage s = storage();
        s.write("A-1.json", new ExamDocument());
        s.write("새이름-A-1.json", new ExamDocument());
        s.delete("A-1.json");
        s.moved("A-1.json", "새이름-A-1.json");
        assertThat(files()).isEmpty();

        s.write("A-2.json", new ExamDocument());
        s.write("새이름-A-2.json", new ExamDocument());
        s.moved("A-2.json", "새이름-A-2.json");
        s.delete("A-2.json");
        assertThat(files()).isEmpty();
    }

    @Test
    void concurrentWritesNeverBreakTheFile() {
        ExamStorage s = storage();
        s.write("A-1.json", new ExamDocument());
        IntStream.range(0, 400).parallel().forEach(i -> {
            if (i % 2 == 0) {
                ExamDocument doc = new ExamDocument();
                doc.setClientName("이름".repeat(i));
                s.write("A-1.json", doc);
            } else {
                s.read("A-1.json");
            }
        });
        assertThat(s.exists("A-1.json.tmp")).isFalse();
    }

    @Test
    void anUnreadableFileDoesNotStopTheStart() throws Exception {
        Files.createDirectories(dir.resolve("exams"));
        byte[] broken = {(byte) 0xff, (byte) 0xfe, 0, 1, (byte) 0x80};
        Files.write(dir.resolve("exams/B-1.json"), broken);
        Files.writeString(dir.resolve("exams/C-2.json"), "{\"clientCode\":\"C\"}");
        ExamStorage s = storage();
        assertThatCode(s::encryptPlainFiles).doesNotThrowAnyException();
        assertThat(Files.readAllBytes(dir.resolve("exams/B-1.json"))).isEqualTo(broken);
        assertThat(Files.readString(dir.resolve("exams/C-2.json"))).startsWith(CryptoConverter.PREFIX);
    }
}
