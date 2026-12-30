package com.inksight.coding;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** 부호 규칙 시험. 근거는 로르샤하 워크북 쪽수로 적는다. */
class CodeLineTest {

    @Test
    void readsAreaNumbersAndSeparatedQualitySymbols() {
        for (String input : java.util.List.of("D1o Mao A", "D1 o Ma o A")) {
            CodeLine code = CodeLine.parse(input);
            assertEquals("D", code.location);
            assertEquals("D1", code.areaCode);
            assertEquals("o", code.dq);
            assertEquals("o", code.fq);
            assertEquals("D1o Mao A", code.format());
        }
        assertEquals("Dd99v CFo Na", CodeLine.parse("Dd99 v CF o Na").format());
        assertEquals("WSo Fo A 1.0", CodeLine.parse("WS o F o A 1.0").format());
        assertEquals("D1o Ma.FCo A", CodeLine.parse("D1 o Ma.FC o A").format());
        assertThrows(CodeLine.CodeFormatException.class, () -> CodeLine.parseForCalculation("D1 Fo A"));
        assertThrows(CodeLine.CodeFormatException.class, () -> CodeLine.parseForCalculation("D1o F A"));
    }

    private static void ok(String card, String code) {
        assertDoesNotThrow(() -> CodeLine.parse(code).validateFor(card), code);
    }

    private static void bad(String card, String code) {
        assertThrows(CodeLine.CodeFormatException.class, () -> CodeLine.parse(code).validateFor(card), code);
    }

    @Test
    void ghrPhrFollowsTable7_1() {
        // 워크북 111쪽의 예
        assertEquals("PHR", CodeLine.parse("D+ Ma.FYo 2 H,Cg P 3.0 FABCOM1").expectedHumanCode("III"));
        assertEquals("GHR", CodeLine.parse("DSo FC'o (Hd)").expectedHumanCode("IX"));
        assertEquals("PHR", CodeLine.parse("W+ FMa.FCo 2 A,Bt 4.5 COP ALOG").expectedHumanCode("VIII"));
        assertEquals("GHR", CodeLine.parse("D+ Ma.mpo 2 Hd,Art P 3.0 DV1").expectedHumanCode("VII"));
        assertEquals("GHR", CodeLine.parse("Do Fo H").expectedHumanCode("I"));
        assertEquals("PHR", CodeLine.parse("Do Fo Hd").expectedHumanCode("I"));
        // 인간표상 반응이 아니면 둘 다 붙이지 않는다
        assertNull(CodeLine.parse("Wo Fo A 1.0").expectedHumanCode("I"));
        assertEquals("GHR", CodeLine.parse("D+ FMao 2 A P 3.0 COP").expectedHumanCode("II"));
    }

    @Test
    void humanCodeRequiredAndOnlyForHumanResponses() {
        ok("I", "Do Fo H GHR");
        bad("I", "Do Fo H");
        bad("I", "Do Fo H PHR");
        bad("I", "Wo Fo A 1.0 GHR");
    }

    @Test
    void pairNotWithReflection() { // 71쪽
        ok("VIII", "W+ FMa.Fro A,Na P 4.5");
        bad("VIII", "W+ FMa.Fro 2 A,Na P 4.5");
    }

    @Test
    void agCopNeedMovement() { // 108쪽
        ok("III", "D+ Mao 2 H P 3.0 COP GHR");
        bad("III", "D+ Fo 2 H P 3.0 COP GHR");
    }

    @Test
    void zRules() { // 92쪽
        bad("II", "Dv C Bl 3.0");          // 형태 없는 반응
        bad("I", "Wv Fu Cl 1.0");          // Wv
        bad("I", "Wo Fo A");               // v 아닌 W에는 ZW
        ok("IV", "Wv TFu Na");             // Wv에는 Z 없음
    }

    @Test
    void movementActivePassiveWrittenAsAp() { // 61쪽
        bad("III", "D+ Ma.Mpo 2 H P 3.0 GHR");
        ok("III", "D+ Ma-po 2 H P 3.0 GHR");
    }

    @Test
    void noChromaticColorOnAchromaticCards() {
        bad("I", "Do FCo A");
        ok("II", "Do FCo A");
        ok("I", "Do FC'o A");
    }

    @Test
    void popularMayHaveMinusFormQuality() {
        // 교육용 매뉴얼 정답 부호에 P이면서 형태질 -인 예가 있어 막지 않는다
        ok("III", "D+ Mp- 2 H,Cg P 3.0 PHR");
    }

    @Test
    void zOnlyWhenOrganized() {
        // 결정도 Z: Do·흰 공간 없는 Dd o에는 Z가 없다. 흰 공간을 함께 쓴 DSo는 ZS가 될 수 있다(워크북 정답 78)
        bad("I", "Do Fo A 4.0");
        ok("II", "DSo FDo An 4.5 DV1");
        ok("II", "Dd+ mpu Hh 3.0");
    }

    @Test
    void colorNamingStandsAlone() {
        ok("VIII", "Wv Cn Art");
        bad("VIII", "Wv Cn.CF Art");
    }

    @Test
    void contamExcludesOtherCombinationScores() {
        ok("VI", "Do Fu (A) CONTAM");
        bad("VI", "Do Fu (A) CONTAM INCOM1");
    }

    @Test
    void colorProjectionHasNoChromaticDeterminant() {
        ok("IV", "D+ ma.YFo Fi 2.5 CP");
        bad("IV", "Wo FCo A 2.0 CP");
    }

    @Test
    void workbookLevelNotationIsAccepted() {
        // 워크북 124쪽 첫 줄처럼 수준 1을 숫자 없이 적어도 받고, 서비스 표기로 저장한다
        ok("VI", "Wo Fo (A) 2.5 MOR,DV");
        assertEquals("Wo Fo (A) 2.5 MOR DV1", CodeLine.parse("Wo Fo (A) 2.5 MOR,DV").format());
        assertEquals(java.util.List.of("DR1", "INCOM1", "FABCOM1"),
                CodeLine.parse("Do Fo A DR INC FAB").specials);
        assertEquals(java.util.List.of("DV2", "DR2", "INCOM2", "FABCOM2"),
                CodeLine.parse("Do Fo A DV2 DR2 INC2 FAB2").specials);
        // 같은 것을 두 표기로 적으면 하나만 남는다
        assertEquals(java.util.List.of("DV1"), CodeLine.parse("Do Fo A DV DV1").specials);
        bad("I", "Do Fo A DV3");
    }

    @Test
    void workbookWhiteSpaceNotationIsAccepted() {
        // 화면과 워크북은 흰 공간 영역을 DS5, DdS26처럼 적는다. 서비스 표기(D5S)로 저장한다
        assertEquals("D5So Fo A", CodeLine.parse("DS5o Fo A").format());
        assertEquals("Dd26S+ Fo A", CodeLine.parse("DdS26 + Fo A").format());
    }
}
