package com.paylite.merchantaccess.repository;

import com.paylite.merchantaccess.entity.Permission;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface PermissionRepository
        extends JpaRepository<Permission, UUID> {


    Optional<Permission> findByName(String name);


    boolean existsByName(String name);
}