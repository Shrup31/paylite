package com.paylite.merchantaccess.entity;

import com.paylite.merchantaccess.enums.RoleType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.Table;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "roles")
public class Role {

  @Id
  @Column(name = "id", nullable = false, updatable = false)
  private UUID id;

  @Enumerated(EnumType.STRING)
  @JdbcTypeCode(SqlTypes.VARCHAR)
  @Column(name = "name", nullable = false,
      unique = true, length = 30)
  private RoleType name;

  @ManyToMany(fetch = FetchType.LAZY)
  @JoinTable(
      name = "role_permissions",

      joinColumns = @JoinColumn(
          name = "role_id",
          referencedColumnName = "id"
      ),

      inverseJoinColumns = @JoinColumn(
          name = "permission_id",
          referencedColumnName = "id"
      )
  )
  private Set<Permission> permissions = new HashSet<>();


  // Required by JPA
  protected Role() {
  }

  // Getters

  public UUID getId() {
    return id;
  }

  public RoleType getName() {
    return name;
  }

  public Set<Permission> getPermissions() {
    return Collections.unmodifiableSet(permissions);
  }
}