package com.inksight.coding;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 더미 AI. 실제 모델을 호출하지 않고, 반응·질문 단계의 단어로 부호를 어림한다.
 * 화면과 흐름을 시험하기 위한 것이며 정확도를 기대하지 않는다. 확신도는 대부분 낮게(0.4) 둔다.
 */
@Component
@ConditionalOnProperty(prefix = "inksight.ai", name = "provider", havingValue = "dummy", matchIfMissing = true)
public class DummyCodingAi implements CodingAi {

    private static final Map<String, String> CONTENT_WORDS = new LinkedHashMap<>();

    static {
        put("H", "사람", "여자", "남자", "아이", "소녀", "소년", "무용수", "춤추는 사람", "임산부", "사람들");
        put("(H)", "천사", "마녀", "악마", "유령", "괴물", "거인", "요정", "외계인", "로봇", "광대");
        put("Hd", "손", "발", "다리", "얼굴", "눈", "머리", "입", "팔", "엄지");
        put("(Hd)", "가면", "탈");
        put("A", "박쥐", "나비", "곰", "개", "고양이", "새", "곤충", "거미", "게", "나방", "벌레", "동물", "늑대",
                "토끼", "쥐", "말", "사자", "호랑이", "곰 두 마리", "갈매기", "드래곤", "용", "침팬지", "해마",
                "뱀장어", "레서판다", "물고기", "개구리", "양", "코끼리", "공룡");
        put("Ad", "가죽", "모피", "뿔", "더듬이", "날개", "동물 머리", "곰 가죽");
        put("An", "골반", "뼈", "척추", "폐", "갈비뼈", "해부", "장기", "심장");
        put("Xy", "초음파", "엑스레이", "X선", "엑스선");
        put("Bl", "피");
        put("Bt", "꽃", "나무", "나뭇잎", "잎", "꽃봉우리", "꽃봉오리", "식물", "덤불");
        put("Cg", "옷", "장갑", "모자", "망토", "드레스", "신발", "넥타이", "리본");
        put("Cl", "구름");
        put("Fi", "불", "불꽃");
        put("Ex", "폭발", "불꽃놀이");
        put("Ls", "산", "섬", "풍경", "강", "호수");
        put("Na", "하늘", "물", "바다", "태양", "눈송이");
        put("Fd", "음식", "과자", "고기");
        put("Sx", "성기", "질");
        put("Art", "그림", "장식", "문장", "조각", "휘장");
        put("Ay", "토템", "고대", "피라미드");
        put("Hh", "램프", "의자", "그릇", "가구", "항아리");
        put("Sc", "비행기", "로켓", "자동차", "기계", "배");
        put("Ge", "지도");
    }

    private static void put(String code, String... words) {
        for (String w : words) {
            CONTENT_WORDS.put(w, code);
        }
    }

