package com.example.TwinSpace.domain;

/** The three kinds of TwinSpace user. Each role can do everything the roles below it can. */
public enum Role {
    VIEWER("Viewer", "View the dashboard and analytics"),
    OPERATOR("Operator", "Monitor conditions and respond to alerts"),
    ADMIN("Admin", "Manage the building, rooms, devices and users");

    public final String label;
    public final String description;

    Role(String label, String description) {
        this.label = label;
        this.description = description;
    }
}
