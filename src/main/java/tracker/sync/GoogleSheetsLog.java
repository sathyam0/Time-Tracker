package tracker.sync;

import com.google.api.client.auth.oauth2.TokenResponseException;
import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.http.GenericUrl;
import com.google.api.client.http.HttpRequestInitializer;
import com.google.api.client.http.HttpResponseException;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.json.GenericJson;
import com.google.api.client.json.JsonObjectParser;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.services.sheets.v4.Sheets;
import com.google.api.services.sheets.v4.model.AddChartRequest;
import com.google.api.services.sheets.v4.model.AddSheetRequest;
import com.google.api.services.sheets.v4.model.BasicChartAxis;
import com.google.api.services.sheets.v4.model.BasicChartDomain;
import com.google.api.services.sheets.v4.model.BasicChartSeries;
import com.google.api.services.sheets.v4.model.BasicChartSpec;
import com.google.api.services.sheets.v4.model.BatchUpdateSpreadsheetRequest;
import com.google.api.services.sheets.v4.model.CellData;
import com.google.api.services.sheets.v4.model.CellFormat;
import com.google.api.services.sheets.v4.model.ChartData;
import com.google.api.services.sheets.v4.model.ChartSourceRange;
import com.google.api.services.sheets.v4.model.ChartSpec;
import com.google.api.services.sheets.v4.model.Color;
import com.google.api.services.sheets.v4.model.DimensionProperties;
import com.google.api.services.sheets.v4.model.DimensionRange;
import com.google.api.services.sheets.v4.model.EmbeddedChart;
import com.google.api.services.sheets.v4.model.EmbeddedObjectPosition;
import com.google.api.services.sheets.v4.model.GridCoordinate;
import com.google.api.services.sheets.v4.model.GridProperties;
import com.google.api.services.sheets.v4.model.GridRange;
import com.google.api.services.sheets.v4.model.NumberFormat;
import com.google.api.services.sheets.v4.model.OverlayPosition;
import com.google.api.services.sheets.v4.model.Request;
import com.google.api.services.sheets.v4.model.Sheet;
import com.google.api.services.sheets.v4.model.SheetProperties;
import com.google.api.services.sheets.v4.model.Spreadsheet;
import com.google.api.services.sheets.v4.model.SpreadsheetProperties;
import com.google.api.services.sheets.v4.model.TextFormat;
import com.google.api.services.sheets.v4.model.UpdateDimensionPropertiesRequest;
import com.google.api.services.sheets.v4.model.ValueRange;
import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import tracker.core.Session;

/**
 * Logs sessions to a Google spreadsheet: one append-only row per session in "Log", and a
 * "Summary" tab built from formulas over Log, so the sheet does the maths, not Java.
 * Dates and durations are sent as numbers and shown through the sheet's own formats
 * (Mon 15 Dec 2026, 21:51, 1:25:00), so the sheet can sort and add them.
 */
public final class GoogleSheetsLog implements SessionLog {

    static final String LOG = "Log";
    static final String SUMMARY = "Summary";
    /**
     * The session id is the last column, hidden. Not the first: Google's append skips a hidden
     * first column and writes every row one column to the right (seen live, 2026-12-15).
     */
    static final List<Object> HEADERS = List.of("Date", "Task", "Mode", "Started", "Ended", "Time spent", "Session ID");
    static final int ID_COLUMN = 6; // G
    static final String SUMMARY_TABLE = "=QUERY(Log!A:G, \"select B, sum(F), count(G), avg(F), max(A) "
            + "where G is not null group by B order by sum(F) desc "
            + "label B 'Task', sum(F) 'Total time', count(G) 'Sessions', avg(F) 'Average', max(A) 'Last done'\", 1)";
    static final String THIS_WEEK = "=MAP(A2:A, LAMBDA(t, IF(t=\"\", \"\", "
            + "SUMIFS(Log!F2:F, Log!B2:B, t, Log!A2:A, \">=\"&(TODAY()-WEEKDAY(TODAY(), 2)+1)))))";
    static final String THIS_MONTH = "=MAP(A2:A, LAMBDA(t, IF(t=\"\", \"\", "
            + "SUMIFS(Log!F2:F, Log!B2:B, t, Log!A2:A, \">=\"&(EOMONTH(TODAY(), -1)+1)))))";
    /** Total hours as a plain number, for the chart (charts can't read [h]:mm durations). Column is hidden. */
    static final String HOURS = "=MAP(B2:B, LAMBDA(x, IF(x=\"\", \"\", x*24)))";
    /** RAW: values are stored exactly as sent, so a task named "=SUM(A1)" is text, never a formula. */
    static final String RAW = "RAW";
    private static final int LOG_ID = 0;
    private static final int SUMMARY_ID = 1;
    private static final long SHEETS_EPOCH_OFFSET = 25_569; // days from 1899-12-30 (Sheets' day 0) to 1970-01-01

