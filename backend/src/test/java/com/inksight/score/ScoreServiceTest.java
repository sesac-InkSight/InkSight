package com.inksight.score;

import com.inksight.common.ApiException;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamFile;
import com.inksight.exam.ExamFileRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:scoretest;MODE=MySQL")
@AutoConfigureMockMvc
public class ScoreServiceTest {
    private static final long ID = 999L;

    @Autowired private ScoreService scoreService;
    @Autowired private ExamSummaryRepository summaryRepository;
    @Autowired private ExamFileRepository examRepository;

    private ExamDocument doc;

    @BeforeEach
    void setUp() {
        doc = new ExamDocument();
        doc.setId(ID);
        doc.setClientCode("C-1");
        doc.setExamDate("2026-12-13");
        ExamDocument.Response r = new ExamDocument.Response();
        r.setNo(1);
        r.setCard("I");
        r.setResponse("나비");
        doc.getResponses().add(r);
    }

    @Test
    @DisplayName("ExamSummaryDto 엔티티 사이의 변환")
    void examSummaryDtoTest() {
        // 1. 엔티티 -> DTO
        ExamSummary summary = makeSummary(0);

        ExamSummaryDto dto = ExamSummaryDto.from(summary);
        assertEquals(0L, dto.getExamId());
        assertNotNull(dto.getLocation().get("DQ"));
        assertEquals(6, ((Map<String, Integer>)dto.getLocation().get("DQ")).get("+"));

        // 2. DTO -> 엔티티
        ExamSummary newSummary = dto.toEntity();
        assertEquals(0L, newSummary.getExam().getId());
        assertNotNull(newSummary.getSpecialIndices());
    }

    @Test
    @DisplayName("요약표 수정 테스트")
    void saveOverrides() {
        ExamFile examFile = new ExamFile();
        // TODO : ExamFile 저장하고 외래키

        ExamSummary summary = summaryRepository.save(makeSummary(ID));
        doc.setSummary(ExamSummaryDto.from(summary));

        ExamSummaryDto overrides = new ExamSummaryDto();

        Map<String, Object> core = Map.of("R", 20, "EA", 8.0); // 올바른 변경값
        overrides.setCore(core);

        // 형식에 맞지 않는 수정을 하려고 하면 ApiException(BadRequest) 가 던져진다.
        Map<String, Object> ideation = Map.of("Lv2", "aaa"); // 잘못된 변경값
        overrides.setIdeation(ideation);

        assertThrows(ApiException.class,
            () -> scoreService.saveOverrides(ID, overrides));

        ExamSummaryDto result1 = ExamSummaryDto.from(summaryRepository.findByExamId(ID));
        assertNotEquals(core.get("R"), result1.getLocation().get("R"));

        // 형식에 맞게 수정하면 수정된다.
        ideation = Map.of("Lv2", 2);
        overrides.setIdeation(ideation);

        scoreService.saveOverrides(ID, overrides);

        ExamSummaryDto result2 = ExamSummaryDto.from(summaryRepository.findByExamId(ID));
        assertEquals(core.get("R"), result2.getLocation().get("R"));
        assertEquals(core.get("EA"), result2.getLocation().get("EA"));
        assertEquals(ideation.get("Lv2"), result2.getIdeation().get("Lv2"));
    }

