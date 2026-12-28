package com.inksight.coding;

import com.inksight.usage.UsageMeter;
import java.util.List;

/**
 * AI 부호 제안. 구현은 둘이다.
 * <ul>
 *   <li>{@link DummyCodingAi} (inksight.ai.provider=dummy, 기본값): 실제 호출 없이 단어로 어림한다. AI 서버를 켜지 않는 팀원용</li>
 *   <li>{@link ServerCodingAi} (inksight.ai.provider=server): Python AI 서버(POST /coding/suggest)를 부른다</li>
 * </ul>
 * 반응영역은 프로그램 확정값이므로 AI가 바꾸지 않는다.
 */
public interface CodingAi {

    Suggestion suggest(Request request);

    String modelName();

    String promptVersion();

    /** 반응 하나당 Spring이 부르는 최대 횟수. AI 서버는 안에서 다시 요청하므로 1번만 부른다. */
    default int maxTries() {
        return 2;
    }

    /**
     * AI에 보내는 값. 내담자 이름·코드와 user_id는 보내지 않는다.
     *
     * @param fqTable       표시한 영역의 형태질 표 A 항목(v4). AI는 이 가운데 대상 이름을 고르고, 형태질 값은 AI 서버가 표에서 가져온다
     * @param rotation      카드 방향(v5): null(바로 봄), "<", ">", "v"
     * @param populars      표시한 영역의 평범반응 목록(v5). AI는 번호만 고르고 P는 AI 서버가 정한다
     * @param locationNotes 반응영역 판정 메모(v5). 예: "1번 표시: D3 경계에 걸쳐 있음". 반응 원문은 없다
     */
    record Request(long examId, int responseNo, String card, String response, String inquiry,
                   String location, List<String> areaCodes, boolean spaceCandidate, boolean locationUncertain,
                   int markCount, List<FqEntry> fqTable, String rotation, List<PopularEntry> populars,
                   List<String> locationNotes) {}

    /** 형태질 표 A 한 줄: 대상 이름, 형태질(o, u, -), 방향 조건(null이면 바로 본 위치, "v" 거꾸로, "<" ">" 옆으로) */
    record FqEntry(String item, String fq, String rot) {}

    /** 평범반응 목록 한 줄(카드 표): 설명과 반응내용 */
    /**
     * 평범반응 목록 한 줄. names가 있으면 대상 이름까지 맞아야 P(카드 I·V 박쥐·나비, VI 피부 등, X 거미·게, 12-12).
     * 비어 있으면 반응내용 기호만 본다.
     */
    record PopularEntry(String description, List<String> contents, List<String> names) {
        PopularEntry(String description, List<String> contents) {
            this(description, contents, List.of());
        }
    }

    /**
     * AI 출력(노션 API 명세서 "AI 서버 부호 제안 요청"의 응답).
     *
     * @param zActivity      ZW, ZA, ZD, ZS 또는 null(없음). Z 숫자는 프로그램이 표로 채운다.
     * @param confidence     확신도 0~1
     * @param responseMasked 실명 등을 가린 반응(정확도 기록 저장용). 더미는 원문을 그대로 둔다
     * @param aiModel        실제로 답한 모델
     * @param promptVersion  실제로 쓴 프롬프트 버전
     * @param fqItem         형태질을 정한 표 항목(v4). null이면 표에서 고르지 못해 AI가 형태질을 직접 정했다
     * @param uncertainFields AI가 숙련 채점자와 다를 가능성이 높다고 본 칸(v4 review_hints): dq, det, fq, pair, cont, p, z, sp, s
     * @param alternatives    uncertainFields 칸마다 두 번째로 그럴듯한 값
     * @param usage           쓴 토큰과 추정 금액. 실제 호출이 없으면(더미) null
     */
    record Suggestion(String dq, List<String> determinants, String fq, boolean pair, List<String> contents,
                      boolean popular, String zActivity, List<String> specials, boolean space, String evidence,
                      double confidence, String responseMasked, String reasonMasked, String aiModel,
                      String promptVersion, String fqItem,
                      List<String> uncertainFields, List<Alternative> alternatives, UsageMeter.Usage usage) {

        /** 확인 필요 칸, 대안, 사용량이 없는 제안(더미 AI 등) */
        public Suggestion(String dq, List<String> determinants, String fq, boolean pair, List<String> contents,
                          boolean popular, String zActivity, List<String> specials, boolean space, String evidence,
                          double confidence, String responseMasked, String reasonMasked, String aiModel,
                          String promptVersion, String fqItem) {
            this(dq, determinants, fq, pair, contents, popular, zActivity, specials, space, evidence, confidence,
                    responseMasked, reasonMasked, aiModel, promptVersion, fqItem, List.of(), List.of(), null);
        }
    }

    /** 확인 필요 칸의 대안 하나. field는 uncertainFields와 같은 칸 이름, value는 그 칸 전체 값(det·cont·sp는 쉼표 목록) */
    record Alternative(String field, String value) {}

    /** AI가 이 반응에 답하지 못함(형식 오류·거절 등). 그 반응만 "AI 제안 없음"으로 둔다. */
    class NoSuggestionException extends RuntimeException {
        /** 실패했어도 이미 쓴 토큰. 모르면 null */
        private final transient UsageMeter.Usage usage;

        public NoSuggestionException(String message) {
            this(message, null);
        }

        public NoSuggestionException(String message, UsageMeter.Usage usage) {
            super(message);
            this.usage = usage;
        }

        public UsageMeter.Usage usage() {
            return usage;
        }
    }

    /** AI 서버에 연결할 수 없거나 시간 제한을 넘김. 분석 전체를 멈춘다. */
    class AiUnavailableException extends RuntimeException {
        public AiUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** AI 회사 사용 한도·잔액 초과(AI 서버 503). 다른 반응도 모두 실패하므로 분석 전체를 멈추고 이유를 알린다. */
    class AiQuotaExceededException extends AiUnavailableException {
        /** 한도에 걸리기 전에 이미 쓴 토큰. 모르면 null */
        private final transient UsageMeter.Usage usage;

        public AiQuotaExceededException(String message, Throwable cause, UsageMeter.Usage usage) {
            super(message, cause);
            this.usage = usage;
        }

        public UsageMeter.Usage usage() {
            return usage;
        }
    }
}
