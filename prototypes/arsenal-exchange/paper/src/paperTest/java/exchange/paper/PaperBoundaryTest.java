package exchange.paper;

import exchange.core.Protocol;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;

/** Records the actual blocks touched by the live plugin's revision render path. */
public final class PaperBoundaryTest {
    private record Position(int x, int y, int z) {}

    public static void main(String[] args) {
        Map<Position, Material> blocks = new HashMap<>();
        World world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (proxy, method, values) -> {
                    if (method.getName().equals("getBlockAt") && values.length == 3) {
                        return block(blocks, new Position((int) values[0], (int) values[1], (int) values[2]));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });

        // The layout is built with its solid gate. The startup rendering must open it at 041.
        ArsenalLayout.setGate(world, true);
        verify(world, blocks, 41, Material.AIR, Material.SEA_LANTERN, Material.GRAY_STAINED_GLASS);
        verify(world, blocks, 42, Material.DEEPSLATE_TILES, Material.RED_CONCRETE, Material.GRAY_STAINED_GLASS);
        verify(world, blocks, 43, Material.DEEPSLATE_TILES, Material.RED_CONCRETE, Material.SEA_LANTERN);
        // A restart rebuilds the scene and reapplies the persisted 043 bulletin.
        ArsenalLayout.setArrivalLight(world, false);
        verify(world, blocks, 43, Material.DEEPSLATE_TILES, Material.RED_CONCRETE, Material.SEA_LANTERN);
        verifyCheckpoint(world, ArsenalLayout.Station.BYPASS, 15, 68, 20, false);
        verifyCheckpoint(world, ArsenalLayout.Station.BYPASS, 15, 68, 22, true);
        verifyCheckpoint(world, ArsenalLayout.Station.RECEIVE, 0, 68, 23, false);
        verifyCheckpoint(world, ArsenalLayout.Station.RECEIVE, 0, 68, 26, true);
        System.out.println("PASS Paper render boundary: 041 open, 042 closed, 043 closed and arrival lit on restore");
        System.out.println("PASS Paper route boundary: feet must cross the bypass and enter receiving");
    }

    private static void verifyCheckpoint(World world, ArsenalLayout.Station station, int x, int y, int z,
            boolean expected) {
        if (ArsenalPlugin.atRouteCheckpoint(station, new Location(world, x, y, z)) != expected) {
            throw new AssertionError("Unexpected checkpoint access for " + station + " at " + x + "," + y + "," + z);
        }
    }

    private static Block block(Map<Position, Material> blocks, Position position) {
        return (Block) Proxy.newProxyInstance(Block.class.getClassLoader(), new Class<?>[]{Block.class},
                (proxy, method, values) -> switch (method.getName()) {
                    case "getType" -> blocks.getOrDefault(position, Material.AIR);
                    case "setType" -> {
                        blocks.put(position, (Material) values[0]);
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static void verify(World world, Map<Position, Material> blocks, int revision,
            Material gate, Material gateIndicator, Material arrival) {
        ArsenalPlugin.applyBulletinBlocks(world, Protocol.revision(revision));
        for (int x = -3; x <= 3; x++) {
            for (int z = 20; z <= 21; z++) {
                expect(blocks, new Position(x, 68, z), gate, revision);
            }
            expect(blocks, new Position(x, 72, 19), gateIndicator, revision);
        }
        expect(blocks, new Position(0, 72, 28), arrival, revision);
        expect(blocks, new Position(15, 69, 20), Material.AIR, revision);
    }

    private static void expect(Map<Position, Material> blocks, Position position, Material material, int revision) {
        Material actual = blocks.getOrDefault(position, Material.AIR);
        if (actual != material) {
            throw new AssertionError("Revision " + revision + " at " + position + ": " + actual + " expected " + material);
        }
    }
}
