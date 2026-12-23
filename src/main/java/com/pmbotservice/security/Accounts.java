package com.pmbotservice.security;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface Accounts extends Repository<Account, UUID> {
  @Query(
      """
      select a.id as userId, a.username as username, a.passwordHash as passwordHash,
             t.id as tenantId, t.name as tenantName
      from Account a join a.tenant t
      where lower(a.username) = lower(:username)
        and a.status = 'ACTIVE' and t.status = 'ACTIVE'
      """)
  List<Credentials> credentials(String username);

  interface Credentials {
    UUID getUserId();

    String getUsername();

    String getPasswordHash();

    UUID getTenantId();

    String getTenantName();
  }

  @Query(
      """
      select a.username as username, a.status as status, t.id as tenantId,
             t.status as tenantStatus
      from Account a join a.tenant t where a.id = :id
      """)
  Optional<Membership> membership(UUID id);

  interface Membership {
    String getUsername();

    String getStatus();

    UUID getTenantId();

    String getTenantStatus();
  }
}
