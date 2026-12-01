package dev.shared.fix3dll.utils;

import com.github.manolo8.darkbot.core.IDarkBotAPI;
import com.github.manolo8.darkbot.core.MemoryAPI;
import com.github.manolo8.darkbot.core.manager.GuiManager;
import com.github.manolo8.darkbot.core.objects.swf.FlashMap;

import eu.darkbot.api.PluginAPI;

/**
 * Finds objects of the game client's facade by name.
 *
 * <p>The game keeps its data holders (proxies) and screen controllers (mediators) in two separate
 * registries of its facade. DarkBot reads both but exposes only the entries it knows itself, so
 * anything else is looked up here. The registries are kept apart on purpose: the same name may
 * stand for a proxy and a mediator at once, e.g. {@code trinityTrials}.
 *
 * <p>Both lookups walk a registry of a few dozen entries; meant to be called once in a while, not
 * on every tick.
 */
public final class GameFacade {
    private static final int GUI_MANAGER_FACADE = 0x50;
    private static final int FACADE_PROXIES = 0x38;
    private static final int PROXIES_TABLE = 0x30;
    private static final int FACADE_MEDIATORS = 0x40;
    private static final int MEDIATORS_TABLE = 0x38;

    private final MemoryAPI memory;
    private final GuiManager guiManager;
    private final FlashMap<String, Long> proxies = FlashMap.of(String.class, Long.class);
    private final FlashMap<String, Long> mediators = FlashMap.of(String.class, Long.class);

    /**
     * @param api source of the game memory and DarkBot's window manager, which knows the facade
     */
    public GameFacade(final PluginAPI api) {
        this.memory = api.requireAPI(IDarkBotAPI.class);
        this.guiManager = api.requireInstance(GuiManager.class);
    }

    /**
     * @param name the name the proxy is registered under
     * @return the proxy's address, or zero if it is not registered
     */
    public long proxy(final String name) {
        return this.find(this.proxies, FACADE_PROXIES, PROXIES_TABLE, name);
    }

    /**
     * @param name the name the mediator is registered under
     * @return the mediator's address, or zero if it is not registered
     */
    public long mediator(final String name) {
        return this.find(this.mediators, FACADE_MEDIATORS, MEDIATORS_TABLE, name);
    }

    private long find(final FlashMap<String, Long> registry,
                      final int registryOffset,
                      final int tableOffset,
                      final String name) {
        long guiAddress = this.guiManager.getAddress();
        if (guiAddress == 0) {
            return 0;
        }
        registry.update(this.memory.readAtom(guiAddress, GUI_MANAGER_FACADE, registryOffset, tableOffset));
        Long found = registry.get(name);
        return found == null ? 0 : found;
    }
}
