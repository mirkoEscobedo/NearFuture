import com.google.common.collect.ImmutableSet;
import exchange.core.Exchange;
import exchange.core.Shipment;
import exchange.paper.ArsenalLayout;
import exchange.paper.ArsenalPlugin;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Sign;
import org.bukkit.block.data.Rotatable;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.sign.SignSide;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.EquipmentSlot;

public final class Qualification {
    private static final UUID FIRST = new UUID(0, 1);
    private static final UUID SECOND = new UUID(0, 2);
    private static int assertions;
    private static int knownBaselineFailures;

    public static void main(String[] args) throws Exception {
        Path expectedJar = Path.of(args[0]).toRealPath();
        Path actualJar = Path.of(ArsenalPlugin.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        check(Files.isSameFile(expectedJar, actualJar), "plugin class is loaded from the expected jar");
        Path root = Path.of(args[1]).toAbsolutePath();
        Path handoff = Path.of(args[2]);
        boolean baseline = args[3].equals("baseline");

        Scene scene = new Scene();
        ArsenalPlugin plugin = plugin(scene.world);
        call(plugin, "prepareWorld");
        check(Boolean.TRUE.equals(scene.rules.get(GameRule.KEEP_INVENTORY)), "demo keeps inventory on respawn");
        samePosition(ArsenalLayout.spawn(scene.world), scene.spawn, "world spawn matches entrance");
        assertRoute(scene);
        assertLifecycle(plugin, scene, baseline);
        assertCargo(plugin, scene, root, handoff);
        if (baseline) {
            check(knownBaselineFailures == 2, "frozen run reproduced both external-world teleport cases");
        }
        System.out.printf("PASS %d headless assertions; known baseline failures observed: %d%n",
                assertions, knownBaselineFailures);
    }

    private static void assertRoute(Scene scene) {
        ArsenalLayout.setGate(scene.world, true);
        Point entrance = new Point(0, 144, -30);
        Point exteriorSide = new Point(0, 144, -14);
        Point balcony = new Point(0, 144, -9);
        Point westStairTop = new Point(-16, 144, -6);
        Point eastStairTop = new Point(16, 144, -6);
        Point westStairBase = new Point(-16, 136, 2);
        Point eastStairBase = new Point(16, 136, 2);
        Point westDepot = new Point(-12, 136, 14);
        Point eastDepot = new Point(12, 136, 14);
        Point bypass = new Point(14, 136, 22);
        Point receiving = new Point(1, 136, 27);
        check(scene.walks(entrance, exteriorSide) && scene.walks(exteriorSide, balcony),
                "entrance reaches balcony on one continuous walking surface");
        check(scene.walks(westDepot, bypass) && scene.walks(eastDepot, bypass) && scene.walks(bypass, receiving),
                "both depots reach receiving by the east bypass with gate closed");
        check(!scene.walks(westDepot, receiving, true), "closed gate requires passage through the east arch");
        check(scene.walks(receiving, westStairBase) && scene.walks(westStairBase, westStairTop, false, -16, -16)
                && scene.walks(westStairTop, entrance), "receiving returns to exterior via west staircase");
        check(scene.walks(receiving, eastStairBase) && scene.walks(eastStairBase, eastStairTop, false, 16, 16)
                && scene.walks(eastStairTop, entrance), "receiving returns to exterior via east staircase");
        System.out.println("PASS recorded layout: continuous entrance, closed-gate bypass, return via either staircase");
    }

    private static void assertLifecycle(ArsenalPlugin plugin, Scene scene, boolean baseline) throws Exception {
        Scene primary = new Scene();
        Location primarySpawn = new Location(primary.world, 4.5, 65, 4.5);
        Person fresh = new Person(FIRST, primarySpawn, false);
        join(plugin, fresh);
        samePosition(scene.spawn, fresh.location, "first-time join delivers to the safe entrance");
        check(fresh.teleports == 1 && fresh.fallDistance == 0 && fresh.gameMode == GameMode.ADVENTURE,
                "first-time join applies adventure and clears fall distance after arrival");

        Person denied = new Person(FIRST, primarySpawn, false);
        denied.acceptTeleport = false;
        join(plugin, denied);
        samePosition(primarySpawn, denied.location, "cancelled teleport leaves first-time player in primary");
        externalTeleportEffect(denied, baseline, "cancelled teleport");

        Person redirected = new Person(FIRST, primarySpawn, false);
        Location redirectedLocation = new Location(primary.world, 9.5, 65, 9.5);
        redirected.redirect = redirectedLocation;
        join(plugin, redirected);
        samePosition(redirectedLocation, redirected.location, "third-party redirect stays in primary");
        externalTeleportEffect(redirected, baseline, "teleport redirected out of demo");

        Person existing = new Person(SECOND, primarySpawn, true);
        join(plugin, existing);
        samePosition(primarySpawn, existing.location, "returning player in primary remains untouched");
        check(existing.teleports == 0 && existing.modeWrites == 0 && existing.fallWrites == 0,
                "returning player outside demo has no state writes");

        Location yard = new Location(scene.world, 14.5, 68, 23.5);
        Person returning = new Person(FIRST, yard, true);
        join(plugin, returning);
        samePosition(yard, returning.location, "returning demo player keeps their place");
        check(returning.teleports == 0 && returning.gameMode == GameMode.ADVENTURE,
                "returning demo player uses Adventure without moving");

        var primaryRespawn = respawn(existing, primarySpawn);
        plugin.onRespawn(primaryRespawn);
        samePosition(primarySpawn, primaryRespawn.getRespawnLocation(), "primary respawn remains untouched");
        var demoRespawn = respawn(returning, primarySpawn);
        plugin.onRespawn(demoRespawn);
        samePosition(scene.spawn, demoRespawn.getRespawnLocation(), "demo respawn selects safe exterior");

        DamageSource damageSource = typed(DamageSource.class, Qualification::objectMethod);
        var demoDamage = new EntityDamageEvent(returning.player, EntityDamageEvent.DamageCause.VOID, damageSource, 10);
        var outsideDamage = new EntityDamageEvent(existing.player, EntityDamageEvent.DamageCause.VOID, damageSource, 10);
        plugin.onDamage(demoDamage);
        plugin.onDamage(outsideDamage);
        check(demoDamage.isCancelled(), "void damage is cancelled in demo");
        check(!outsideDamage.isCancelled(), "damage handling does not affect primary");
        System.out.println(baseline ? "PASS baseline join, respawn and damage cases with known teleport defects"
                : "PASS join, respawn and damage cases with primary-world state preserved");
    }

    private static void externalTeleportEffect(Person person, boolean baseline, String context) {
        check(person.teleports == 1, context + " was attempted once");
        boolean untouched = person.modeWrites == 0 && person.fallWrites == 0
                && person.gameMode == GameMode.SURVIVAL && person.fallDistance == 7;
        if (baseline) {
            check(!untouched, context + " reproduced the frozen external-world mutation");
            knownBaselineFailures++;
            System.out.println("REPRODUCED frozen JAR: " + context + " still applies demo game mode and fall reset");
        } else {
            check(untouched, context + " leaves external-world mode and fall distance unchanged");
        }
    }

    private static void assertCargo(ArsenalPlugin plugin, Scene scene, Path root, Path handoff) throws Exception {
        Path state = root.resolve("state");
        Path spool = Files.createDirectory(root.resolve("spool"));
        Path disconnected = root.resolve("spool-disconnected");
        Files.write(spool.resolve("bulletin.json"), Files.readAllBytes(handoff.resolve("042.json")));
        set(plugin, "board", display());
        set(plugin, "receivingCaption", display());
        Person first = new Person(FIRST, new Location(scene.world, -12.5, 68, 14.5), true);
        Person second = new Person(SECOND, new Location(scene.world, 12.5, 68, 14.5), true);

        try (Exchange ledger = Exchange.open(state)) {
            set(plugin, "exchange", ledger);
            Person fallen = new Person(FIRST, new Location(scene.world, 22.5, 60, 32.5), true);
            scene.players.clear();
            scene.players.add(fallen.player);
            call(plugin, "animate");
            samePosition(scene.spawn, fallen.location, "tick rescues a player from outside the walk bounds");
            check(fallen.fallDistance == 0 && fallen.gameMode == GameMode.ADVENTURE, "rescue resets the arrival state");
            scene.players.clear();

            check(ledger.poll(spool).current(), "042 read in Paper-only spool");
            join(plugin, first);
            join(plugin, second);
            click(plugin, scene, first, ArsenalLayout.Station.DEPOT_WEST);
            check(ledger.shipment().activeQuantity(FIRST) == 8, "first player claims all eight via a depot click");
            scene.players.add(first.player);
            scene.players.add(second.player);
            call(plugin, "animate");
            check(first.actionBarWrites == 1, "online carrier received its cargo action bar");
            scene.players.remove(first.player);
            call(plugin, "animate");
            check(first.actionBarWrites == 1, "offline carrier no longer receives the tick action bar");
            check(ledger.shipment().activeQuantity(FIRST) == 8, "logout keeps the authoritative active lease");
            click(plugin, scene, second, ArsenalLayout.Station.DEPOT_EAST);
            check(ledger.shipment().activeQuantity(SECOND) == 0, "another player cannot claim the logged-out user's cargo");
            check(!Files.exists(spool.resolve("report.json")), "claim and logout produce no wire report");
            scene.players.clear();
        }

        try (Exchange ledger = Exchange.open(state)) {
            set(plugin, "exchange", ledger);
            Person rejoined = new Person(FIRST, new Location(scene.world, 14.5, 68, 20.5), true);
            join(plugin, rejoined);
            check(ledger.shipment().activeQuantity(FIRST) == 8 && rejoined.teleports == 0,
                    "same synthetic player reopens ledger and rejoins with claim and position");
            click(plugin, scene, rejoined, ArsenalLayout.Station.BYPASS);
            check(ledger.shipment().west().stage() == Shipment.Stage.CLAIMED, "north side cannot record bypass");
            rejoined.location = new Location(scene.world, 14.5, 68, 22.5);
            click(plugin, scene, rejoined, ArsenalLayout.Station.BYPASS);
            check(ledger.shipment().west().stage() == Shipment.Stage.BYPASS, "south side records bypass");
            Files.move(spool, disconnected);
            rejoined.location = new Location(scene.world, 1.5, 68, 26.5);
            click(plugin, scene, rejoined, ArsenalLayout.Station.RECEIVE);
            check(ledger.pending() && ledger.shipment().deliveredQuantity() == 8,
                    "unload through plugin while disconnected commits eight and sets pending");
            check(!ledger.poll(spool).current(), "disconnected scope retains pending");
            click(plugin, scene, rejoined, ArsenalLayout.Station.RECEIVE);
            check(ledger.shipment().deliveredQuantity() == 8 && ledger.pending(), "duplicate unload cannot add freight");
            check(first.inventoryAccess == 0 && second.inventoryAccess == 0 && rejoined.inventoryAccess == 0,
                    "join, logout, claims and unload never access inventory");
        }

        Exchange beforeShutdown = Exchange.open(state);
        set(plugin, "exchange", beforeShutdown);
        set(plugin, "buildReady", true);
        plugin.onDisable();
        check(scene.worldSaves == 1 && scene.ticketRemovals == 1, "shutdown saves only the injected demo and removes tickets");

        Files.move(disconnected, spool);
        try (Exchange ledger = Exchange.open(state)) {
            check(ledger.pending() && ledger.shipment().deliveredQuantity() == 8,
                    "pending completion reopens while no player is present");
            check(ledger.poll(spool).current(), "restored spool accepts pending report");
            check(Files.mismatch(spool.resolve("report.json"), handoff.resolve("report.json")) == -1,
                    "published bytes match immutable report without identity, inventory or cart data");
        }

        try (Exchange leases = Exchange.open(root.resolve("expiry-state"))) {
            leases.scriptedClosure();
            check(leases.claim(FIRST, Shipment.Depot.WEST, 8, 1000) == Shipment.Outcome.CLAIMED,
                    "lease issued for disconnect-expiry case");
            leases.expire(1000 + Shipment.LEASE_MILLIS);
            check(leases.claim(SECOND, Shipment.Depot.WEST, 8, 1000 + Shipment.LEASE_MILLIS)
                    == Shipment.Outcome.CLAIMED, "expired logout lease can be recovered");
        }
        System.out.println("PASS rescue, logout/rejoin, inventory exclusion, expired claim and durable pending state");
    }

    private static PlayerRespawnEvent respawn(Person person, Location destination) {
        return new PlayerRespawnEvent(person.player, destination, false, false, false,
                PlayerRespawnEvent.RespawnReason.DEATH, ImmutableSet.builder());
    }

    static void join(ArsenalPlugin plugin, Person person) {
        plugin.onJoin(new PlayerJoinEvent(person.player, Component.empty()));
    }

    static void click(ArsenalPlugin plugin, Scene scene, Person person, ArsenalLayout.Station station) {
        Block block = scene.block(new Cell(station.x, station.y, station.z));
        var event = new PlayerInteractEvent(person.player, Action.RIGHT_CLICK_BLOCK, null,
                block, BlockFace.UP, EquipmentSlot.HAND);
        plugin.onInteract(event);
        check(event.isCancelled(), "demo station protects the clicked block");
    }

    private static TextDisplay display() {
        return typed(TextDisplay.class, (proxy, method, args) -> {
            if (method.getName().equals("remove") || (method.getName().equals("text") && args.length == 1)) {
                return null;
            }
            return objectMethod(proxy, method, args);
        });
    }

    static ArsenalPlugin plugin(World world) throws Exception {
        // Paper supplies the JavaPlugin constructor's server classloader. The test only invokes handlers
        // and helpers whose dependencies are injected, without emulating that startup path.
        Class<?> factoryType = Class.forName("sun.reflect.ReflectionFactory");
        Object factory = factoryType.getMethod("getReflectionFactory").invoke(null);
        Constructor<?> constructor = (Constructor<?>) factoryType
                .getMethod("newConstructorForSerialization", Class.class, Constructor.class)
                .invoke(factory, ArsenalPlugin.class, Object.class.getConstructor());
        ArsenalPlugin result = (ArsenalPlugin) constructor.newInstance();
        set(result, "world", world);
        return result;
    }

    private static void set(ArsenalPlugin plugin, String name, Object value) throws Exception {
        var field = ArsenalPlugin.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(plugin, value);
    }

    private static void call(ArsenalPlugin plugin, String name) throws Exception {
        Method method = ArsenalPlugin.class.getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(plugin);
    }

    private static void samePosition(Location expected, Location actual, String message) {
        check(expected.getWorld() == actual.getWorld() && expected.getX() == actual.getX()
                && expected.getY() == actual.getY() && expected.getZ() == actual.getZ(), message);
    }

    private static void check(boolean value, String message) {
        if (!value) {
            throw new AssertionError(message);
        }
        assertions++;
    }

    static <T> T typed(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    static Object objectMethod(Object proxy, Method method, Object[] args) {
        return switch (method.getName()) {
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            case "toString" -> proxy.getClass().getName();
            default -> throw new UnsupportedOperationException(method.toString());
        };
    }

    private record Point(int x, int halfY, int z) {}
    private record Cell(int x, int y, int z) {}

    static class Scene {
        final Map<Cell, Material> materials = new HashMap<>();
        final Map<GameRule<?>, Object> rules = new HashMap<>();
        final List<Player> players = new ArrayList<>();
        final World world = typed(World.class, this::worldMethod);
        Location spawn;
        int worldSaves;
        int ticketRemovals;

        protected Object worldMethod(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getBlockAt" -> block(new Cell((int) args[0], (int) args[1], (int) args[2]));
                case "getPlayers" -> List.copyOf(players);
                case "setGameRule" -> {
                    rules.put((GameRule<?>) args[0], args[1]);
                    yield true;
                }
                case "setSpawnLocation" -> {
                    spawn = ((Location) args[0]).clone();
                    yield true;
                }
                case "setPVP", "setTime", "setStorm", "setThundering" -> null;
                case "addPluginChunkTicket" -> true;
                case "save" -> {
                    worldSaves++;
                    yield null;
                }
                case "removePluginChunkTickets" -> {
                    ticketRemovals++;
                    yield null;
                }
                default -> objectMethod(proxy, method, args);
            };
        }

        Block block(Cell cell) {
            return typed(Block.class, (proxy, method, args) -> switch (method.getName()) {
                case "getX" -> cell.x();
                case "getY" -> cell.y();
                case "getZ" -> cell.z();
                case "getType" -> material(cell);
                case "setType" -> {
                    materials.put(cell, (Material) args[0]);
                    yield null;
                }
                case "setBlockData" -> null;
                case "getBlockData" -> material(cell) == Material.CRIMSON_SIGN
                        ? typed(Rotatable.class, Qualification::blockData)
                        : typed(Slab.class, Qualification::blockData);
                case "getState" -> typed(Sign.class, Qualification::sign);
                default -> objectMethod(proxy, method, args);
            });
        }

        private Material material(Cell cell) {
            return materials.getOrDefault(cell, Material.AIR);
        }

        boolean walks(Point first, Point last) {
            return walks(first, last, false);
        }

        boolean walks(Point first, Point last, boolean excludeBypass) {
            return walks(first, last, excludeBypass, Integer.MIN_VALUE, Integer.MAX_VALUE);
        }

        boolean walks(Point first, Point last, boolean excludeBypass, int minX, int maxX) {
            check(canStand(first) && canStand(last), "route endpoints support walking: " + first + " to " + last);
            Set<Point> seen = new HashSet<>();
            ArrayDeque<Point> queue = new ArrayDeque<>();
            seen.add(first);
            queue.add(first);
            int[][] directions = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            while (!queue.isEmpty()) {
                Point current = queue.removeFirst();
                if (current.equals(last)) {
                    return true;
                }
                for (int[] direction : directions) {
                    int x = current.x() + direction[0];
                    int z = current.z() + direction[1];
                    if (x < minX || x > maxX || (excludeBypass && x >= 12 && x <= 17 && z >= 20 && z <= 21)) {
                        continue;
                    }
                    for (int change = -1; change <= 1; change++) {
                        Point next = new Point(x, current.halfY() + change, z);
                        if (!seen.contains(next) && canStand(next)) {
                            seen.add(next);
                            queue.addLast(next);
                        }
                    }
                }
            }
            return false;
        }

        private boolean canStand(Point position) {
            if (!occupied(position.x(), position.halfY() - 1, position.z())) {
                return false;
            }
            // Four half-blocks of headroom approximate standing clearance conservatively.
            for (int layer = 0; layer < 4; layer++) {
                if (occupied(position.x(), position.halfY() + layer, position.z())) {
                    return false;
                }
            }
            return true;
        }

        private boolean occupied(int x, int halfY, int z) {
            Material material = material(new Cell(x, Math.floorDiv(halfY, 2), z));
            return switch (material) {
                case AIR, CRIMSON_SIGN -> false;
                case SMOOTH_STONE_SLAB -> Math.floorMod(halfY, 2) == 0;
                default -> true;
            };
        }
    }

    private static Object blockData(Object proxy, Method method, Object[] args) {
        return switch (method.getName()) {
            case "setRotation", "setType" -> null;
            default -> objectMethod(proxy, method, args);
        };
    }

    private static Object sign(Object proxy, Method method, Object[] args) {
        return switch (method.getName()) {
            case "getSide" -> typed(SignSide.class, (side, setter, values) -> switch (setter.getName()) {
                case "setColor", "setGlowingText", "line" -> null;
                default -> objectMethod(side, setter, values);
            });
            case "setWaxed" -> null;
            case "update" -> true;
            default -> objectMethod(proxy, method, args);
        };
    }

    static final class Person {
        final Player player = typed(Player.class, this::method);
        final UUID id;
        final boolean hasPlayed;
        Location location;
        Location redirect;
        boolean acceptTeleport = true;
        GameMode gameMode = GameMode.SURVIVAL;
        float fallDistance = 7;
        int teleports;
        int modeWrites;
        int fallWrites;
        int inventoryAccess;
        int actionBarWrites;

        Person(UUID id, Location location, boolean hasPlayed) {
            this.id = id;
            this.location = location.clone();
            this.hasPlayed = hasPlayed;
        }

        private Object method(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id;
                case "hasPlayedBefore" -> hasPlayed;
                case "isSneaking" -> false;
                case "getWorld" -> location.getWorld();
                case "getLocation" -> location.clone();
                case "getEyeLocation" -> location.clone().add(0, 1.62, 0);
                case "getGameMode" -> gameMode;
                case "teleport" -> {
                    teleports++;
                    if (acceptTeleport) {
                        location = redirect == null ? ((Location) args[0]).clone() : redirect.clone();
                    }
                    yield acceptTeleport;
                }
                case "setGameMode" -> {
                    modeWrites++;
                    gameMode = (GameMode) args[0];
                    yield null;
                }
                case "setFallDistance" -> {
                    fallWrites++;
                    fallDistance = (float) args[0];
                    yield null;
                }
                case "sendMessage" -> null;
                case "sendActionBar" -> {
                    actionBarWrites++;
                    yield null;
                }
                case "getInventory", "getEnderChest", "getOpenInventory", "openInventory",
                        "setItemOnCursor", "updateInventory" -> {
                    inventoryAccess++;
                    throw new AssertionError("Unexpected player inventory access: " + method.getName());
                }
                default -> objectMethod(proxy, method, args);
            };
        }
    }
}
