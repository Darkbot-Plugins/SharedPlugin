package dev.shared.fix3dll.behaviour.orbital_sweeper;

import eu.darkbot.api.managers.BotAPI;
import eu.darkbot.api.utils.Version;
import org.jetbrains.annotations.Nullable;

/**
 * Stub of {@link BotAPI} for unit tests; only {@link #isRunning()} is used by SweeperSchedule.
 */
final class BotAPIStub implements BotAPI {
    private boolean running = false;

    @Override
    public Version getVersion() {
        return null;
    }

    @Override
    public double getTickTime() {
        return 0;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public void setRunning(final boolean running) {
        this.running = running;
    }

    @Override
    public eu.darkbot.api.extensions.Module getModule() {
        return null;
    }

    @Override
    public eu.darkbot.api.extensions.Module getNonTemporalModule() {
        return null;
    }

    @Override
    public <M extends eu.darkbot.api.extensions.Module> M setModule(@Nullable final M module) {
        return module;
    }

    @Override
    public void handleRefresh() {
    }
}
