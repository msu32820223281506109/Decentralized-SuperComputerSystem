package com.santoge.compute.analysis;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.io.input.BOMInputStream;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.openxml4j.exceptions.OpenXML4JException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.ooxml.POIXMLException;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Comment;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.util.XMLHelper;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.eventusermodel.XSSFSheetXMLHandler;
import org.springframework.web.multipart.MultipartFile;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

final class TabularFiles {

    static final long MAX_WORKBOOK_ENTRY_BYTES = 768L * 1024 * 1024;
    private static final CSVFormat CSV = CSVFormat.RFC4180.builder()
            .setIgnoreEmptyLines(true).setTrim(true).get();
    private static final CSVFormat TSV = CSV.builder().setDelimiter('\t').get();

    static {
        ZipSecureFile.setMaxEntrySize(MAX_WORKBOOK_ENTRY_BYTES);
    }

    private TabularFiles() {
    }

    static boolean supports(String filename) {
        return format(filename) != null;
    }

    static void read(MultipartFile file, Consumer<List<String>> accept) throws IOException {
        Format format = format(file.getOriginalFilename());
        if (format == Format.CSV || format == Format.TSV) {
            delimited(file, format == Format.CSV ? CSV : TSV, accept);
            return;
        }
        Path copy = Files.createTempFile("workmesh-workbook-", null);
        try {
            file.transferTo(copy);
            switch (format) {
                case XLS -> legacyExcel(copy, accept);
                case XLSX, XLSM -> excel(copy, accept);
                case ODS -> OpenDocumentRows.read(copy, accept);
                default -> throw new IllegalStateException("Expected a workbook format.");
            }
        } catch (OpenXML4JException | SAXException | XMLStreamException | ParserConfigurationException | POIXMLException
                 | IllegalArgumentException | EncryptedDocumentException invalidWorkbook) {
            throw new IOException("Use a valid, unencrypted spreadsheet.", invalidWorkbook);
        } finally {
            Files.deleteIfExists(copy);
        }
    }

    private static void delimited(MultipartFile file, CSVFormat format, Consumer<List<String>> accept)
            throws IOException {
        try (var stream = BOMInputStream.builder().setInputStream(file.getInputStream()).get();
             var reader = new InputStreamReader(stream, StandardCharsets.UTF_8.newDecoder()
                     .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT));
             var parser = CSVParser.parse(reader, format)) {
            int width = -1;
            for (var row : parser) {
                if (width == -1) {
                    width = row.size();
                } else if (row.size() != width) {
                    throw TabularDatasets.badRequest("Row " + row.getRecordNumber() + " has the wrong number of columns.");
                }
                accept.accept(row.toList());
            }
        }
    }

    private static void legacyExcel(Path file, Consumer<List<String>> accept) throws IOException {
        try (var filesystem = new POIFSFileSystem(file.toFile(), true);
             var workbook = new HSSFWorkbook(filesystem)) {
            if (workbook.getNumberOfSheets() == 0) return;
            boolean date1904 = workbook.getInternalWorkbook().isUsing1904DateWindowing();
            for (var sheetRow : workbook.getSheetAt(0)) {
                var row = new SpreadsheetRow();
                for (Cell cell : sheetRow) {
                    CellType type = cell.getCellType() == CellType.FORMULA
                            ? cell.getCachedFormulaResultType() : cell.getCellType();
                    String value = switch (type) {
                        case NUMERIC -> numeric(cell.getNumericCellValue(), DateUtil.isCellDateFormatted(cell), date1904);
                        case STRING -> cell.getStringCellValue();
                        case BOOLEAN -> Boolean.toString(cell.getBooleanCellValue());
                        default -> "";
                    };
                    row.put(cell.getColumnIndex(), value);
                }
                row.emit(accept);
            }
        }
    }

    private static void excel(Path file, Consumer<List<String>> accept)
            throws IOException, OpenXML4JException, SAXException, XMLStreamException, ParserConfigurationException {
        try (var workbook = OPCPackage.open(file.toFile(), PackageAccess.READ)) {
            var workbookReader = new XSSFReader(workbook);
            workbookReader.setUseReadOnlySharedStringsTable(true);
            var sheets = workbookReader.getSheetsData();
            if (!sheets.hasNext()) return;

            boolean date1904;
            try (var workbookData = workbookReader.getWorkbookData()) {
                date1904 = uses1904Dates(workbookData);
            }
            var formatter = new DataFormatter(Locale.ROOT) {
                @Override
                public String formatRawCellContents(double value, int index, String pattern, boolean ignoredDateSystem) {
                    return numeric(value, DateUtil.isADateFormat(index, pattern), date1904);
                }
            };
            var parser = XMLHelper.newXMLReader();
            parser.setContentHandler(new XSSFSheetXMLHandler(workbookReader.getStylesTable(),
                    workbookReader.getSharedStringsTable(), new XSSFSheetXMLHandler.SheetContentsHandler() {
                        private SpreadsheetRow row;

                        @Override
                        public void startRow(int rowNum) {
                            row = new SpreadsheetRow();
                        }

                        @Override
                        public void endRow(int rowNum) {
                            row.emit(accept);
                        }

                        @Override
                        public void cell(String reference, String value, Comment comment) {
                            row.put(reference == null ? row.size() : new CellReference(reference).getCol(), value);
                        }
                    }, formatter, false));
            try (var firstSheet = sheets.next()) {
                parser.parse(new InputSource(firstSheet));
            }
        }
    }

    static XMLInputFactory spreadsheetXml() {
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return factory;
    }

    private static boolean uses1904Dates(InputStream workbook) throws XMLStreamException {
        var xml = spreadsheetXml().createXMLStreamReader(workbook);
        try {
            while (xml.hasNext()) {
                if (xml.next() == XMLStreamConstants.START_ELEMENT && xml.getLocalName().equals("workbookPr")) {
                    String flag = xml.getAttributeValue(null, "date1904");
                    return "1".equals(flag) || "true".equals(flag);
                }
            }
            return false;
        } finally {
            xml.close();
        }
    }

    private static String numeric(double value, boolean date, boolean date1904) {
        if (date && DateUtil.isValidExcelDate(value)) {
            var timestamp = DateUtil.getLocalDateTime(value, date1904);
            return timestamp.toLocalTime().toNanoOfDay() == 0
                    ? timestamp.toLocalDate().toString() : timestamp.toString();
        }
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    private static Format format(String filename) {
        if (filename == null || filename.lastIndexOf('.') < 0) return null;
        return switch (filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)) {
            case "csv" -> Format.CSV;
            case "tsv" -> Format.TSV;
            case "xls" -> Format.XLS;
            case "xlsx" -> Format.XLSX;
            case "xlsm" -> Format.XLSM;
            case "ods" -> Format.ODS;
            default -> null;
        };
    }

    private enum Format { CSV, TSV, XLS, XLSX, XLSM, ODS }

    static final class SpreadsheetRow {
        private final List<String> cells = new ArrayList<>();

        void put(int index, String value) {
            if (value == null || value.isBlank()) return;
            if (index >= TabularDatasets.MAX_COLUMNS) {
                throw TabularDatasets.badRequest("Data files can have up to 128 columns.");
            }
            while (cells.size() <= index) cells.add("");
            cells.set(index, value);
        }

        int size() {
            return cells.size();
        }

        void emit(Consumer<List<String>> accept) {
            if (!cells.isEmpty()) accept.accept(cells);
        }
    }
}
