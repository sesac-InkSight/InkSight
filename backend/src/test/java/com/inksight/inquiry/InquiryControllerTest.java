package com.inksight.inquiry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:inquirytest;MODE=MySQL")
@AutoConfigureMockMvc
class InquiryControllerTest {
    @Autowired MockMvc mvc;
    @Autowired InquiryRepository inquiries;

    @Test
    void postSavesInquiryToDatabase() throws Exception {
        String res = mvc.perform(post("/api/inquiries").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category\":\"버그\",\"targetFunc\":\"부호 검토\",\"writer\":\"서울병원\",\"text\":\" 오류가 납니다 \"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andReturn().getResponse().getContentAsString();
        long id = Long.parseLong(res.replaceAll("\\D", ""));
        Inquiry saved = inquiries.findById(id).orElseThrow();
        assertEquals("오류가 납니다", saved.getText());
        assertEquals("버그", saved.getCategory());
        assertEquals("부호 검토", saved.getTargetFunc());
        assertEquals("서울병원", saved.getWriter());
        assertEquals(InquiryState.WAITING, saved.getState());
    }

    @Test
    void blankTextIsRejected() throws Exception {
        mvc.perform(post("/api/inquiries").contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"  \"}"))
                .andExpect(status().isBadRequest());
    }
}
