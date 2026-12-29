package exchange.paper;

import net.kyori.adventure.text.Component;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Sign;
import org.bukkit.block.data.Rotatable;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.sign.Side;

/** Reversible, original blockout in one continuous coordinate space. */
public final class ArsenalLayout {
    public enum Station {
        DESK_WEST(-8, 68, 0, Material.YELLOW_CONCRETE, "DISPATCH A", "North Gate"),
        DESK_EAST(8, 68, 0, Material.LIGHT_BLUE_CONCRETE, "DISPATCH B", "North Gate"),
        DEPOT_WEST(-13, 68, 14, Material.YELLOW_CONCRETE, "DEPOT A", "Iron crates"),
        DEPOT_EAST(13, 68, 14, Material.LIGHT_BLUE_CONCRETE, "DEPOT B", "Iron crates"),
        BYPASS(15, 68, 22, Material.LIME_CONCRETE, "FREIGHT BYPASS", "Check through"),
        RECEIVE(0, 68, 27, Material.ORANGE_CONCRETE, "RECEIVING", "Unload here");

        public final int x;
        public final int y;
        public final int z;
        private final Material color;
        private final String label;
        private final String detail;

        Station(int x, int y, int z, Material color, String label, String detail) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.color = color;
            this.label = label;
            this.detail = detail;
        }

