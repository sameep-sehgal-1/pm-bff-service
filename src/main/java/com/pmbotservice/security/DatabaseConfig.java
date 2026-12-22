package com.pmbotservice.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class DatabaseConfig {
  @Bean
  static org.springframework.beans.factory.config.BeanFactoryPostProcessor
      validateBeforeHibernate() {
    return factory -> {
      var definition = factory.getBeanDefinition("entityManagerFactory");
      String[] dependencies = definition.getDependsOn();
      definition.setDependsOn(
          org.springframework.util.StringUtils.addStringToArray(
              dependencies, "databaseValidation"));
    };
  }
}
