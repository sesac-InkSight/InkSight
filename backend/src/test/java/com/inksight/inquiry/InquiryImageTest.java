package com.inksight.inquiry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:inquiryimage;MODE=MySQL")
@AutoConfigureMockMvc
class InquiryImageTest {
    @Autowired MockMvc mvc;
    @Autowired InquiryRepository inquiries;
    @Autowired JdbcTemplate jdbc;
    @Autowired InquiryService service;

    private static MockMultipartFile png(int width, int height) throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", out);
        return new MockMultipartFile("images", "screen.png", "image/png", out.toByteArray());
    }

    private ResultActions send(MockMultipartFile... images) throws Exception {
        var request = multipart("/api/inquiries").file(new MockMultipartFile("inquiry", "", "application/json",
                "{\"text\":\"화면이 깨져요\"}".getBytes("UTF-8")));
        for (MockMultipartFile image : images) {
            request.file(image);
        }
        return mvc.perform(request.with(csrf()));
    }

    private long imageId() {
        return jdbc.queryForObject("select max(image_id) from inquiry_image", Long.class);
    }

    @Test
    void imagesAreShrunkEncryptedAndShownOnlyToAdmin() throws Exception {
        send(png(3000, 100), png(10, 10)).andExpect(status().isCreated());

        long id = imageId();
        byte[] stored = jdbc.queryForObject("select data from inquiry_image where image_id = ?", byte[].class, id - 1);
        assertThat(new String(stored, 0, 6, "US-ASCII")).isEqualTo("INKENC"); // 평문 JPEG가 아니다

        mvc.perform(get("/api/admin/inquiries").with(user("a").roles("ADMIN")))
                .andExpect(jsonPath("$.items[0].imageIds.length()").value(2));
        byte[] jpeg = mvc.perform(get("/api/admin/inquiries/images/" + (id - 1)).with(user("a").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/jpeg"))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(ImageIO.read(new ByteArrayInputStream(jpeg)).getWidth()).isEqualTo(2576);

        mvc.perform(get("/api/admin/inquiries/images/" + id)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/inquiries/images/" + id).with(user("u").roles("USER")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/inquiries/images/999999").with(user("a").roles("ADMIN")))
                .andExpect(status().isNotFound());
    }

    @Test
    void onlyAdminDeletesAndImagesGoToo() throws Exception {
        send(png(1, 1)).andExpect(status().isCreated());
        long id = jdbc.queryForObject("select max(inquiry_id) from inquiry", Long.class);
        String url = "/api/admin/inquiries/" + id;

        mvc.perform(delete(url).with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(delete(url).with(user("u").roles("USER")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete(url).with(user("a").roles("ADMIN")).with(csrf())).andExpect(status().isNoContent());

        assertThat(inquiries.existsById(id)).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from inquiry_image where inquiry_id = ?", Integer.class, id))
                .isZero();
        mvc.perform(delete(url).with(user("a").roles("ADMIN")).with(csrf())).andExpect(status().isNotFound());
    }

    @Test
    void expiredInquiriesArePurgedWithImages() throws Exception {
        send(png(1, 1)).andExpect(status().isCreated());
        long old = jdbc.queryForObject("select max(inquiry_id) from inquiry", Long.class);
        send(png(1, 1)).andExpect(status().isCreated());
        long recent = jdbc.queryForObject("select max(inquiry_id) from inquiry", Long.class);
        String age = "update inquiry set created_at = ? where inquiry_id = ?";
        jdbc.update(age, LocalDateTime.now().minusDays(366), old);
        jdbc.update(age, LocalDateTime.now().minusDays(364), recent);

        service.purgeExpired();

        assertThat(inquiries.existsById(old)).isFalse();
        assertThat(inquiries.existsById(recent)).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from inquiry_image where inquiry_id = ?", Integer.class, old))
                .isZero();
    }

    @Test
    void moreThanThreeOrNotAnImageSavesNothing() throws Exception {
        long before = inquiries.count();

        send(png(1, 1), png(1, 1), png(1, 1), png(1, 1)).andExpect(status().isBadRequest());
        for (var bad : List.of(new byte[] {'G', 'I', 'F', '8'}, new byte[0])) {
            send(png(1, 1), new MockMultipartFile("images", "a.png", "image/png", bad))
                    .andExpect(status().isBadRequest());
        }

        assertThat(inquiries.count()).isEqualTo(before);
    }
}
