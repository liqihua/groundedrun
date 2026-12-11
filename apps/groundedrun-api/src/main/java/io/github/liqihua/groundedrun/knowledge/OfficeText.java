package io.github.liqihua.groundedrun.knowledge;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.usermodel.Range;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class OfficeText {
    private static final Pattern HEADING = Pattern.compile("(?i)(?:heading|标题)\\s*([1-9])");
    private final String[] headings = new String[9];
    private final ParsedText.Builder result;
    private int paragraph;

    private OfficeText(ParsedText.Builder result) {
        this.result = result;
    }

    static void word(byte[] bytes, ParsedText.Builder result) throws IOException {
        try (var doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            new OfficeText(result).body(doc, doc.getStyles(), 0);
        }
    }

    private void body(IBody body, XWPFStyles styles, int depth) {
        if (depth > 32) throw new IllegalArgumentException("Word 嵌套表格层数过多");
        for (var element : body.getBodyElements()) {
            if (element instanceof XWPFParagraph p) {
                addParagraph(p.getText(), level(p, styles));
            } else if (element instanceof XWPFTable table) {
                for (var row : table.getRows()) {
                    for (var cell : row.getTableCells()) body(cell, styles, depth + 1);
                }
            }
        }
    }

    private static int level(XWPFParagraph p, XWPFStyles styles) {
        var properties = p.getCTP().getPPr();
        if (properties != null && properties.isSetOutlineLvl())
            return properties.getOutlineLvl().getVal().intValue();
        String id = p.getStyleID();
        for (int i = 0; id != null && i < 32; i++) {
            var match = HEADING.matcher(id);
            if (match.matches()) return Integer.parseInt(match.group(1)) - 1;
            var style = styles == null ? null : styles.getStyle(id);
            if (style == null) break;
            var props = style.getCTStyle().getPPr();
            if (props != null && props.isSetOutlineLvl())
                return props.getOutlineLvl().getVal().intValue();
            match = HEADING.matcher(Objects.toString(style.getName(), ""));
            if (match.matches()) return Integer.parseInt(match.group(1)) - 1;
            id = style.getBasisStyleID();
        }
        return -1;
    }

    static void legacyWord(byte[] bytes, ParsedText.Builder result) throws IOException {
        try (var doc = new HWPFDocument(new ByteArrayInputStream(bytes))) {
            var word = new OfficeText(result);
            var range = doc.getRange();
            for (int i = 0; i < range.numParagraphs(); i++) {
                var p = range.getParagraph(i);
                String text =
                        Range.stripFields(p.text())
                                .replace('\r', '\n')
                                .replace('\u0007', ' ')
                                .replace('\u000B', '\n');
                var style = doc.getStyleSheet().getStyleDescription(p.getStyleIndex());
                var match =
                        HEADING.matcher(style == null ? "" : Objects.toString(style.getName(), ""));
                word.addParagraph(
                        text, match.matches() ? Integer.parseInt(match.group(1)) - 1 : -1);
            }
        }
    }

    private void addParagraph(String text, int level) {
        paragraph++;
        if (paragraph > 100_000) throw new IllegalArgumentException("Word 段落过多，请拆分文件");
        text = text.strip();
        if (text.isEmpty()) return;
        if (level >= 0 && level < headings.length) {
            Arrays.fill(headings, level, headings.length, null);
            headings[level] =
                    text.substring(
                            0,
                            text.offsetByCodePoints(
                                    0, Math.min(120, text.codePointCount(0, text.length()))));
        }
        String path =
                Arrays.stream(headings).filter(Objects::nonNull).collect(Collectors.joining(" / "));
        result.add(text, path, Map.of("type", "word", "paragraph", paragraph, "headingPath", path));
    }

    static void sheet(byte[] bytes, ParsedText.Builder result, boolean xml) throws IOException {
        var input = new ByteArrayInputStream(bytes);
        try (Workbook wb = xml ? new XSSFWorkbook(input) : new HSSFWorkbook(input)) {
            var formatter = new DataFormatter(Locale.ROOT);
            formatter.setUseCachedValuesForFormulaCells(true);
            int visited = 0;
            for (Sheet sheet : wb) {
                for (Row row : sheet) {
                    var group = new StringBuilder();
                    String first = null, last = null;
                    for (Cell cell : row) {
                        if (++visited > 500_000)
                            throw new IllegalArgumentException("Excel 单元格过多，请拆分文件");
                        if (cell.getCellType() == CellType.FORMULA
                                && cell instanceof XSSFCell x
                                && x.getRawValue() == null) continue;
                        String value = formatter.formatCellValue(cell);
                        if (value.isBlank()) continue;
                        if (!group.isEmpty() && group.length() + value.length() + 1 > 1600) {
                            addCells(result, sheet.getSheetName(), group, first, last);
                            group.setLength(0);
                        }
                        String address = cell.getAddress().formatAsString();
                        if (group.isEmpty()) first = address;
                        else group.append('\t');
                        group.append(value);
                        last = address;
                    }
                    if (!group.isEmpty())
                        addCells(result, sheet.getSheetName(), group, first, last);
                }
            }
        }
    }

    private static void addCells(
            ParsedText.Builder result, String sheet, StringBuilder row, String first, String last) {
        String range = first.equals(last) ? first : first + ":" + last;
        result.add(row.toString(), sheet, Map.of("type", "excel", "sheet", sheet, "range", range));
    }
}
