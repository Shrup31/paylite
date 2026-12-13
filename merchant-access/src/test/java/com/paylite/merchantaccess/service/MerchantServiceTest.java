package com.paylite.merchantaccess.service;

import com.paylite.merchantaccess.dto.request.MerchantRegistrationRequest;

import com.paylite.merchantaccess.enums.ErrorCode;

import com.paylite.merchantaccess.exception.ApiException;

import com.paylite.merchantaccess.mapper.MerchantMapper;

import com.paylite.merchantaccess.repository.MerchantRepository;
import com.paylite.merchantaccess.repository.RoleRepository;
import com.paylite.merchantaccess.repository.UserRepository;

import com.paylite.merchantaccess.validation.PasswordPolicy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;

import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.context.ApplicationEventPublisher;

import org.springframework.http.HttpStatus;

import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Clock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import static org.mockito.ArgumentMatchers.any;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MerchantServiceTest {

    @Mock
    private MerchantRepository merchantRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private RoleRepository roleRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private AuditService auditService;

    @Mock
    private MerchantMapper merchantMapper;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Mock
    private Clock clock;


    @Spy
    private PasswordPolicy passwordPolicy =
            new PasswordPolicy();


    @InjectMocks
    private MerchantService merchantService;


    @Test
    void shouldRejectDuplicateMerchantEmail() {

        MerchantRegistrationRequest request =
                validRequest();


        when(
                merchantRepository.existsByEmail(
                        request.merchantEmail()
                )
        )
                .thenReturn(true);


        ApiException exception =
                assertThrows(

                        ApiException.class,

                        () -> merchantService.register(
                                request
                        )
                );


        assertEquals(

                HttpStatus.CONFLICT,

                exception.getStatus()
        );

        assertEquals(

                ErrorCode.MERCHANT_EMAIL_EXISTS,

                exception.getErrorCode()
        );


        verify(
                merchantRepository,
                never()
        )
                .saveAndFlush(any());


        verifyNoInteractions(

                userRepository,

                passwordEncoder,

                auditService,

                eventPublisher
        );
    }


    @Test
    void shouldRejectDuplicateUserEmail() {

        MerchantRegistrationRequest request =
                validRequest();


        when(
                merchantRepository.existsByEmail(
                        request.merchantEmail()
                )
        )
                .thenReturn(false);


        when(
                userRepository.existsByEmail(
                        request.adminEmail()
                )
        )
                .thenReturn(true);


        ApiException exception =
                assertThrows(

                        ApiException.class,

                        () -> merchantService.register(
                                request
                        )
                );


        assertEquals(

                ErrorCode.USER_EMAIL_EXISTS,

                exception.getErrorCode()
        );


        verify(
                merchantRepository,
                never()
        )
                .saveAndFlush(any());


        verifyNoInteractions(

                passwordEncoder,

                auditService,

                eventPublisher
        );
    }


    @Test
    void shouldRejectInvalidPasswordBeforeDatabaseOperations() {

        MerchantRegistrationRequest request =
                new MerchantRegistrationRequest(

                        "ABC Electronics",

                        "merchant@example.com",

                        "Test Admin",

                        "admin@example.com",

                        "abc123"
                );


        ApiException exception =
                assertThrows(

                        ApiException.class,

                        () -> merchantService.register(
                                request
                        )
                );


        assertEquals(

                HttpStatus.BAD_REQUEST,

                exception.getStatus()
        );

        assertEquals(

                ErrorCode.VALIDATION_ERROR,

                exception.getErrorCode()
        );


        verifyNoInteractions(

                merchantRepository,

                userRepository,

                roleRepository,

                passwordEncoder,

                auditService,

                eventPublisher
        );
    }


    private MerchantRegistrationRequest validRequest() {

        return new MerchantRegistrationRequest(

                "ABC Electronics",

                "merchant@example.com",

                "Test Administrator",

                "admin@example.com",

                "ExamplePassword123!"
        );
    }
}