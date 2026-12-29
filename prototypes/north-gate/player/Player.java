import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** In-process controls and a line driver for a synthetic NearFuture player. */
public final class Player {
    private static final Pattern MATCH = Pattern.compile("[0-9a-fA-F]{32}");
    private static final Pattern DIGEST = Pattern.compile("[0-9a-fA-F]{64}");
    private static final Pattern ASCII_LINE = Pattern.compile("[!-~]+( [!-~]+)*");
    private static final String DENIED = "DENIED";

    public enum Action {
        PLAY, NET, CHAT, APPLETS, RETURN_TO_GAME
    }

    public enum Peer {
        ALICE(3), BOB(5);

        private final int lot;

        Peer(int lot) {
            this.lot = lot;
        }
    }

    private enum Membership {
        SIGNED_OUT, SIGNED_IN, REVIEW, JOINED, CLOSED
    }

    private enum Connection {
        IDLE, AWAITING_STATE, READY, DELIVERING, OFFLINE
    }

    public record InviteReview(String location, String scope, String cost, String stop) {}

    public record View(
            Action screen,
            List<Action> actions,
            String status,
            Peer peer,
            int ownLot,
            Integer total,
            String receipt,
            boolean deliveryEligible,
            InviteReview invite) {}

    private Membership membership = Membership.SIGNED_OUT;
    private Connection connection = Connection.IDLE;
    private Action screen = Action.PLAY;
    private Peer peer;
    private String matchId;
    private int revision;
    private int total;
    private String receipt;

    public View navigate(Action action) {
        screen = switch (action) {
            case RETURN_TO_GAME -> Action.PLAY;
            default -> action;
        };
        return view();
    }

    public View view() {
        String status = switch (membership) {
            case SIGNED_OUT -> "SIGN_IN";
            case SIGNED_IN -> "SIGNED_IN";
            case REVIEW -> "REVIEW";
            case CLOSED -> "CLOSED";
            case JOINED -> switch (connection) {
                case IDLE, AWAITING_STATE -> "RECOVER";
                case READY -> receipt == null ? "READY" : "ARRIVED";
                case DELIVERING -> "DELIVER";
                case OFFLINE -> "OFFLINE";
            };
        };
        boolean showState = membership == Membership.JOINED
                && connection == Connection.READY && revision != 0;
        InviteReview invite = membership == Membership.REVIEW
                ? new InviteReview(
                        "Private Windows host / Net / Invitations / North Gate (" + matchId + ")",
                        "Join Alice's private North Gate match and deliver your five crates.",
                        "Synthetic crates only. Joining has no fee.",
                        "Dismiss this game invite or return to Play. Leaving the view keeps the match open.")
                : null;
        return new View(screen, List.of(Action.values()), status, peer, peer == null ? 0 : peer.lot,
                showState ? total : null, showState ? receipt : null, canDeliver(), invite);
    }

    public String handle(String line) {
        if (membership == Membership.CLOSED || !ASCII_LINE.matcher(line).matches()) {
            return DENIED;
        }
        String[] parts = line.split(" ");
        return switch (parts[0]) {
            case "signin" -> parts.length == 2 ? signIn(parts[1]) : DENIED;
            case "invite" -> parts.length == 2 ? invite(parts[1]) : DENIED;
            case "decline" -> parts.length == 1 ? decline() : DENIED;
            case "accept" -> parts.length == 1 ? accept() : DENIED;
            case "open" -> parts.length == 2 ? open(parts[1]) : DENIED;
            case "state" -> parts.length == 5 ? state(parts) : DENIED;
            case "deliver" -> parts.length == 1 ? deliver() : DENIED;
            case "unknown" -> parts.length == 1 ? unknown() : DENIED;
            case "disconnect" -> parts.length == 1 ? disconnect() : DENIED;
            case "reconnect" -> parts.length == 1 ? reconnect() : DENIED;
            case "revoke" -> parts.length == 1 ? revoke() : DENIED;
            default -> DENIED;
        };
    }

    private String signIn(String name) {
        if (membership != Membership.SIGNED_OUT) {
            return DENIED;
        }
        Peer selectedPeer = switch (name) {
            case "alice" -> Peer.ALICE;
            case "bob" -> Peer.BOB;
            default -> null;
        };
        if (selectedPeer == null) {
            return DENIED;
        }
        peer = selectedPeer;
        membership = Membership.SIGNED_IN;
        return "OK";
    }

