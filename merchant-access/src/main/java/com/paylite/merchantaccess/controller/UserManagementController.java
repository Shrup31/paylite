package com.paylite.merchantaccess.controller;

import com.paylite.merchantaccess.generated.api.MerchantUsersApi;
import com.paylite.merchantaccess.generated.dto.CreateUserRequest;
import com.paylite.merchantaccess.generated.dto.MerchantUserRole;
import com.paylite.merchantaccess.generated.dto.UpdateUserRequest;
import com.paylite.merchantaccess.generated.dto.UserPage;
import com.paylite.merchantaccess.generated.dto.UserView;
import com.paylite.merchantaccess.service.UserManagementService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.time.ZoneOffset;
import java.util.UUID;

@RestController
public class UserManagementController implements MerchantUsersApi {

    private final UserManagementService service;
    private final AuthenticatedRequest context;
    private final RequestValidator validator;

    public UserManagementController(UserManagementService service, AuthenticatedRequest context,
                                    RequestValidator validator) {
        this.service = service;
        this.context = context;
        this.validator = validator;
    }

    @Override
    public ResponseEntity<UserView> createUser(CreateUserRequest request, String xCorrelationId) {
        var input = new com.paylite.merchantaccess.dto.request.CreateUserRequest(
                request.getFullName(), request.getEmail(), request.getPassword(), request.getRole());
        var created = service.create(context.actor(), validator.validate(input));
        return ResponseEntity.status(HttpStatus.CREATED).body(view(created));
    }

    @Override
    public ResponseEntity<UserPage> listUsers(String xCorrelationId, Integer page, Integer size, String sort) {
        var result = service.list(context.actor(), context.pagination());
        var content = result.content().stream().map(UserManagementController::view).toList();
        return ResponseEntity.ok(new UserPage(content, result.page(), result.size(),
                result.totalElements(), result.totalPages(), result.first(), result.last()));
    }

    @Override
    public ResponseEntity<UserView> updateUser(UUID userId, UpdateUserRequest request, String xCorrelationId) {
        var input = new com.paylite.merchantaccess.dto.request.UpdateUserRequest();
        input.setFullName(request.getFullName());
        input.setEmail(request.getEmail());
        input.setRole(request.getRole());
        var updated = service.update(context.actor(), context.requireFullId("userId", userId), validator.validate(input));
        return ResponseEntity.ok(view(updated));
    }

    @Override
    public ResponseEntity<Void> disableUser(UUID userId, String xCorrelationId) {
        service.disable(context.actor(), context.requireFullId("userId", userId));
        return ResponseEntity.noContent().build();
    }

    private static UserView view(com.paylite.merchantaccess.dto.response.UserView user) {
        return new UserView(user.userId(), user.merchantId(), user.fullName(), user.email(),
                MerchantUserRole.valueOf(user.role().name()), user.enabled(),
                user.createdAt().atOffset(ZoneOffset.UTC), user.updatedAt().atOffset(ZoneOffset.UTC));
    }
}
