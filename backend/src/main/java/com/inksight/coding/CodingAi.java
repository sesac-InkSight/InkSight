package com.inksight.coding;

import java.util.List;

/**
 * AI 부호 제안. 실제 LLM 연결은 AI 담당자가 이 인터페이스를 구현한다(구조화된 출력·프롬프트 캐싱 사용).
 * 반응영역은 프로그램 확정값이므로 AI가 바꾸지 않는다.
 */
public interface CodingAi {

    Suggestion suggest(Request request);

    String modelName();

    String promptVersion();

    /** AI에 보내는 값. 내담자 이름은 보내지 않는다. */
    record Request(String clientCode, int responseNo, String card, String response, String inquiry,
                   String location, List<String> areaCodes, boolean spaceCandidate, int markCount) {}

    /**
     * AI 출력(기획서 4-③의 JSON 스키마).
     *
     * @param zActivity ZW, ZA, ZD, ZS 또는 null(없음). Z 숫자는 프로그램이 표로 채운다.
     * @param confidence "높음" 또는 "낮음"
     */
    record Suggestion(String dq, List<String> determinants, String fq, boolean pair, List<String> contents,
                      boolean popular, String zActivity, List<String> specials, boolean space, String evidence,
                      String confidence) {}
}
