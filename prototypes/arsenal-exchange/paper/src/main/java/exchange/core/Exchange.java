package exchange.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

public final class Exchange implements AutoCloseable {
    private static final int FORMAT = 0x41585231;
    private static final Snapshot INITIAL = new Snapshot(41, Shipment.State.empty());

    private final Path statePath;
    private final FileChannel lockChannel;
    private final FileLock lock;
    private Snapshot snapshot;

    private record Snapshot(int revision, Shipment.State shipment) {}

    public record Poll(boolean current, boolean arrivalAnnounced, String issue) {}

    public static Exchange open(Path stateDirectory) throws IOException {
        return new Exchange(LocalFiles.createDirectory(stateDirectory).resolve("state.bin"));
    }

    private Exchange(Path statePath) throws IOException {
        this.statePath = statePath;
        lockChannel = FileChannel.open(statePath.resolveSibling("state.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            lock = lockChannel.tryLock();
            if (lock == null) {
                throw new IOException("Private delivery state is already in use");
            }
            snapshot = readState();
        } catch (IOException | RuntimeException error) {
            lockChannel.close();
            if (error instanceof OverlappingFileLockException) {
                throw new IOException("Private delivery state is already in use", error);
            }
            throw error;
        }
    }

    public Protocol.Bulletin bulletin() {
        return Protocol.revision(snapshot.revision());
    }

    public Shipment.State shipment() {
        return snapshot.shipment();
    }

    public boolean pending() {
        return shipment().completed() && snapshot.revision() == 42;
    }

    public void scriptedClosure() throws IOException {
        if (snapshot.revision() == 41) {
            commit(new Snapshot(42, shipment()));
        }
    }

    public void expire(long now) throws IOException {
        commit(new Snapshot(snapshot.revision(), shipment().expire(now)));
    }

    public Shipment.Outcome claim(UUID owner, Shipment.Depot depot, int quantity, long now) throws IOException {
        return apply(state -> Shipment.claim(state, owner, depot, quantity, now));
    }

    public Shipment.Outcome passBypass(UUID owner, long now) throws IOException {
        return apply(state -> Shipment.passBypass(state, owner, now));
    }

    public Shipment.Outcome unload(UUID owner, long now) throws IOException {
        return apply(state -> Shipment.unload(state, owner, now));
    }

    private Shipment.Outcome apply(Function<Shipment.State, Shipment.Result> action) throws IOException {
        if (snapshot.revision() != 42) {
            return Shipment.Outcome.UNAVAILABLE;
        }
        Shipment.Result result = action.apply(shipment());
        commit(new Snapshot(snapshot.revision(), result.state()));
        return result.outcome();
    }

    public Poll poll(Path spoolDirectory) {
        try {
            Path spool = LocalFiles.directory(spoolDirectory);
            Path stateDirectory = statePath.getParent();
            if (spool.startsWith(stateDirectory) || stateDirectory.startsWith(spool)) {
                throw new IOException("Exchange spool and local state must be separate directories");
            }
            for (Path part : spool) {
                if (part.toString().equalsIgnoreCase("handoff")) {
                    throw new IOException("The immutable handoff cannot be used as an exchange spool");
                }
            }
            if (pending()) {
                publishReport(spool.resolve("report.json"));
            }

            Protocol.Bulletin offered = Protocol.bulletin(LocalFiles.read(spool.resolve("bulletin.json")));
            if (offered.revision() < snapshot.revision()) {
                return new Poll(false, false, "Stale bulletin");
            }
            if (offered.revision() == snapshot.revision()) {
                return new Poll(true, false, null);
            }
            if (offered.revision() == 43) {
                if (!pending()) {
                    return new Poll(false, false, "Arrival requires a completed local shipment");
                }
                Protocol.validateReceipt(LocalFiles.read(spool.resolve("receipt.json")));
                commit(new Snapshot(43, shipment()));
                return new Poll(true, true, null);
            }
            commit(new Snapshot(offered.revision(), shipment()));
            return new Poll(true, false, null);
        } catch (NoSuchFileException missing) {
            return new Poll(false, false, "Exchange file or directory is missing");
        } catch (IOException invalid) {
            return new Poll(false, false, invalid.getMessage());
        }
    }

    private static void publishReport(Path report) throws IOException {
        try {
            Protocol.validateReport(LocalFiles.read(report));
        } catch (NoSuchFileException absent) {
            LocalFiles.replace(report, Protocol.REPORT_JSON.getBytes(StandardCharsets.UTF_8));
        }
    }

    private Snapshot readState() throws IOException {
        byte[] bytes;
        try {
            bytes = LocalFiles.read(statePath);
        } catch (NoSuchFileException absent) {
            return INITIAL;
        }
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (input.readInt() != FORMAT) {
                throw new IOException("Invalid private delivery state format");
            }
            int revision = input.readUnsignedByte();
            Protocol.revision(revision);
            Shipment.State shipment = new Shipment.State(readLot(input), readLot(input));
            if (input.read() != -1 || (revision == 43 && !shipment.completed())
                    || (revision == 41 && !Shipment.State.empty().equals(shipment))) {
                throw new IOException("Inconsistent private delivery state");
            }
            return new Snapshot(revision, shipment);
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new IOException("Invalid private delivery state", invalid);
        }
    }

    private static Shipment.Lot readLot(DataInputStream input) throws IOException {
        Shipment.Stage stage = Shipment.Stage.valueOf(input.readUTF());
        if (stage == Shipment.Stage.CLAIMED || stage == Shipment.Stage.BYPASS) {
            UUID owner = new UUID(input.readLong(), input.readLong());
            return new Shipment.Lot(stage, owner, input.readLong());
        }
        return new Shipment.Lot(stage, null, 0);
    }

    private void commit(Snapshot next) throws IOException {
        if (Objects.equals(snapshot, next)) {
            return;
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeInt(FORMAT);
            output.writeByte(next.revision());
            writeLot(output, next.shipment().west());
            writeLot(output, next.shipment().east());
        }
        LocalFiles.replace(statePath, bytes.toByteArray());
        snapshot = next;
    }

    private static void writeLot(DataOutputStream output, Shipment.Lot lot) throws IOException {
        output.writeUTF(lot.stage().name());
        if (lot.owner() != null) {
            output.writeLong(lot.owner().getMostSignificantBits());
            output.writeLong(lot.owner().getLeastSignificantBits());
            output.writeLong(lot.expiresAt());
        }
    }

    @Override
    public void close() throws IOException {
        try {
            lock.release();
        } finally {
            lockChannel.close();
        }
    }
}
