package dev.shared.deeme.task.voucher;

import java.time.LocalDate;

public final class Voucher {

    private final String code;
    private final LocalDate start;
    private final LocalDate end;

    public Voucher(String code, LocalDate start, LocalDate end) {
        this.code = code;
        this.start = start;
        this.end = end;
    }

    public String getCode() {
        return this.code;
    }

    public LocalDate getStart() {
        return this.start;
    }

    public LocalDate getEnd() {
        return this.end;
    }

    public boolean isValidOn(LocalDate date) {
        boolean started = this.start == null || !date.isBefore(this.start);
        boolean notExpired = this.end == null || !date.isAfter(this.end);
        return started && notExpired;
    }

    public boolean isExpiredOn(LocalDate date) {
        return this.end != null && date.isAfter(this.end);
    }
}
