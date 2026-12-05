package dev.shared.fix3dll.behaviour.orbital_sweeper;

import java.util.Locale;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import eu.darkbot.api.PluginAPI;
import eu.darkbot.api.events.EventHandler;
import eu.darkbot.api.events.Listener;
import eu.darkbot.api.managers.GameLogAPI;
import eu.darkbot.api.managers.GameResourcesAPI;

/**
 * Reports the Quantum Prisms and Xyralith received, as announced in the game log, e.g.
 * {@code "You received 21 Quantum Prism(s)."}.
 *
 * <p>The lines are localized: the game fills the template {@value #TEMPLATE_KEY} with the full
 * name of the item, so both are looked up in DarkBot's translations.
 *
 * <p>DarkBot sets the game language only once the translations of that language are loaded, so
 * they are looked up once per language, as soon as it is known. If something is missing, gains
 * are not reported in that language and the behavior relies on its other checks. Lines that
 * arrive before the translations are loaded are not matched.
 *
 * <p>Log events arrive on the bot's main thread, the one that ticks the behavior. The class is
 * public because DarkBot calls {@link #onLogMessage} through reflection.
 */
public final class SweeperGainLog implements Listener {
    private static final String TEMPLATE_KEY = "log_msg_gather_ore_p";
    private static final String PRISM_NAME_KEY = "items_" + SweeperReader.PRISM_ID + "_fullname";
    private static final String XYRALITH_NAME_KEY = "items_" + SweeperReader.XYRALITH_ID + "_fullname";
    private static final String COUNT = "%COUNT%";
    private static final String TYPE = "%TYPE%";
    /** A number with the thousands separators of any language, e.g. {@code 1,280} or {@code 1.280}. */
    private static final String COUNT_GROUP = "(\\d[\\d.,]*)";

    /** Receives one kind of resource. */
    interface Gain {
        /**
         * @param amount number received
         * @param at     epoch milliseconds at which the line arrived
         */
        void received(int amount, long at);
    }

    private final GameResourcesAPI resources;
    private final BooleanSupplier active;
    private final Gain prisms;
    private final Gain xyralith;
    private final Consumer<String> log;

    /** Language the translations were last looked up in; {@code null} until it is known. */
    private Locale lookedUp;
    /** {@code null} until the translations have been found in the current language. */
    private LinePatterns patterns;

    /**
     * @param api      source of the translations
     * @param active   whether gains are wanted at all, i.e. the feature is enabled
     * @param prisms   receives the Quantum Prisms
     * @param xyralith receives the Xyralith
     * @param log      where a failed lookup is reported
     */
    SweeperGainLog(final PluginAPI api,
                   final BooleanSupplier active,
                   final Gain prisms,
                   final Gain xyralith,
                   final Consumer<String> log) {
        this.resources = api.requireAPI(GameResourcesAPI.class);
        this.active = active;
        this.prisms = prisms;
        this.xyralith = xyralith;
        this.log = log;
    }

    @EventHandler
    public void onLogMessage(final GameLogAPI.LogMessageEvent event) {
        if (this.patterns != null && this.active.getAsBoolean()) {
            this.match(this.patterns, event.getMessage(), System.currentTimeMillis());
        }
    }

    /**
     * Looks the translations up once the game language is known and again whenever it changes;
     * to be called on every tick.
     */
    void tick() {
        if (!this.active.getAsBoolean()) {
            return;
        }
        Locale language = this.resources.getLanguage();
        if (language != null && !language.equals(this.lookedUp)) {
            this.lookedUp = language;
            this.patterns = this.lookUp();
        }
    }

    /**
     * @return the patterns of the gain lines, or {@code null} if a translation is missing, which is logged
     */
    private LinePatterns lookUp() {
        Optional<String> template = this.resources.findTranslation(TEMPLATE_KEY).filter(SweeperGainLog::isUsable);
        Optional<String> prismName = this.resources.findTranslation(PRISM_NAME_KEY);
        Optional<String> xyralithName = this.resources.findTranslation(XYRALITH_NAME_KEY);
        if (template.isEmpty() || prismName.isEmpty() || xyralithName.isEmpty()) {
            this.log.accept("item names or the gain message are missing from the game translations, "
                    + "resource gains are not tracked");
            return null;
        }
        this.log.accept("recognising resource gains as '" + prismName.get() + "' and '" + xyralithName.get() + "'");
        return new LinePatterns(
                linePattern(template.get(), prismName.get()),
                linePattern(template.get(), xyralithName.get())
        );
    }

    private void match(final LinePatterns found, final String text, final long at) {
        Matcher prism = found.prism.matcher(text);
        if (prism.matches()) {
            this.report(this.prisms, prism.group(1), text, at);
            return;
        }
        Matcher xyralithMatch = found.xyralith.matcher(text);
        if (xyralithMatch.matches()) {
            this.report(this.xyralith, xyralithMatch.group(1), text, at);
        }
    }

    /**
     * Passes the gain on. A line whose amount cannot be read, which would take more digits than
     * an {@code int} holds, is logged and ignored; the next reading corrects the balance anyway.
     */
    private void report(final Gain gain, final String count, final String line, final long at) {
        int amount;
        try {
            amount = Integer.parseInt(count.replaceAll("\\D", ""));
        } catch (NumberFormatException e) {
            this.log.accept("could not read the amount in '" + line + "', line ignored");
            return;
        }
        gain.received(amount, at);
    }

    /**
     * @return {@code true} if the template has the placeholders the patterns are built from
     */
    private static boolean isUsable(final String template) {
        return template.contains(TYPE) && template.split(Pattern.quote(COUNT), -1).length == 2;
    }

    /**
     * @return a pattern for the whole line, with the amount as its only group
     */
    private static Pattern linePattern(final String template, final String name) {
        String[] parts = template.replace(TYPE, name).split(Pattern.quote(COUNT), -1);
        return Pattern.compile(Pattern.quote(parts[0]) + COUNT_GROUP + Pattern.quote(parts[1]));
    }

    /** Patterns of the two gain lines. */
    private static final class LinePatterns {
        private final Pattern prism;
        private final Pattern xyralith;

        private LinePatterns(final Pattern prism, final Pattern xyralith) {
            this.prism = prism;
            this.xyralith = xyralith;
        }
    }
}
