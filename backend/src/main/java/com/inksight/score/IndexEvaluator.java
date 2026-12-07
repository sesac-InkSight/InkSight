package com.inksight.score;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 특수지표(PTI, DEPI, CDI, S-CON, HVI, OBS) 판정.
 * 조건식은 비공개 자료(score-tables.json의 indices)에 글로 적혀 있고, 여기서 작은 식 해석기로 계산한다.
 * 값이 정의되지 않은 변수(null)가 들어간 비교는 거짓으로 본다(명세 결정).
 * 나이를 받지 않으므로 성인 기준을 쓴다.
 */
@Component
public class IndexEvaluator {
    private static final Pattern COUNT_GE = Pattern.compile("count\\s*(?:\\([^)]*\\))?\\s*>=\\s*(\\d+)");
    private static final Map<String, String> LABELS = Map.of("PTI", "PTI", "DEPI", "DEPI", "CDI", "CDI",
            "SCON", "S-CON", "HVI", "HVI", "OBS", "OBS");

    /** 지표 이름 → 표시 값. 예: "CDI" → "4 (해당)" */
    public Map<String, Object> evaluate(JsonNode indices, Map<String, Double> vars, List<String> notes) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!indices.isObject()) {
            return out;
        }
        for (String key : List.of("PTI", "DEPI", "CDI", "SCON", "HVI", "OBS")) {
            JsonNode idx = indices.path(key);
            if (!idx.isObject()) {
                continue;
            }
            try {
                out.put(LABELS.get(key), evaluateOne(key, idx, vars));
            } catch (RuntimeException e) {
                notes.add(LABELS.get(key) + " 계산식을 해석하지 못했습니다: " + e.getMessage());
            }
        }
        return out;
    }

    private Object evaluateOne(String key, JsonNode idx, Map<String, Double> vars) {
        Map<String, Double> scope = new HashMap<>(vars);
        int count = 0;
        for (JsonNode c : idx.path("conditions")) {
            boolean t = truth(eval(c.path("expr").asString(), scope));
            scope.put("c" + c.path("id").asInt(), t ? 1.0 : 0.0);
            if (t) {
                count++;
            }
        }
        if ("HVI".equals(key) || "OBS".equals(key)) {
            boolean positive;
            if (idx.has("positiveRules")) {
                positive = false;
                for (JsonNode rule : idx.path("positiveRules")) {
                    positive |= truth(eval(rule.path("expr").asString(), scope));
                }
            } else {
                boolean required = !idx.has("required") || truth(eval(idx.path("required").path("expr").asString(),
                        scope));
                positive = required && count >= threshold(idx.path("positive").asString(), 4);
            }
            return positive ? "해당" : "해당 없음";
        }
        String positiveText = idx.path("positive").asString("");
        if (positiveText.isBlank()) {
            return count;
        }
        return count >= threshold(positiveText, Integer.MAX_VALUE) ? count + " (해당)" : String.valueOf(count);
    }

    private static int threshold(String text, int fallback) {
        Matcher m = COUNT_GE.matcher(text);
        return m.find() ? Integer.parseInt(m.group(1)) : fallback;
    }

    private static boolean truth(Object v) {
        if (v instanceof Boolean b) {
            return b;
        }
        return v instanceof Double d && d != 0;
    }

    /** 식 하나를 계산한다. 결과는 Boolean, Double 또는 null(정의 없음). */
    static Object eval(String expr, Map<String, Double> vars) {
        Parser p = new Parser(tokenize(expr), vars);
        Object v = p.or();
        if (p.pos != p.tokens.size()) {
            throw new IllegalArgumentException("남은 기호: " + p.tokens.get(p.pos));
        }
        return v;
    }

    private static List<String> tokenize(String s) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            char ch = s.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
            } else if (Character.isDigit(ch) || (ch == '.' && i + 1 < s.length()
                    && Character.isDigit(s.charAt(i + 1)))) {
                int j = i;
                while (j < s.length() && (Character.isDigit(s.charAt(j)) || (s.charAt(j) == '.'
                        && !(j + 1 < s.length() && s.charAt(j + 1) == '.')))) {
                    j++;
                }
                out.add(s.substring(i, j));
                i = j;
            } else if (Character.isLetter(ch) || ch == '_') {
                int j = i;
                while (j < s.length() && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_')) {
                    j++;
                }
                out.add(s.substring(i, j));
                i = j;
            } else if (ch == '\'') {
                int j = s.indexOf('\'', i + 1);
                out.add(s.substring(i, j + 1));
                i = j + 1;
            } else if (s.startsWith("..", i) || s.startsWith("<=", i) || s.startsWith(">=", i)
                    || s.startsWith("==", i) || s.startsWith("!=", i)) {
                out.add(s.substring(i, i + 2));
                i += 2;
            } else {
                out.add(String.valueOf(ch));
                i++;
            }
        }
        return out;
    }

    private static final class Parser {
        final List<String> tokens;
        final Map<String, Double> vars;
        int pos;

        Parser(List<String> tokens, Map<String, Double> vars) {
            this.tokens = tokens;
            this.vars = vars;
        }

        String peek() {
            return pos < tokens.size() ? tokens.get(pos) : "";
        }

        String next() {
            return tokens.get(pos++);
        }

        void expect(String t) {
            if (!t.equals(peek())) {
                throw new IllegalArgumentException("'" + t + "'가 필요합니다. 위치 " + pos);
            }
            pos++;
        }

        Object or() {
            Object v = and();
            while ("or".equals(peek())) {
                next();
                Object r = and();
                v = truth(v) || truth(r);
            }
            return v;
        }

        Object and() {
            Object v = cmp();
            while ("and".equals(peek())) {
                next();
                Object r = cmp();
                v = truth(v) && truth(r);
            }
            return v;
        }

        Object cmp() {
            Object l = add();
            String op = peek();
            if (List.of("<", ">", "<=", ">=", "==", "!=").contains(op)) {
                next();
                Object r = add();
                if (!(l instanceof Double a) || !(r instanceof Double b)) {
                    return false;
                }
                double x = round2(a);
                double y = round2(b);
                return switch (op) {
                    case "<" -> x < y;
                    case ">" -> x > y;
                    case "<=" -> x <= y;
                    case ">=" -> x >= y;
                    case "==" -> x == y;
                    default -> x != y;
                };
            }
            return l;
        }

        Object add() {
            Object v = mul();
            while ("+".equals(peek()) || "-".equals(peek())) {
                String op = next();
                Object r = mul();
                v = arith(v, r, op);
            }
            return v;
        }

        Object mul() {
            Object v = unary();
            while ("*".equals(peek()) || "/".equals(peek())) {
                String op = next();
                Object r = unary();
                v = arith(v, r, op);
            }
            return v;
        }

        Object unary() {
            if ("-".equals(peek())) {
                next();
                Object v = unary();
                return v instanceof Double d ? -d : null;
            }
            return primary();
        }

        Object primary() {
            String t = next();
            if ("(".equals(t)) {
                Object v = or();
                expect(")");
                return v;
            }
            if (Character.isDigit(t.charAt(0)) || t.charAt(0) == '.') {
                return Double.parseDouble(t);
            }
            if ("(".equals(peek())) {
                next();
                Object v = call(t);
                expect(")");
                return v;
            }
            if (!vars.containsKey(t)) {
                throw new IllegalArgumentException("알 수 없는 변수: " + t);
            }
            return vars.get(t);
        }

        Object call(String fn) {
            if ("countDet".equals(fn)) {
                String arg = next();
                String name = arg.substring(1, arg.length() - 1);
                return vars.getOrDefault("det_" + name, 0.0);
            }
            if ("count_true".equals(fn)) {
                String from = next();
                expect("..");
                String to = next();
                int a = Integer.parseInt(from.substring(1));
                int b = Integer.parseInt(to.substring(1));
                double n = 0;
                for (int i = a; i <= b; i++) {
                    Double v = vars.get("c" + i);
                    if (v != null && v != 0) {
                        n++;
                    }
                }
                return n;
            }
            throw new IllegalArgumentException("알 수 없는 함수: " + fn);
        }

        static Object arith(Object l, Object r, String op) {
            if (!(l instanceof Double a) || !(r instanceof Double b)) {
                return null;
            }
            return switch (op) {
                case "+" -> a + b;
                case "-" -> a - b;
                case "*" -> a * b;
                default -> b == 0 ? null : a / b;
            };
        }
    }

    private static double round2(double d) {
        return Math.round(d * 100) / 100.0;
    }
}
