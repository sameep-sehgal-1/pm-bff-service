package com.pmbotservice.security;

import static org.assertj.core.api.Assertions.*;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class DataLayerConfigTest {
  @Test
  void requiresInternalCredentialAndPositiveDeadline() {
    assertThatThrownBy(
            () -> new DataLayerConfig.Settings("localhost", 50051, "", Duration.ofSeconds(1), 1024))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () -> new DataLayerConfig.Settings("localhost", 50051, "test", Duration.ZERO, 1024))
        .isInstanceOf(IllegalStateException.class);
  }
}
