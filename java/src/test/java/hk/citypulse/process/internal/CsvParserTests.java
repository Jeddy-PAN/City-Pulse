package hk.citypulse.process.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import hk.citypulse.process.internal.CsvParser.CsvTable;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 轻量 RFC 4180 CSV 解析器单测（不需要 Docker）。 */
class CsvParserTests {

    @Test
    void stripsUtf8BomAndParsesQuotedHeadersAndValues() {
        String csv = "\uFEFF\"Date time\",\"Automatic Weather Station\",\"10 minute mean visibility\"\r\n"
                + "202612160800,Central,\"28 km\"\r\n"
                + "202612160800,\"Chek Lap Kok\",\"45 km\"\r\n";

        CsvTable table = CsvParser.parse(csv.getBytes(StandardCharsets.UTF_8), "utf-8");

        assertThat(table.headers()).containsExactly(
                "Date time", "Automatic Weather Station", "10 minute mean visibility");
        assertThat(table.rows()).hasSize(2);
        assertThat(table.rows().get(0)).containsExactly("202612160800", "Central", "28 km");
        assertThat(table.rows().get(1)).containsExactly("202612160800", "Chek Lap Kok", "45 km");
    }

    @Test
    void handlesEscapedQuotesCommasNewlinesAndBlankLines() {
        String csv = "a,b,c\n"
                + "\n"
                + "\"x,1\",\"he said \"\"hi\"\"\",\"line1\nline2\"\r\n"
                + "\r\n"
                + "1,2,\n";

        CsvTable table = CsvParser.parse(csv.getBytes(StandardCharsets.UTF_8), null);

        assertThat(table.headers()).containsExactly("a", "b", "c");
        assertThat(table.rows()).hasSize(2);
        assertThat(table.rows().get(0)).containsExactly("x,1", "he said \"hi\"", "line1\nline2");
        assertThat(table.rows().get(1)).containsExactly("1", "2", "");
    }

    @Test
    void toleratesShortRowsAndEmptyCsv() {
        CsvTable empty = CsvParser.parse(new byte[0], "utf-8");
        assertThat(empty.isEmpty()).isTrue();
        assertThat(empty.rows()).isEmpty();

        String headerOnly = "Date time,Automatic Weather Station,Air Temperature(degree Celsius)\n";
        CsvTable onlyHeader = CsvParser.parse(headerOnly.getBytes(StandardCharsets.UTF_8), "utf-8");
        assertThat(onlyHeader.headers()).hasSize(3);
        assertThat(onlyHeader.rows()).isEmpty();

        String shortRow = "a,b,c\n1,2\n";
        CsvTable shortTable = CsvParser.parse(shortRow.getBytes(StandardCharsets.UTF_8), "utf-8");
        List<String> row = shortTable.rows().getFirst();
        assertThat(shortTable.cell(row, 0)).isEqualTo("1");
        assertThat(shortTable.cell(row, 1)).isEqualTo("2");
        assertThat(shortTable.cell(row, 2)).isEqualTo("");
    }

    @Test
    void rejectsUnclosedQuote() {
        byte[] bad = "a,b\n\"unclosed,2\n".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> CsvParser.parse(bad, "utf-8"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("引号未闭合");
    }
}
