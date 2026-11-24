package campus;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

/** Isolated local HTTP fixtures and headless-safe Swing component checks; no backend or account needed. */
class DesktopClientTest {
    private HttpServer fixture;
    private HttpClient client;
    private String baseUrl;

    @BeforeEach
    void startFixture() throws IOException {
        fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fixture.start();
        baseUrl = "http://127.0.0.1:" + fixture.getAddress().getPort();
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @AfterEach
    void closeFixture() {
        if (fixture != null) fixture.stop(0);
        if (client != null) client.close();
    }

    @Test
    void sendsBearerAndReadsJsonWithoutCookies() throws Exception {
        fixture.createContext("/api/health", request -> {
            boolean valid = "GET".equals(request.getRequestMethod())
                    && "Bearer fixture-token".equals(request.getRequestHeaders().getFirst("Authorization"))
                    && request.getRequestHeaders().getFirst("Cookie") == null
                    && "application/json".equals(request.getRequestHeaders().getFirst("Accept"));
            respond(request, valid ? 200 : 403, valid ? "{\"status\":\"ok\",\"storage\":\"demo-h2\"}" : "{\"error\":\"Wrong authentication headers\"}");
        });
        JsonObject result = exchange("GET", "/api/health", null);
        assertEquals("ok", result.get("status").getAsString());
        assertEquals("demo-h2", result.get("storage").getAsString());
    }

    @Test
    void sendsPatchWithExactJsonAndContentType() throws Exception {
        fixture.createContext("/api/reports/42", request -> {
            String contentType = request.getRequestHeaders().getFirst("Content-Type");
            String body = new String(request.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            boolean valid = "PATCH".equals(request.getRequestMethod()) && "{\"status\":\"RETURNED\"}".equals(body)
                    && "application/json; charset=utf-8".equals(contentType);
            respond(request, valid ? 200 : 400, valid ? "{\"ok\":true}" : "{\"error\":\"Wrong request\"}");
        });
        assertTrue(exchange("PATCH", "/api/reports/42", "{\"status\":\"RETURNED\"}").get("ok").getAsBoolean());
    }

    @Test
    void preservesApiErrorMessage() {
        fixture.createContext("/api/claims", request -> respond(request, 403, "{\"error\":\"Private claim\"}"));
        Exception failure = assertThrows(Exception.class, () -> exchange("GET", "/api/claims", null));
        assertEquals("Private claim", failure.getMessage());
    }

    @Test
    void sanitizesNonJsonErrorBody() {
        fixture.createContext("/api/broken", request -> respond(request, 502, "<html>upstream offline</html>"));
        Exception failure = assertThrows(Exception.class, () -> exchange("GET", "/api/broken", null));
        assertTrue(failure.getMessage().contains("502"));
        assertFalse(failure.getMessage().contains("<html>"));
        assertFalse(failure.getMessage().contains("upstream offline"));
    }

    @Test
    void rejectsUnexpectedSuccessfulJsonShape() {
        fixture.createContext("/api/broken", request -> respond(request, 200, "[]"));
        Exception failure = assertThrows(Exception.class, () -> exchange("GET", "/api/broken", null));
        assertTrue(failure.getMessage().contains("JSON object"));
    }

    @Test
    void doesNotFollowRedirectsOrForwardBearer() {
        AtomicInteger targetRequests = new AtomicInteger();
        fixture.createContext("/api/redirect", request -> {
            request.getResponseHeaders().add("Location", "/api/target");
            respond(request, 302, "{}");
        });
        fixture.createContext("/api/target", request -> { targetRequests.incrementAndGet(); respond(request, 200, "{}"); });
        assertThrows(Exception.class, () -> exchange("GET", "/api/redirect", null));
        assertEquals(0, targetRequests.get(), "Redirect target must not receive a request or token");
    }

    @Test
    void reportTableIsReadOnly() throws Exception {
        onEdt(() -> {
            JTable table = sampleTable();
            assertFalse(table.getModel().isCellEditable(0, 0));
            assertFalse(table.getModel().isCellEditable(0, 1));
        });
    }

    @Test
    void userTextDoesNotEnableSwingHtmlRendering() throws Exception {
        onEdt(() -> {
            JTable table = sampleTable();
            JLabel label = (JLabel) table.prepareRenderer(table.getCellRenderer(0, 1), 0, 1);
            assertEquals(Boolean.TRUE, label.getClientProperty("html.disable"));
            assertEquals("<html>untrusted", label.getText());
        });
    }

    @Test
    void localSearchIsCaseInsensitiveAndKeepsModelMapping() throws Exception {
        onEdt(() -> {
            JTable table = sampleTable();
            filter(table, "BLUE");
            assertEquals(1, table.getRowCount());
            assertEquals(1L, table.getValueAt(0, 0));
            assertEquals(1, table.convertRowIndexToModel(0));
        });
    }

    @Test
    void localSearchTreatsRegexCharactersLiterally() throws Exception {
        onEdt(() -> {
            JTable table = sampleTable();
            filter(table, "[");
            assertEquals(0, table.getRowCount());
            filter(table, "");
            assertEquals(2, table.getRowCount());
        });
    }

    @Test
    void contextSpecificLabelsDoNotConflateApprovalAndHandover() {
        assertEquals("Pending review", DesktopApp.reportStatusLabel("PENDING"));
        assertEquals("Awaiting decision", DesktopApp.claimStatusLabel("PENDING"));
        assertEquals("Ownership approved / claimed", DesktopApp.claimStatusLabel("APPROVED"));
        assertEquals("Claimed — awaiting handover", DesktopApp.reportStatusLabel("CLAIMED"));
        assertEquals("Returned / recovered", DesktopApp.reportStatusLabel("RETURNED"));
        assertTrue(DesktopApp.reportStatusLabel("RESOLVED").contains("handover not confirmed"));
        assertTrue(DesktopApp.reportStatusLabel("").contains("refresh required"));
    }

    @Test
    void reportFiltersIncludeLifecycleAndKeepPrivateStatusesOutOfBrowse() {
        assertArrayEquals(new String[]{"OPEN", "CLAIMED", "RETURNED", "RESOLVED"}, DesktopApp.reportStatusOptions(false));
        assertArrayEquals(new String[]{"All statuses", "PENDING", "OPEN", "CLAIMED", "RETURNED", "RESOLVED", "REJECTED"},
                DesktopApp.reportStatusOptions(true));
    }

    @Test
    void returnEligibilityRequiresOwnerAdminOrApprovedClaimantInCorrectState() {
        for (String status : new String[]{"OPEN", "CLAIMED"}) {
            assertTrue(DesktopApp.canReturn(status, true, false, false));
            assertTrue(DesktopApp.canReturn(status, false, true, false));
            assertFalse(DesktopApp.canReturn(status, false, false, false));
        }
        assertTrue(DesktopApp.canReturn("CLAIMED", false, false, true));
        for (String status : new String[]{"PENDING", "OPEN", "RETURNED", "RESOLVED", "REJECTED", ""}) {
            assertFalse(DesktopApp.canReturn(status, false, false, true));
        }
        for (String status : new String[]{"RETURNED", "RESOLVED", "REJECTED", ""}) {
            assertFalse(DesktopApp.canReturn(status, true, true, true));
        }
    }

    @Test
    void pendingReportCannotReturnForAnyActorToPreventModerationBypass() {
        for (boolean owner : new boolean[]{false, true}) {
            for (boolean admin : new boolean[]{false, true}) {
                for (boolean approvedClaimant : new boolean[]{false, true}) {
                    assertFalse(DesktopApp.canReturn("PENDING", owner, admin, approvedClaimant),
                            "Pending review must complete moderation before return/recovery is available");
                }
            }
        }
    }

    @Test
    void claimDecisionsRequireOpenReportAndNeverAllowSelfApproval() {
        JsonObject claim = claim("PENDING", "OPEN");
        assertTrue(DesktopApp.canDecideClaim(claim, 10, false));
        assertTrue(DesktopApp.canDecideClaim(claim, 30, true));
        assertFalse(DesktopApp.canDecideClaim(claim, 30, false));
        assertFalse(DesktopApp.canDecideClaim(claim, 20, false));
        assertFalse(DesktopApp.canDecideClaim(claim, 20, true), "Admins must not approve their own claim");
        for (String status : new String[]{"PENDING", "CLAIMED", "RETURNED", "RESOLVED", "REJECTED", ""}) {
            claim.addProperty("reportStatus", status);
            assertFalse(DesktopApp.canDecideClaim(claim, 10, true));
        }
        claim.addProperty("reportStatus", "OPEN");
        for (String status : new String[]{"APPROVED", "REJECTED"}) {
            claim.addProperty("status", status);
            assertFalse(DesktopApp.canDecideClaim(claim, 10, true));
        }
    }

    @Test
    void claimStatusFilterUsesClaimNotParentReportOrDisplayLabel() {
        JsonObject claim = claim("APPROVED", "RETURNED");
        assertTrue(DesktopApp.claimMatchesStatus(claim, "All statuses"));
        assertTrue(DesktopApp.claimMatchesStatus(claim, "APPROVED"));
        assertFalse(DesktopApp.claimMatchesStatus(claim, "RETURNED"));
        assertFalse(DesktopApp.claimMatchesStatus(claim, "Ownership approved / claimed"));
        assertFalse(DesktopApp.claimMatchesStatus(claim, "PENDING"));
    }

    @Test
    void overviewRetainsExistingStatsAndAddsSeparateLifecycleCounts() throws Exception {
        var field = DesktopApp.class.getDeclaredField("STAT_KEYS");
        field.setAccessible(true);
        assertArrayEquals(new String[]{"open", "claimed", "returned", "legacyResolved", "resolved", "myReports", "myClaims", "pending"},
                (String[]) field.get(null));
    }

    private static JsonObject claim(String status, String reportStatus) {
        JsonObject claim = new JsonObject();
        claim.addProperty("status", status);
        claim.addProperty("reportStatus", reportStatus);
        claim.addProperty("reportOwnerId", 10);
        claim.addProperty("claimantId", 20);
        return claim;
    }

    // Reflection keeps production helpers private. Centralize signatures here so a refactor has one repair point.
    private JsonObject exchange(String method, String path, String payload) throws Exception {
        Method helper = DesktopApp.class.getDeclaredMethod("exchange", HttpClient.class, String.class, String.class, String.class, String.class, String.class);
        helper.setAccessible(true);
        try { return (JsonObject) helper.invoke(null, client, baseUrl, "fixture-token", method, path, payload); }
        catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof Exception cause) throw cause;
            throw failure;
        }
    }

