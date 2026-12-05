package dev.shared.fix3dll.utils;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;

import eu.darkbot.util.TimeUtils;

/**
 * Estimated points in time: formatted for status rows and logs, and chosen for the next check
 * after an event, the same way for every feature.
 */
public final class ScheduleTime {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private ScheduleTime() {
        // Utility class
    }

    /**
     * Formats a point in time in the local time zone, rounded up to the next full minute so that
     * the displayed time is never earlier than the actual one.
     * @param epochMs the point in time, in epoch milliseconds
     * @return {@code HH:mm} for today, {@code MM-dd HH:mm} for any other day
     */
    public static String roundedUp(final long epochMs) {
        ZoneId zone = ZoneId.systemDefault();
        ZonedDateTime time = Instant.ofEpochMilli(roundUpToMinute(epochMs)).atZone(zone);
        return (time.toLocalDate().equals(LocalDate.now(zone)) ? TIME : DATE_TIME).format(time);
    }

    /**
     * Picks a random second within the minute that starts when the event's time is rounded up,
     * so that a check never comes before the event and checks do not always fall on the same
     * second.
     * @param eventAt the time of the event, in epoch milliseconds
     * @return a point in time within the minute after the rounded-up event time
     */
    public static long randomInMinuteAfter(final long eventAt) {
        return roundUpToMinute(eventAt) + ThreadLocalRandom.current().nextLong(TimeUtils.MINUTE);
    }

    /**
     * @return the point in time rounded up to the next full minute; unchanged if it is one
     */
    private static long roundUpToMinute(final long epochMs) {
        return (epochMs + TimeUtils.MINUTE - 1) / TimeUtils.MINUTE * TimeUtils.MINUTE;
    }
}
