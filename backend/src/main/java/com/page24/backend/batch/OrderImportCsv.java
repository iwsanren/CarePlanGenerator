package com.page24.backend.batch;

import com.page24.backend.exception.ValidationError;
import com.page24.backend.intake.HospitalDAdapter;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reads a multi-row Hospital D CSV: quoted fields may contain commas, line breaks and doubled quotes. The header row is
 * required and names every Hospital D column; {@code allergies} may be added. A column that is not known refuses the
 * whole file, because its values would otherwise be dropped without anyone noticing. The messages are fixed and never
 * repeat what was in the file: without a header the first line is patient data.
 */
final class OrderImportCsv {

    static final String ALLERGIES_COLUMN = "allergies";

    private OrderImportCsv() {
    }

    /**
     * One data row. {@code lineNumber} is the line of the file the row starts on, counted from 1 as an editor does.
     * The values are patient data, so toString shows the line number only.
     */
    record Row(int lineNumber, Map<String, String> values, boolean columnCountMatches) {

        String allergies() {
            return values.get(ALLERGIES_COLUMN);
        }

        @Override
        public String toString() {
            return "Row[line " + lineNumber + "]";
        }
    }

    /** Checks the file as a whole and returns its data rows; throws before anything is stored. */
    static List<Row> read(byte[] content, int maxRows) {
        List<CsvRecord> records = split(decode(content));
        if (records.size() < 2) {
            throw new ValidationError("IMPORT_FILE_EMPTY", "The file needs a header row and at least one data row");
        }
        List<String> header = headerOf(records.get(0));
        if (records.size() - 1 > maxRows) {
            throw new ValidationError("IMPORT_TOO_MANY_ROWS", "The file has more than " + maxRows + " data rows");
        }
        return records.subList(1, records.size()).stream().map(record -> rowOf(header, record)).toList();
    }

    private static String decode(byte[] content) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content))
                    .toString();
            return text.startsWith("﻿") ? text.substring(1) : text;
        } catch (CharacterCodingException e) {
            throw new ValidationError("IMPORT_FILE_NOT_UTF8", "The file must be UTF-8 text");
        }
    }

    private static List<String> headerOf(CsvRecord record) {
        List<String> names = record.fields().stream().map(name -> name.trim().toLowerCase(Locale.ROOT)).toList();
        List<String> required = HospitalDAdapter.columns();
        Set<String> distinct = new HashSet<>(names);
        boolean known = names.stream().allMatch(name -> required.contains(name) || ALLERGIES_COLUMN.equals(name));
        if (distinct.size() != names.size() || !distinct.containsAll(required) || !known) {
            throw new ValidationError("IMPORT_HEADER_INVALID",
                    "The header row must name each of these columns once: " + String.join(",", required)
                            + "; " + ALLERGIES_COLUMN + " is optional and no other column is accepted");
        }
        return names;
    }

    private static Row rowOf(List<String> header, CsvRecord record) {
        Map<String, String> values = new LinkedHashMap<>();
        boolean matches = record.fields().size() == header.size();
        if (matches) {
            for (int i = 0; i < header.size(); i++) {
                values.put(header.get(i), record.fields().get(i));
            }
        }
        return new Row(record.line(), values, matches);
    }

    private record CsvRecord(int line, List<String> fields) {
        @Override
        public String toString() {
            return "CsvRecord[line " + line + "]";
        }
    }

    /** Splits the text into records, leaving out blank lines. */
    private static List<CsvRecord> split(String text) {
        Splitter splitter = new Splitter();
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if (splitter.state == State.QUOTED && c == '"' && i + 1 < normalized.length()
                    && normalized.charAt(i + 1) == '"') {
                splitter.field.append('"');
                i++;
            } else {
                splitter.accept(c);
            }
        }
        return splitter.finish();
    }

    private enum State {
        /** Outside quotes: at the start of a field or inside an unquoted one. */
        PLAIN,
        QUOTED,
        /** After the closing quote: only blanks may follow before the next comma or line break. */
        CLOSED
    }

    private static final class Splitter {
        private final List<CsvRecord> records = new ArrayList<>();
        private final StringBuilder field = new StringBuilder();
        private List<String> fields = new ArrayList<>();
        private State state = State.PLAIN;
        private boolean quotedInRecord;
        private int line = 1;
        private int recordLine = 1;

        private void accept(char c) {
            if (c == '\n') {
                line++;
            }
            if (state == State.QUOTED) {
                if (c == '"') {
                    state = State.CLOSED;
                } else {
                    field.append(c);
                }
            } else if (c == ',') {
                endField();
            } else if (c == '\n') {
                endRecord();
                recordLine = line;
            } else if (state == State.CLOSED) {
                if (!Character.isWhitespace(c)) {
                    throw malformed();
                }
            } else if (c == '"' && field.toString().isBlank()) {
                field.setLength(0);
                state = State.QUOTED;
                quotedInRecord = true;
            } else {
                field.append(c);
            }
        }

        private void endField() {
            // blanks around an unquoted value are not part of it; a quoted value is taken as it is
            fields.add(state == State.CLOSED ? field.toString() : field.toString().trim());
            field.setLength(0);
            state = State.PLAIN;
        }

        private void endRecord() {
            endField();
            boolean blankLine = !quotedInRecord && fields.size() == 1 && fields.get(0).isEmpty();
            if (!blankLine) {
                records.add(new CsvRecord(recordLine, fields));
            }
            fields = new ArrayList<>();
            quotedInRecord = false;
        }

        private List<CsvRecord> finish() {
            if (state == State.QUOTED) {
                throw malformed();
            }
            endRecord();
            return records;
        }

        private static ValidationError malformed() {
            return new ValidationError("IMPORT_FILE_MALFORMED",
                    "The file is not valid CSV: check that every quoted value is closed");
        }
    }
}
