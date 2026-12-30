package com.fams.report;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

final class ReportWindow {
    private static final int FIRST_DATABASE_YEAR = 1000;
    private static final int LAST_DATABASE_YEAR = 9999;
    private static final int MAX_DAYS = 366;

    private ReportWindow() { }

    static boolean validWindow(LocalDate from, LocalDate toExclusive) {
        return from.getYear() >= FIRST_DATABASE_YEAR && toExclusive.getYear() <= LAST_DATABASE_YEAR
                && from.isBefore(toExclusive) && ChronoUnit.DAYS.between(from, toExclusive) <= MAX_DAYS;
    }
}
