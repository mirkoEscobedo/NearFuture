package exchange.test;

import exchange.core.Exchange;
import exchange.core.Protocol;
import exchange.core.Shipment;
import java.nio.file.Path;
import java.util.UUID;

/** Process-sized runner for the production ledger and actual file transport. */
public final class Headless {
    private static final UUID FIRST = new UUID(0, 1);
    private static final UUID SECOND = new UUID(0, 2);

    private Headless() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            throw new IllegalArgumentException("Usage: Headless <state-dir> <spool-dir> <action>");
        }
        try (Exchange exchange = Exchange.open(Path.of(args[0]))) {
            Path spool = Path.of(args[1]);
            long now = System.currentTimeMillis();
            exchange.expire(now);
            switch (args[2]) {
                case "show" -> { }
                case "poll" -> {
                    Exchange.Poll result = exchange.poll(spool);
                    System.out.printf("link=%s announced=%s%n",
                            result.current() ? "current" : "delayed", result.arrivalAnnounced());
                    if (result.issue() != null) {
                        System.out.println("issue=" + result.issue());
                    }
                }
                case "script-close" -> exchange.scriptedClosure();
                case "solo-claim" -> check(exchange.claim(FIRST, Shipment.Depot.WEST, 8, now), Shipment.Outcome.CLAIMED);
                case "solo-bypass" -> check(exchange.passBypass(FIRST, now), Shipment.Outcome.BYPASS_RECORDED);
                case "solo-unload" -> check(exchange.unload(FIRST, now), Shipment.Outcome.COMPLETED);
                case "solo" -> {
                    check(exchange.claim(FIRST, Shipment.Depot.WEST, 8, now), Shipment.Outcome.CLAIMED);
                    check(exchange.passBypass(FIRST, now), Shipment.Outcome.BYPASS_RECORDED);
                    check(exchange.unload(FIRST, now), Shipment.Outcome.COMPLETED);
                }
                case "split" -> {
                    check(exchange.claim(FIRST, Shipment.Depot.WEST, 3, now), Shipment.Outcome.CLAIMED);
                    check(exchange.claim(SECOND, Shipment.Depot.EAST, 5, now), Shipment.Outcome.CLAIMED);
                    check(exchange.passBypass(FIRST, now), Shipment.Outcome.BYPASS_RECORDED);
                    check(exchange.passBypass(SECOND, now), Shipment.Outcome.BYPASS_RECORDED);
                    check(exchange.unload(FIRST, now), Shipment.Outcome.UNLOADED);
                    check(exchange.unload(SECOND, now), Shipment.Outcome.COMPLETED);
                }
                default -> throw new IllegalArgumentException("Unknown action: " + args[2]);
            }
            Protocol.Bulletin board = exchange.bulletin();
            System.out.printf("revision=%03d event=%s gate=%s index=%d work=%d delivered=%d pending=%s arrivalId=%s%n",
                    board.revision(), board.event(), board.gate(), board.index(), board.work(),
                    exchange.shipment().deliveredQuantity(), exchange.pending(), board.arrivalId());
        }
    }

    private static void check(Shipment.Outcome actual, Shipment.Outcome expected) {
        if (actual != expected) {
            throw new IllegalStateException("Expected " + expected + ", got " + actual);
        }
    }
}
