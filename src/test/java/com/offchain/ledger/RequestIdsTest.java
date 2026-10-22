package com.offchain.ledger;

import com.offchain.ledger.logging.LogFields;
import com.offchain.ledger.logging.RequestIds;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import static org.assertj.core.api.Assertions.assertThat;

class RequestIdsTest {

    @Test
    void acceptsSafeIdsFromCallers() {
        assertThat(RequestIds.acceptOrGenerate("gw-1a2b.3C_4")).isEqualTo("gw-1a2b.3C_4");
    }

    @Test
    void replacesMissingOversizedOrUnsafeIdsSoTheyCantForgeLogLines() {
        for (String unsafe : new String[]{null, "", "x".repeat(65), "abc\r\nFAKE LOG LINE", "a b", "<script>"}) {
            String id = RequestIds.acceptOrGenerate(unsafe);
            assertThat(id).as(String.valueOf(unsafe)).isNotEqualTo(unsafe).matches("[0-9a-f-]{36}");
        }
    }

    @Test
    void bindsAndUnbindsTheLoggingContext() {
        try (RequestIds.Scope ignored = RequestIds.bind("r-1")) {
            assertThat(MDC.get(LogFields.REQUEST_ID)).isEqualTo("r-1");
            assertThat(RequestIds.current()).isEqualTo("r-1");
        }
        assertThat(MDC.get(LogFields.REQUEST_ID)).isNull();
        try (RequestIds.Scope ignored = RequestIds.bind(null)) {
            assertThat(MDC.get(LogFields.REQUEST_ID)).isNull();
        }
    }
}