    private String invite(String offeredMatch) {
        if (membership != Membership.SIGNED_IN || peer != Peer.BOB
                || !MATCH.matcher(offeredMatch).matches()) {
            return DENIED;
        }
        matchId = offeredMatch.toLowerCase(Locale.ROOT);
        membership = Membership.REVIEW;
        return "REVIEW";
    }

    private String decline() {
        if (membership != Membership.REVIEW) {
            return DENIED;
        }
        membership = Membership.SIGNED_IN;
        matchId = null;
        return "DECLINED";
    }

    private String accept() {
        if (membership != Membership.REVIEW) {
            return DENIED;
        }
        return join();
    }

    private String open(String openedMatch) {
        if (membership != Membership.SIGNED_IN || peer != Peer.ALICE
                || !MATCH.matcher(openedMatch).matches()) {
            return DENIED;
        }
        matchId = openedMatch.toLowerCase(Locale.ROOT);
        return join();
    }

    private String join() {
        membership = Membership.JOINED;
        connection = Connection.AWAITING_STATE;
        return "JOIN";
    }

    private String state(String[] parts) {
        if (membership != Membership.JOINED || connection == Connection.OFFLINE
                || !MATCH.matcher(parts[1]).matches() || !matchId.equalsIgnoreCase(parts[1])) {
            return DENIED;
        }
        String digest = parts[4];
        return switch (parts[2]) {
            case "42" -> stateReady(parts[3], digest);
            case "43" -> parts[3].equals("8") && DIGEST.matcher(digest).matches()
                    ? stateArrived(digest) : DENIED;
            default -> DENIED;
        };
    }

    private String stateReady(String incomingTotal, String digest) {
        if (!digest.equals("-") || revision == 43) {
            return DENIED;
        }
        int nextTotal = switch (incomingTotal) {
            case "0" -> 0;
            case "3" -> 3;
            case "5" -> 5;
            default -> -1;
        };
        if (nextTotal < 0 || (total != 0 && nextTotal != total)) {
            return DENIED;
        }
        revision = 42;
        total = nextTotal;
        connection = Connection.READY;
        return "READY " + total;
    }

    private String stateArrived(String incomingReceipt) {
        if (receipt != null && !receipt.equalsIgnoreCase(incomingReceipt)) {
            return DENIED;
        }
        revision = 43;
        total = 8;
        if (receipt == null) {
            receipt = incomingReceipt;
        }
        connection = Connection.READY;
        return "ARRIVED " + receipt;
    }

    private boolean canDeliver() {
        return membership == Membership.JOINED && connection == Connection.READY
                && revision == 42 && total != peer.lot;
    }

    private String deliver() {
        if (!canDeliver()) {
            return DENIED;
        }
        connection = Connection.DELIVERING;
        return "DELIVER";
    }

    private String unknown() {
        if (membership != Membership.JOINED || connection == Connection.OFFLINE) {
            return DENIED;
        }
        connection = Connection.AWAITING_STATE;
        return "RECOVER";
    }

    private String disconnect() {
        if (membership != Membership.JOINED || connection == Connection.OFFLINE) {
            return DENIED;
        }
        connection = Connection.OFFLINE;
        return "OFFLINE";
    }

    private String reconnect() {
        if (membership != Membership.JOINED || connection != Connection.OFFLINE) {
            return DENIED;
        }
        connection = Connection.AWAITING_STATE;
        return "RECOVER";
    }

    private String revoke() {
        if (membership == Membership.SIGNED_OUT) {
            return DENIED;
        }
        membership = Membership.CLOSED;
        return "CLOSED";
    }

    private static void reply(Player player, PrintWriter output, byte[] line, int size) {
        output.println(size > line.length ? DENIED
                : player.handle(new String(line, 0, size, StandardCharsets.US_ASCII)));
        output.flush();
    }

    static void run(InputStream input, PrintWriter output) throws IOException {
        Player player = new Player();
        byte[] line = new byte[128];
        int size = 0;
        int next;
        while ((next = input.read()) != -1) {
            if (next == '\n') {
                if (size > 0 && size <= line.length && line[size - 1] == '\r') {
                    size--;
                }
                reply(player, output, line, size);
                size = 0;
            } else if (size < line.length) {
                line[size++] = (byte) next;
            } else {
                size = line.length + 1;
            }
        }
        if (size > 0) {
            reply(player, output, line, size);
        }
    }

    public static void main(String[] args) throws IOException {
        run(new BufferedInputStream(System.in), new PrintWriter(System.out, false, StandardCharsets.US_ASCII));
    }
}
