package com.example.TwinSpace.config;

import java.util.List;

/**
 * A synthetic weekly timetable. It is NOT a real university timetable: periods and booking rates are
 * plausible values chosen for the demo.
 *
 * @param teachingPeriods     lecture / tutorial periods on weekdays, e.g. "09:00-13:00"
 * @param labPeriods          laboratory sessions on weekdays
 * @param classroomBookingRate share of teaching hours in which a classroom or lecture hall is booked
 * @param seminarBookingRate  share of hours in which the seminar hall is booked
 * @param labBookingRate      share of lab periods in which a lab is booked
 * @param meetingBookingRate  share of office hours in which a meeting room is booked
 * @param officeHours         staffed hours for offices and meeting rooms
 * @param weekendFactor       how busy common spaces are on weekends compared with weekdays
 */
public record TimetableConfig(
        List<String> teachingPeriods,
        List<String> labPeriods,
        double classroomBookingRate,
        double seminarBookingRate,
        double labBookingRate,
        double meetingBookingRate,
        String officeHours,
        double weekendFactor) {

    /** A time window within a day, in fractional hours. */
    public record Period(double start, double end) {
        public boolean contains(double hour) {
            return hour >= start && hour < end;
        }

        public static Period parse(String text) {
            String[] parts = text.split("-");
            if (parts.length != 2) throw new IllegalArgumentException("Period must look like 09:00-13:00: " + text);
            return new Period(hours(parts[0]), hours(parts[1]));
        }

        private static double hours(String hhmm) {
            String[] p = hhmm.trim().split(":");
            return Integer.parseInt(p[0]) + (p.length > 1 ? Integer.parseInt(p[1]) / 60.0 : 0);
        }
    }

    public List<Period> teaching() {
        return teachingPeriods.stream().map(Period::parse).toList();
    }

    public List<Period> labs() {
        return labPeriods.stream().map(Period::parse).toList();
    }

    public Period office() {
        return Period.parse(officeHours);
    }

    /** The timetable used when the configuration file does not provide one. */
    public static TimetableConfig defaults() {
        return new TimetableConfig(List.of("09:00-13:00", "14:00-17:00"), List.of("10:00-13:00", "14:00-17:30"),
                0.72, 0.3, 0.65, 0.4, "09:00-18:00", 0.4);
    }
}
