package com.paylite.merchantaccess.repository;

import com.paylite.merchantaccess.entity.Role;
import com.paylite.merchantaccess.enums.RoleType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface RoleRepository
        extends JpaRepository<Role, UUID> {


    Optional<Role> findByName(RoleType name);


    @Query("""
            SELECT DISTINCT r
            FROM Role r
            LEFT JOIN FETCH r.permissions
            WHERE r.name = :name
            """)
    Optional<Role> findByNameWithPermissions(
            @Param("name") RoleType name
    );
}