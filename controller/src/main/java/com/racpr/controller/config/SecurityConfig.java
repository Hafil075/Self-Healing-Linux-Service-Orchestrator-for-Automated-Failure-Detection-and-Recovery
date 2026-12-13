package com.racpr.controller.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers token authentication configuration and filter bean.
 */
@Configuration
@EnableConfigurationProperties(SecurityProperties.class)
public class SecurityConfig {

    @Bean
    public TokenAuthFilter tokenAuthFilter(SecurityProperties securityProperties) {
        return new TokenAuthFilter(securityProperties);
    }
}
