package com.inksight.hospital;

import java.util.List;

/**
 * 문의 작성자의 소속 병원 목록. 테이블 정의서에 따라 원래는 외부 API(공공데이터 병원 정보)에서 불러온다.
 * 지금은 {@link StaticHospitalDirectory}가 임시 목록 100곳을 준다. 외부 API를 붙일 때는 이 인터페이스를
 * 구현하는 클래스를 새로 만들고 그쪽을 빈으로 쓰면 된다.
 */
public interface HospitalDirectory {
    record Hospital(String name, String region) {}

    /** 이름이나 지역에 검색어가 들어간 병원. 검색어가 비면 전부. */
    List<Hospital> search(String query, int limit);

    /** 목록에 있는 병원 이름인지 */
    boolean contains(String name);
}
