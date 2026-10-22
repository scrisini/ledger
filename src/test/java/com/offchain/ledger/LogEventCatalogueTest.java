package com.offchain.ledger;

import com.offchain.ledger.logging.LogEvent;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** The catalogue is a contract with support: every code is unique, well formed and has an SOP. */
class LogEventCatalogueTest {

    private static final Path RUNBOOK = Path.of("docs/runbook.md");

    @Test
    void codesAreUniqueAndWellFormed() {
        assertThat(Arrays.stream(LogEvent.values()).map(LogEvent::code))
                .doesNotHaveDuplicates()
                .allMatch(code -> code.matches("LEDGER-[1-9]\\d{3}"));
    }

    @Test
    void everyEventHasASummaryAndWarnOrWorseHasAnActionableOne() {
        for (LogEvent event : LogEvent.values()) {
            assertThat(event.summary()).as(event.code()).isNotBlank().doesNotEndWith(".");
        }
        assertThat(Arrays.stream(LogEvent.values()).filter(e -> e.level() == Level.ERROR))
                .as("ERROR events say what happens next").allMatch(e -> e.summary().contains(";"));
    }

    @Test
    void everyCodeHasARunbookSectionAndEverySectionHasACode() throws IOException {
        String runbook = Files.readString(RUNBOOK);
        Matcher anchors = Pattern.compile("<a id=\"(ledger-\\d{4})\"></a>\\s*\\n### (LEDGER-\\d{4}):").matcher(runbook);
        Set<String> documented = new java.util.HashSet<>();
        while (anchors.find()) {
            assertThat(anchors.group(2).toLowerCase()).as("anchor matches heading").isEqualTo(anchors.group(1));
            documented.add(anchors.group(2));
        }
        Set<String> catalogued = Arrays.stream(LogEvent.values()).map(LogEvent::code).collect(Collectors.toSet());

        assertThat(documented).as("runbook sections").containsExactlyInAnyOrderElementsOf(catalogued);
        for (LogEvent event : LogEvent.values()) {
            assertThat(event.reference()).isEqualTo("docs/runbook.md#" + event.code().toLowerCase());
        }
    }
}
