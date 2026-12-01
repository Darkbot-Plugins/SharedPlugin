package dev.shared.fix3dll.behaviour.orbital_sweeper.config;

import eu.darkbot.api.config.annotations.Configuration;
import eu.darkbot.api.config.annotations.Editor;
import eu.darkbot.api.config.annotations.Option;
import eu.darkbot.api.config.annotations.Readonly;

/**
 * User settings of the Orbital Sweeper Upgrader feature.
 *
 * <p>Field names are part of the saved configuration; renaming one resets that setting for
 * existing users. Labels and tooltips come from the {@code fix3dll.orbital_sweeper_upgrader.*}
 * keys of the language files.
 */
@Configuration("fix3dll.orbital_sweeper_upgrader")
public class OrbitalSweeperConfig {

    @Option("general.enabled")
    public boolean enabled = false;

    /** Skips running upgrades with Xyralith whenever the balance covers the price. */
    @Option("fix3dll.orbital_sweeper_upgrader.use_xyralith")
    public boolean useXyralith = false;

    /**
     * Placeholder for the read-only status row. It never holds a value; the row is rendered by
     * {@link SweeperStatusEditor} from live data, so nothing about it is saved.
     */
    @Option("fix3dll.orbital_sweeper_upgrader.status")
    @Readonly
    @Editor(SweeperStatusEditor.class)
    public String status = null;
}
