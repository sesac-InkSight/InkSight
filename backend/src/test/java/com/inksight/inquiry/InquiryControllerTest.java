package com.inksight.inquiry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.security.test.context.support.WithMockUser;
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
        String res = mvc.perform(post("/api/inquiries").with(csrf()).contentType(MediaType.APPLICATION_JSON)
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
        mvc.perform(post("/api/inquiries").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"  \"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void adminPatchChangesState() throws Exception {
        Inquiry i = new Inquiry();
        i.setText("상태 변경 테스트");
        long id = inquiries.save(i).getId();
        mvc.perform(patch("/api/admin/inquiries").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":" + id + ",\"state\":\"RESOLVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("RESOLVED"));
        assertEquals(InquiryState.RESOLVED, inquiries.findById(id).orElseThrow().getState());
    }

    @Test
    void patchWithoutAdminIsRejected() throws Exception {
        mvc.perform(patch("/api/admin/inquiries").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":1,\"state\":\"RESOLVED\"}"))
                .andExpect(status().is4xxClientError());
    }
}
