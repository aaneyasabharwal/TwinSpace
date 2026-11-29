package com.example.TwinSpace.sim.model;

import static org.junit.jupiter.api.Assertions.*;

import com.example.TwinSpace.config.TimetableConfig;
import com.example.TwinSpace.domain.RoomType;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class OccupancyModelTest {

    private final OccupancyModel model = new OccupancyModel(TimetableConfig.defaults());
    /** 2026-03-04 is a Wednesday; 2026-03-07 a Saturday. */
    private static final LocalDate WEDNESDAY = LocalDate.of(2026, 3, 4), SATURDAY = LocalDate.of(2026, 3, 7);

    @ParameterizedTest
    @EnumSource(RoomType.class)
    void everyRoomTypeIsEmptyAtNightAndWithinBoundsByDay(RoomType type) {
        assertEquals(0, model.targetFraction(type, 3, WEDNESDAY.atTime(3, 0)));
        for (int h = 0; h < 24; h++) {
            double f = model.targetFraction(type, 3, WEDNESDAY.atTime(h, 20));
            assertTrue(f >= 0 && f <= 1, type + " at " + h + ":20 gave " + f);
        }
    }

    @Test
    void teachingRoomsAreEmptyOnWeekends() {
        for (long room = 1; room <= 20; room++) {
            for (int h = 8; h < 18; h++) {
                assertEquals(0, model.targetFraction(RoomType.CLASSROOM, room, SATURDAY.atTime(h, 15)));
                assertEquals(0, model.targetFraction(RoomType.COMPUTER_LAB, room, SATURDAY.atTime(h, 15)));
            }
        }
    }

    @Test
    void classroomsAreBookedForMostTeachingHoursOnWeekdays() {
        int booked = 0, slots = 0;
        for (long room = 1; room <= 30; room++) {
            for (int h : new int[]{9, 10, 11, 12, 14, 15, 16}) {
                slots++;
                if (model.targetFraction(RoomType.CLASSROOM, room, WEDNESDAY.atTime(h, 20)) > 0) booked++;
            }
        }
        double rate = booked / (double) slots;
        assertEquals(TimetableConfig.defaults().classroomBookingRate(), rate, 0.12, "booking rate should match the timetable");
    }

    @Test
    void noClassesOutsideTeachingPeriods() {
        assertEquals(0, model.targetFraction(RoomType.LECTURE_HALL, 2, WEDNESDAY.atTime(13, 30)), "lunch break");
        assertEquals(0, model.targetFraction(RoomType.LECTURE_HALL, 2, WEDNESDAY.atTime(18, 0)), "evening");
    }

    @Test
    void timetableIsDeterministic() {
        LocalDateTime t = WEDNESDAY.atTime(10, 20);
        for (RoomType type : RoomType.values()) {
            assertEquals(model.targetFraction(type, 7, t), new OccupancyModel(TimetableConfig.defaults()).targetFraction(type, 7, t));
        }
    }

    @Test
    void weekendsAreQuieterInCommonSpaces() {
        assertTrue(model.targetFraction(RoomType.LIBRARY, 1, SATURDAY.atTime(15, 0))
                < model.targetFraction(RoomType.LIBRARY, 1, WEDNESDAY.atTime(15, 0)));
    }

    @Test
    void periodParsing() {
        TimetableConfig.Period p = TimetableConfig.Period.parse("09:30-13:00");
        assertTrue(p.contains(9.5));
        assertFalse(p.contains(13));
        assertThrows(IllegalArgumentException.class, () -> TimetableConfig.Period.parse("nine to five"));
    }
}
