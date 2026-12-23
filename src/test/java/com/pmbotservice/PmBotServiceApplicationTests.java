package com.pmbotservice;

import static org.assertj.core.api.Assertions.assertThat;

import com.pmbotservice.security.Account;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
class PmBotServiceApplicationTests extends TestDatabase {

  @Test
  @Transactional
  void readsExistingAccountWithDefaults(@Autowired JdbcTemplate jdbc, @Autowired EntityManager em) {
    UUID id = UUID.randomUUID();
    String hash = new BCryptPasswordEncoder(10).encode(UUID.randomUUID().toString());
    jdbc.update(
        "insert into core.users (user_id,tenant_id,username,password_hash) values (?,?,?,?)",
        id,
        UUID.fromString(TENANT),
        "Test_" + id,
        hash);
    Account user = em.find(Account.class, id);
    assertThat(user.getUsername()).isEqualTo("Test_" + id);
    assertThat(user.getRole()).isEqualTo("ADMIN");
    assertThat(user.getStatus()).isEqualTo("ACTIVE");
    assertThat(user.getEmail()).isNull();
    assertThat(user.getTenant().getName()).isEqualTo("Test bank");
  }
}
