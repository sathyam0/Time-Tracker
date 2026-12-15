package tracker.sync;

import static java.time.Duration.ofMinutes;
import static org.junit.jupiter.api.Assertions.*;

import com.google.api.client.http.LowLevelHttpRequest;
import com.google.api.client.http.LowLevelHttpResponse;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import com.google.api.services.sheets.v4.Sheets;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tracker.core.Session;
import tracker.core.Session.Mode;

/** Runs the real request code against a fake Sheets server, never the real Google API. */
class GoogleSheetsLogTest {

    static final ZoneId ZONE = ZoneId.of("Europe/London");
    static final Instant START = Instant.parse("2026-12-15T23:50:00Z");

    /** A pretend Sheets API: records every request and answers from a small handler. */
    static final class FakeSheets extends MockHttpTransport {
        record Call(String method, String url, String body) {}
        interface Handler { MockLowLevelHttpResponse answer(Call call) throws IOException; }

        final List<Call> calls = new ArrayList<>();
        Handler handler = call -> json(200, "{}");

        @Override
        public LowLevelHttpRequest buildRequest(String method, String url) {
            return new MockLowLevelHttpRequest(url) {
                @Override
                public LowLevelHttpResponse execute() throws IOException {
                    Call call = new Call(method, URLDecoder.decode(url, StandardCharsets.UTF_8),
                            getContentAsString());
                    calls.add(call);
                    return handler.answer(call);
                }
            };
        }

        List<Call> appends() {
            return calls.stream().filter(c -> c.url().contains(":append")).toList();
        }
    }

    static MockLowLevelHttpResponse json(int status, String body) {
        return new MockLowLevelHttpResponse().setStatusCode(status)
                .setContentType("application/json; charset=UTF-8").setContent(body);
    }

    static MockLowLevelHttpResponse error(int status, String googleStatus, String message) {
        return json(status, "{\"error\":{\"code\":" + status + ",\"message\":\"" + message
                + "\",\"status\":\"" + googleStatus + "\"}}");
    }

    final FakeSheets server = new FakeSheets();
    final Sheets api = GoogleSheetsLog.api(server, null);

    Session session(String id, String task) {
        return new Session(id, task, Mode.TIMER, START, START.plus(ofMinutes(25)), ofMinutes(25).plusSeconds(3));
    }

    GoogleSheetsLog openWithLog() throws IOException {
        server.handler = call -> call.url().contains("fields=sheets.properties.title")
                ? json(200, "{\"sheets\":[{\"properties\":{\"title\":\"Log\"}},{\"properties\":{\"title\":\"Summary\"}}]}")
                : call.url().contains("Log!A1:G1") ? json(200, "{\"values\":[[\"session_id\"]]}")
                : json(200, "{}");
        GoogleSheetsLog log = GoogleSheetsLog.open(api, "sheet-1", ZONE);
        server.calls.clear();
        return log;
    }

    @Test
    void rowSendsDatesAndDurationsAsSheetNumbersAndCountsOnTheStartDate() {
        List<Object> row = GoogleSheetsLog.row(session("id-1", "Mario Kart 8 Deluxe"), ZONE);
        assertEquals(46371.0, row.get(0));                                  // 15 Dec 2026, the start date
        assertEquals("Mario Kart 8 Deluxe", row.get(1));
        assertEquals("Timer", row.get(2));
        assertEquals(46371 + (23 * 60 + 50) / 1440.0, (double) row.get(3), 1e-9); // 23:50 on the 15th
        assertEquals(46372 + 15 / 1440.0, (double) row.get(4), 1e-9);             // 00:15 on the 16th
        assertEquals((25 * 60 + 3) / 86400.0, (double) row.get(5), 1e-12);        // 0:25:03 as a fraction of a day
        assertEquals("id-1", row.get(GoogleSheetsLog.ID_COLUMN));            // last, hidden: see HEADERS
        assertEquals(GoogleSheetsLog.HEADERS.size(), row.size());
    }

