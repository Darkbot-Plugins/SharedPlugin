package dev.shared.fix3dll.behaviour.orbital_sweeper;

/**
 * Asserts that {@link SweeperSchedule#canAfford()} accounts for the resources received since the
 * last module reading.
 */
final class SweeperScheduleAffordabilityTest {

    private static SweeperSnapshot idle(final int level, final int owned, final int price) {
        return new SweeperSnapshot(1L, 0L, false, false, owned, price, level, 0);
    }

    public static void main(final String[] args) {
        int failures = 0;

        // No known module state: nothing can be afforded.
        SweeperSchedule schedule = new SweeperSchedule(new BotAPIStub());
        failures += check("no state", !schedule.canAfford());

        // State says idle with not enough prisms.
        schedule.planAfter(idle(4, 3, 5));
        failures += check("idle not affordable before gain", !schedule.canAfford());

        // After enough prisms are received, it becomes affordable.
        schedule.addPrisms(2, System.currentTimeMillis());
        failures += check("idle affordable after gain", schedule.canAfford());

        // A fresh state replaces the received counter; not affordable again until more arrives.
        schedule.planAfter(idle(4, 1, 5));
        failures += check("new state not affordable", !schedule.canAfford());

        if (failures == 0) {
            System.out.println("SweeperScheduleAffordabilityTest: OK");
        } else {
            System.out.println("SweeperScheduleAffordabilityTest: " + failures + " FAILURE(S)");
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