    private final Sheets sheets;
    private final String spreadsheetId;
    private final ZoneId zone;
    private static final long BIN_CHECK_NANOS = 60_000_000_000L;
    private Set<String> knownIds; // ids already in Log; null means "read them again before trusting"
    long lastBinCheck = Long.MIN_VALUE / 2; // package-private so a test can make it a minute old

    private GoogleSheetsLog(Sheets sheets, String spreadsheetId, ZoneId zone) {
        this.sheets = sheets;
        this.spreadsheetId = spreadsheetId;
        this.zone = zone;
    }

    public static Sheets api(HttpTransport transport, HttpRequestInitializer auth) {
        return new Sheets.Builder(transport, GsonFactory.getDefaultInstance(), auth)
                .setApplicationName("Time Tracker").build();
    }

    /** Creates a new "Time Tracker" spreadsheet with both tabs ready. */
    public static GoogleSheetsLog create(Sheets sheets, ZoneId zone) throws IOException {
        try {
            Spreadsheet created = sheets.spreadsheets().create(new Spreadsheet()
                    // en_US so the formulas' commas parse the same in every country; the zone makes TODAY() yours
                    .setProperties(new SpreadsheetProperties().setTitle("Time Tracker").setLocale("en_US")
                            .setTimeZone(zone.getId()))
                    .setSheets(List.of(tab(LOG, LOG_ID), tab(SUMMARY, SUMMARY_ID))))
                    .setFields("spreadsheetId").execute();
            GoogleSheetsLog log = new GoogleSheetsLog(sheets, created.getSpreadsheetId(), zone);
            log.setUpLog(LOG_ID);
            log.setUpSummary(SUMMARY_ID);
            log.knownIds = new HashSet<>();
            return log;
        } catch (IOException e) {
            throw translate(e);
        }
    }

    /** Opens the saved spreadsheet and adds any missing tab, without touching other data. */
    public static GoogleSheetsLog open(Sheets sheets, String spreadsheetId, ZoneId zone) throws IOException {
        try {
            GoogleSheetsLog log = new GoogleSheetsLog(sheets, spreadsheetId, zone);
            log.failIfBinned();
            Set<String> titles = sheets.spreadsheets().get(spreadsheetId).setFields("sheets.properties.title").execute()
                    .getSheets().stream().map(s -> s.getProperties().getTitle()).collect(Collectors.toSet());
            if (!titles.contains(LOG)) log.setUpLog(log.addTab(LOG));
            if (!titles.contains(SUMMARY)) log.setUpSummary(log.addTab(SUMMARY)); // only ever a tab it just made
            if (titles.contains(LOG)) {
                List<List<Object>> firstRow = sheets.spreadsheets().values().get(spreadsheetId, LOG + "!A1:G1").execute().getValues();
                if (firstRow == null || firstRow.isEmpty()) log.writeHeaders();
            }
            return log;
        } catch (IOException e) {
            throw translate(e);
        }
    }

    public String id() {
        return spreadsheetId;
    }

    @Override
    public void log(Session session) throws IOException {
        try {
            if (System.nanoTime() - lastBinCheck > BIN_CHECK_NANOS) failIfBinned();
            if (knownIds == null) knownIds = readIds();
            if (knownIds.contains(session.id())) return;
            sheets.spreadsheets().values()
                    .append(spreadsheetId, LOG + "!A:G", new ValueRange().setValues(List.of(row(session, zone))))
                    .setValueInputOption(RAW)
                    // OVERWRITE fills the empty, pre-formatted rows below the table. INSERT_ROWS would copy the
                    // header's formatting onto each row and push Summary's Log!X2:X references down a row (seen live).
                    .setInsertDataOption("OVERWRITE")
                    .execute();
            knownIds.add(session.id());
        } catch (IOException e) {
            knownIds = null; // the append may have landed even though we got an error: re-check next time
            throw translate(e);
        }
    }

    /**
     * One Log row. Dates and times go as Sheets serial numbers (days since 1899-12-30) and the
     * time spent as a fraction of a day, so the column formats show them and formulas add them.
     */
    static List<Object> row(Session s, ZoneId zone) {
        return List.of(
                serial(s.date(zone)),
                s.task(),
                s.mode() == Session.Mode.TIMER ? "Timer" : "Stopwatch",
                serial(s.start().atZone(zone)),
                serial(s.end().atZone(zone)),
                s.active().toMillis() / 86_400_000.0,
                s.id());
    }

    static double serial(LocalDate date) {
        return date.toEpochDay() + SHEETS_EPOCH_OFFSET;
    }

    static double serial(ZonedDateTime t) {
        return serial(t.toLocalDate()) + t.toLocalTime().toSecondOfDay() / 86_400.0;
    }

