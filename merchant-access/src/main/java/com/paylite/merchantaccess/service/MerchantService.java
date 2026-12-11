package com.paylite.merchantaccess.service;

import com.paylite.merchantaccess.dto.request.MerchantRegistrationRequest;
import com.paylite.merchantaccess.dto.response.MerchantRegistrationResponse;

import com.paylite.merchantaccess.entity.Merchant;
import com.paylite.merchantaccess.entity.Role;
import com.paylite.merchantaccess.entity.User;

import com.paylite.merchantaccess.enums.AuditEventType;
import com.paylite.merchantaccess.enums.AuditOutcome;
import com.paylite.merchantaccess.enums.ErrorCode;
import com.paylite.merchantaccess.enums.RoleType;

import com.paylite.merchantaccess.event.MerchantRegisteredEvent;

import com.paylite.merchantaccess.exception.ApiException;

import com.paylite.merchantaccess.mapper.MerchantMapper;

import com.paylite.merchantaccess.repository.MerchantRepository;
import com.paylite.merchantaccess.repository.RoleRepository;
import com.paylite.merchantaccess.repository.UserRepository;

import com.paylite.merchantaccess.validation.PasswordPolicy;

import org.springframework.context.ApplicationEventPublisher;

import org.springframework.dao.DataIntegrityViolationException;

import org.springframework.http.HttpStatus;

import org.springframework.security.crypto.password.PasswordEncoder;

import org.springframework.stereotype.Service;

import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;

import java.time.Clock;
import java.time.Instant;

import java.util.Locale;

@Service
public class MerchantService {

    private final MerchantRepository merchantRepository;

    private final UserRepository userRepository;

    private final RoleRepository roleRepository;

    private final PasswordEncoder passwordEncoder;

    private final PasswordPolicy passwordPolicy;

    private final AuditService auditService;

    private final MerchantMapper merchantMapper;

    private final ApplicationEventPublisher eventPublisher;

    private final Clock clock;


    public MerchantService(

            MerchantRepository merchantRepository,

            UserRepository userRepository,

            RoleRepository roleRepository,

            PasswordEncoder passwordEncoder,

            PasswordPolicy passwordPolicy,

            AuditService auditService,

            MerchantMapper merchantMapper,

            ApplicationEventPublisher eventPublisher,

            Clock clock

    ) {

        this.merchantRepository = merchantRepository;

        this.userRepository = userRepository;

        this.roleRepository = roleRepository;

        this.passwordEncoder = passwordEncoder;

        this.passwordPolicy = passwordPolicy;

        this.auditService = auditService;

        this.merchantMapper = merchantMapper;

        this.eventPublisher = eventPublisher;

        this.clock = clock;
    }


    @Transactional
    public MerchantRegistrationResponse register(
            MerchantRegistrationRequest request
    ) {

        // STEP 1: Validate password

        passwordPolicy.validate(
                request.password()
        );


        // STEP 2: Check duplicate merchant email

        if (merchantRepository.existsByEmail(
                request.merchantEmail()
        )) {

            throw merchantEmailExists();
        }


        // STEP 3: Check duplicate user email

        if (userRepository.existsByEmail(
                request.adminEmail()
        )) {

            throw userEmailExists();
        }


        // STEP 4: Retrieve the predefined admin role

        Role adminRole = roleRepository

                .findByName(
                        RoleType.MERCHANT_ADMIN
                )

                .orElseThrow(() ->

                        new ApiException(

                                HttpStatus.INTERNAL_SERVER_ERROR,

                                ErrorCode.INTERNAL_SERVER_ERROR,

                                "Required merchant role is unavailable"
                        )
                );


        // STEP 5: Hash the password

        String passwordHash =
                passwordEncoder.encode(
                        request.password()
                );


        // STEP 6: Obtain current UTC timestamp

        Instant now = clock.instant();


        // STEP 7: Create merchant with PENDING status

        Merchant merchant = new Merchant(

                request.merchantName(),

                request.merchantEmail(),

                now
        );


        // STEP 8: Save merchant

        Merchant savedMerchant;

        try {

            savedMerchant =
                    merchantRepository.saveAndFlush(
                            merchant
                    );

        } catch (DataIntegrityViolationException exception) {

            if (isUniqueConstraintViolation(
                    exception,
                    "uq_merchants_email"
            )) {

                throw merchantEmailExists();
            }

            throw exception;
        }


        // STEP 9: Create the first merchant administrator

        User admin = new User(

                savedMerchant,

                adminRole,

                request.adminEmail(),

                passwordHash,

                request.adminName(),

                now
        );


        // STEP 10: Save administrator

        User savedAdmin;

        try {

            savedAdmin =
                    userRepository.saveAndFlush(
                            admin
                    );

        } catch (DataIntegrityViolationException exception) {

            if (isUniqueConstraintViolation(
                    exception,
                    "uq_users_email"
            )) {

                throw userEmailExists();
            }

            throw exception;
        }


        // STEP 11: Record audit event

        auditService.record(

                AuditEventType.MERCHANT_REGISTERED,

                AuditOutcome.SUCCESS,

                savedAdmin.getId(),

                savedMerchant.getId(),

                "MERCHANT",

                savedMerchant.getId(),

                "Merchant registered with PENDING status"
        );


        // STEP 12: Publish welcome email event
        // Email listener executes after commit.

        eventPublisher.publishEvent(

                new MerchantRegisteredEvent(

                        savedMerchant.getId(),

                        savedAdmin.getEmail()
                )
        );


        // STEP 13: Convert entities to response DTO

        return merchantMapper.toRegistrationResponse(

                savedMerchant,

                savedAdmin
        );
    }


    private ApiException merchantEmailExists() {

        return new ApiException(

                HttpStatus.CONFLICT,

                ErrorCode.MERCHANT_EMAIL_EXISTS,

                "Merchant email already exists"
        );
    }


    private ApiException userEmailExists() {

        return new ApiException(

                HttpStatus.CONFLICT,

                ErrorCode.USER_EMAIL_EXISTS,

                "User email already exists"
        );
    }


    // Handles concurrent duplicate registration attempts.
    // H2 uses SQL state 23505 for unique constraint violations.

    private boolean isUniqueConstraintViolation(

            Throwable exception,

            String constraintName

    ) {

        Throwable current = exception;

        while (current != null) {

            if (current instanceof SQLException sqlException) {

                String message =
                        sqlException.getMessage();

                if ("23505".equals(
                        sqlException.getSQLState()
                )

                        && message != null

                        && message.toLowerCase(Locale.ROOT)
                        .contains(
                                constraintName.toLowerCase(
                                        Locale.ROOT
                                )
                        )) {

                    return true;
                }
            }

            current = current.getCause();
        }

        return false;
    }
}