package com.pmbotservice.security;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.*;
import lombok.Getter;

@Entity
@Table(schema = "core", name = "tenants")
@Getter
public class Tenant {
  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  @Column(name = "tenant_id")
  private UUID id;

  @Column(name = "tenant_name", nullable = false, length = 200)
  private String name;

  @Column(name = "tenant_code", nullable = false, unique = true, length = 50)
  private String code;

  @Column(nullable = false, length = 20)
  private String status;

  @Column(name = "created_at", updatable = false)
  private Instant createdAt = Instant.now();

  @OneToMany(mappedBy = "tenant", fetch = FetchType.LAZY)
  private List<Account> users = new ArrayList<>();
}
