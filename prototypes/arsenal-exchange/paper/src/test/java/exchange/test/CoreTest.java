package exchange.test;

import exchange.core.Exchange;
import exchange.core.Protocol;
import exchange.core.Shipment;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import java.util.UUID;

public final class CoreTest {
    private static final UUID WEST = new UUID(0, 1);
    private static final UUID EAST = new UUID(0, 2);
    private static final long NOW = 50_000;
    private static int assertions;

    public static void main(String[] args) throws Exception {
        Path handoff = Path.of(args[0]).toAbsolutePath().normalize();
        Path working = Files.createTempDirectory(Path.of(args[1]).toAbsolutePath(), "core-test-");
        Path state = working.resolve("state");
        Path spool = working.resolve("spool");
        Path disconnected = working.resolve("disconnected");
        Files.createDirectory(spool);
        Path report = spool.resolve("report.json");
        Path bulletin = spool.resolve("bulletin.json");
        Path receipt = spool.resolve("receipt.json");

        try (Exchange exchange = Exchange.open(state)) {
            equal(41, exchange.bulletin().revision(), "starts at 041");
            equal(Shipment.Outcome.UNAVAILABLE, exchange.claim(WEST, Shipment.Depot.WEST, 8, NOW),
                    "no claims before closure");
            try {
                Exchange.open(state).close();
                throw new AssertionError("parallel writer accepted");
            } catch (IOException expected) {
                assertions++;
            }
            copy(handoff, "042.json", bulletin);
            current(exchange.poll(spool), "041 to 042");
            require(!Files.exists(report), "no report without completion");
            equal(Shipment.Outcome.INVALID_QUANTITY, exchange.claim(WEST, Shipment.Depot.WEST, 9, NOW),
                    "ninth crate rejected");
            equal(Shipment.Outcome.CLAIMED, exchange.claim(WEST, Shipment.Depot.WEST, 3, NOW), "west reserves 3");
            equal(Shipment.Outcome.CLAIMED, exchange.claim(EAST, Shipment.Depot.EAST, 5, NOW), "east reserves 5");
            equal(Shipment.Outcome.ALREADY_CLAIMED, exchange.claim(WEST, Shipment.Depot.WEST, 8, NOW),
                    "claim cannot be copied");
            equal(Shipment.Outcome.BYPASS_REQUIRED, exchange.unload(WEST, NOW), "bypass required");
            equal(Shipment.Outcome.BYPASS_RECORDED, exchange.passBypass(WEST, NOW), "west bypass");
            equal(Shipment.Outcome.ALREADY_PASSED, exchange.passBypass(WEST, NOW), "duplicate bypass");
            equal(Shipment.Outcome.BYPASS_RECORDED, exchange.passBypass(EAST, NOW), "east bypass");
            Files.move(spool, disconnected);
            equal(Shipment.Outcome.UNLOADED, exchange.unload(WEST, NOW), "unload 3 offline");
            equal(Shipment.Outcome.NO_CLAIM, exchange.unload(WEST, NOW), "duplicate unload rejected");
            require(!exchange.pending(), "partial delivery has no outbox");
            require(!exchange.poll(spool).current(), "disconnection recognised");
        }
        try (Exchange exchange = Exchange.open(state)) {
            equal(3, exchange.shipment().deliveredQuantity(), "partial delivery restored");
            equal(Shipment.Outcome.COMPLETED, exchange.unload(EAST, NOW), "completion after restart");
            require(exchange.pending(), "completion immediately saved as pending");
            require(!Files.exists(disconnected.resolve("report.json")), "no report across cut link");
        }
        Files.move(disconnected, spool);
        try (Exchange exchange = Exchange.open(state)) {
            require(exchange.pending(), "outbox restored");
            Files.writeString(report, Protocol.REPORT_JSON.replace("\"quantity\":8", "\"quantity\":9"));
            require(!exchange.poll(spool).current(), "conflicting report rejected");
            require(Files.readString(report).contains("\"quantity\":9"), "conflict preserved");
            Files.delete(report);
            current(exchange.poll(spool), "restored spool at 042");
            require(Files.mismatch(handoff.resolve("report.json"), report) == -1, "report exact fixture");
            long originalReportTimestamp = Files.getLastModifiedTime(report).toMillis();
            current(exchange.poll(spool), "identical report not replaced");
            equal(originalReportTimestamp, Files.getLastModifiedTime(report).toMillis(), "immutable pending retry");

            copy(handoff, "043.json", bulletin);
            require(!exchange.poll(spool).current(), "043 blocked without receipt");
            String valid = Files.readString(handoff.resolve("receipt.json"));
            Files.writeString(receipt, valid.replace(Protocol.ARRIVAL_ID, "some-other-arrival"));
            require(!exchange.poll(spool).current(), "mismatched receipt rejected");
            Files.writeString(receipt, valid.replace("\"quantity\":8", "\"quantity\":8,\"quantity\":8"));
            require(!exchange.poll(spool).current(), "duplicate key rejected");
            Files.writeString(receipt, valid.substring(0, 1) + " " + valid.substring(1));
            require(!exchange.poll(spool).current(), "noncompact JSON rejected");
            Files.writeString(receipt, "\uFEFF" + valid);
            require(!exchange.poll(spool).current(), "BOM rejected");
            Files.writeString(receipt, "0".repeat(1025));
            require(!exchange.poll(spool).current(), "oversized receipt rejected");
            copy(handoff, "receipt.json", receipt);
            Exchange.Poll arrival = exchange.poll(spool);
            require(arrival.current() && arrival.arrivalAnnounced(), "single validated arrival");
            equal(Protocol.ARRIVAL_ID, exchange.bulletin().arrivalId(), "canonical arrival identity");
            equal("closed", exchange.bulletin().gate(), "gate remains closed");
            equal(106, exchange.bulletin().index(), "bypass relief index");
            require(!exchange.pending(), "receipt clears pending report state");
            require(!exchange.poll(spool).arrivalAnnounced(), "duplicate pair stays quiet");
        }
        try (Exchange exchange = Exchange.open(state)) {
            equal(43, exchange.bulletin().revision(), "restore 043");
            require(!exchange.poll(spool).arrivalAnnounced(), "restore stays quiet");
            copy(handoff, "042.json", bulletin);
            require(!exchange.poll(spool).current(), "stale rollback rejected");
            equal(43, exchange.bulletin().revision(), "stale rollback leaves visible 043");
            equal(8, exchange.shipment().deliveredQuantity(), "exactly eight after all retries");
        }

        try (Exchange exchange = Exchange.open(working.resolve("recovery"))) {
            exchange.scriptedClosure();
            equal(Shipment.Outcome.CLAIMED, exchange.claim(WEST, Shipment.Depot.WEST, 8, NOW),
                    "solo reservation covers both lots");
            equal(Shipment.Outcome.UNAVAILABLE, exchange.claim(EAST, Shipment.Depot.EAST, 5, NOW),
                    "solo prevents another player taking a duplicate lot");
            long expired = NOW + Shipment.LEASE_MILLIS;
            exchange.expire(expired);
            equal(0, exchange.shipment().activeQuantity(WEST), "expired solo freight returned");
            equal(Shipment.Outcome.CLAIMED, exchange.claim(EAST, Shipment.Depot.WEST, 8, expired),
                    "recovered solo load claimable");
            equal(Shipment.Outcome.BYPASS_RECORDED, exchange.passBypass(EAST, expired), "solo bypass");
            equal(Shipment.Outcome.COMPLETED, exchange.unload(EAST, expired), "solo completion");
            equal(Shipment.Outcome.NO_CLAIM, exchange.unload(EAST, expired), "solo completion deduplicated");
        }

        try (Exchange exchange = Exchange.open(working.resolve("unrelated"))) {
            copy(handoff, "043.json", bulletin);
            require(!exchange.poll(spool).current(), "arrival cannot complete an unrelated local ledger");
            equal(41, exchange.bulletin().revision(), "unrelated startup stays at 041");
            require(!exchange.poll(handoff).current(), "immutable handoff is not a spool");
            Files.delete(bulletin);
            try {
                Files.createSymbolicLink(bulletin, handoff.resolve("042.json"));
                require(!exchange.poll(spool).current(), "linked bulletin rejected");
                equal(41, exchange.bulletin().revision(), "linked bulletin cannot update board");
            } catch (UnsupportedOperationException | IOException unavailable) {
                System.out.println("SKIP filesystem symlink creation: " + unavailable.getMessage());
            }
        }
        System.out.printf("PASS %d headless assertions%n", assertions);
    }

    private static void copy(Path handoff, String file, Path destination) throws IOException {
        Files.write(destination, Files.readAllBytes(handoff.resolve(file)));
    }

    private static void current(Exchange.Poll result, String context) {
        require(result.current() && !result.arrivalAnnounced(), context + " (" + result.issue() + ")");
    }

    private static void equal(Object expected, Object actual, String context) {
        require(expected.equals(actual), context + ": expected " + expected + ", got " + actual);
    }

    private static void require(boolean passed, String context) {
        if (!passed) {
            throw new AssertionError(context);
        }
        assertions++;
    }
}
