package exchange.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Protocol {
    public static final String ARRIVAL_ID = "north-gate-arrival-043";
    public static final String SHIPMENT_ID = "north-gate-iron-042";
    public static final String REPORT_JSON = """
            {"schema":"arsenal.delivery/1","source":"paper","scenario":"north-gate","revision":42,"shipmentId":"north-gate-iron-042","quantity":8}""" + "\n";

    private static final Map<Integer, Bulletin> BULLETINS = Map.of(
            41, new Bulletin(41, "normal", "open", 100, 0, null),
            42, new Bulletin(42, "gate-closed", "closed", 128, 8, null),
            43, new Bulletin(43, "bypass-arrival", "closed", 106, 0, ARRIVAL_ID));
    private static final String WHITESPACE = "[ \\t\\r\\n]*";
    private static final Pattern FIELD = Pattern.compile(WHITESPACE
            + "\"([A-Za-z]+)\"" + WHITESPACE + ":" + WHITESPACE
            + "(\"[A-Za-z0-9./_-]+\"|0|[1-9][0-9]*|null)" + WHITESPACE);
    private static final Pattern PADDING = Pattern.compile(WHITESPACE);

    private Protocol() {}

    public record Bulletin(int revision, String event, String gate, int index, int work, String arrivalId) {
        private Map<String, String> fields() {
            return Map.of("schema", quote("arsenal.bulletin/1"), "source", quote("nearfuture"),
                    "scenario", quote("north-gate"), "revision", Integer.toString(revision),
                    "event", quote(event), "gate", quote(gate), "index", Integer.toString(index),
                    "work", Integer.toString(work), "arrivalId", arrivalId == null ? "null" : quote(arrivalId));
        }
    }

    public static Bulletin revision(int revision) {
        Bulletin bulletin = BULLETINS.get(revision);
        if (bulletin == null) {
            throw new IllegalArgumentException("Unknown bulletin revision");
        }
        return bulletin;
    }

    public static Bulletin bulletin(byte[] bytes) throws IOException {
        Map<String, String> fields = fields(bytes);
        for (Bulletin bulletin : BULLETINS.values()) {
            if (bulletin.fields().equals(fields)) {
                return bulletin;
            }
        }
        throw new IOException("Bulletin does not match the North Gate contract");
    }

    public static void validateReceipt(byte[] bytes) throws IOException {
        Map<String, String> expected = Map.of(
                "schema", quote("arsenal.receipt/1"), "source", quote("nearfuture"),
                "scenario", quote("north-gate"), "revision", "43", "shipmentId", quote(SHIPMENT_ID),
                "quantity", "8", "arrivalId", quote(ARRIVAL_ID));
        if (!expected.equals(fields(bytes))) {
            throw new IOException("Receipt does not match the North Gate shipment");
        }
    }

    public static void validateReport(byte[] bytes) throws IOException {
        if (!fields(REPORT_JSON.getBytes(StandardCharsets.UTF_8)).equals(fields(bytes))) {
            throw new IOException("Report spool contains a conflicting delivery");
        }
    }

    private static String quote(String value) {
        return "\"" + value + "\"";
    }

    private static Map<String, String> fields(byte[] bytes) throws IOException {
        String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        if (!json.endsWith("\n") || json.substring(0, json.length() - 1).chars()
                .anyMatch(character -> character == ' ' || character == '\t' || character == '\r' || character == '\n')) {
            throw new IOException("Expected compact UTF-8 JSON followed by one LF");
        }
        Matcher padding = PADDING.matcher(json);
        padding.lookingAt();
        int position = padding.end();
        if (position == json.length() || json.charAt(position++) != '{') {
            throw new IOException("Expected a flat North Gate object");
        }
        Matcher field = FIELD.matcher(json);
        Map<String, String> fields = new HashMap<>();
        while (position < json.length() && field.region(position, json.length()).lookingAt()) {
            if (fields.putIfAbsent(field.group(1), field.group(2)) != null) {
                throw new IOException("Duplicate North Gate field");
            }
            position = field.end();
            if (position == json.length()) {
                break;
            }
            char separator = json.charAt(position++);
            if (separator == '}' && padding.region(position, json.length()).matches()) {
                return fields;
            }
            if (separator != ',') {
                break;
            }
        }
        throw new IOException("Malformed North Gate object");
    }
}
