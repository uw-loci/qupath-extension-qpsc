package qupath.ext.qpsc.service.microscope;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.util.List;
import org.junit.jupiter.api.Test;

class ServerStatusMonitorTest {

    private static List<ServerStatusMonitor.ServerError> feed(ServerStatusMonitor.ErrorTracker t, String json) {
        return t.newErrors(JsonParser.parseString(json).getAsJsonObject());
    }

    private static String report(long seq, double now, String errors) {
        return "{\"stage\":{},\"error_seq\":" + seq + ",\"server_time\":" + now + ",\"errors\":[" + errors + "]}";
    }

    private static String error(long seq, double time, String message, int repeats) {
        return "{\"seq\":" + seq + ",\"time\":" + time + ",\"last_time\":" + time + ",\"level\":\"ERROR\","
                + "\"logger\":\"live\",\"message\":\"" + message + "\",\"repeats\":" + repeats + "}";
    }

    @Test
    void eachServerErrorIsReportedOnce() {
        var t = new ServerStatusMonitor.ErrorTracker();
        assertTrue(feed(t, report(0, 1000, "")).isEmpty());
        var first = feed(t, report(1, 1001, error(1, 1001, "Live frame failed", 1)));
        assertEquals(1, first.size());
        assertEquals("Live frame failed", first.get(0).message());
        assertTrue(
                feed(t, report(1, 1004, error(1, 1001, "Live frame failed", 1))).isEmpty());
        // the same error again: the server keeps one record with a higher seq and a count
        var again = feed(t, report(2, 1007, error(2, 1006, "Live frame failed", 2)));
        assertEquals(1, again.size());
        assertEquals(2, again.get(0).repeats());
    }

    @Test
    void errorsLongBeforeTheFirstContactAreNotShownButNewOnesAre() {
        var t = new ServerStatusMonitor.ErrorTracker();
        var got = feed(t, report(2, 5000, error(1, 100, "old", 1) + "," + error(2, 4990, "recent", 1)));
        assertEquals(
                List.of("recent"),
                got.stream().map(ServerStatusMonitor.ServerError::message).toList());
    }

    @Test
    void aRestartedServerStartsOver() {
        var t = new ServerStatusMonitor.ErrorTracker();
        feed(t, report(40, 1000, error(40, 999, "before restart", 1)));
        var got = feed(t, report(1, 2000, error(1, 1999, "after restart", 1)));
        assertEquals(
                List.of("after restart"),
                got.stream().map(ServerStatusMonitor.ServerError::message).toList());
    }

    @Test
    void aServerWithoutTheErrorFeedReportsNothing() {
        var t = new ServerStatusMonitor.ErrorTracker();
        assertTrue(feed(t, "{\"stage\":{}}").isEmpty());
    }
}
