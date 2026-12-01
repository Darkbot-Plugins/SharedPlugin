package dev.shared.fix3dll.behaviour.orbital_sweeper;

import java.util.ArrayList;
import java.util.List;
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
import eu.darkbot.util.TimeUtils;
import eu.darkbot.util.Timer;

/**
 * Reports the Quantum Prisms and Xyralith received, as announced in the game log, e.g.
 * {@code "You received 21 Quantum Prism(s)."}.
 *
 * <p>The lines are localized: the game fills the template {@value #TEMPLATE_KEY} with the full
 * name of the item, so both are looked up in DarkBot's translations.
 *
 * <p>The translations are loaded a few seconds after the game; until then, lines are kept and
 * matched once they are. The lookup is retried {@link #MAX_RETRIES} times, a minute apart. If it
 * still fails, the kept lines are dropped and gains are not reported until the feature is loaded
 * again; the behavior then relies on its other checks. A change of the game language starts the
 * lookup over.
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
    private static final long RETRY_MS = TimeUtils.MINUTE;
    private static final int MAX_RETRIES = 3;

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
    private final Timer retry = Timer.get();
    /** Lines that arrived while the translations were not loaded yet. */
    private final List<Line> pending = new ArrayList<>();

    /** Empty until the translations have been found. */
    private Optional<LinePatterns> patterns = Optional.empty();
    private int retries;
    /** Whether lines are kept for later: only while the translations are not loaded at all. */
    private boolean keeping;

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
        if (!this.active.getAsBoolean()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (this.patterns.isPresent()) {
            this.match(this.patterns.get(), event.getMessage(), now);
        } else if (this.keeping) {
            this.pending.add(new Line(event.getMessage(), now));
        }
    }

    /**
     * Looks the translations up while they are missing; to be called on every tick.
     */
    void tick() {
        if (!this.active.getAsBoolean()) {
            return;
        }
        if (this.patterns.filter(found -> !found.language.equals(this.resources.getLanguage())).isPresent()) {
            this.reset();
        }
        if (this.patterns.isEmpty() && this.retries <= MAX_RETRIES && this.retry.isInactive()) {
            this.lookUp();
        }
    }

    private void lookUp() {
        Optional<Locale> current = Optional.ofNullable(this.resources.getLanguage());
        Optional<String> template = this.resources.findTranslation(TEMPLATE_KEY);
        Optional<String> prismName = this.resources.findTranslation(PRISM_NAME_KEY);
        Optional<String> xyralithName = this.resources.findTranslation(XYRALITH_NAME_KEY);
        if (current.isPresent() && template.filter(SweeperGainLog::isUsable).isPresent()
                && prismName.isPresent() && xyralithName.isPresent()) {
            this.log.accept("recognising resource gains as '" + prismName.get() + "' and '" + xyralithName.get() + "'"
                    + (this.pending.isEmpty() ? "" : " (" + this.pending.size() + " log lines kept while loading)"));
            this.use(new LinePatterns(
                    current.get(),
                    linePattern(template.get(), prismName.get()),
                    linePattern(template.get(), xyralithName.get())
            ));
        } else {
            this.failed(template.isEmpty());
        }
    }

    private void use(final LinePatterns found) {
        this.patterns = Optional.of(found);
        this.pending.forEach(line -> this.match(found, line.text, line.at));
        this.pending.clear();
    }

    /**
     * @param noTranslations whether the translations are not loaded at all, as opposed to
     *                       loaded without what is needed, which waiting does not change
     */
    private void failed(final boolean noTranslations) {
        this.retries++;
        if (this.retries <= MAX_RETRIES) {
            this.keeping = noTranslations;
            this.retry.activate(RETRY_MS);
            return;
        }
        this.keeping = false;
        this.pending.clear();
        this.log.accept(noTranslations
                ? "game translations were not loaded, resource gains are not tracked"
                : "item names or the gain message are missing from the game translations, resource gains are not tracked");
    }

    private void reset() {
        this.patterns = Optional.empty();
        this.retries = 0;
        this.keeping = false;
        this.retry.disarm();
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

    /** Patterns of the two gain lines, in the language they were built for. */
    private static final class LinePatterns {
        private final Locale language;
        private final Pattern prism;
        private final Pattern xyralith;

        private LinePatterns(final Locale language, final Pattern prism, final Pattern xyralith) {
            this.language = language;
            this.prism = prism;
            this.xyralith = xyralith;
        }
    }

    private static final class Line {
        private final String text;
        private final long at;

        private Line(final String text, final long at) {
            this.text = text;
            this.at = at;
        }
    }
}
