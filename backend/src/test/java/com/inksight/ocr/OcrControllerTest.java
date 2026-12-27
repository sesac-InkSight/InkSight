package com.inksight.ocr;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:ocrtest;MODE=MySQL", "inksight.ai.ocr-provider=dummy", "inksight.ocr-limit-per-account=0"})
@AutoConfigureMockMvc
@WithMockUser(roles = "USER") // 사진 읽기는 로그인한 사람만 쓴다
class OcrControllerTest {
    @Autowired
    MockMvc mvc;
    @Autowired
    ExamService exams;
    @Autowired
    OcrJobRepository jobs;
    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbc;

    private MockHttpSession here;
    private TestingAuthenticationToken me;

    @BeforeEach
    private void signUp() throws Exception {
        String email = UUID.randomUUID().toString().substring(0, 5) + "@hospital.com";
        here = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + email + "\",\"password\":\"" + "test1234" + "\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());

        me = new TestingAuthenticationToken(email, null, "ROLE_USER");
        TestSecurityContextHolder.setAuthentication(me);
        mvc.perform(post("/api/ocr/consent").with(csrf()).session(here)).andExpect(status().isNoContent());
        TestSecurityContextHolder.setAuthentication(me); // 요청이 끝나면 지워지므로 다시 둔다
    }

