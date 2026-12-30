package dev.shared.fix3dll.behaviour.orbital_sweeper;

import eu.darkbot.util.TimeUtils;

/**
 * Asserts the affordability logic of one {@link SweeperSnapshot} message, including the gains
 * received since the message was read.
 */
final class SweeperSnapshotAffordabilityTest {

    private static SweeperSnapshot idle(final int level, final int owned, final int price) {
        return new SweeperSnapshot(
                1L, 0L, false, false, owned, price, level, 0);
    }

    private static SweeperSnapshot building(final int level, final int owned, final int price) {
        return new SweeperSnapshot(
                2L, 0L, true, false, owned, price, level, 30);
    }

    public static void main(final String[] args) {
        int failures = 0;

        // Idle module without enough prisms: not affordable with nothing received.
        failures += check("idle not affordable", !idle(4, 3, 5).isAffordableWith(0));
        // Idle module with enough prisms: affordable with nothing received.
        failures += check("idle affordable", idle(4, 5, 5).isAffordableWith(0));
        // Idle module where received gains cover the price.
        failures += check("idle affordable with received", idle(4, 3, 5).isAffordableWith(3));
        // Idle module where received gains almost but do not cover the price.
        failures += check("idle received not enough", !idle(4, 3, 5).isAffordableWith(1));
        // Exact match is affordable.
        failures += check("idle exact match", idle(4, 5, 5).isAffordableWith(0));
        // Zero price is affordable even with nothing owned.
        failures += check("idle zero price", idle(4, 0, 0).isAffordableWith(0));

        // Building module without enough xyralith: not affordable with nothing received.
        failures += check("building not affordable", !building(4, 2, 4).isAffordableWith(0));
        // Building module where received xyralith covers the skip price.
        failures += check("building affordable with received", building(4, 2, 4).isAffordableWith(2));
        // Exact match is affordable while building.
        failures += check("building exact match", building(4, 4, 4).isAffordableWith(0));

        // awaitsUpgrade reflects idle + not max.
        failures += check("awaitsUpgrade idle not max", idle(4, 5, 5).awaitsUpgrade());
        failures += check("awaitsUpgrade building", !building(4, 5, 5).awaitsUpgrade());
        failures += check("awaitsUpgrade idle max", !new SweeperSnapshot(3L, 0L, false, true, 9, 0, 9, 0).awaitsUpgrade());

        // owned() reports the right currency for each state.
        failures += check("owned idle", idle(4, 7, 5).owned() == 7);
        failures += check("owned building", building(4, 7, 5).owned() == 7);

        if (failures == 0) {
            System.out.println("SweeperSnapshotAffordabilityTest: OK");
        } else {
            System.out.println("SweeperSnapshotAffordabilityTest: " + failures + " FAILURE(S)");
            System.exit(1);
        }
    }

    private static int check(final String name, final boolean ok) {
        if (!ok) {
            System.out.println("FAILED: " + name);
            return 1;
        }
        return 0;
    }
}
