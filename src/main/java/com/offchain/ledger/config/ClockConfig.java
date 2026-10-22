package com.offchain.ledger.config;

import com.offchain.ledger.service.Ticker;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/** The sources of time: wall-clock time for timestamps, a ticker for durations. Tests replace both. */
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public Ticker ticker() {
        return Ticker.SYSTEM;
    }
}
