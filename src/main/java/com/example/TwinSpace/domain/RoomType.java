package com.example.TwinSpace.domain;

public enum RoomType {
    LECTURE_HALL("Lecture hall"),
    CLASSROOM("Classroom"),
    COMPUTER_LAB("Computer lab"),
    SCIENCE_LAB("Science lab"),
    LIBRARY("Library"),
    OFFICE("Office"),
    SEMINAR_HALL("Seminar hall"),
    SERVER_ROOM("Server room"),
    LOBBY("Lobby"),
    UTILITY("Utility");

    public final String label;

    RoomType(String label) { this.label = label; }
}