    /** Turns Google's errors into the two that need the user: reconnect, or a missing sheet. */
    static IOException translate(IOException e) {
        if (e instanceof SessionLog.AccessLost || e instanceof SessionLog.DestinationGone) return e;
        if (e instanceof TokenResponseException) {
            return new SessionLog.AccessLost("Google sign-in expired or was revoked.", e);
        }
        if (e instanceof HttpResponseException h) {
            String details = e instanceof GoogleJsonResponseException g && g.getDetails() != null
                    ? String.valueOf(g.getDetails().get("status")) + " " + g.getDetails().getMessage() : "";
            if (h.getStatusCode() == 401 || details.contains("SCOPE_INSUFFICIENT") || details.contains("insufficient authentication scopes")) {
                return new SessionLog.AccessLost("Google sign-in no longer allows access.", e);
            }
            if (h.getStatusCode() == 404 || h.getStatusCode() == 403) {
                return new SessionLog.DestinationGone("The Time Tracker sheet can't be found.", e);
            }
        }
        return e;
    }

    /**
     * A sheet in the Bin still accepts rows, so "deleted" has to be asked of Drive. Only a clear
     * "in the Bin" or "not found" counts: any other answer (offline, Drive API not enabled) is
     * ignored, so a hiccup can never make the app start a new sheet.
     */
    void failIfBinned() throws SessionLog.DestinationGone {
        lastBinCheck = System.nanoTime();
        Object trashed;
        try {
            trashed = sheets.getRequestFactory()
                    .buildGetRequest(new GenericUrl("https://www.googleapis.com/drive/v3/files/" + spreadsheetId + "?fields=trashed"))
                    .setParser(new JsonObjectParser(GsonFactory.getDefaultInstance()))
                    .execute().parseAs(GenericJson.class).get("trashed");
        } catch (HttpResponseException e) {
            if (e.getStatusCode() == 404) throw new SessionLog.DestinationGone("The Time Tracker sheet was deleted.", e);
            System.err.println("Couldn't check the Bin (HTTP " + e.getStatusCode() + "); carrying on.");
            return;
        } catch (IOException | RuntimeException e) {
            System.err.println("Couldn't check the Bin: " + e.getClass().getSimpleName() + "; carrying on.");
            return;
        }
        if (Boolean.TRUE.equals(trashed)) throw new SessionLog.DestinationGone("The Time Tracker sheet is in the Bin.", null);
    }

    private Set<String> readIds() throws IOException {
        List<List<Object>> col = sheets.spreadsheets().values().get(spreadsheetId, LOG + "!G2:G").execute().getValues();
        Set<String> ids = new HashSet<>();
        if (col != null) col.stream().filter(r -> !r.isEmpty()).forEach(r -> ids.add(String.valueOf(r.get(0))));
        return ids;
    }

    private void writeHeaders() throws IOException {
        sheets.spreadsheets().values().update(spreadsheetId, LOG + "!A1:G1", new ValueRange().setValues(List.of(HEADERS)))
                .setValueInputOption(RAW).execute();
    }

    private void setUpLog(int sheetId) throws IOException {
        writeHeaders();
        batch(List.of(
                header(sheetId),
                columnFormat(sheetId, 0, 1, "DATE", "ddd d mmm yyyy"),
                columnFormat(sheetId, 3, 5, "TIME", "hh:mm"),
                columnFormat(sheetId, 5, 6, "NUMBER", "[h]:mm:ss"), // NUMBER, not TIME: QUERY won't sum a time-of-day column
                hideColumn(sheetId, ID_COLUMN),                    // the session id is for the app, not for you
                width(sheetId, 0, 1, 140), width(sheetId, 1, 2, 220), width(sheetId, 2, 6, 100)));
    }

    private void setUpSummary(int sheetId) throws IOException {
        // The one place formulas are written, so USER_ENTERED (not RAW) is right here.
        sheets.spreadsheets().values().batchUpdate(spreadsheetId,
                new com.google.api.services.sheets.v4.model.BatchUpdateValuesRequest()
                        .setValueInputOption("USER_ENTERED")
                        .setData(List.of(
                                new ValueRange().setRange(SUMMARY + "!A1").setValues(List.of(List.of(SUMMARY_TABLE))),
                                new ValueRange().setRange(SUMMARY + "!F1:H2").setValues(List.of(
                                        List.of("This week", "This month", "Hours"),
                                        List.of(THIS_WEEK, THIS_MONTH, HOURS))))))
                .execute();
        batch(List.of(
                header(sheetId),
                columnFormat(sheetId, 1, 2, "TIME", "[h]:mm"),
                columnFormat(sheetId, 3, 4, "TIME", "[h]:mm"),
                columnFormat(sheetId, 4, 5, "DATE", "ddd d mmm yyyy"),
                columnFormat(sheetId, 5, 7, "TIME", "[h]:mm"),
                hideColumn(sheetId, 7),
                width(sheetId, 0, 1, 220), width(sheetId, 1, 7, 110),
                chart(sheetId)));
    }

