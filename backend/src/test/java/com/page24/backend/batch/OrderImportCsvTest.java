package com.page24.backend.batch;

import com.page24.backend.exception.BaseAppException;
import com.page24.backend.intake.HospitalDAdapter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderImportCsvTest {

    private static final String HEADER = String.join(",", HospitalDAdapter.columns());

    @Test
    @DisplayName("several rows: quoted commas, line breaks and doubled quotes; line numbers are those of the file")
    void readsSeveralRows() {
        String file = HEADER + "\r\n"
                + row("\"Doe, Dr.\"", "\"first line\r\nsaid \"\"hello\"\"\"") + "\r\n"
                + "\r\n"
                + "   \r\n"
                + row("  Dr. Plain  ", "note") + "\r"
                + row("\"  kept  \" ", "");

        List<OrderImportCsv.Row> rows = read(file);

        assertThat(rows).extracting(OrderImportCsv.Row::lineNumber).containsExactly(2, 6, 7);
        assertThat(rows).allMatch(OrderImportCsv.Row::columnCountMatches);
        assertThat(rows.get(0).values())
                .containsEntry("doc_full_name", "Doe, Dr.")
                .containsEntry("clinical_note_blob", "first line\nsaid \"hello\"");
        assertThat(rows.get(1).values()).containsEntry("doc_full_name", "Dr. Plain");
        assertThat(rows.get(2).values()).containsEntry("doc_full_name", "  kept  ")
                .containsEntry("clinical_note_blob", "");
    }

    @Test
    @DisplayName("a byte order mark, any column order, header capitals and the optional allergies column are accepted")
    void acceptsBomReorderedHeaderAndAllergies() {
        List<String> columns = new ArrayList<>(HospitalDAdapter.columns());
        java.util.Collections.reverse(columns);
        String header = "Allergies," + String.join(",", columns).toUpperCase(java.util.Locale.ROOT);
        String values = "Penicillin," + String.join(",", columns);

        OrderImportCsv.Row only = read("﻿" + header + "\n" + values + "\n").get(0);

        assertThat(only.allergies()).isEqualTo("Penicillin");
        assertThat(only.values()).containsEntry("pt_id", "pt_id").containsEntry("drug_label", "drug_label");
    }

    @Test
    @DisplayName("without the allergies column a row has no allergies")
    void allergiesAreOptional() {
        assertThat(read(HEADER + "\n" + row("Dr.", "n")).get(0).allergies()).isNull();
    }

    @Test
    @DisplayName("a row with too few or too many values is marked, the others are not affected")
    void marksRowsWithAnotherColumnCount() {
        List<OrderImportCsv.Row> rows = read(HEADER + "\na,b\n" + row("Dr.", "n") + ",extra\n" + row("Dr.", "n"));

        assertThat(rows).extracting(OrderImportCsv.Row::columnCountMatches).containsExactly(false, false, true);
        assertThat(rows.get(0).values()).isEmpty();
    }

    @Test
    @DisplayName("a row shows nothing but its line number")
    void toStringHidesValues() {
        assertThat(read(HEADER + "\n" + row("Zyxquill", "n")).get(0).toString()).isEqualTo("Row[line 2]");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\n\n", "HEADER", "HEADER\n\n"})
    @DisplayName("a file without a header and a data row is refused")
    void refusesFilesWithoutData(String file) {
        assertRefused(file.replace("HEADER", HEADER), "IMPORT_FILE_EMPTY");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        // a column missing, an unknown one, one named twice
        "source_system,request_id", "HEADER,weight", "HEADER,pt_id",
        // no header at all: the first line is data and must not come back in the message
        "Zyxquill,918273"})
    @DisplayName("a header that is not exactly the known columns refuses the whole file without echoing it")
    void refusesOtherHeaders(String header) {
        assertRefused(header.replace("HEADER", HEADER) + "\n" + row("Dr.", "n"), "IMPORT_HEADER_INVALID");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"Zyxquill", "\"Zyxquill\" tail,x"})
    @DisplayName("an unclosed quote, or text after a closing quote, refuses the whole file")
    void refusesBrokenQuoting(String row) {
        assertRefused(HEADER + "\n" + row, "IMPORT_FILE_MALFORMED");
    }

    @Test
    @DisplayName("bytes that are not UTF-8 refuse the file instead of becoming replacement characters")
    void refusesOtherEncodings() {
        byte[] latin1 = (HEADER + "\n" + row("Dr. Müller", "n")).getBytes(StandardCharsets.ISO_8859_1);

        assertThatThrownBy(() -> OrderImportCsv.read(latin1, 50))
                .satisfies(failure -> assertThat(codeOf(failure)).isEqualTo("IMPORT_FILE_NOT_UTF8"));
    }

    @Test
    @DisplayName("the row limit counts data rows, not lines: the limit itself is accepted, one more is not")
    void limitsRows() {
        String two = HEADER + "\n" + row("Dr.", "\"two\nlines\"") + "\n\n" + row("Dr.", "n") + "\n";

        assertThat(OrderImportCsv.read(two.getBytes(StandardCharsets.UTF_8), 2)).hasSize(2);
        assertThatThrownBy(() -> OrderImportCsv.read(two.getBytes(StandardCharsets.UTF_8), 1))
                .satisfies(failure -> assertThat(codeOf(failure)).isEqualTo("IMPORT_TOO_MANY_ROWS"));
    }

    private static String row(String doctor, String note) {
        return "src,req,when,100001,Ann,Alpha,19800101,1111111111," + doctor + ",IVIG,G70.00,,," + note;
    }

    private static List<OrderImportCsv.Row> read(String file) {
        return OrderImportCsv.read(file.getBytes(StandardCharsets.UTF_8), 50);
    }

    private static void assertRefused(String file, String code) {
        assertThatThrownBy(() -> read(file)).satisfies(failure -> {
            assertThat(codeOf(failure)).isEqualTo(code);
            assertThat(failure.getMessage()).doesNotContain("Zyxquill", "918273");
        });
    }

    private static String codeOf(Throwable failure) {
        return ((BaseAppException) failure).getCode();
    }
}
