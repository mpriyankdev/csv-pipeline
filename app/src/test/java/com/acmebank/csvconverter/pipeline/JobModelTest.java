package com.acmebank.csvconverter.pipeline;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JobModelTest {

    @Test
    void jobIdStripsTheQuotesS3PutsAroundETags() {
        var fromHeader = new JobId("in", "incoming/a.csv", "\"abc\"");
        var fromEvent = new JobId("in", "incoming/a.csv", "abc");

        assertThat(fromHeader).isEqualTo(fromEvent);
        assertThat(fromHeader.value()).isEqualTo("in/incoming/a.csv#abc");
        assertThat(fromHeader).hasToString("in/incoming/a.csv#abc");
    }

    @Test
    void jobIdNeedsAnETag() {
        assertThatThrownBy(() -> new JobId("in", "k", "\"\"")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JobId("in", "k", null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void onlyInProgressIsNotFinal() {
        for (JobStatus s : JobStatus.values()) {
            assertThat(s.isFinal()).isEqualTo(s != JobStatus.IN_PROGRESS);
        }
    }

    @Test
    void outcomeNeedsAFinalStatusAndCopiesItsOutputs() {
        assertThatThrownBy(() -> new JobOutcome(JobStatus.IN_PROGRESS, 0, 0, 0, Optional.empty(), Map.of()))
                .isInstanceOf(IllegalArgumentException.class);

        var outputs = new HashMap<String, String>();
        outputs.put("ledger", "s3://out/p.psv");
        var outcome = new JobOutcome(JobStatus.SUCCEEDED, 1, 1, 0, Optional.empty(), outputs);
        outputs.clear();
        assertThat(outcome.outputs()).containsEntry("ledger", "s3://out/p.psv");
    }
}
