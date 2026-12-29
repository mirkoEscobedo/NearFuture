import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public final class PlayerTest {
    private static final String MATCH = "0123456789abcdef0123456789abcdef";
    private static final String OTHER = "f".repeat(32);
    private static final String RECEIPT = "0123456789abcdef".repeat(4);
    private static final String REPLACEMENT = "c".repeat(64);

    private int checks;

    private void equal(Object expected, Object actual) {
        checks++;
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("Expected [" + expected + "], got [" + actual + "]");
        }
    }

    private void command(Player player, String command, String expected) {
        try {
            equal(expected, player.handle(command));
        } catch (AssertionError failure) {
            throw new AssertionError(command, failure);
        }
    }

    private void alice() {
        Player player = new Player();
        equal(List.of(Player.Action.PLAY, Player.Action.NET, Player.Action.CHAT,
                Player.Action.APPLETS, Player.Action.RETURN_TO_GAME), player.view().actions());
        equal(Player.Action.CHAT, player.navigate(Player.Action.CHAT).screen());
        equal(Player.Action.PLAY, player.navigate(Player.Action.RETURN_TO_GAME).screen());
        command(player, "signin alice", "OK");
        equal(3, player.view().ownLot());
        command(player, "invite " + MATCH, "DENIED");
        command(player, "open " + MATCH, "JOIN");
        command(player, "deliver", "DENIED");
        command(player, "state " + OTHER + " 42 0 -", "DENIED");
        command(player, "state " + MATCH + " 042 0 -", "DENIED");
        command(player, "state " + MATCH + " 42 8 -", "DENIED");
        command(player, "state " + MATCH + " 42 3 " + RECEIPT, "DENIED");
        command(player, "state " + MATCH + " 43 8 -", "DENIED");
        command(player, "state " + MATCH.toUpperCase(Locale.ROOT) + " 42 0 -", "READY 0");
        equal(true, player.view().deliveryEligible());
        command(player, "deliver", "DELIVER");
        command(player, "deliver", "DENIED");
        command(player, "unknown", "RECOVER");
        equal(null, player.view().total());
        command(player, "deliver", "DENIED");
        command(player, "state " + MATCH + " 42 3 -", "READY 3");
        equal(false, player.view().deliveryEligible());
        command(player, "deliver", "DENIED");
        command(player, "state " + MATCH + " 42 5 -", "DENIED");
        command(player, "state " + MATCH + " 42 0 -", "DENIED");
        command(player, "state " + MATCH + " 43 8 " + RECEIPT, "ARRIVED " + RECEIPT);
        command(player, "disconnect", "OFFLINE");
        equal(null, player.view().receipt());
        command(player, "state " + MATCH + " 43 8 " + RECEIPT, "DENIED");
        command(player, "reconnect", "RECOVER");
        command(player, "state " + MATCH + " 42 3 -", "DENIED");
        command(player, "state " + MATCH + " 43 8 " + REPLACEMENT, "DENIED");
        equal("RECOVER", player.view().status());
        command(player, "state " + MATCH + " 43 8 " + RECEIPT.toUpperCase(Locale.ROOT), "ARRIVED " + RECEIPT);
        equal(RECEIPT, player.view().receipt());
        command(player, "revoke", "CLOSED");
        equal(null, player.view().receipt());
        command(player, "state " + MATCH + " 43 8 " + RECEIPT, "DENIED");
        command(player, "signin alice", "DENIED");
    }

    private void bob() {
        Player player = new Player();
        command(player, "signin bob", "OK");
        command(player, "open " + MATCH, "DENIED");
        command(player, "accept", "DENIED");
        command(player, "invite " + MATCH, "REVIEW");
        equal(5, player.view().ownLot());
        command(player, "decline", "DECLINED");
        equal(null, player.view().invite());
        command(player, "accept", "DENIED");
        command(player, "decline", "DENIED");
        command(player, "invite " + MATCH, "REVIEW");
        equal(true, player.view().invite().location().contains(MATCH));
        equal("Synthetic crates only. Joining has no fee.", player.view().invite().cost());
        command(player, "invite " + OTHER, "DENIED");
        command(player, "state " + MATCH + " 42 3 -", "DENIED");
        command(player, "deliver", "DENIED");
        command(player, "accept", "JOIN");
        equal(null, player.view().invite());
        command(player, "state " + MATCH + " 42 3 -", "READY 3");
        command(player, "deliver", "DELIVER");
        command(player, "disconnect", "OFFLINE");
        command(player, "deliver", "DENIED");
        command(player, "reconnect", "RECOVER");
        command(player, "deliver", "DENIED");
        command(player, "state " + MATCH + " 42 3 -", "READY 3");
        command(player, "deliver", "DELIVER");
        command(player, "state " + MATCH + " 43 8 " + RECEIPT, "ARRIVED " + RECEIPT);
    }

    private void bobAlreadyDelivered() {
        Player player = new Player();
        command(player, "signin bob", "OK");
        command(player, "invite " + MATCH, "REVIEW");
        command(player, "accept", "JOIN");
        command(player, "state " + MATCH + " 42 5 -", "READY 5");
        command(player, "deliver", "DENIED");
        command(player, "state " + MATCH + " 42 3 -", "DENIED");
    }

    private void lineProtocol() throws Exception {
        String lines = "\n signin bob\nsignin  bob\nsignin\tbob\nsignin b\u00f6b\n"
                + "signin bob\raccept\n" + "x".repeat(1000) + "\n"
                + "signin bob\r\ninvite " + MATCH + "\naccept\n"
                + "state " + MATCH + " 42 0 - \nstate " + MATCH + " 42 +0 -\n"
                + "state " + MATCH + " 42 0 -";
        StringWriter out = new StringWriter();
        Player.run(new ByteArrayInputStream(lines.getBytes(StandardCharsets.UTF_8)), new PrintWriter(out));
        equal(List.of("DENIED", "DENIED", "DENIED", "DENIED", "DENIED", "DENIED", "DENIED",
                        "OK", "REVIEW", "JOIN", "DENIED", "DENIED", "READY 0"),
                out.toString().lines().toList());
        out = new StringWriter();
        Player.run(new ByteArrayInputStream(new byte[0]), new PrintWriter(out));
        equal("", out.toString());
    }

    public static void main(String[] args) throws Exception {
        PlayerTest suite = new PlayerTest();
        suite.alice();
        suite.bob();
        suite.bobAlreadyDelivered();
        suite.lineProtocol();
        System.out.println("Player controls passed " + suite.checks + " assertions.");
    }
}