    private static JTable sampleTable() throws Exception {
        Method modelHelper = DesktopApp.class.getDeclaredMethod("model", String[].class);
        modelHelper.setAccessible(true);
        DefaultTableModel model = (DefaultTableModel) modelHelper.invoke(null, (Object) new String[]{"ID", "Title"});
        model.addRow(new Object[]{2L, "<html>untrusted"});
        model.addRow(new Object[]{1L, "blue bag"});
        Method tableHelper = DesktopApp.class.getDeclaredMethod("table", DefaultTableModel.class);
        tableHelper.setAccessible(true);
        return (JTable) tableHelper.invoke(null, model);
    }

    private static void filter(JTable table, String query) throws Exception {
        Method helper = DesktopApp.class.getDeclaredMethod("filterRows", JTable.class, String.class, Predicate.class);
        helper.setAccessible(true);
        helper.invoke(null, table, query, null);
    }

    @FunctionalInterface private interface EdtCheck { void run() throws Exception; }

    private static void onEdt(EdtCheck check) throws Exception {
        try {
            SwingUtilities.invokeAndWait(() -> {
                try { check.run(); }
                catch (RuntimeException | Error failure) { throw failure; }
                catch (Exception failure) { throw new RuntimeException(failure); }
            });
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof AssertionError assertion) throw assertion;
            if (failure.getCause() instanceof Exception cause) throw cause;
            throw failure;
        }
    }

    private static void respond(HttpExchange request, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        request.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        request.sendResponseHeaders(status, bytes.length);
        try (var output = request.getResponseBody()) { output.write(bytes); }
        finally { request.close(); }
    }
}
