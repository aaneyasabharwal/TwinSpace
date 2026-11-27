package com.example.TwinSpace.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AppUserRepository extends JpaRepository<AppUser, Long> {
    Optional<AppUser> findByUsernameIgnoreCase(String username);

    List<AppUser> findAllByOrderByRoleDescUsernameAsc();

    long countByRoleAndEnabledTrue(Role role);
}
