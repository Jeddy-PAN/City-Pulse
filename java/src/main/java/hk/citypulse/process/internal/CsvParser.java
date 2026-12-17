package hk.citypulse.process.internal;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 轻量 RFC 4180 CSV 解析器（P02 §2.3）：
 * 支持 UTF-8 BOM 剥离、引号包裹、转义双引号（""）、引号内换行与逗号、CRLF/LF、行尾逗号及空行跳过。
 */
final class CsvParser {

    record CsvTable(List<String> headers, List<List<String>> rows) {

        boolean isEmpty() {
            return headers.isEmpty();
        }

        String cell(List<String> row, int index) {
            return index >= 0 && index < row.size() ? row.get(index) : "";
        }
    }

    private CsvParser() {
    }

    static CsvTable parse(byte[] bytes, String encoding) {
        Charset charset = (encoding == null || encoding.isBlank())
                ? StandardCharsets.UTF_8
                : Charset.forName(encoding);
        String text = new String(bytes, charset);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        List<List<String>> allRows = parseRows(text);
        if (allRows.isEmpty()) {
            return new CsvTable(List.of(), List.of());
        }
        List<String> headers = allRows.getFirst().stream().map(String::trim).toList();
        List<List<String>> dataRows = allRows.size() > 1
                ? List.copyOf(allRows.subList(1, allRows.size()))
                : List.of();
        return new CsvTable(headers, dataRows);
    }

    private static List<List<String>> parseRows(String text) {
        List<List<String>> rows = new ArrayList<>();
        int len = text.length();
        int i = 0;

        while (i < len) {
            // 跳过空行（仅含 \r 或 \n）
            if (text.charAt(i) == '\r' || text.charAt(i) == '\n') {
                i++;
                continue;
            }
            List<String> row = new ArrayList<>();
            while (true) {
                if (i < len && text.charAt(i) == '"') {
                    // 引号包裹字段
                    i++;
                    StringBuilder field = new StringBuilder();
                    boolean closed = false;
                    while (i < len) {
                        char c = text.charAt(i);
                        if (c == '"') {
                            if (i + 1 < len && text.charAt(i + 1) == '"') {
                                field.append('"');
                                i += 2;
                            } else {
                                closed = true;
                                i++;
                                break;
                            }
                        } else {
                            field.append(c);
                            i++;
                        }
                    }
                    if (!closed) {
                        throw new IllegalArgumentException("CSV 引号未闭合");
                    }
                    // 跳过闭合引号后到逗号/换行之间的尾部空白
                    while (i < len && text.charAt(i) != ',' && text.charAt(i) != '\r' && text.charAt(i) != '\n') {
                        if (!Character.isWhitespace(text.charAt(i))) {
                            throw new IllegalArgumentException("CSV 引号闭合后存在非法字符: " + text.charAt(i));
                        }
                        i++;
                    }
                    row.add(field.toString());
                } else {
                    // 非引号字段
                    int start = i;
                    while (i < len && text.charAt(i) != ',' && text.charAt(i) != '\r' && text.charAt(i) != '\n') {
                        i++;
                    }
                    row.add(text.substring(start, i));
                }

                if (i < len && text.charAt(i) == ',') {
                    i++;
                    // 行尾逗号：紧接着换行或 EOF 时补一个空字段并结束本行
                    if (i >= len || text.charAt(i) == '\r' || text.charAt(i) == '\n') {
                        row.add("");
                        if (i < len) {
                            i = consumeNewline(text, i);
                        }
                        break;
                    }
                } else {
                    if (i < len) {
                        i = consumeNewline(text, i);
                    }
                    break;
                }
            }
            if (!isBlankRow(row)) {
                rows.add(List.copyOf(row));
            }
        }
        return rows;
    }

    private static int consumeNewline(String text, int i) {
        if (text.charAt(i) == '\r') {
            i++;
            if (i < text.length() && text.charAt(i) == '\n') {
                i++;
            }
        } else if (text.charAt(i) == '\n') {
            i++;
        }
        return i;
    }

    private static boolean isBlankRow(List<String> row) {
        for (String cell : row) {
            if (!cell.trim().isEmpty()) {
                return false;
            }
        }
        return true;
    }
}
