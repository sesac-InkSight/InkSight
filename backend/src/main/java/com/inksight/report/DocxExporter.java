package com.inksight.report;

import com.inksight.exam.ExamDocument;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.springframework.stereotype.Component;

/** 작성 완료된 결과지를 Word(.docx)로 만든다. */
@Component
public class DocxExporter {
    private static final String FONT = "맑은 고딕";

    public byte[] export(ExamDocument doc) {
        try (XWPFDocument d = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFParagraph title = d.createParagraph();
            title.setAlignment(ParagraphAlignment.CENTER);
            run(title, "로르샤흐 검사 결과지", 18, true);

            XWPFParagraph info = d.createParagraph();
            run(info, "내담자 코드: " + doc.getClientCode()
                    + (doc.getClientName() == null ? "" : "    내담자: " + doc.getClientName())
                    + "    검사일: " + doc.getExamDate(), 10, false);

            heading(d, "1. 반응별 부호");
            XWPFTable codes = d.createTable(doc.getResponses().size() + 1, 4);
            cell(codes, 0, 0, "번호", true);
            cell(codes, 0, 1, "카드", true);
            cell(codes, 0, 2, "반응", true);
            cell(codes, 0, 3, "부호", true);
            for (int i = 0; i < doc.getResponses().size(); i++) {
                ExamDocument.Response r = doc.getResponses().get(i);
                cell(codes, i + 1, 0, String.valueOf(r.getNo()), false);
                cell(codes, i + 1, 1, r.getCard(), false);
                cell(codes, i + 1, 2, r.getResponse(), false);
                cell(codes, i + 1, 3, r.getCoding() == null ? "" : r.getCoding().getCode(), false);
            }

            heading(d, "2. 구조적 요약 (주요 값)");
            Map<String, Object> summary = ReportService.effectiveSummary(doc);
            List<Map.Entry<String, Object>> rows = new ArrayList<>();
            for (Map.Entry<String, Object> e : summary.entrySet()) {
                if (!(e.getValue() instanceof Map) && !(e.getValue() instanceof List)) {
                    rows.add(e);
                }
            }
            int perRow = 3;
            int lines = (rows.size() + perRow - 1) / perRow;
            if (lines > 0) {
                XWPFTable t = d.createTable(lines, perRow * 2);
                for (int i = 0; i < rows.size(); i++) {
                    cell(t, i / perRow, (i % perRow) * 2, rows.get(i).getKey(), true);
                    cell(t, i / perRow, (i % perRow) * 2 + 1, String.valueOf(rows.get(i).getValue()), false);
                }
            }

            heading(d, "3. 해석");
            for (String para : doc.getReport().getText().split("\\n+")) {
                run(d.createParagraph(), para, 11, false);
            }
            XWPFParagraph note = d.createParagraph();
            run(note, "※ 이 결과지의 해석은 가설이며, 다른 검사 결과와 임상 면담을 종합하여 판단해야 합니다.", 9, false);

            d.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void heading(XWPFDocument d, String text) {
        XWPFParagraph p = d.createParagraph();
        p.setSpacingBefore(240);
        run(p, text, 13, true);
    }

    private static void run(XWPFParagraph p, String text, int size, boolean bold) {
        XWPFRun r = p.createRun();
        r.setFontFamily(FONT);
        r.setFontSize(size);
        r.setBold(bold);
        r.setText(text == null ? "" : text);
    }

    private static void cell(XWPFTable t, int row, int col, String text, boolean bold) {
        XWPFParagraph p = t.getRow(row).getCell(col).getParagraphs().get(0);
        run(p, text, 9, bold);
    }
}