    @Override
    public Suggestion suggest(Request req) {
        String resp = req.response() == null ? "" : req.response();
        String inq = req.inquiry() == null ? "" : req.inquiry();
        String all = resp + " " + inq;
        List<String> evidence = new ArrayList<>();
        boolean low = inq.isBlank();

        // 반응내용
        List<String> contents = new ArrayList<>();
        String longest = null;
        for (Map.Entry<String, String> e : CONTENT_WORDS.entrySet()) {
            if (all.contains(e.getKey()) && !contents.contains(e.getValue())) {
                contents.add(e.getValue());
                if (longest == null) {
                    longest = e.getKey();
                }
            }
        }
        if (contents.isEmpty()) {
            contents.add("Id");
            low = true;
        } else {
            evidence.add("\"" + longest + "\"");
        }
        // 사람과 사람 부분이 함께 나오면 전체 사람으로 본다
        if (contents.contains("H") && contents.contains("Hd")) {
            contents.remove("Hd");
        }
        if (contents.contains("A") && contents.contains("Ad")) {
            contents.remove("Ad");
        }
        String main = contents.get(0);
        boolean human = main.contains("H");

        // 결정인
        List<String> dets = new ArrayList<>();
        boolean moving = containsAny(all, "날아", "춤", "뛰", "걷", "싸우", "들고", "맞대", "기대", "서 있", "앉아",
                "보고 있", "웃", "기어", "달려", "올라", "매달");
        boolean passive = containsAny(all, "서 있", "앉아", "누워", "매달", "기대", "쉬", "떠 있", "보고 있");
        if (moving) {
            String ap = passive ? "p" : "a";
            if (human) {
                dets.add("M" + ap);
            } else if (main.startsWith("A") || main.startsWith("(A")) {
                dets.add("FM" + ap);
            } else {
                dets.add("m" + ap);
            }
            evidence.add("움직임 표현");
        }
        if (containsAny(all, "빨간", "빨강", "색깔", "색이", "초록", "파란", "노란", "분홍", "주황", "색 때문")) {
            dets.add(containsAny(all, "모양", "생김") ? "FC" : "CF");
            evidence.add("색 표현");
        }
        if (containsAny(all, "털", "부드러", "거칠", "질감", "폭신")) {
            dets.add("FT");
            evidence.add("질감 표현");
        }
        if (containsAny(all, "흑백", "흑백으로", "회색")) {
            dets.add("FC'");
            evidence.add("무채색 표현");
        }
        if (containsAny(all, "검은", "까만")) {
            // 알려진 함정: "검은"이라는 단어가 곧 C'은 아니다
            low = true;
        }
        if (containsAny(all, "전체적으로")) {
            low = true;
        }
        if (dets.isEmpty()) {
            dets.add("F");
        }

        boolean pair = containsAny(all, "두 마리", "두 명", "양쪽", "서로", "둘이", "한 쌍", "양 옆");
        String dq = containsAny(all, "서로", "들고", "맞대", "위에", "뒤에", "옆에", "싸우", "함께") ? "+" : "o";
        if (containsAny(all, "구름", "피", "얼룩", "물감") && !moving) {
            dq = "v";
        }
        String fq = "o";
        if ("v".equals(dq) && dets.size() == 1 && "F".equals(dets.get(0))) {
            fq = "u";
        }
        if ("Id".equals(main)) {
            fq = "u";
        }

        String zActivity = null;
        if ("W".equals(req.location()) && !"v".equals(dq)) {
            zActivity = "ZW";
        } else if ("+".equals(dq) && req.markCount() > 1) {
            zActivity = "ZA";
        } else if (req.spaceCandidate() && containsAny(all, "흰", "하얀", "빈 곳", "구멍")) {
            zActivity = "ZS";
        }
        boolean space = req.spaceCandidate() && containsAny(all, "흰", "하얀", "빈 곳", "구멍");

        List<String> specials = new ArrayList<>();
        if (dets.stream().anyMatch(d -> d.startsWith("M")) && containsAny(all, "서로", "함께", "도와", "춤")) {
            specials.add("COP");
        }
        if (containsAny(all, "싸우", "공격", "물어뜯", "때리")) {
            specials.add("AG");
        }
        if (containsAny(all, "죽은", "상처", "썩은", "찢어진", "부서진", "슬픈")) {
            specials.add("MOR");
        }
        if (human || dets.stream().anyMatch(d -> d.startsWith("M"))) {
            specials.add(specials.contains("AG") || specials.contains("MOR") ? "PHR" : "GHR");
        }

        return new Suggestion(dq, dets, fq, pair, contents, false, zActivity, specials, space,
                String.join(", ", evidence), low ? 0.4 : 0.8, req.response(), req.inquiry(), modelName(),
                promptVersion(), null, false, null, List.of(), List.of());
    }

    private static boolean containsAny(String s, String... words) {
        for (String w : words) {
            if (s.contains(w)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String modelName() {
        return "dummy";
    }

    @Override
    public String promptVersion() {
        return "dummy-v1";
    }
}
