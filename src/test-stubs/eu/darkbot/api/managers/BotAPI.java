package eu.darkbot.api.managers;

import eu.darkbot.api.API;
import eu.darkbot.api.extensions.Module;
import eu.darkbot.api.extensions.TemporalModule;
import eu.darkbot.api.utils.Version;
import org.jetbrains.annotations.Nullable;

/**
 * Provides access bot management.
 */
public interface BotAPI extends API.Singleton {
    Version getVersion();
    double getTickTime();
    boolean isRunning();
    void setRunning(final boolean running);
    Module getModule();
    default Module getNonTemporalModule() {
        Module module = getModule();
        if (module instanceof TemporalModule) return ((TemporalModule) module).getBack();
        return module;
    }
    <M extends Module> M setModule(@Nullable M module);
    void handleRefresh();
}
