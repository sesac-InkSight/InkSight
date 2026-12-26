package com.inksight.ocr;

import org.springframework.stereotype.Component;

/**
 * 더미: 사진을 보지 않고 고정된 예시 초안을 돌려준다. 화면과 흐름을 시험하는 용도.
 * 항상 만들어 두고, ocr-provider=server이면 {@link ServerOcrAi}가 우선한다(예전 값 claude처럼 알 수 없는 값이어도 서버가 뜬다).
 */
@Component
public class DummyOcrAi implements OcrAi {

    static final String SAMPLE = """
            {"cards":[
              {"cardNo":1,"responses":[
                {"order":1,"responseText":"박쥐 같아요","inquiryText":"날개가 펼쳐진 모양이라서요","rowBox":{"x":0.05,"y":0.12,"w":0.9,"h":0.08},"confidence":0.9,"needsReview":false,"note":""},
                {"order":2,"responseText":"(읽기 어려움)","inquiryText":"","rowBox":{"x":0.05,"y":0.22,"w":0.9,"h":0.08},"confidence":0.3,"needsReview":true,"note":"글씨가 번져 읽을 수 없음"}]},
              {"cardNo":2,"responses":[
                {"order":1,"responseText":"곰 두 마리","inquiryText":"빨간 부분이 피 같아요","rowBox":{"x":0.05,"y":0.5,"w":0.9,"h":0.08},"confidence":0.85,"needsReview":false,"note":""}]}
            ],"unreadable":["2번 반응 단계"]}""";

    @Override
    public Result read(byte[] jpeg) {
        return new Result(SAMPLE, "dummy", 0, 0);
    }

    @Override
    public Result readDocument(byte[] file, String ext) {
        return new Result(SAMPLE, "dummy", 0, 0);
    }
}