    private void batch(List<Request> requests) throws IOException {
        sheets.spreadsheets().batchUpdate(spreadsheetId, new BatchUpdateSpreadsheetRequest().setRequests(requests)).execute();
    }

    private int addTab(String title) throws IOException {
        return sheets.spreadsheets().batchUpdate(spreadsheetId, new BatchUpdateSpreadsheetRequest().setRequests(List.of(
                        new Request().setAddSheet(new AddSheetRequest().setProperties(tab(title, null).getProperties())))))
                .execute().getReplies().get(0).getAddSheet().getProperties().getSheetId();
    }

    private static Sheet tab(String title, Integer sheetId) {
        return new Sheet().setProperties(new SheetProperties().setTitle(title).setSheetId(sheetId)
                .setGridProperties(new GridProperties().setFrozenRowCount(1)));
    }

    private static Request header(int sheetId) {
        return new Request().setRepeatCell(new com.google.api.services.sheets.v4.model.RepeatCellRequest()
                .setRange(new GridRange().setSheetId(sheetId).setStartRowIndex(0).setEndRowIndex(1))
                .setCell(new CellData().setUserEnteredFormat(new CellFormat()
                        .setTextFormat(new TextFormat().setBold(true))
                        .setBackgroundColor(new Color().setRed(0.93f).setGreen(0.94f).setBlue(0.96f))))
                .setFields("userEnteredFormat(textFormat,backgroundColor)"));
    }

    private static Request columnFormat(int sheetId, int fromCol, int toCol, String type, String pattern) {
        return new Request().setRepeatCell(new com.google.api.services.sheets.v4.model.RepeatCellRequest()
                .setRange(new GridRange().setSheetId(sheetId).setStartRowIndex(1).setStartColumnIndex(fromCol).setEndColumnIndex(toCol))
                .setCell(new CellData().setUserEnteredFormat(new CellFormat()
                        .setNumberFormat(new NumberFormat().setType(type).setPattern(pattern))))
                .setFields("userEnteredFormat.numberFormat"));
    }

    private static Request hideColumn(int sheetId, int col) {
        return new Request().setUpdateDimensionProperties(new UpdateDimensionPropertiesRequest()
                .setRange(new DimensionRange().setSheetId(sheetId).setDimension("COLUMNS").setStartIndex(col).setEndIndex(col + 1))
                .setProperties(new DimensionProperties().setHiddenByUser(true))
                .setFields("hiddenByUser"));
    }

    private static Request width(int sheetId, int fromCol, int toCol, int pixels) {
        return new Request().setUpdateDimensionProperties(new UpdateDimensionPropertiesRequest()
                .setRange(new DimensionRange().setSheetId(sheetId).setDimension("COLUMNS").setStartIndex(fromCol).setEndIndex(toCol))
                .setProperties(new DimensionProperties().setPixelSize(pixels))
                .setFields("pixelSize"));
    }

    /** Bar chart of hours per task, beside the Summary table. */
    private static Request chart(int sheetId) {
        GridRange tasks = new GridRange().setSheetId(sheetId).setStartRowIndex(1).setEndRowIndex(51).setStartColumnIndex(0).setEndColumnIndex(1);
        GridRange hours = new GridRange().setSheetId(sheetId).setStartRowIndex(1).setEndRowIndex(51).setStartColumnIndex(7).setEndColumnIndex(8);
        return new Request().setAddChart(new AddChartRequest().setChart(new EmbeddedChart()
                .setSpec(new ChartSpec().setTitle("Hours per task").setBasicChart(new BasicChartSpec()
                        .setChartType("BAR").setLegendPosition("NO_LEGEND").setHeaderCount(0)
                        .setAxis(List.of(new BasicChartAxis().setPosition("BOTTOM_AXIS").setTitle("Hours")))
                        .setDomains(List.of(new BasicChartDomain().setDomain(data(tasks))))
                        .setSeries(List.of(new BasicChartSeries().setSeries(data(hours))
                                .setColor(new Color().setRed(0.37f).setGreen(0.42f).setBlue(0.82f))))))
                .setPosition(new EmbeddedObjectPosition().setOverlayPosition(new OverlayPosition()
                        .setAnchorCell(new GridCoordinate().setSheetId(sheetId).setRowIndex(1).setColumnIndex(8))
                        .setWidthPixels(520).setHeightPixels(320)))));
    }

    private static ChartData data(GridRange range) {
        return new ChartData().setSourceRange(new ChartSourceRange().setSources(List.of(range)));
    }
}
