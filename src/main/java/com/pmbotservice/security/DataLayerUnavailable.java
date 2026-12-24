package com.pmbotservice.security;

public class DataLayerUnavailable extends RuntimeException {
  DataLayerUnavailable() {
    super("Authentication service unavailable");
  }
}
