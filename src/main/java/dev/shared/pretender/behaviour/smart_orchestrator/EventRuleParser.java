package dev.shared.pretender.behaviour.smart_orchestrator;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Parses human-readable event window rules so users can add any current or future
 * DarkOrbit event profile directly in the GUI without editing Java code.
 *
 * Syntax (semicolon-separated, ordered by priority):
 *   profile@hours:minStart-minEnd
 * Examples:
 *   greed@9,11,16,19,20,22:0-11; mimesis@10-23:0-4
 *   new_event@14,18,21:0-15
 *   dse@*
 */
public final class EventRuleParser {

    private String cachedRaw = null;
    private List<EventWindowRule> cachedRules = Collections.emptyList();

    public List<EventWindowRule> parse(final String rawRules) {
        String normalized = rawRules == null ? "" : rawRules.trim();
        if (normalized.equals(this.cachedRaw)) {
            return this.cachedRules;
        }
        this.cachedRaw = normalized;
        if (normalized.isEmpty()) {
            this.cachedRules = Collections.emptyList();
            return this.cachedRules;
        }
        List<EventWindowRule> list = new ArrayList<>();
        for (String entry : normalized.split("[;\\r\\n]+")) {
            EventWindowRule rule = this.parseSingleRule(entry.trim());
            if (rule != null) {
                list.add(rule);
            }
        }
        this.cachedRules = Collections.unmodifiableList(list);
        return this.cachedRules;
    }

    private EventWindowRule parseSingleRule(final String entry) {
        if (entry.isEmpty() || !entry.contains("@")) {
            return null;
        }
        String[] parts = entry.split("@", 2);
        String profile = parts[0].trim();
        String schedule = parts[1].trim();
        if (profile.isEmpty() || schedule.isEmpty()) {
            return null;
        }
        if ("*".equals(schedule)) {
            return new EventWindowRule(profile, allHours(), 0, 59);
        }
        String[] timeParts = schedule.split(":", 2);
        Set<Integer> hours = this.parseHours(timeParts[0].trim());
        if (hours.isEmpty()) {
            return null;
        }
        int minStart = 0;
        int minEnd = 59;
        if (timeParts.length == 2) {
            int[] mins = this.parseMinuteRange(timeParts[1].trim());
            if (mins == null) {
                return null;
            }
            minStart = mins[0];
            minEnd = mins[1];
        }
        return new EventWindowRule(profile, hours, minStart, minEnd);
    }

    private Set<Integer> parseHours(final String spec) {
        if ("*".equals(spec)) {
            return allHours();
        }
        Set<Integer> hours = new HashSet<>();
        for (String token : spec.split(",")) {
            String t = token.trim();
            if (t.isEmpty()) {
                continue;
            }
            if (t.contains("-")) {
                this.addHourRange(t, hours);
            } else {
                Integer val = this.parseIntBounded(t, 0, 23);
                if (val != null) {
                    hours.add(val);
                }
            }
        }
        return hours;
    }

    private void addHourRange(final String rangeToken, final Set<Integer> out) {
        String[] bounds = rangeToken.split("-", 2);
        if (bounds.length < 2) {
            return;
        }
        Integer start = this.parseIntBounded(bounds[0].trim(), 0, 23);
        Integer end = this.parseIntBounded(bounds[1].trim(), 0, 23);
        if (start == null || end == null || start > end) {
            return;
        }
        for (int h = start; h <= end; h++) {
            out.add(h);
        }
    }

    private int[] parseMinuteRange(final String spec) {
        if (spec.isEmpty() || "*".equals(spec)) {
            return new int[]{0, 59};
        }
        if (spec.contains("-")) {
            String[] bounds = spec.split("-", 2);
            if (bounds.length < 2) {
                return null;
            }
            Integer start = this.parseIntBounded(bounds[0].trim(), 0, 59);
            Integer end = this.parseIntBounded(bounds[1].trim(), 0, 59);
            if (start == null || end == null || start > end) {
                return null;
            }
            return new int[]{start, end};
        }
        Integer exact = this.parseIntBounded(spec, 0, 59);
        return exact != null ? new int[]{exact, exact} : null;
    }

    private Integer parseIntBounded(final String text, final int min, final int max) {
        try {
            int val = Integer.parseInt(text);
            return (val >= min && val <= max) ? val : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Set<Integer> allHours() {
        Set<Integer> all = new HashSet<>(24);
        for (int h = 0; h < 24; h++) {
            all.add(h);
        }
        return all;
    }

    public static final class EventWindowRule {
        public final String profile;
        private final Set<Integer> hours;
        private final int minStart;
        private final int minEnd;

        public EventWindowRule(final String profile, final Set<Integer> hours, final int minStart, final int minEnd) {
            if (profile == null || profile.trim().isEmpty()) {
                throw new IllegalArgumentException("Profile name must not be empty");
            }
            if (hours == null || hours.isEmpty()) {
                throw new IllegalArgumentException("Hours set must not be empty");
            }
            if (minStart < 0 || minEnd > 59 || minStart > minEnd) {
                throw new IllegalArgumentException("Invalid minute range: " + minStart + "-" + minEnd);
            }
            this.profile = profile.trim();
            this.hours = Set.copyOf(hours);
            this.minStart = minStart;
            this.minEnd = minEnd;
        }

        public boolean matches(final LocalDateTime serverTime) {
            int h = serverTime.getHour();
            int m = serverTime.getMinute();
            return this.hours.contains(h) && m >= this.minStart && m <= this.minEnd;
        }
    }
}
