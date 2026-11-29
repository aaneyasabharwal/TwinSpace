package com.example.TwinSpace.sim.model;

import static com.example.TwinSpace.sim.model.SimMath.bell;
import static com.example.TwinSpace.sim.model.SimMath.hash;

import com.example.TwinSpace.config.TimetableConfig;
import com.example.TwinSpace.config.TimetableConfig.Period;
import com.example.TwinSpace.domain.RoomType;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Synthetic occupancy: how full a room is expected to be at a given time, as a fraction of its capacity.
 *
 * Bookings come from a deterministic hash of (room, day, hour), so the same room always has the same
 * "timetable" on the same date. That makes the history reproducible and lets forecasts look ahead.
 */
public final class OccupancyModel {

    private final TimetableConfig timetable;
    private final List<Period> teaching;
    private final List<Period> labs;
    private final Period office;

    public OccupancyModel(TimetableConfig timetable) {
        this.timetable = timetable;
        this.teaching = timetable.teaching();
        this.labs = timetable.labs();
        this.office = timetable.office();
    }

    public static boolean isWeekend(LocalDateTime t) {
        return t.getDayOfWeek() == DayOfWeek.SATURDAY || t.getDayOfWeek() == DayOfWeek.SUNDAY;
    }

    /** Expected share of capacity (0..1) present in a room of this type at time {@code t}. */
    public double targetFraction(RoomType type, long roomId, LocalDateTime t) {
        double h = t.getHour() + t.getMinute() / 60.0;
        boolean weekend = isWeekend(t);
        long slotSeed = roomId * 7919L + t.toLocalDate().toEpochDay() * 131L + t.getHour();
        double booked = hash(slotSeed);
        // The last ten minutes of each hour are the changeover between classes.
        boolean changeover = t.getMinute() >= 50;
        return switch (type) {
            case LECTURE_HALL, CLASSROOM, SEMINAR_HALL -> {
                double rate = type == RoomType.SEMINAR_HALL ? timetable.seminarBookingRate() : timetable.classroomBookingRate();
                if (weekend || !inAny(teaching, h) || booked > rate) yield 0;
                yield (changeover ? 0.08 : 1) * (0.55 + 0.4 * hash(slotSeed + 1));
            }
            case COMPUTER_LAB, SCIENCE_LAB -> {
                if (weekend || !inAny(labs, h) || booked > timetable.labBookingRate()) yield 0;
                yield (changeover ? 0.25 : 1) * (0.6 + 0.35 * hash(slotSeed + 2));
            }
            case MEETING_ROOM -> {
                if (weekend || !office.contains(h) || booked > timetable.meetingBookingRate()) yield 0;
                yield 0.5 + 0.4 * hash(slotSeed + 3);
            }
            case LIBRARY -> (h >= 8 && h < 20) ? (0.15 + 0.5 * bell(h, 15, 3)) * (weekend ? timetable.weekendFactor() : 1) : 0;
            case OFFICE -> {
                if (weekend) yield h >= 10 && h < 13 ? 0.1 : 0;
                if (!office.contains(h)) yield 0;
                yield h >= 13 && h < 14 ? 0.3 : 0.75;
            }
            case LOBBY -> (h >= 7.5 && h < 20)
                    ? (0.08 + 0.55 * bell(h, 9, 0.4) + 0.5 * bell(h, 13.3, 0.5) + 0.45 * bell(h, 17, 0.4))
                    * (weekend ? timetable.weekendFactor() : 1) : 0;
            case UTILITY -> (h >= 8 && h < 18) ? (0.2 + 0.2 * booked) * (weekend ? timetable.weekendFactor() : 1) : 0;
            case SERVER_ROOM -> (!weekend && h >= 10 && h < 17 && booked < 0.15) ? 0.5 : 0;
        };
    }

    private static boolean inAny(List<Period> periods, double h) {
        for (Period p : periods) if (p.contains(h)) return true;
        return false;
    }
}
