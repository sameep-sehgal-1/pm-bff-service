package com.pmbotservice.security;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.*;

@Entity
@Table(schema = "core", name = "users")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Account {
  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  @Column(name = "user_id")
  private UUID id;

  @Column(nullable = false, length = 150)
  private String username;

  @Column(name = "first_name", length = 100)
  private String firstName;

  @Column(name = "middle_name", length = 100)
  private String middleName;

  @Column(name = "last_name", length = 100)
  private String lastName;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(length = 254)
  private String email;

  @Column(nullable = false, length = 100)
  private String role;

  @JsonIgnore
  @Getter(AccessLevel.NONE)
  @Column(name = "password_hash", nullable = false, columnDefinition = "text")
  private String passwordHash;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "tenant_id", nullable = false)
  private Tenant tenant;

  @Column(nullable = false, length = 20)
  private String status;
}
