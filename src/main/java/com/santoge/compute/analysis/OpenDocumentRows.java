package com.santoge.compute.analysis;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.ZipFile;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

final class OpenDocumentRows {

    private static final String OFFICE = "urn:oasis:names:tc:opendocument:xmlns:office:1.0";
    private static final String TABLE = "urn:oasis:names:tc:opendocument:xmlns:table:1.0";
    private static final String TEXT = "urn:oasis:names:tc:opendocument:xmlns:text:1.0";

    private OpenDocumentRows() {
    }

    static void read(Path path, Consumer<List<String>> accept) throws IOException, XMLStreamException {
        try (var archive = new ZipFile(path.toFile())) {
            var content = archive.getEntry("content.xml");
            if (content == null || content.getSize() > TabularFiles.MAX_WORKBOOK_ENTRY_BYTES) {
                throw new IOException("Missing or oversized ODS workbook content.");
            }
            try (var stream = archive.getInputStream(content)) {
                var xml = TabularFiles.spreadsheetXml().createXMLStreamReader(stream);
                try {
                    readFirstSheet(xml, accept);
                } finally {
                    xml.close();
                }
            }
        }
    }

    private static void readFirstSheet(XMLStreamReader xml, Consumer<List<String>> accept) throws XMLStreamException {
        boolean spreadsheet = false;
        boolean sheet = false;
        while (xml.hasNext()) {
            int event = xml.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                if (element(xml, OFFICE, "spreadsheet")) {
                    spreadsheet = true;
                } else if (spreadsheet && element(xml, TABLE, "table")) {
                    sheet = true;
                } else if (sheet && element(xml, TABLE, "table-row")) {
                    int count = repeat(xml, TABLE, "number-rows-repeated");
                    var row = readRow(xml);
                    if (row.size() > 0) {
                        for (int index = 0; index < count; index++) row.emit(accept);
                    }
                }
            } else if (event == XMLStreamConstants.END_ELEMENT && sheet && element(xml, TABLE, "table")) {
                return;
            }
        }
    }

    private static TabularFiles.SpreadsheetRow readRow(XMLStreamReader xml) throws XMLStreamException {
        var row = new TabularFiles.SpreadsheetRow();
        long column = 0;
        while (xml.hasNext()) {
            int event = xml.next();
            if (event == XMLStreamConstants.END_ELEMENT && element(xml, TABLE, "table-row")) return row;
            if (event != XMLStreamConstants.START_ELEMENT
                    || !(element(xml, TABLE, "table-cell") || element(xml, TABLE, "covered-table-cell"))) continue;

            int count = repeat(xml, TABLE, "number-columns-repeated");
            String value = readCell(xml);
            if (!value.isBlank()) {
                if (column + count > TabularDatasets.MAX_COLUMNS) {
                    throw TabularDatasets.badRequest("Data files can have up to 128 columns.");
                }
                for (int index = 0; index < count; index++) row.put((int) column + index, value);
            }
            column += count;
        }
        return row;
    }

    private static String readCell(XMLStreamReader xml) throws XMLStreamException {
        String type = xml.getAttributeValue(OFFICE, "value-type");
        String raw = switch (type == null ? "" : type) {
            case "float", "currency", "percentage" -> decimal(xml.getAttributeValue(OFFICE, "value"));
            case "date" -> xml.getAttributeValue(OFFICE, "date-value");
            case "time" -> xml.getAttributeValue(OFFICE, "time-value");
            case "boolean" -> xml.getAttributeValue(OFFICE, "boolean-value");
            case "string" -> xml.getAttributeValue(OFFICE, "string-value");
            default -> null;
        };

        StringBuilder text = new StringBuilder();
        int depth = 1;
        int paragraph = 0;
        while (xml.hasNext() && depth > 0) {
            int event = xml.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                depth++;
                if (raw != null) continue;
                if (element(xml, TEXT, "p") && depth == 2) {
                    if (!text.isEmpty()) text.append('\n');
                    paragraph = depth;
                } else if (paragraph > 0 && element(xml, TEXT, "s")) {
                    text.append(" ".repeat(Math.min(2049, repeat(xml, TEXT, "c"))));
                } else if (paragraph > 0 && element(xml, TEXT, "tab")) {
                    text.append('\t');
                } else if (paragraph > 0 && element(xml, TEXT, "line-break")) {
                    text.append('\n');
                }
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                if (depth == paragraph) paragraph = 0;
                depth--;
            } else if (paragraph > 0 && (event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA)) {
                text.append(xml.getTextCharacters(), xml.getTextStart(), xml.getTextLength());
            }
            if (text.length() > 2048) {
                throw TabularDatasets.badRequest("A data field exceeds the supported length.");
            }
        }
        return raw == null ? text.toString() : raw;
    }

    private static String decimal(String value) {
        if (value == null) return null;
        BigDecimal decimal = new BigDecimal(value).stripTrailingZeros();
        return Math.abs((long) decimal.scale()) <= 512 ? decimal.toPlainString() : value;
    }

    private static boolean element(XMLStreamReader xml, String namespace, String name) {
        return name.equals(xml.getLocalName()) && namespace.equals(xml.getNamespaceURI());
    }

    private static int repeat(XMLStreamReader xml, String namespace, String name) throws XMLStreamException {
        String value = xml.getAttributeValue(namespace, name);
        if (value == null) return 1;
        int count = Integer.parseInt(value);
        if (count < 1) throw new XMLStreamException("Spreadsheet repeat counts must be positive.");
        return count;
    }
}
