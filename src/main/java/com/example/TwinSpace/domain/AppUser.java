package com.example.TwinSpace.domain;

import jakarta.persistence.*;

/** A person who can sign in to TwinSpace. Passwords are stored as BCrypt hashes only. */
@Entity
@Table(name = "app_users")
public class AppUser {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;
    @Column(unique = true, nullable = false)
    public String username;
    public String displayName;
    @Column(nullable = false)
    public String passwordHash;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    public Role role;
    public boolean enabled = true;

    protected AppUser() {}

    public AppUser(String username, String displayName, String passwordHash, Role role) {
        this.username = username;
        this.displayName = displayName;
        this.passwordHash = passwordHash;
        this.role = role;
    }
}