    @Test
    void formulaLikeTaskNameIsSentAsPlainTextWithRaw() throws IOException {
        GoogleSheetsLog log = openWithLog();
        server.handler = call -> call.method().equals("GET") ? json(200, "{}") : json(200, "{}");
        log.log(session("id-1", "=SUM(A1)"));

        FakeSheets.Call append = server.appends().get(0);
        assertTrue(append.url().contains("valueInputOption=RAW"), append.url());
        assertTrue(append.body().contains("\"=SUM(A1)\""), append.body());
    }

    @Test
    void retryAfterLostReplyChecksTheSheetAndDoesNotAppendTwice() throws IOException {
        GoogleSheetsLog log = openWithLog();
        List<String> idsInSheet = new ArrayList<>();
        server.handler = call -> {
            if (call.url().contains("Log!G2:G")) {
                StringBuilder values = new StringBuilder();
                for (String id : idsInSheet) values.append(values.isEmpty() ? "" : ",").append("[\"").append(id).append("\"]");
                return json(200, "{\"values\":[" + values + "]}");
            }
            idsInSheet.add("id-1"); // Google stored the row...
            throw new SocketTimeoutException("...but the reply never arrived");
        };
        Session s = session("id-1", "Read");
        assertThrows(SocketTimeoutException.class, () -> log.log(s));
        log.log(s); // the retry

        assertEquals(1, server.appends().size());
        assertEquals(List.of("id-1"), idsInSheet);
    }

    @Test
    void sessionAlreadyInTheSheetIsSkipped() throws IOException {
        GoogleSheetsLog log = openWithLog();
        server.handler = call -> json(200, "{\"values\":[[\"id-1\"]]}");
        log.log(session("id-1", "Read"));
        assertTrue(server.appends().isEmpty());
    }

    @Test
    void createMakesTheSheetWithHeadersAndSummaryFormula() throws IOException {
        server.handler = call -> call.url().endsWith("/spreadsheets?fields=spreadsheetId")
                ? json(200, "{\"spreadsheetId\":\"new-1\"}") : json(200, "{}");
        GoogleSheetsLog log = GoogleSheetsLog.create(api, ZONE);

        assertEquals("new-1", log.id());
        String create = server.calls.get(0).body();
        assertTrue(create.contains("\"title\":\"Time Tracker\"") && create.contains("\"en_US\""), create);
        assertTrue(create.contains("\"Log\"") && create.contains("\"Summary\""), create);
        assertTrue(create.contains("\"timeZone\":\"Europe/London\""), create);
        assertTrue(server.calls.stream().anyMatch(c -> c.url().contains("Log!A1:G1") && c.url().contains("RAW")
                && c.body().contains("Time spent")));
        assertTrue(server.calls.stream().anyMatch(c -> c.url().contains("values:batchUpdate")
                && c.body().contains("USER_ENTERED") && c.body().contains("=QUERY(Log!A:G") && c.body().contains("This week")));
        String formatting = server.calls.stream().filter(c -> c.url().endsWith(":batchUpdate"))
                .map(FakeSheets.Call::body).collect(java.util.stream.Collectors.joining());
        assertTrue(formatting.contains("[h]:mm:ss") && formatting.contains("ddd d mmm yyyy") && formatting.contains("hiddenByUser"), formatting);
        assertTrue(formatting.contains("\"addChart\""), formatting);
    }

