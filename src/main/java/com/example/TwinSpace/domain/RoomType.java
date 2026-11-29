package com.example.TwinSpace.domain;

/**
 * Kinds of space in the building. Each type also carries the baseline environmental characteristics the
 * simulation uses, so physics code does not need a switch statement for every room type.
 */
public enum RoomType {
    LECTURE_HALL("Lecture hall", 0.55, 1.0, true),
    CLASSROOM("Classroom", 0.55, 1.0, true),
    COMPUTER_LAB("Computer lab", 0.45, 1.0, true),
    SCIENCE_LAB("Science lab", 0.55, 1.15, true),
    LIBRARY("Library", 0.6, 1.0, false),
    OFFICE("Faculty / office", 0.6, 1.0, false),
    SEMINAR_HALL("Seminar hall", 0.4, 1.0, true),
    SERVER_ROOM("Server room", 0.1, 1.0, false),
    LOBBY("Common space", 0.7, 1.2, false),
    UTILITY("Utility", 0.1, 1.3, false),
    MEETING_ROOM("Meeting room", 0.55, 0.9, false);

    public final String label;
    /** Share of outdoor daylight that reaches the room (windows); 0 = no windows. */
    public final double daylightFactor;
    /** Relative fresh-air exchange compared with a typical room (1 = typical). */
    public final double ventilationFactor;
    /** Spaces used for scheduled teaching (lectures, tutorials, lab sessions). */
    public final boolean teaching;

    RoomType(String label, double daylightFactor, double ventilationFactor, boolean teaching) {
        this.label = label;
        this.daylightFactor = daylightFactor;
        this.ventilationFactor = ventilationFactor;
        this.teaching = teaching;
    }
}
