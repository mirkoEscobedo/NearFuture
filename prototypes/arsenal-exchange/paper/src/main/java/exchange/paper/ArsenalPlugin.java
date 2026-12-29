package exchange.paper;

import exchange.core.Exchange;
import exchange.core.Protocol;
import exchange.core.Shipment;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.block.Block;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

public final class ArsenalPlugin extends JavaPlugin implements Listener {
    private static final String WORLD_NAME = "arsenal_exchange_r1_demo";
    private static final String MARKER = ".arsenal-exchange-owner";
    private static final long FILE_POLL_TICKS = 20;
    private World world;
    private Exchange exchange;
    private Path spool;
    private boolean connectedMode;
    private boolean buildReady;
    private long frame;
    private TextDisplay board;
    private TextDisplay receivingCaption;
    private int renderedRevision;
    private String renderedBoard;
    private String lastIssue;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!getConfig().getBoolean("demo-enabled")) {
            getLogger().info("The disposable Arsenal world is disabled.");
            return;
        }
        try {
            Path data = getDataFolder().toPath().toAbsolutePath().normalize();
            exchange = Exchange.open(data.resolve("state"));
            connectedMode = getConfig().getBoolean("file-exchange");
            spool = data.resolve("spool");
            world = openWorld(data);
            prepareWorld();
            board = display(new Location(world, 0.5, 74.4, 3.2), 2.6f);
            receivingCaption = display(new Location(world, 0.5, 72.9, 27.8), 1.6f);
            refresh(connectedMode, false);
            buildReady = true;
            getServer().getPluginManager().registerEvents(this, this);
            getServer().getScheduler().runTaskTimer(this, this::poll, 1, FILE_POLL_TICKS);
            getServer().getScheduler().runTaskTimer(this, this::animate, 1, 6);
        } catch (IOException | RuntimeException error) {
            getLogger().severe("Arsenal demo initialization failed: " + error.getMessage());
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    private World openWorld(Path data) throws IOException {
        Path container = getServer().getWorldContainer().toPath().toRealPath();
        Path directory = container.resolve(WORLD_NAME);
        Path ownerFile = data.resolve("world-owner.txt");
        Path marker = directory.resolve(MARKER);
        if (getServer().getWorld(WORLD_NAME) != null) {
            throw new IOException("The Arsenal world name is already loaded");
        }
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
            String owner = loadOrCreateOwner(ownerFile);
            Files.createDirectory(directory);
            Files.writeString(marker, owner, StandardCharsets.US_ASCII, StandardOpenOption.CREATE_NEW);
        } else {
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                    || !directory.equals(directory.toRealPath())
                    || !readOwner(ownerFile).equals(readOwner(marker))) {
                throw new IOException("The Arsenal world name belongs to an existing directory");
            }
        }
        WorldCreator creator = new WorldCreator(WORLD_NAME)
                .environment(World.Environment.NORMAL)
                .generateStructures(false)
                .generator(new ChunkGenerator() {
                    @Override
                    public Location getFixedSpawnLocation(World generated, Random random) {
                        return ArsenalLayout.spawn(generated);
                    }
                });
        World created = creator.createWorld();
        if (created == null) {
            throw new IOException("Paper did not load the disposable Arsenal world");
        }
        return created;
    }

    private static String loadOrCreateOwner(Path ownerFile) throws IOException {
        try {
            return readOwner(ownerFile);
        } catch (java.nio.file.NoSuchFileException absent) {
            String owner = UUID.randomUUID().toString();
            Files.writeString(ownerFile, owner, StandardCharsets.US_ASCII, StandardOpenOption.CREATE_NEW);
            return owner;
        }
    }

    private static String readOwner(Path file) throws IOException {
        var attributes = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.size() != 36 || !file.equals(file.toRealPath())) {
            throw new IOException("Invalid Arsenal ownership marker");
        }
        String owner = Files.readString(file, StandardCharsets.US_ASCII);
        if (!UUID.fromString(owner).toString().equals(owner)) {
            throw new IOException("Invalid Arsenal ownership marker");
        }
        return owner;
    }

    private void prepareWorld() {
        world.setGameRule(GameRule.DO_MOB_SPAWNING, false);
        world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
        world.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        world.setGameRule(GameRule.DO_FIRE_TICK, false);
        world.setGameRule(GameRule.DO_PATROL_SPAWNING, false);
        world.setGameRule(GameRule.DO_TRADER_SPAWNING, false);
        world.setGameRule(GameRule.DO_INSOMNIA, false);
        world.setGameRule(GameRule.KEEP_INVENTORY, true);
        world.setPVP(false);
        world.setTime(13000);
        world.setStorm(false);
        world.setThundering(false);
        world.setSpawnLocation(ArsenalLayout.spawn(world));
        for (int chunkX = -2; chunkX <= 1; chunkX++) {
            for (int chunkZ = -3; chunkZ <= 2; chunkZ++) {
                world.addPluginChunkTicket(chunkX, chunkZ, this);
            }
        }
        ArsenalLayout.build(world);
    }

    private TextDisplay display(Location location, float scale) {
        return world.spawn(location, TextDisplay.class, entity -> {
            entity.setPersistent(false);
            entity.setBillboard(Display.Billboard.VERTICAL);
            entity.setTransformation(new Transformation(new Vector3f(), new Quaternionf(),
                    new Vector3f(scale), new Quaternionf()));
            entity.setBrightness(new Display.Brightness(15, 15));
            entity.setBackgroundColor(Color.fromARGB(230, 15, 24, 31));
            entity.setLineWidth(194);
            entity.setViewRange(2.0f);
            entity.setShadowed(true);
        });
    }

    private void poll() {
        try {
            exchange.expire(System.currentTimeMillis());
        } catch (IOException failure) {
            logIssue(failure.getMessage());
            return;
        }
        if (connectedMode) {
            Exchange.Poll result = exchange.poll(spool);
            logIssue(result.issue());
            refresh(!result.current(), result.arrivalAnnounced());
        } else {
            refresh(false, false);
        }
    }

    private void logIssue(String issue) {
        if (issue != null && !Objects.equals(lastIssue, issue)) {
            getLogger().warning(issue);
        }
        lastIssue = issue;
    }

    private void refresh(boolean delayed, boolean newArrival) {
        Protocol.Bulletin bulletin = exchange.bulletin();
        boolean arrived = bulletin.arrivalId() != null;
        if (renderedRevision != bulletin.revision()) {
            applyBulletinBlocks(world, bulletin);
            receivingCaption.text(Component.text(arrived
                    ? "FREIGHT RECEIVED\n" + bulletin.arrivalId()
                    : "RECEIVING\nNorth Gate freight"));
            renderedRevision = bulletin.revision();
        }
        String status = connectedMode ? (delayed ? "Delayed" : "Last validated") : "Scripted replay";
        if (exchange.pending()) {
            status += " · Pending station receipt";
        }
        String caption = """
                ARSENAL EXCHANGE · NORTH GATE
                %03d · %s
                Gate %s · Fictional index %d
                Work %d · Unloaded %d/8
                %s%s""".formatted(bulletin.revision(), eventName(bulletin.event()), bulletin.gate(),
                bulletin.index(), bulletin.work(), exchange.shipment().deliveredQuantity(),
                arrived ? bulletin.arrivalId() + " · " : "", status);
        if (!caption.equals(renderedBoard)) {
            board.text(Component.text(caption));
            renderedBoard = caption;
        }
        if (newArrival) {
            world.playSound(ArsenalLayout.Station.RECEIVE.center(world), Sound.BLOCK_BELL_USE, 1.2f, 0.8f);
        }
    }

    static void applyBulletinBlocks(World target, Protocol.Bulletin bulletin) {
        ArsenalLayout.setGate(target, bulletin.gate().equals("closed"));
        ArsenalLayout.setArrivalLight(target, bulletin.arrivalId() != null);
    }

    private static String eventName(String event) {
        return switch (event) {
            case "normal" -> "Normal";
            case "gate-closed" -> "Gate closed";
            case "bypass-arrival" -> "Bypass arrival";
            default -> throw new IllegalArgumentException("Unrecognized North Gate event");
        };
    }

    private void animate() {
        ArsenalLayout.tickFreight(world, ++frame);
        for (Player player : world.getPlayers()) {
            if (!ArsenalLayout.validWalk(player.getLocation())) {
                placeAtEntrance(player);
            }
            int cargo = exchange.shipment().activeQuantity(player.getUniqueId());
            if (cargo > 0) {
                Shipment.Lot lot = player.getUniqueId().equals(exchange.shipment().west().owner())
                        ? exchange.shipment().west() : exchange.shipment().east();
                String next = lot.stage() == Shipment.Stage.BYPASS ? "Receiving bay" : "East freight bypass";
                player.sendActionBar(Component.text(cargo + " iron crates · " + next));
            }
        }
    }

    private void placeAtEntrance(Player player) {
        if (!player.teleport(ArsenalLayout.spawn(world)) || player.getWorld() != world) {
            return;
        }
        player.setFallDistance(0);
        player.setGameMode(GameMode.ADVENTURE);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (!player.hasPlayedBefore()) {
            placeAtEntrance(player);
        } else if (player.getWorld() == world) {
            player.setGameMode(GameMode.ADVENTURE);
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        if (event.getPlayer().getWorld() == world) {
            event.setRespawnLocation(ArsenalLayout.spawn(world));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && player.getWorld() == world) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onEnterHall(PlayerMoveEvent event) {
        Location destination = event.getTo();
        if (connectedMode || exchange.bulletin().revision() != 41 || destination == null
                || destination.getWorld() != world || destination.getBlockZ() < -12
                || destination.getBlockZ() > -7 || Math.abs(destination.getX()) > 4
                || destination.getY() < 71 || destination.getY() >= 74) {
            return;
        }
        try {
            exchange.scriptedClosure();
            refresh(false, false);
        } catch (IOException failure) {
            logIssue(failure.getMessage());
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        Block block = event.getClickedBlock();
        if (player.getWorld() != world || block == null || event.getAction() != Action.RIGHT_CLICK_BLOCK
                || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        ArsenalLayout.Station station = ArsenalLayout.stationAt(block);
        if (station == null) {
            return;
        }
        event.setCancelled(true);
        if (player.getEyeLocation().distanceSquared(station.center(world)) > 36
                || player.getGameMode() != GameMode.ADVENTURE) {
            return;
        }
        if (!atRouteCheckpoint(station, player.getLocation())) {
            player.sendMessage(Component.text("Walk through the arch and up to the freight control."));
            return;
        }
        try {
            UUID owner = player.getUniqueId();
            long now = System.currentTimeMillis();
            switch (station) {
                case DESK_WEST, DESK_EAST -> dispatch(player);
                case DEPOT_WEST -> feedback(player, exchange.claim(owner, Shipment.Depot.WEST,
                        player.isSneaking() ? Shipment.WEST_QUANTITY : Shipment.TOTAL_QUANTITY, now));
                case DEPOT_EAST -> feedback(player, exchange.claim(owner, Shipment.Depot.EAST,
                        Shipment.EAST_QUANTITY, now));
                case BYPASS -> feedback(player, exchange.passBypass(owner, now));
                case RECEIVE -> feedback(player, exchange.unload(owner, now));
            }
            refresh(connectedMode && lastIssue != null, false);
        } catch (IOException failure) {
            logIssue(failure.getMessage());
            player.sendMessage(Component.text("The ledger could not save your action. Try again."));
        }
    }

    static boolean atRouteCheckpoint(ArsenalLayout.Station station, Location feet) {
        return switch (station) {
            case BYPASS -> feet.getBlockX() >= 12 && feet.getBlockX() <= 17
                    && feet.getBlockZ() >= 22 && feet.getBlockY() == 68;
            case RECEIVE -> feet.getBlockZ() >= 24 && feet.getBlockY() == 68;
            default -> true;
        };
    }

    private void dispatch(Player player) {
        String instructions = switch (exchange.bulletin().revision()) {
            case 41 -> "North Gate is open. Check the board for new freight work.";
            case 42 -> exchange.pending()
                    ? "Eight crates unloaded. Awaiting the station receipt."
                    : "Deliver eight iron crates. Depot A click for eight solo or crouch-click for three. "
                    + "Depot B click for five. Check through the east bypass, then unload at receiving.";
            default -> "Freight received through the bypass. The North Gate is still closed.";
        };
        player.sendMessage(Component.text(instructions));
    }

    private void feedback(Player player, Shipment.Outcome outcome) {
        String message = switch (outcome) {
            case CLAIMED -> "Crates reserved for three minutes. Follow the east bypass.";
            case BYPASS_RECORDED -> "Bypass recorded. Continue to the receiving bay.";
            case UNLOADED -> "Your crates are unloaded. The shipment still needs its other lot.";
            case COMPLETED -> "Eight crates unloaded. Delivery saved. Awaiting the station receipt.";
            case INVALID_QUANTITY, UNAVAILABLE -> "That load is unavailable. At Depot A, crouch-click for three.";
            case ALREADY_CLAIMED -> "You already have a reserved load.";
            case NO_CLAIM -> "Pick up an available load at a depot.";
            case BYPASS_REQUIRED -> "Check through the east bypass before unloading.";
            case ALREADY_PASSED -> "Bypass already recorded. Continue to receiving.";
        };
        player.sendMessage(Component.text(message));
    }

    @Override
    public void onDisable() {
        if (board != null) {
            board.remove();
        }
        if (receivingCaption != null) {
            receivingCaption.remove();
        }
        if (world != null) {
            world.removePluginChunkTickets(this);
            if (buildReady) {
                world.save();
            }
        }
        if (exchange != null) {
            try {
                exchange.close();
            } catch (IOException failure) {
                getLogger().warning("Closing the Arsenal ledger failed: " + failure.getMessage());
            }
        }
    }
}