    private ExamSummary makeSummary(long id) {
        ExamSummary summary = new ExamSummary();
        ExamFile exam = new ExamFile();
        exam.setId(id);
        summary.setExam(exam);
        summary.setLocation("""
            {"Zf":12,"ZSum":38.5,"ZEst":38.0,"W":8,"D":10,"W+D":18,"Dd":3,"S":4,"DQ":{"+":6,"o":13,"v/+":1,"v":1}}"""
        );
        summary.setFq("""
            {"FQx":{"+":1,"o":12,"u":5,"-":3,"none":0},
            "MQual":{"+":1,"o":3,"u":1,"-":0,"none":0},
            "W+D":{"+":1,"o":11,"u":4,"-":2,"none":0}}"""
        );
        summary.setDeterminants("""
            {"blends": ["M.FC", "FM.CF", "m.YF"],
              "single": {
                "M": 3, "FM": 2, "m": 1, "FC": 2, "CF": 1, "C": 0, "Cn": 0, "FC'": 1, "C'F": 0, "C'": 0, "FT": 1, "TF": 0, "T": 0,
                "FV": 0, "VF": 0, "V": 0, "FY": 1, "YF": 0, "Y": 0, "Fr": 0, "rF": 0, "FD": 1, "F": 7
              },
              "pair": 6
            }"""
        );
        summary.setContents("""
            {"H":3,"(H)":1,"Hd":1,"(Hd)":0,"Hx":0,"A":8,"(A)":1,"Ad":2,"(Ad)":0,"An":1,"Art":1,"Ay":0,
            "Bl":0,"Bt":2,"Cg":2,"Cl":0,"Ex":0,"Fd":0,"Fi":1,"Ge":0,"Hh":1,"Ls":1,"Na":0,"Sc":1,"Sx":0,"Xy":0,"Id":1}"""
        );
        summary.setApproach("""
            {"I":["W","D"],"II":["D","DS"],"III":["D"],"IV":["W"],"V":["W"],"VI":["D","Dd"],
            "VII":["W"],"VIII":["W","D"],"IX":["DdS"],"X":["W","D","D"]}"""
        );
        summary.setSpecialScores("""
            {"DV":{"lv1":1,"lv2":0},"INC":{"lv1":1,"lv2":0},"DR":{"lv1":0,"lv2":1},"FAB":{"lv1":0,"lv2":0},
            "ALOG":0,"CONTAM":0,"raw_sum6":3,"wsum6":11,"AB":0,"AG":1,"COP":2,"CP":0,"GHR":4,"PHR":2,"MOR":1,"PER":0,"PSV":0}"""
        );
        summary.setCore("""
            {"R":21,"L":0.5,"EB":{"left":4,"right":3.5},"EA":7.5,"EBPer":null,"eb":{"left":3,"right":3},"es":6,
            "D":0,"adj_es":6,"adj_D":0,"FM":2,"m":1,"SumC'":1,"SumT":1,"SumV":0,"SumY":1}"""
        );
        summary.setIdeation("""
            {"a:p":{"left":5,"right":2},"Ma:Mp":{"left":3,"right":1},"intellect":1,"MOR":1,
            "sum6":3,"lv2":1,"wsum6":11,"M-":0,"M_none":0}"""
        );
        summary.setAffect("""
            {"FC:CF+C":{"left":2,"right":1},"pure_C":0,"SumC':WSumC":{"left":1,"right":3.5},"Afr":0.62
            ,"S":4,"blends:R":{"left":3,"right":21},"CP":0}"""
        );
        summary.setMediation("""
            {"XA%":0.86,"WDA%":0.89,"X-%":0.14,"S-":1,"P":6,"X+%":0.62,"Xu%":0.24}"""
        );
        summary.setProcessing("""
            {"Zf":12,"W:D:Dd":"8:10:3","W:M":{"left":8,"right":4},"Zd":0.5,"PSV":0,"DQ+":6,"DQv":1}"""
        );
        summary.setInterpersonal("""
            {"COP":2,"AG":1,"a:p":{"left":5,"right":2},"Food":0,"SumT":1,"human_cont":5,"pure_H":3,
            "PER":0,"isolate_R":0.14,"GHR:PHR":{"left":4,"right":2}}"""
        );
        summary.setSelfPerception("""
            {"egocentricity":0.29,"Fr+rF":0,"SumV":0,"FD":1,"An+Xy":1,"MOR":1,"H:(H)+Hd+(Hd)":{"left":3,"right":2}}"""
        );
        summary.setSpecialIndices("""
            {"PTI":{"score":1,"max":5,"positive":false,"met":["WSum6>17"]},"DEPI":{"score":3,"max":7,"positive":false,"met":[]},
            "CDI":{"score":2,"max":5,"positive":false,"met":[]},"S-CON":{"score":4,"max":12,"positive":false,"met":[]},
            "HVI":{"positive":false,"met":[]},"OBS":{"positive":false,"met":[]}}"""
        );

        return summary;
    }
}