    private static byte[] png(int w, int h) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB), "png", o);
        return o.toByteArray();
    }

    private long newExam() {
        TestSecurityContextHolder.setAuthentication(me); // 요청이 끝나면 로그인 상태가 지워지므로 다시 건다
        return exams.create(new CreateExamRequest("O-" + System.nanoTime(), null, "2026-12-13")).getId();
    }

    @Test
    void uploadCreatesJobThenDummyFinishes() throws Exception {
        long exam = newExam();
        var res = mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam))
                        .file(new MockMultipartFile("file", "a.png", "image/png", png(3000, 1000))))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").exists())
                .andReturn().getResponse().getContentAsString();
        long id = JsonMapper.builder().build().readTree(res).get("id").asLong();

        String state = "";
        for (int i = 0; i < 50 && !state.equals("DONE"); i++) {
            Thread.sleep(100);
            state = JsonMapper.builder().build().readTree(
                    mvc.perform(get("/api/ocr/" + id).session(here)).andReturn().getResponse().getContentAsString())
                    .get("status").asString();
        }
        assertThat(state).isEqualTo("DONE");
        mvc.perform(get("/api/ocr/" + id).session(here))
                .andExpect(jsonPath("$.result.cards[0].cardNo").value(1))
                .andExpect(jsonPath("$.result.cards[0].responses[1].needsReview").value(true));

        // 사진은 긴 변 2576px 이하 JPEG로 저장되고, 결과 원본은 암호화되어 DB에 들어간다
        var img = ImageIO.read(new java.io.ByteArrayInputStream(
                mvc.perform(get("/api/ocr/" + id + "/image").session(here)).andReturn().getResponse().getContentAsByteArray()));
        assertThat(img.getWidth()).isEqualTo(OcrService.MAX_SIDE);
        String path = jdbc.queryForObject("select image_path from ocr_job where ocr_id = ?", String.class, id);
        byte[] onDisk = java.nio.file.Files.readAllBytes(java.nio.file.Path.of(path));
        assertThat(onDisk[0] & 0xFF).as("디스크의 사진은 JPEG 그대로가 아니다").isNotEqualTo(0xFF);
        assertThat(new String(onDisk, 0, 6, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("INKENC");
        String stored = jdbc.queryForObject("select raw_result from ocr_job where ocr_id = ?", String.class, id);
        assertThat(stored).startsWith("enc:v1:");
    }

    private long uploadAndWait(long exam) throws Exception {
        var res = mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam))
                .file(new MockMultipartFile("file", "a.png", "image/png", png(100, 100)))).andReturn().getResponse().getContentAsString();
        long id = JsonMapper.builder().build().readTree(res).get("id").asLong();
        for (int i = 0; i < 50; i++) {
            Thread.sleep(100);
            String st = JsonMapper.builder().build().readTree(
                    mvc.perform(get("/api/ocr/" + id).session(here)).andReturn().getResponse().getContentAsString()).get("status").asString();
            if (st.equals("DONE")) return id;
        }
        throw new AssertionError("not done");
    }

    @Test
    void confirmAppendsToRecordOnceAndKeepsExisting() throws Exception {
        long exam = newExam();
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType("application/json")
                .content("{\"examId\":" + exam + ",\"responses\":[{\"card\":\"I\",\"response\":\"기존\"}]}"))
                .andExpect(status().isOk());
        long job = uploadAndWait(exam);
        // 초안 단계에서는 기록에 들어가지 않는다
        mvc.perform(get("/api/record").session(here).param("examId", String.valueOf(exam)))
                .andExpect(jsonPath("$.responses.length()").value(1));
        String body = "{\"jobIds\":[" + job + "],\"cards\":[{\"cardNo\":3,\"responses\":[{\"responseText\":\" 나비 \",\"inquiryText\":\"대칭이라서\"},"
                + "{\"responseText\":\"  \",\"inquiryText\":\"\"}]},"
                + "{\"cardNo\":2,\"responses\":[{\"responseText\":\"곰\",\"inquiryText\":\"\"}]}]}";
        mvc.perform(post("/api/ocr/confirm").with(csrf()).session(here).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.added").value(2));
        // 카드 순서대로 정렬되고 기존 반응은 그대로다
        mvc.perform(get("/api/record").session(here).param("examId", String.valueOf(exam)))
                .andExpect(jsonPath("$.responses.length()").value(3))
                .andExpect(jsonPath("$.responses[0].response").value("기존"))
                .andExpect(jsonPath("$.responses[1].card").value("II"))
                .andExpect(jsonPath("$.responses[1].response").value("곰"))
                .andExpect(jsonPath("$.responses[2].card").value("III"))
                .andExpect(jsonPath("$.responses[2].response").value("나비"))
                .andExpect(jsonPath("$.responses[2].inquiry").value("대칭이라서"));
        // 같은 사진은 두 번 넣을 수 없다
        mvc.perform(post("/api/ocr/confirm").with(csrf()).session(here).contentType("application/json").content(body))
                .andExpect(status().isConflict());
    }

    @Test
    void confirmSeveralPhotosAtOnceAndOnlyWithinSameExam() throws Exception {
        long exam = newExam();
        long other = newExam();
        long j1 = uploadAndWait(exam);
        long j2 = uploadAndWait(exam);
        long jo = uploadAndWait(other);
        String cards = "\"cards\":[{\"cardNo\":1,\"responses\":[{\"responseText\":\"박쥐\",\"inquiryText\":\"\"}]}]";
        // 다른 검사의 사진이 섞이면 아무것도 넣지 않는다
        mvc.perform(post("/api/ocr/confirm").with(csrf()).session(here).contentType("application/json")
                .content("{\"jobIds\":[" + j1 + "," + jo + "]," + cards + "}")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/record").session(here).param("examId", String.valueOf(exam))).andExpect(jsonPath("$.responses.length()").value(0));
        mvc.perform(post("/api/ocr/confirm").with(csrf()).session(here).contentType("application/json")
                .content("{\"jobIds\":[" + j1 + "," + j2 + "]," + cards + "}")).andExpect(status().isOk());
        // 두 사진 모두 확정 처리되어 다시 넣을 수 없다
        for (long j : new long[] {j1, j2}) {
            mvc.perform(post("/api/ocr/confirm").with(csrf()).session(here).contentType("application/json")
                    .content("{\"jobIds\":[" + j + "]," + cards + "}")).andExpect(status().isConflict());
        }
    }

    @Test
    void confirmRejectsBadInput() throws Exception {
        long exam = newExam();
        long job = uploadAndWait(exam);
        String[] bad = {
            "{\"jobIds\":[" + job + "],\"cards\":[{\"cardNo\":11,\"responses\":[{\"responseText\":\"a\",\"inquiryText\":\"\"}]}]}",
            "{\"jobIds\":[" + job + "],\"cards\":[{\"cardNo\":2,\"responses\":[{\"responseText\":\"\",\"inquiryText\":\"\"}]}]}",
            "{\"jobIds\":[" + job + "],\"cards\":[]}",
            "{\"jobIds\":[" + job + "],\"cards\":[{\"cardNo\":2,\"responses\":[{\"responseText\":\"" + "가".repeat(201) + "\",\"inquiryText\":\"\"}]}]}",
            // 한 카드가 잘못이면 다른 카드도 넣지 않는다
            "{\"jobIds\":[" + job + "],\"cards\":[{\"cardNo\":2,\"responses\":[{\"responseText\":\"ok\",\"inquiryText\":\"\"}]},"
                + "{\"cardNo\":3,\"responses\":[{\"responseText\":\"" + "가".repeat(201) + "\",\"inquiryText\":\"\"}]}]}"
        };
        for (String b : bad) {
            mvc.perform(post("/api/ocr/confirm").with(csrf()).session(here).contentType("application/json").content(b))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(get("/api/record").session(here).param("examId", String.valueOf(exam)))
                .andExpect(jsonPath("$.responses.length()").value(0));
    }

    @Test
    void statusReportsUnavailableInDummyMode() throws Exception {
        // 테스트 환경은 더미 모드라 AI 서버로 읽을 수 없다고 알려야 한다
        mvc.perform(get("/api/ocr/status").session(here)).andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.reason").value("PROVIDER_OFF"));
    }

    private static byte[] bigBinaryPng(int w, int h) throws Exception {
        // 한 색으로 채운 1비트 PNG: 파일은 작지만 풀면 화소가 매우 많다(압축 폭탄 모양)
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(w, h, BufferedImage.TYPE_BYTE_BINARY), "png", o);
        return o.toByteArray();
    }

    @Test
    void rejectsPhotoWithTooManyPixelsWithoutDecodingIt() throws Exception {
        long exam = newExam();
        byte[] bomb = bigBinaryPng(12000, 9000); // 1억 8백만 화소
        assertThat(bomb.length).isLessThan(10 * 1024 * 1024);
        mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam)).file(new MockMultipartFile("file", "b.png", "image/png", bomb)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("너무 큽니다")));
    }

    @Test
    void shrinksLargePhotoWhileReadingInsteadOfLoadingFullSize() throws Exception {
        long exam = newExam();
        byte[] big = bigBinaryPng(8000, 6000); // 4,800만 화소: 거절 기준 아래, 긴 변은 상한의 3배
        var res = mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam)).file(new MockMultipartFile("file", "b.png", "image/png", big)))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        long id = JsonMapper.builder().build().readTree(res).get("id").asLong();
        var img = ImageIO.read(new java.io.ByteArrayInputStream(
                mvc.perform(get("/api/ocr/" + id + "/image").session(here)).andReturn().getResponse().getContentAsByteArray()));
        assertThat(Math.max(img.getWidth(), img.getHeight())).isEqualTo(OcrService.MAX_SIDE);
        assertThat((double) img.getWidth() / img.getHeight()).isCloseTo(8000.0 / 6000.0, org.assertj.core.data.Offset.offset(0.01));
    }

    @Test
    void rejectsBrokenImageWithMessageNotServerError() throws Exception {
        long exam = newExam();
        byte[] png = png(50, 50);
        byte[] broken = java.util.Arrays.copyOf(png, png.length / 2);
        mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam)).file(new MockMultipartFile("file", "c.png", "image/png", broken)))
                .andExpect(status().isBadRequest());
    }

    /** 왼쪽 절반 빨강, 오른쪽 절반 파랑인 가로 사진(300x100) JPEG에 EXIF 방향 값을 넣는다 */
    private static byte[] jpegWithOrientation(int orientation, boolean littleEndian) throws Exception {
        BufferedImage im = new BufferedImage(300, 100, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 300; x++) {
            for (int y = 0; y < 100; y++) {
                im.setRGB(x, y, x < 150 ? 0xFF0000 : 0x0000FF);
            }
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(im, "jpg", o);
        byte[] j = o.toByteArray();
        java.nio.ByteBuffer e = java.nio.ByteBuffer.allocate(36).order(java.nio.ByteOrder.BIG_ENDIAN);
        e.put((byte) 0xFF).put((byte) 0xE1).putShort((short) 34).put("Exif\0\0".getBytes());
        java.nio.ByteBuffer tiff = java.nio.ByteBuffer.allocate(26).order(littleEndian ? java.nio.ByteOrder.LITTLE_ENDIAN : java.nio.ByteOrder.BIG_ENDIAN);
        tiff.put((byte) (littleEndian ? 'I' : 'M')).put((byte) (littleEndian ? 'I' : 'M')).putShort((short) 42).putInt(8);
        tiff.putShort((short) 1).putShort((short) 0x0112).putShort((short) 3).putInt(1).putShort((short) orientation).putShort((short) 0).putInt(0);
        e.put(tiff.array(), 0, 26);
        byte[] seg = e.array();
        byte[] out = new byte[j.length + seg.length];
        System.arraycopy(j, 0, out, 0, 2); // SOI
        System.arraycopy(seg, 0, out, 2, seg.length);
        System.arraycopy(j, 2, out, 2 + seg.length, j.length - 2);
        return out;
    }

    private BufferedImage storedImageOf(byte[] upload) throws Exception {
        long exam = newExam();
        var res = mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam))
                        .file(new MockMultipartFile("file", "p.jpg", "image/jpeg", upload)))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        long id = JsonMapper.builder().build().readTree(res).get("id").asLong();
        return ImageIO.read(new java.io.ByteArrayInputStream(
                mvc.perform(get("/api/ocr/" + id + "/image").session(here)).andReturn().getResponse().getContentAsByteArray()));
    }

    private static boolean isRed(int rgb) { return ((rgb >> 16) & 0xFF) > 150 && (rgb & 0xFF) < 100; }
    private static boolean isBlue(int rgb) { return (rgb & 0xFF) > 150 && ((rgb >> 16) & 0xFF) < 100; }

    @Test
    void exifOrientationIsAppliedSoPhotoStandsUpright() throws Exception {
        // 6 = 시계 방향 90도: 가로 사진(왼쪽 빨강)이 세워져 빨강이 위로 간다
        var six = storedImageOf(jpegWithOrientation(6, false));
        assertThat(six.getWidth()).isEqualTo(100);
        assertThat(six.getHeight()).isEqualTo(300);
        assertThat(isRed(six.getRGB(50, 20))).isTrue();
        assertThat(isBlue(six.getRGB(50, 280))).isTrue();
        // 8 = 반시계 방향 90도(리틀 엔디언 EXIF): 빨강이 아래로 간다
        var eight = storedImageOf(jpegWithOrientation(8, true));
        assertThat(eight.getWidth()).isEqualTo(100);
        assertThat(isBlue(eight.getRGB(50, 20))).isTrue();
        assertThat(isRed(eight.getRGB(50, 280))).isTrue();
        // 3 = 180도: 크기는 그대로, 빨강이 오른쪽으로 간다
        var three = storedImageOf(jpegWithOrientation(3, false));
        assertThat(three.getWidth()).isEqualTo(300);
        assertThat(isBlue(three.getRGB(20, 50))).isTrue();
        assertThat(isRed(three.getRGB(280, 50))).isTrue();
        // 2 = 좌우 뒤집기
        var two = storedImageOf(jpegWithOrientation(2, false));
        assertThat(isBlue(two.getRGB(20, 50))).isTrue();
        // 1 = 그대로
        var one = storedImageOf(jpegWithOrientation(1, false));
        assertThat(one.getWidth()).isEqualTo(300);
        assertThat(isRed(one.getRGB(20, 50))).isTrue();
    }

    @Test
    void brokenOrMissingExifIsIgnored() {
        assertThat(ExifOrientation.of(null)).isEqualTo(1);
        assertThat(ExifOrientation.of(new byte[] {1, 2, 3})).isEqualTo(1);
        byte[] cut = java.util.Arrays.copyOf(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1, 0, 34, 'E', 'x', 'i', 'f', 0, 0, 'M', 'M'}, 14);
        assertThat(ExifOrientation.of(cut)).isEqualTo(1);
    }

    @Test
    void rejectsNonImageAndUnknownExam() throws Exception {
        long exam = newExam();
        mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam))
                        .file(new MockMultipartFile("file", "a.txt", "text/plain", "hello world".getBytes())))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", "99999999")
                        .file(new MockMultipartFile("file", "a.png", "image/png", png(10, 10))))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/ocr/99999999").session(here)).andExpect(status().isNotFound());
    }

    @Test
    void extractJsonToleratesFencesAndRejectsGarbage() {
        assertThat(OcrService.extractJson("```json\n{\"a\":1}\n```")).isEqualTo("{\"a\":1}");
        assertThat(OcrService.extractJson("읽을 수 없습니다")).isNull();
        assertThat(OcrService.extractJson("{not json}")).isNull();
    }

    private void upload(long exam, int expectedStatus) throws Exception {
        mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam))
                        .file(new MockMultipartFile("file", "a.png", "image/png", png(100, 100))))
                .andExpect(status().is(expectedStatus));
    }

    @Test
    void eleventhOpenPhotoIsRejected() throws Exception {
        long exam = newExam();
        for (int i = 0; i < 10; i++) {
            upload(exam, 202);
        }
        upload(exam, 409);
        upload(newExam(), 202); // 다른 검사는 영향받지 않는다
    }

    @Test
    void failedAndConfirmedJobsDoNotCountTowardTheLimit() throws Exception {
        long exam = newExam();
        for (int i = 0; i < 10; i++) {
            upload(exam, 202);
        }
        jdbc.update("update ocr_job set status = 'FAILED' where exam_id = ?", exam);
        upload(exam, 202);
    }

    @Test
    void deletingPhotosFreesTheLimitAndRemovesTheFile() throws Exception {
        long exam = newExam();
        long first = uploadAndWait(exam);
        java.nio.file.Path image = java.nio.file.Path.of(jobs.findById(first).orElseThrow().getImagePath());
        assertThat(image).exists();
        for (int i = 0; i < 9; i++) {
            upload(exam, 202);
        }
        upload(exam, 409); // 10장이 차 있다
        mvc.perform(delete("/api/ocr/" + first).with(csrf()).session(here)).andExpect(status().isNoContent());
        assertThat(image).doesNotExist();
        mvc.perform(get("/api/ocr/" + first).session(here)).andExpect(status().isNotFound());
        upload(exam, 202); // 지운 만큼 다시 올릴 수 있다
    }

    @Test
    void confirmedPhotoCannotBeDeletedAndUnknownIsNotFound() throws Exception {
        long exam = newExam();
        long job = uploadAndWait(exam);
        mvc.perform(post("/api/ocr/confirm").with(csrf()).session(here).contentType("application/json")
                .content("{\"jobIds\":[" + job + "],\"cards\":[{\"cardNo\":1,\"responses\":[{\"responseText\":\"나비\",\"inquiryText\":\"\"}]}]}"))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/ocr/" + job).with(csrf()).session(here)).andExpect(status().isConflict());
        mvc.perform(delete("/api/ocr/99999999").with(csrf()).session(here)).andExpect(status().isNotFound());
    }

    @Test
    void enteringTheScreenDiscardsOpenJobsOfThatExamOnly() throws Exception {
        long exam = newExam();
        long other = newExam();
        long confirmed = uploadAndWait(exam);
        mvc.perform(post("/api/ocr/confirm").with(csrf()).session(here).contentType("application/json")
                .content("{\"jobIds\":[" + confirmed + "],\"cards\":[{\"cardNo\":1,\"responses\":[{\"responseText\":\"나비\",\"inquiryText\":\"\"}]}]}"))
                .andExpect(status().isOk());
        long left1 = uploadAndWait(exam);
        long left2 = uploadAndWait(exam);
        long keep = uploadAndWait(other);
        java.nio.file.Path image = java.nio.file.Path.of(jobs.findById(left1).orElseThrow().getImagePath());

        mvc.perform(delete("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.discarded").value(2));

        assertThat(image).doesNotExist();
        assertThat(jobs.existsById(left1)).isFalse();
        assertThat(jobs.existsById(left2)).isFalse();
        assertThat(jobs.existsById(confirmed)).isTrue(); // 기록에 추가한 작업은 남긴다
        assertThat(jobs.existsById(keep)).isTrue(); // 다른 검사는 건드리지 않는다
    }
}
