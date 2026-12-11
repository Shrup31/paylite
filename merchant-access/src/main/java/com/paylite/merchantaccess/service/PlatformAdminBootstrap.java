package com.paylite.merchantaccess.service;

import com.paylite.merchantaccess.dto.request.LoginRequest;
import com.paylite.merchantaccess.entity.User;
import com.paylite.merchantaccess.enums.RoleType;
import com.paylite.merchantaccess.repository.RoleRepository;
import com.paylite.merchantaccess.repository.UserRepository;
import com.paylite.merchantaccess.validation.PasswordPolicy;
import jakarta.validation.Validator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

@Component
@ConditionalOnProperty(prefix = "paylite.auth.bootstrap", name = "enabled", havingValue = "true")
public class PlatformAdminBootstrap implements ApplicationRunner {

    private final UserRepository users;
    private final RoleRepository roles;
    private final PasswordEncoder encoder;
    private final PasswordPolicy passwordPolicy;
    private final Validator validator;
    private final Clock clock;
    private final LoginRequest credentials;
    private final String fullName;

    public PlatformAdminBootstrap(UserRepository users, RoleRepository roles, PasswordEncoder encoder,
                                  PasswordPolicy passwordPolicy, Validator validator, Clock clock,
                                  @Value("${paylite.auth.bootstrap.email}") String email,
                                  @Value("${paylite.auth.bootstrap.password}") String password,
                                  @Value("${paylite.auth.bootstrap.full-name}") String fullName) {
        this.users = users;
        this.roles = roles;
        this.encoder = encoder;
        this.passwordPolicy = passwordPolicy;
        this.validator = validator;
        this.clock = clock;
        this.credentials = new LoginRequest(email, password);
        this.fullName = fullName.strip();
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!validator.validate(credentials).isEmpty() || fullName.isBlank() || fullName.length() > 150
                || fullName.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalStateException("Invalid platform bootstrap credentials or full name");
        }
        passwordPolicy.validate(credentials.password());

        var existing = users.findByEmail(credentials.email());
        if (existing.isPresent()) {
            User user = existing.get();
            if (user.getRole().getName() != RoleType.PLATFORM_ADMIN || user.getMerchant() != null || !user.isEnabled()) {
                throw new IllegalStateException("Platform bootstrap identity conflicts with an existing account");
            }
            return;
        }

        var role = roles.findByName(RoleType.PLATFORM_ADMIN)
                .orElseThrow(() -> new IllegalStateException("Platform bootstrap role is unavailable"));
        users.save(new User(null, role, credentials.email(), encoder.encode(credentials.password()),
                fullName, clock.instant()));
    }
}
