package tracker.sync;

import com.google.api.client.auth.oauth2.TokenResponseException;
import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.http.HttpRequestInitializer;
import com.google.api.client.http.HttpResponseException;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.services.sheets.v4.Sheets;
import com.google.api.services.sheets.v4.model.AddSheetRequest;
import com.google.api.services.sheets.v4.model.BatchUpdateSpreadsheetRequest;
import com.google.api.services.sheets.v4.model.GridProperties;
import com.google.api.services.sheets.v4.model.Request;
import com.google.api.services.sheets.v4.model.Sheet;
import com.google.api.services.sheets.v4.model.SheetProperties;
import com.google.api.services.sheets.v4.model.Spreadsheet;
import com.google.api.services.sheets.v4.model.SpreadsheetProperties;
import com.google.api.services.sheets.v4.model.ValueRange;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import tracker.core.Session;

/**
 * Logs sessions to a Google spreadsheet: one append-only row per session in "Log", and a
 * "Summary" tab that is one QUERY formula over Log, so the sheet does the maths, not Java.
 */
public final class GoogleSheetsLog implements SessionLog {

    static final String LOG = "Log";
    static final String SUMMARY = "Summary";
    static final List<Object> HEADERS = List.of("session_id", "date", "task", "mode", "start", "end", "active_minutes");
    static final String SUMMARY_FORMULA = "=QUERY(Log!A:G, \"select C, sum(G), count(A), avg(G), max(B) "
            + "where A is not null group by C order by sum(G) desc "
            + "label C 'task', sum(G) 'total time', count(A) 'sessions', avg(G) 'average per session', max(B) 'last done' "
            + "format sum(G) '0', avg(G) '0'\", 1)";
    /** RAW: values are stored exactly as sent, so a task named "=SUM(A1)" is text, never a formula. */
    static final String RAW = "RAW";
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Sheets sheets;
    private final String spreadsheetId;
    private final ZoneId zone;
    private Set<String> knownIds; // ids already in Log; null means "read them again before trusting"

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
                    // en_US so the formula's commas and decimal points parse the same in every country
                    .setProperties(new SpreadsheetProperties().setTitle("Time Tracker").setLocale("en_US"))
                    .setSheets(List.of(tab(LOG), tab(SUMMARY))))
                    .setFields("spreadsheetId").execute();
            GoogleSheetsLog log = new GoogleSheetsLog(sheets, created.getSpreadsheetId(), zone);
            log.writeHeaders();
            log.writeSummary();
            log.knownIds = new HashSet<>();
            return log;
        } catch (IOException e) {
            throw translate(e);
        }
    }

    /** Opens the saved spreadsheet and adds any missing tab or header, without touching other data. */
    public static GoogleSheetsLog open(Sheets sheets, String spreadsheetId, ZoneId zone) throws IOException {
        try {
            GoogleSheetsLog log = new GoogleSheetsLog(sheets, spreadsheetId, zone);
            Set<String> titles = sheets.spreadsheets().get(spreadsheetId).setFields("sheets.properties.title").execute()
                    .getSheets().stream().map(s -> s.getProperties().getTitle()).collect(Collectors.toSet());
            if (!titles.contains(LOG)) log.addTab(LOG);
            if (!titles.contains(SUMMARY)) {
                log.addTab(SUMMARY);
                log.writeSummary(); // only ever into a tab this app just created
            }
            List<List<Object>> firstRow = sheets.spreadsheets().values().get(spreadsheetId, LOG + "!A1:G1").execute().getValues();
            if (firstRow == null || firstRow.isEmpty()) log.writeHeaders();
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
            if (knownIds == null) knownIds = readIds();
            if (knownIds.contains(session.id())) return;
            sheets.spreadsheets().values()
                    .append(spreadsheetId, LOG + "!A:G", new ValueRange().setValues(List.of(row(session, zone))))
                    .setValueInputOption(RAW)
                    .setInsertDataOption("INSERT_ROWS")
                    .execute();
            knownIds.add(session.id());
        } catch (IOException e) {
            knownIds = null; // the append may have landed even though we got an error: re-check next time
            throw translate(e);
        }
    }

    /** One Log row. Dates and times are ISO text; minutes are a number, so the formulas can add them. */
    static List<Object> row(Session s, ZoneId zone) {
        return List.of(
                s.id(),
                s.date(zone).toString(),
                s.task(),
                s.mode().name().toLowerCase(Locale.ROOT),
                DATE_TIME.format(s.start().atZone(zone)),
                DATE_TIME.format(s.end().atZone(zone)),
                BigDecimal.valueOf(s.active().toMillis()).divide(BigDecimal.valueOf(60_000), 2, RoundingMode.HALF_UP));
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

    private Set<String> readIds() throws IOException {
        List<List<Object>> col = sheets.spreadsheets().values().get(spreadsheetId, LOG + "!A2:A").execute().getValues();
        Set<String> ids = new HashSet<>();
        if (col != null) col.stream().filter(r -> !r.isEmpty()).forEach(r -> ids.add(String.valueOf(r.get(0))));
        return ids;
    }

    private void writeHeaders() throws IOException {
        sheets.spreadsheets().values().update(spreadsheetId, LOG + "!A1:G1", new ValueRange().setValues(List.of(HEADERS)))
                .setValueInputOption(RAW).execute();
    }

    private void writeSummary() throws IOException {
        sheets.spreadsheets().values().update(spreadsheetId, SUMMARY + "!A1", new ValueRange().setValues(List.of(List.of(SUMMARY_FORMULA))))
                .setValueInputOption("USER_ENTERED").execute(); // the one place a formula is wanted
    }

    private void addTab(String title) throws IOException {
        sheets.spreadsheets().batchUpdate(spreadsheetId, new BatchUpdateSpreadsheetRequest().setRequests(List.of(
                new Request().setAddSheet(new AddSheetRequest().setProperties(tab(title).getProperties()))))).execute();
    }

    private static Sheet tab(String title) {
        return new Sheet().setProperties(new SheetProperties().setTitle(title)
                .setGridProperties(new GridProperties().setFrozenRowCount(1)));
    }
}
