package com.inksight.score;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** 구조적 요약 항목의 값 타입. 변환할 수 없으면 IllegalArgumentException 을 던진다. */
public enum FieldType {
    /** 개수: 0 이상의 정수 */
    INTEGER("0 이상의 정수") {
        @Override
        Object doConvert(Object v) {
            // 3, 3.0, "3", "3.0" 은 허용하고 3.5 처럼 소수부가 있으면 ArithmeticException
            int n = toDecimal(v).intValueExact();
            if (n < 0) throw new IllegalArgumentException();
            return n;
        }
    },
    DOUBLE("0 이상의 수") {
        @Override
        Object doConvert(Object v) {
            double d = (double) SIGNED_DOUBLE.doConvert(v);
            if (d < 0) throw new IllegalArgumentException();
            return d;
        }
    },
    /** 음수도 되는 수 (Zd) */
    SIGNED_DOUBLE("실수") {
        @Override
        Object doConvert(Object v) {
            double d = toDecimal(v).doubleValue();
            if (!Double.isFinite(d)) throw new IllegalArgumentException();
            return d;
        }
    },
    /** 이름은 %지만 값은 비율이다 (XA% 등). 85%는 0.85 */
    RATE("0에서 1 사이의 수") {
        @Override
        Object doConvert(Object v) {
            double d = (double) DOUBLE.doConvert(v);
            if (d > 1) throw new IllegalArgumentException();
            return d;
        }
    },
    /** 부호를 붙여 저장하는 정수 문자열 : "+3", "0", "-1" (D, Adj D) */
    SIGNED_INTEGER("정수") {
        @Override
        Object doConvert(Object v) {
            int n = toDecimal(v).intValueExact();
            return n > 0 ? "+" + n : String.valueOf(n);
        }
    },
    /** 실수 또는 해당 없음 "N/A" (EBPer) */
    DOUBLE_OR_NA("실수 또는 N/A") {
        @Override
        Object doConvert(Object v) {
            if (v instanceof String s && s.trim().equalsIgnoreCase("N/A")) return "N/A";
            return DOUBLE.doConvert(v);
        }
    },
    STRING("문자열") {
        @Override
        Object doConvert(Object v) {
            if (v instanceof Map || v instanceof Collection || v.getClass().isArray()) {
                throw new IllegalArgumentException();
            }
            return v.toString();
        }
    },
    BOOLEAN("참/거짓") {
        @Override
        Object doConvert(Object v) {
            if (v instanceof Boolean) return v;
            if (v instanceof String s) {
                if (s.trim().equalsIgnoreCase("true")) return true;
                if (s.trim().equalsIgnoreCase("false")) return false;
            }
            throw new IllegalArgumentException();
        }
    },
    STRING_LIST("문자열 목록") {
        @Override
        Object doConvert(Object v) {
            if (!(v instanceof Collection<?> source)) throw new IllegalArgumentException();
            List<Object> result = new ArrayList<>();
            for (Object item : source) {
                if (item == null) throw new IllegalArgumentException();
                result.add(STRING.doConvert(item));
            }
            return result;
        }
    },
    /** "숫자:숫자:숫자" 형식의 문자열 : "10:5:2" (W:D:Dd) */
    RATIO3("숫자:숫자:숫자 형식") {
        @Override
        Object doConvert(Object v) {
            if (!(v instanceof String s)) throw new IllegalArgumentException();
            String ratio = s.trim().replaceAll("\\s*:\\s*", ":");
            if (!ratio.matches("[0-9]{1,3}:[0-9]{1,3}:[0-9]{1,3}")) throw new IllegalArgumentException();
            return ratio;
        }
    };

    private final String label;

    FieldType(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    abstract Object doConvert(Object v);

    public Object convert(Object v) {
        try {
            return doConvert(v);
        } catch (IllegalArgumentException | ArithmeticException e) {
            throw new IllegalArgumentException(label + "(으)로 변환할 수 없는 값입니다: " + v, e);
        }
    }

    private static BigDecimal toDecimal(Object v) {
        if (v instanceof Number || v instanceof String) {
            return new BigDecimal(v.toString().trim());
        }
        throw new IllegalArgumentException();
    }
}
