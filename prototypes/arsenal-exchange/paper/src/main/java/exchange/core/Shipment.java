package exchange.core;

import java.util.Objects;
import java.util.UUID;

/**
 * Local ledger for the North Gate shipment. The adapter verifies revision and physical station
 * before calling an action, then commits the returned state before acknowledging it.
 */
public final class Shipment {
    public static final int WEST_QUANTITY = 3;
    public static final int EAST_QUANTITY = 5;
    public static final int TOTAL_QUANTITY = WEST_QUANTITY + EAST_QUANTITY;
    public static final long LEASE_MILLIS = 180_000L;

    private Shipment() {
    }

    public enum Depot {
        WEST, EAST
    }

    public enum Stage {
        AVAILABLE, CLAIMED, BYPASS, DELIVERED
    }

    public enum Outcome {
        CLAIMED,
        BYPASS_RECORDED,
        UNLOADED,
        COMPLETED,
        INVALID_QUANTITY,
        ALREADY_CLAIMED,
        UNAVAILABLE,
        NO_CLAIM,
        BYPASS_REQUIRED,
        ALREADY_PASSED
    }

    public record Lot(Stage stage, UUID owner, long expiresAt) {
        public Lot {
            Objects.requireNonNull(stage, "stage");
            if (stage == Stage.CLAIMED || stage == Stage.BYPASS) {
                Objects.requireNonNull(owner, "owner");
                if (expiresAt <= 0) {
                    throw new IllegalArgumentException("Active lots require a positive lease deadline");
                }
            } else if (owner != null || expiresAt != 0) {
                throw new IllegalArgumentException("Inactive lots cannot hold leases");
            }
        }

        private boolean ownedBy(UUID player) {
            return player.equals(owner);
        }

        private Lot expire(long now) {
            return owner != null && now >= expiresAt ? AVAILABLE : this;
        }
    }

    private static final Lot AVAILABLE = new Lot(Stage.AVAILABLE, null, 0);
    private static final Lot DELIVERED = new Lot(Stage.DELIVERED, null, 0);

    public record State(Lot west, Lot east) {
        public State {
            Objects.requireNonNull(west, "west");
            Objects.requireNonNull(east, "east");
            if (west.owner() != null && west.owner().equals(east.owner()) && !west.equals(east)) {
                throw new IllegalArgumentException("A solo claim moves both lots together");
            }
        }

        public static State empty() {
            return new State(AVAILABLE, AVAILABLE);
        }

        public int deliveredQuantity() {
            return (west.stage() == Stage.DELIVERED ? WEST_QUANTITY : 0)
                    + (east.stage() == Stage.DELIVERED ? EAST_QUANTITY : 0);
        }

        public boolean completed() {
            return deliveredQuantity() == TOTAL_QUANTITY;
        }

        public int activeQuantity(UUID owner) {
            Objects.requireNonNull(owner, "owner");
            return (west.ownedBy(owner) ? WEST_QUANTITY : 0)
                    + (east.ownedBy(owner) ? EAST_QUANTITY : 0);
        }

        /** Expired freight returns to its depot. Recorded unloads are permanent. */
        public State expire(long now) {
            if (now < 0) {
                throw new IllegalArgumentException("Time must be a nonnegative epoch millisecond");
            }
            Lot currentWest = west.expire(now);
            Lot currentEast = east.expire(now);
            return currentWest == west && currentEast == east
                    ? this : new State(currentWest, currentEast);
        }

        private Lot ownedLot(UUID owner) {
            return west.ownedBy(owner) ? west : east.ownedBy(owner) ? east : null;
        }

        private State replaceOwned(UUID owner, Lot replacement) {
            return new State(west.ownedBy(owner) ? replacement : west,
                    east.ownedBy(owner) ? replacement : east);
        }
    }

    /** The state can change through lease expiry even when the requested action is rejected. */
    public record Result(State state, Outcome outcome) {
    }

    /** Each depot issues its own lot. The west depot can also dispatch both lots as one load. */
    public static Result claim(State state, UUID owner, Depot depot, int quantity, long now) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(depot, "depot");
        State current = state.expire(now);
        boolean west = depot == Depot.WEST;
        boolean solo = west && quantity == TOTAL_QUANTITY;
        if (!solo && quantity != (west ? WEST_QUANTITY : EAST_QUANTITY)) {
            return new Result(current, Outcome.INVALID_QUANTITY);
        }
        if (current.ownedLot(owner) != null) {
            return new Result(current, Outcome.ALREADY_CLAIMED);
        }
        Lot requested = west ? current.west() : current.east();
        if (requested.stage() != Stage.AVAILABLE
                || (solo && current.east().stage() != Stage.AVAILABLE)) {
            return new Result(current, Outcome.UNAVAILABLE);
        }
        Lot claim = new Lot(Stage.CLAIMED, owner, Math.addExact(now, LEASE_MILLIS));
        State next = new State(west ? claim : current.west(),
                solo || !west ? claim : current.east());
        return new Result(next, Outcome.CLAIMED);
    }

    public static Result passBypass(State state, UUID owner, long now) {
        Objects.requireNonNull(owner, "owner");
        State current = state.expire(now);
        Lot claim = current.ownedLot(owner);
        if (claim == null) {
            return new Result(current, Outcome.NO_CLAIM);
        }
        if (claim.stage() == Stage.BYPASS) {
            return new Result(current, Outcome.ALREADY_PASSED);
        }
        Lot routed = new Lot(Stage.BYPASS, owner, claim.expiresAt());
        return new Result(current.replaceOwned(owner, routed), Outcome.BYPASS_RECORDED);
    }

    public static Result unload(State state, UUID owner, long now) {
        Objects.requireNonNull(owner, "owner");
        State current = state.expire(now);
        Lot claim = current.ownedLot(owner);
        if (claim == null) {
            return new Result(current, Outcome.NO_CLAIM);
        }
        if (claim.stage() != Stage.BYPASS) {
            return new Result(current, Outcome.BYPASS_REQUIRED);
        }
        State next = current.replaceOwned(owner, DELIVERED);
        return new Result(next, next.completed() ? Outcome.COMPLETED : Outcome.UNLOADED);
    }
}