    @Test
    void openAddsOnlyWhatIsMissingAndNeverOverwrites() throws IOException {
        server.handler = call -> call.url().contains("fields=sheets.properties.title")
                ? json(200, "{\"sheets\":[{\"properties\":{\"title\":\"Log\"}},{\"properties\":{\"title\":\"My notes\"}}]}")
                : call.url().contains("Log!A1:G1") ? json(200, "{\"values\":[[\"Date\",\"Task\"]]}")
                : call.body() != null && call.body().contains("addSheet")
                        ? json(200, "{\"replies\":[{\"addSheet\":{\"properties\":{\"sheetId\":42,\"title\":\"Summary\"}}}]}")
                : json(200, "{}");
        GoogleSheetsLog.open(api, "sheet-1", ZONE);

        assertTrue(server.calls.stream().anyMatch(c -> c.url().contains(":batchUpdate") && c.body().contains("\"Summary\"")));
        assertTrue(server.calls.stream().anyMatch(c -> c.url().contains("values:batchUpdate") && c.body().contains("=QUERY")));
        assertTrue(server.calls.stream().anyMatch(c -> c.body() != null && c.body().contains("\"sheetId\":42")),
                "the new Summary tab is formatted by the id Google gave it");
        assertFalse(server.calls.stream().anyMatch(c -> c.url().contains("Log!A1:G1") && c.method().equals("PUT")),
                "Log already has headers, so they are left alone");
        assertFalse(server.calls.stream().anyMatch(c -> c.body() != null && c.body().contains("My notes")));
    }

    @Test
    void missingSheetAndLostAccessAreTold() {
        server.handler = call -> error(404, "NOT_FOUND", "Requested entity was not found.");
        assertThrows(SessionLog.DestinationGone.class, () -> GoogleSheetsLog.open(api, "gone", ZONE));

        server.handler = call -> error(403, "PERMISSION_DENIED", "The caller does not have permission");
        assertThrows(SessionLog.DestinationGone.class, () -> GoogleSheetsLog.open(api, "other-account", ZONE));

        server.handler = call -> error(403, "PERMISSION_DENIED", "Request had insufficient authentication scopes.");
        assertThrows(SessionLog.AccessLost.class, () -> GoogleSheetsLog.open(api, "sheet-1", ZONE));

        server.handler = call -> error(401, "UNAUTHENTICATED", "Invalid Credentials");
        assertThrows(SessionLog.AccessLost.class, () -> GoogleSheetsLog.open(api, "sheet-1", ZONE));

        server.handler = call -> error(500, "INTERNAL", "Oops");
        IOException other = assertThrows(IOException.class, () -> GoogleSheetsLog.open(api, "sheet-1", ZONE));
        assertFalse(other instanceof SessionLog.AccessLost || other instanceof SessionLog.DestinationGone);
    }

    @Test
    void sheetInTheBinCountsAsGone() {
        server.handler = call -> call.url().contains("drive/v3/files/sheet-1")
                ? json(200, "{\"trashed\":true}") : json(200, "{}");
        assertThrows(SessionLog.DestinationGone.class, () -> GoogleSheetsLog.open(api, "sheet-1", ZONE));
    }

    @Test
    void binnedWhileRunningIsNoticedBeforeTheNextAppend() throws IOException {
        GoogleSheetsLog log = openWithLog();
        server.handler = call -> call.url().contains("drive/v3/files") ? json(200, "{\"trashed\":true}") : json(200, "{}");
        log.lastBinCheck = System.nanoTime() - 61_000_000_000L; // the last check was over a minute ago
        assertThrows(SessionLog.DestinationGone.class, () -> log.log(session("id-1", "Read")));
        assertTrue(server.appends().isEmpty());
    }

    @Test
    void failedBinCheckNeverMakesANewSheet() throws IOException {
        // e.g. the Drive API isn't enabled in the Cloud project: 403, which must be ignored here
        server.handler = call -> call.url().contains("drive/v3/files")
                ? error(403, "PERMISSION_DENIED", "Drive API has not been used in project")
                : call.url().contains("fields=sheets.properties.title")
                ? json(200, "{\"sheets\":[{\"properties\":{\"title\":\"Log\"}},{\"properties\":{\"title\":\"Summary\"}}]}")
                : call.url().contains("Log!A1:G1") ? json(200, "{\"values\":[[\"Date\"]]}")
                : json(200, "{}");
        assertEquals("sheet-1", GoogleSheetsLog.open(api, "sheet-1", ZONE).id());
    }
}
