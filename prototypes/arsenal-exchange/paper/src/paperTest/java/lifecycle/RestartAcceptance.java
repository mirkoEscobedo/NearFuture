import exchange.core.Exchange;
import exchange.core.Protocol;
import exchange.paper.ArsenalLayout;
import exchange.paper.ArsenalPlugin;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Method;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.Sound;
import org.bukkit.UnsafeValues;
import org.bukkit.WorldCreator;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.TextDisplay;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;

public final class RestartAcceptance {
    private static final UUID CARRIER = new UUID(0, 29);
    private static int assertions;

    public static void main(String[] args) throws Exception {
        Path jar = Path.of(args[0]);
        Path loadedJar = Path.of(ArsenalPlugin.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        check(Files.isSameFile(loadedJar, jar), "running the pinned candidate JAR");
        Path run = Path.of(args[1]);
        Path fixtures = Path.of(args[2]);
        String phase = args[3];
        Path data = run.resolve("plugin-data");
        Path spool = data.resolve("spool");
        Path stagedCommit = run.resolve("station-double/committed-043.bin");
        Path config = data.resolve("config.yml");
        Path worlds = run.resolve("world-container");
        if (phase.equals("withhold")) {
            Files.createDirectory(data);
            Files.createDirectory(spool);
            Files.createDirectory(stagedCommit.getParent());
            Files.createDirectory(worlds);
            Files.writeString(config, "demo-enabled: true\nfile-exchange: true\n");
        }
        Host host = new Host(worlds);
        var singleton = Bukkit.class.getDeclaredField("server");
        singleton.setAccessible(true);
        singleton.set(null, host.server);
        int bells = switch (phase) {
            case "withhold" -> withhold(host, data, config, spool, stagedCommit, fixtures);
            case "recover" -> recover(host, data, config, spool, stagedCommit, fixtures);
            case "cold" -> cold(host, data, config, spool);
            default -> throw new IllegalArgumentException("Unknown phase: " + phase);
        };
        System.out.printf("PASS phase=%s assertions=%d bells=%d%n", phase, assertions, bells);
    }

    private static int withhold(Host host, Path data, Path config, Path spool, Path stagedCommit, Path fixtures)
            throws Exception {
        writeAtomic(spool.resolve("bulletin.json"), Files.readAllBytes(fixtures.resolve("042.json")));
        Instance before = host.enable(data, config);
        before.poll();
        check(before.board().contains("042") && before.board().contains("Last validated"), "plugin read station 042");
        var carrier = new Qualification.Person(CARRIER, new Location(before.scene.world, -12.5, 68, 14.5), false);
        before.scene.players.add(carrier.player);
        Qualification.join(before.plugin, carrier);
        carrier.location = new Location(before.scene.world, -12.5, 68, 14.5);
        Qualification.click(before.plugin, before.scene, carrier, ArsenalLayout.Station.DEPOT_WEST);
        carrier.location = new Location(before.scene.world, 14.5, 68, 22.5);
        Qualification.click(before.plugin, before.scene, carrier, ArsenalLayout.Station.BYPASS);
        carrier.location = new Location(before.scene.world, 1.5, 68, 26.5);
        Qualification.click(before.plugin, before.scene, carrier, ArsenalLayout.Station.RECEIVE);
        check(before.ledger().pending() && before.ledger().shipment().deliveredQuantity() == 8,
                "actual controls committed one eight-crate delivery");
        before.scene.players.remove(carrier.player);
        before.poll();
        Path report = spool.resolve("report.json");
        check(Files.mismatch(report, fixtures.resolve("report.json")) == -1, "Paper published the original eight-crate report");
        check(carrier.inventoryAccess == 0, "carrier inventory was untouched");

        commitStationDouble(stagedCommit, fixtures);
        check(Files.isRegularFile(stagedCommit) && !Files.exists(spool.resolve("receipt.json")),
                "station double committed before shutdown while withholding the reply");
        before.poll();
        checkPending(before, false);
        before.disable();
        System.out.println("01 committed 043 at station double before Paper shutdown; spool still 042; no player online");
        return before.scene.bellOnlineCounts.size();
    }

    private static int recover(Host host, Path data, Path config, Path spool, Path stagedCommit, Path fixtures)
            throws Exception {
        Path report = spool.resolve("report.json");
        long reportTime = Files.getLastModifiedTime(report).toMillis();
        Instance restarted = host.enable(data, config);
        checkPending(restarted, true);
        restarted.poll();
        checkPending(restarted, false);
        ReceiptPair committed = readCommit(stagedCommit);
        writeAtomic(spool.resolve("bulletin.json"), committed.bulletin());
        restarted.poll();
        checkPending(restarted, true);
        System.out.println("02 real onEnable reopened the pending ledger; 043 alone kept 042, delayed and quiet");

        writeAtomic(spool.resolve("receipt.json"), committed.receipt());
        check(restarted.scene.players.isEmpty(), "no player online when station reply becomes visible");
        restarted.poll();
        checkArrived(restarted);
        check(restarted.scene.bellOnlineCounts.equals(List.of(0)), "one real plugin bell call with zero players present");
        check(restarted.scene.bellLocations.equals(List.of(27)), "bell used the receiving location");
        System.out.println("03 matching receipt accepted at 043 after restart; board and receiving share arrival ID; one bell call with nobody online");

        var returning = new Qualification.Person(CARRIER, new Location(restarted.scene.world, 1.5, 68, 26.5), true);
        restarted.scene.players.add(returning.player);
        Qualification.join(restarted.plugin, returning);
        restarted.poll();
        checkArrived(restarted);
        check(restarted.scene.bellOnlineCounts.equals(List.of(0)), "rejoin did not replay the bell");
        writeAtomic(spool.resolve("bulletin.json"), committed.bulletin());
        writeAtomic(spool.resolve("receipt.json"), committed.receipt());
        restarted.poll();
        Qualification.click(restarted.plugin, restarted.scene, returning, ArsenalLayout.Station.RECEIVE);
        checkArrived(restarted);
        check(restarted.scene.bellOnlineCounts.equals(List.of(0)), "duplicate station reply and repeat unload stayed quiet");
        check(Files.mismatch(report, fixtures.resolve("report.json")) == -1
                && reportTime == Files.getLastModifiedTime(report).toMillis(), "Paper retained the same report");
        restarted.scene.players.remove(returning.player);
        restarted.disable();
        System.out.println("04 rejoin, duplicate station reply, and repeat unload preserved eight crates and one bell");
        check(returning.inventoryAccess == 0, "returning inventory was untouched");
        return restarted.scene.bellOnlineCounts.size();
    }

    private static int cold(Host host, Path data, Path config, Path spool) throws Exception {
        Path disconnected = data.resolve("spool-disconnected");
        Files.move(spool, disconnected);
        Instance cold = host.enable(data, config);
        checkArrived(cold);
        check(cold.board().contains("Delayed"), "startup without spool renders persisted 043 as delayed");
        cold.poll();
        checkArrived(cold);
        check(cold.scene.bellOnlineCounts.isEmpty(), "fresh restart restored display and light silently");
        Files.move(disconnected, spool);
        cold.poll();
        checkArrived(cold);
        check(cold.board().contains("Last validated") && cold.scene.bellOnlineCounts.isEmpty(),
                "restored spool replay stayed silent");
        cold.disable();
        System.out.println("05 fresh JVM with spool absent restored 043 and the light silently; reconnect stayed quiet");
        return cold.scene.bellOnlineCounts.size();
    }

    private static void checkPending(Instance instance, boolean delayed) throws Exception {
        check(instance.ledger().bulletin().revision() == 42 && instance.ledger().pending(), "042 pending is durable");
        check(instance.board().contains("042") && instance.board().contains("Pending station receipt")
                && instance.board().contains(delayed ? "Delayed" : "Last validated"), "board renders 042 pending status");
        check(instance.scene.bellOnlineCounts.isEmpty() && instance.light() == Material.GRAY_STAINED_GLASS,
                "withheld or torn reply leaves receiving dark and quiet");
        check(!instance.caption().contains(Protocol.ARRIVAL_ID), "unaccepted arrival never appears at receiving");
    }

    private static void checkArrived(Instance instance) throws Exception {
        check(instance.ledger().bulletin().revision() == 43 && !instance.ledger().pending()
                && instance.ledger().shipment().deliveredQuantity() == 8, "one durable 043 completion");
        check(instance.board().contains("043") && instance.board().contains("Gate closed")
                && instance.board().contains(Protocol.ARRIVAL_ID)
                && instance.caption().contains(Protocol.ARRIVAL_ID), "same arrival appears in both public displays");
        check(instance.light() == Material.SEA_LANTERN
                && instance.scene.world.getBlockAt(0, 68, 20).getType() == Material.DEEPSLATE_TILES,
                "arrival light is on and the physical gate stays closed");
    }

    private static void commitStationDouble(Path commit, Path fixtures) throws Exception {
        byte[] bulletin = Files.readAllBytes(fixtures.resolve("043.json"));
        byte[] receipt = Files.readAllBytes(fixtures.resolve("receipt.json"));
        Path temporary = Files.createTempFile(commit.getParent(), "commit-", ".tmp");
        try (FileChannel output = FileChannel.open(temporary, StandardOpenOption.WRITE);
                DataOutputStream wire = new DataOutputStream(java.nio.channels.Channels.newOutputStream(output))) {
            wire.writeInt(bulletin.length);
            wire.write(bulletin);
            wire.write(receipt);
            wire.flush();
            output.force(true);
        }
        Files.move(temporary, commit, StandardCopyOption.ATOMIC_MOVE);
    }

    private static ReceiptPair readCommit(Path commit) throws Exception {
        try (DataInputStream read = new DataInputStream(Files.newInputStream(commit))) {
            return new ReceiptPair(read.readNBytes(read.readInt()), read.readAllBytes());
        }
    }

    private static void writeAtomic(Path target, byte[] bytes) throws Exception {
        Path temporary = Files.createTempFile(target.getParent(), "reply-", ".tmp");
        Files.write(temporary, bytes);
        Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void check(boolean condition, String reason) {
        if (!condition) {
            throw new AssertionError(reason);
        }
        assertions++;
    }

    private record ReceiptPair(byte[] bulletin, byte[] receipt) {}

    private record Instance(ArsenalPlugin plugin, RecordedScene scene, Runnable pollTask) {
        void poll() {
            pollTask.run();
        }

        void disable() {
            plugin.onDisable();
        }

        Exchange ledger() throws Exception {
            var field = ArsenalPlugin.class.getDeclaredField("exchange");
            field.setAccessible(true);
            return (Exchange) field.get(plugin);
        }

        String board() {
            return scene.captions.get(0);
        }

        String caption() {
            return scene.captions.get(1);
        }

        Material light() {
            return scene.world.getBlockAt(0, 72, 28).getType();
        }
    }

    private static final class Host {
        final Server server = Qualification.typed(Server.class, this::serverMethod);
        final Logger logger = Logger.getAnonymousLogger();
        private final Path worlds;
        private final List<Runnable> jobs = new ArrayList<>();
        private RecordedScene scene;
        private int registrations;

        Host(Path worlds) {
            this.worlds = worlds;
            logger.setUseParentHandlers(true);
        }

        Instance enable(Path data, Path config) throws Exception {
            scene = new RecordedScene();
            jobs.clear();
            registrations = 0;
            ArsenalPlugin plugin = Qualification.plugin(null);
            setApiField(plugin, "server", server);
            setApiField(plugin, "dataFolder", data.toFile());
            setApiField(plugin, "configFile", config.toFile());
            setApiField(plugin, "newConfig", new TestConfig());
            setApiField(plugin, "logger", logger);
            plugin.onEnable();
            check(jobs.size() == 2 && registrations == 1 && scene.captions.size() == 2,
                    "real onEnable built both displays and registered the listener and tasks");
            return new Instance(plugin, scene, jobs.get(0));
        }

        private Object serverMethod(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getName", "getVersion", "getBukkitVersion" -> "Paper test double";
                case "getLogger" -> logger;
                case "getWorldContainer" -> worlds.toFile();
                case "getWorld" -> null;
                case "getUnsafe" -> Qualification.typed(UnsafeValues.class, (api, call, values) -> {
                    if (call.getName().equals("getMainLevelName")) {
                        return "synthetic-primary";
                    }
                    return Qualification.objectMethod(api, call, values);
                });
                case "createWorld" -> {
                    check(((WorldCreator) args[0]).name().equals("arsenal_exchange_r1_demo"),
                            "world creation is scoped to the disposable demo");
                    yield scene.world;
                }
                case "getPluginManager" -> Qualification.typed(PluginManager.class, (manager, call, values) -> {
                    return switch (call.getName()) {
                        case "registerEvents" -> {
                            registrations++;
                            yield null;
                        }
                        case "disablePlugin" -> throw new AssertionError("onEnable disabled the test plugin");
                        default -> Qualification.objectMethod(manager, call, values);
                    };
                });
                case "getScheduler" -> Qualification.typed(BukkitScheduler.class, (scheduler, call, values) -> {
                    if (call.getName().equals("runTaskTimer")) {
                        jobs.add((Runnable) values[1]);
                        return null;
                    }
                    return Qualification.objectMethod(scheduler, call, values);
                });
                default -> Qualification.objectMethod(proxy, method, args);
            };
        }

        private static void setApiField(ArsenalPlugin plugin, String name, Object value) throws Exception {
            var field = JavaPlugin.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(plugin, value);
        }
    }

    private static final class TestConfig extends FileConfiguration {
        TestConfig() {
            set("demo-enabled", true);
            set("file-exchange", true);
        }

        @Override
        public String saveToString() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void loadFromString(String data) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class RecordedScene extends Qualification.Scene {
        final List<String> captions = new ArrayList<>();
        final List<Integer> bellOnlineCounts = new ArrayList<>();
        final List<Integer> bellLocations = new ArrayList<>();

        @Override
        protected Object worldMethod(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "spawn" -> spawnDisplay(args);
                case "playSound" -> {
                    check(((Sound) args[1]).key().asString().equals("minecraft:block.bell.use"), "plugin emitted the known arrival bell");
                    bellOnlineCounts.add(players.size());
                    bellLocations.add(((Location) args[0]).getBlockZ());
                    yield null;
                }
                default -> super.worldMethod(proxy, method, args);
            };
        }

        @SuppressWarnings("unchecked")
        private TextDisplay spawnDisplay(Object[] args) {
            int index = captions.size();
            captions.add("");
            TextDisplay display = Qualification.typed(TextDisplay.class, (proxy, method, values) -> {
                return switch (method.getName()) {
                    case "text" -> {
                        captions.set(index, ((TextComponent) values[0]).content());
                        yield null;
                    }
                    case "setPersistent", "setBillboard", "setTransformation", "setBrightness",
                         "setBackgroundColor", "setLineWidth", "setViewRange", "setShadowed", "remove" -> null;
                    default -> Qualification.objectMethod(proxy, method, values);
                };
            });
            ((Consumer<TextDisplay>) args[2]).accept(display);
            return display;
        }
    }
}