        public Location center(World world) {
            return new Location(world, x + 0.5, y + 0.5, z + 0.5);
        }
    }

    private static final Material FRAME = Material.POLISHED_DEEPSLATE;
    private static final Material RIB = Material.DEEPSLATE_TILES;
    private static final Material WALL = Material.GRAY_CONCRETE;
    private static final Material COPPER = Material.WAXED_OXIDIZED_CUT_COPPER;
    private static final Material GLASS = Material.CYAN_STAINED_GLASS;
    private static final Material LAMP = Material.SEA_LANTERN;
    private static final Material PATH = Material.LIGHT_GRAY_CONCRETE;
    private static final Material LINE = Material.LIGHT_BLUE_CONCRETE;

    private ArsenalLayout() {
    }

    public static Location spawn(World world) {
        return new Location(world, 0.5, 72, -29.5, 0, 0);
    }

    public static boolean contains(Location location) {
        return location.getBlockX() >= -20 && location.getBlockX() <= 20
            && location.getBlockZ() >= -34 && location.getBlockZ() <= 33
            && location.getY() >= 65 && location.getY() < 86;
    }

    public static boolean validWalk(Location location) {
        return contains(location);
    }

    public static Station stationAt(Block block) {
        for (Station station : Station.values()) {
            if (block.getX() == station.x && block.getZ() == station.z
                    && (block.getY() == station.y || block.getY() == station.y + 1)) {
                return station;
            }
        }
        return null;
    }

    public static void build(World world) {
        exterior(world);
        hall(world);
        yard(world);

        for (Station station : Station.values()) {
            fill(world, station.x - 1, station.y - 1, station.z - 1,
                station.x + 1, station.y - 1, station.z + 1, station.color);
            put(world, station.x, station.y, station.z, station.color);
            sign(world, station.x, station.y + 1, station.z, BlockFace.NORTH,
                station.label, station.detail, "Right-click");
        }
        tickFreight(world, 0);
    }

    public static void setArrivalLight(World world, boolean arrived) {
        put(world, 0, 72, 28, arrived ? LAMP : Material.GRAY_STAINED_GLASS);
    }

    public static void setGate(World world, boolean closed) {
        fill(world, -3, 68, 20, 3, 71, 21, closed ? RIB : Material.AIR);
        fill(world, -3, 69, 20, 3, 69, 20, closed ? Material.RED_CONCRETE : Material.AIR);
        fill(world, -3, 72, 19, 3, 72, 19, closed ? Material.RED_CONCRETE : LAMP);
    }

    public static void tickFreight(World world, long frame) {
        int front = Math.floorMod(frame + 16, 33);
        for (int i = 0; i < 33; i++) {
            int gap = Math.floorMod(front - i, 33);
            Material cargo = switch (gap) {
                case 0 -> Material.COPPER_BLOCK;
                case 2 -> Material.WAXED_EXPOSED_COPPER;
                case 4 -> Material.DARK_PRISMARINE;
                default -> Material.AIR;
            };
            put(world, i - 16, 76, -22, cargo);
        }
    }

    private static void exterior(World world) {
        fill(world, -20, 70, -34, 20, 71, -13, FRAME);
        fill(world, -3, 71, -32, 3, 71, -13, PATH);
        fill(world, -4, 71, -32, -4, 71, -13, COPPER);
        fill(world, 4, 71, -32, 4, 71, -13, COPPER);
        fill(world, -20, 72, -34, -20, 74, -13, RIB);
        fill(world, 20, 72, -34, 20, 74, -13, RIB);
        fill(world, -20, 72, -34, 20, 74, -34, RIB);
        for (int z = -31; z <= -16; z += 3) {
            put(world, -4, 71, z, LAMP);
            put(world, 4, 71, z, LAMP);
        }

        fill(world, -19, 71, -13, 19, 81, -13, WALL);
        fill(world, -3, 72, -13, 3, 76, -13, Material.AIR);
        fill(world, -6, 77, -15, 6, 77, -12, FRAME);
        fill(world, -8, 81, -14, 8, 81, -12, RIB);
        for (int side : new int[]{-1, 1}) {
            for (int x : new int[]{5, 9, 17}) {
                fill(world, side * x, 72, -14, side * x, 80, -13, FRAME);
            }
            int glassLeft = side < 0 ? -16 : 10;
            int glassRight = side < 0 ? -10 : 16;
            fill(world, glassLeft, 74, -13, glassRight, 78, -13, GLASS);
            fill(world, side * 4, 72, -14, side * 4, 76, -14, LAMP);
            fill(world, side * 17, 72, -22, side * 17, 75, -22, RIB);
        }

        fill(world, -18, 75, -23, 18, 75, -21, FRAME);
        fill(world, -18, 75, -22, 18, 75, -22, COPPER);
        for (int x = -16; x <= 16; x += 4) {
            put(world, x, 75, -23, LAMP);
        }
        emblem(world, -14);
        sign(world, -5, 72, -16, BlockFace.NORTH, "ARSENAL", "Exchange entrance", "Walk through");
    }

    private static void emblem(World world, int z) {
        fill(world, -4, 78, z, 4, 80, z, FRAME);
        fill(world, -3, 78, z, -3, 80, z, COPPER);
        fill(world, 3, 78, z, 3, 80, z, COPPER);
        fill(world, -2, 80, z, 2, 80, z, LAMP);
        fill(world, -2, 79, z, -1, 79, z, LAMP);
        fill(world, 1, 79, z, 2, 79, z, LAMP);
        put(world, 0, 78, z, LAMP);
    }

    private static void hall(World world) {
        fill(world, -19, 66, -13, 19, 67, 8, FRAME);
        fill(world, -18, 67, -11, 18, 67, 7, PATH);
        fill(world, -5, 67, -5, 5, 67, 4, Material.AIR);
        fill(world, -5, 66, -5, 5, 66, 4, COPPER);
        for (int x = -5; x <= 5; x++) {
            slab(world, x, 67, -5);
            slab(world, x, 67, 4);
        }
        for (int z = -4; z <= 3; z++) {
            put(world, -5, 66, z, LAMP);
            put(world, 5, 66, z, LAMP);
        }
        fill(world, -19, 71, -12, 19, 71, -6, RIB);
        fill(world, -3, 71, -12, 3, 71, -7, PATH);
        fill(world, -13, 72, -6, 13, 72, -6, GLASS);
        fill(world, -19, 68, -13, -19, 80, 8, WALL);
        fill(world, 19, 68, -13, 19, 80, 8, WALL);
        fill(world, -19, 80, -12, 19, 80, 8, FRAME);
        fill(world, -8, 80, -10, 8, 80, 6, GLASS);
        for (int z : new int[]{-10, -5, 0, 5}) {
            fill(world, -19, 79, z, 19, 79, z, RIB);
            for (int x : new int[]{-16, -8, 0, 8, 16}) {
                put(world, x, 79, z, LAMP);
            }
        }
        fill(world, -19, 68, 8, 19, 79, 8, WALL);
        fill(world, -9, 69, 8, 9, 76, 8, GLASS);
        fill(world, -13, 68, 8, -11, 71, 8, Material.AIR);
        fill(world, 11, 68, 8, 13, 71, 8, Material.AIR);
        fill(world, -6, 74, 4, 6, 77, 4, RIB);
        fill(world, -6, 77, 3, 6, 77, 3, COPPER);
        fill(world, -6, 78, 4, -6, 80, 4, RIB);
        fill(world, 6, 78, 4, 6, 80, 4, RIB);
        put(world, -6, 76, 3, LAMP);
        put(world, 6, 76, 3, LAMP);
        for (int side : new int[]{-1, 1}) {
            for (int x = 14; x <= 18; x++) {
                for (int step = 0; step < 7; step++) {
                    int z = -5 + step;
                    int y = 71 - (step + 1) / 2;
                    if (step % 2 == 0) {
                        slab(world, x * side, y, z);
                    } else {
                        put(world, x * side, y, z, PATH);
                    }
                    if (x == 14) {
                        put(world, x * side, y + 1, z, GLASS);
                    }
                }
            }
            sign(world, side * 5, 72, -8, BlockFace.NORTH,
                "EXCHANGE FLOOR", side < 0 ? "Stairs left" : "Stairs right", "Dispatch below");
            sign(world, side * 10, 68, 7, BlockFace.NORTH, "FREIGHT YARD",
                side < 0 ? "Depot A" : "Depot B", "Via open door");
            sign(world, side * 13, 68, -3, BlockFace.SOUTH, "ARSENAL EXIT",
                "Up the stairs", "and out");
        }
        emblem(world, -12);
    }

    private static void yard(World world) {
        fill(world, -20, 66, 9, 20, 67, 33, FRAME);
        fill(world, -18, 67, 9, 18, 67, 31, PATH);
        fill(world, -20, 68, 8, -20, 71, 33, RIB);
        fill(world, 20, 68, 8, 20, 71, 33, RIB);
        fill(world, -20, 68, 33, 20, 72, 33, RIB);
        fill(world, -19, 68, 20, 11, 73, 21, FRAME);
        fill(world, 18, 68, 20, 19, 73, 21, FRAME);
        fill(world, -18, 70, 19, 10, 70, 19, Material.RED_CONCRETE);
        fill(world, -18, 68, 21, 11, 68, 21, Material.RED_CONCRETE);
        fill(world, -3, 70, 19, 3, 70, 19, Material.AIR);
        setGate(world, true);
        fill(world, 12, 67, 10, 12, 67, 25, LINE);
        fill(world, 17, 67, 16, 17, 67, 26, LINE);
        fill(world, 0, 67, 25, 16, 67, 25, LINE);
        fill(world, 0, 67, 26, 0, 67, 29, LINE);
        fill(world, 12, 71, 20, 17, 71, 21, COPPER);
        fill(world, 12, 71, 20, 17, 71, 20, LAMP);
        fill(world, -5, 71, 28, 5, 71, 31, RIB);
        fill(world, -5, 68, 28, -5, 71, 28, COPPER);
        fill(world, 5, 68, 28, 5, 71, 28, COPPER);
        fill(world, -3, 73, 28, 3, 73, 28, FRAME);
        setArrivalLight(world, false);
        sign(world, -4, 68, 17, BlockFace.NORTH, "NORTH GATE", "Check bulletin", "Bypass to east");
        sign(world, 15, 68, 18, BlockFace.NORTH, "BYPASS", "Through lit arch", "Receiving beyond");
        sign(world, 2, 72, 28, BlockFace.NORTH, "ARRIVAL LIGHT", "Station bulletin", "lights on relief");
        for (int x : new int[]{-16, -8, 0, 8, 16}) {
            put(world, x, 67, 10, LAMP);
            put(world, x, 67, 30, LAMP);
        }
    }

    private static void sign(World world, int x, int y, int z, BlockFace facing, String... lines) {
        Block block = world.getBlockAt(x, y, z);
        block.setType(Material.CRIMSON_SIGN, false);
        Rotatable data = (Rotatable) block.getBlockData();
        data.setRotation(facing);
        block.setBlockData(data, false);
        Sign sign = (Sign) block.getState();
        var front = sign.getSide(Side.FRONT);
        front.setColor(DyeColor.WHITE);
        front.setGlowingText(true);
        for (int i = 0; i < lines.length; i++) {
            front.line(i, Component.text(lines[i]));
        }
        sign.setWaxed(true);
        sign.update(true, false);
    }

    private static void slab(World world, int x, int y, int z) {
        Block block = world.getBlockAt(x, y, z);
        block.setType(Material.SMOOTH_STONE_SLAB, false);
        Slab slab = (Slab) block.getBlockData();
        slab.setType(Slab.Type.BOTTOM);
        block.setBlockData(slab, false);
    }

    private static void fill(World world, int x1, int y1, int z1, int x2, int y2, int z2, Material material) {
        for (int x = x1; x <= x2; x++) {
            for (int y = y1; y <= y2; y++) {
                for (int z = z1; z <= z2; z++) {
                    put(world, x, y, z, material);
                }
            }
        }
    }

    private static void put(World world, int x, int y, int z, Material material) {
        Block block = world.getBlockAt(x, y, z);
        if (block.getType() != material) {
            block.setType(material, false);
        }
    }
}
