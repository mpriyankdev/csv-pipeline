package com.acmebank.csvconverter;

import com.sun.management.HotSpotDiagnosticMXBean;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.assertj.core.api.Assertions.assertThat;

class JvmSettingsTest {

    private static String flag(String name) {
        return ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class).getVMOption(name).getValue();
    }

    @Test
    void describesTheJitLevelThisJvmReallyUses() {
        // The smoke test greps this exact phrase (ADR 0016): level 4 = C2, level 1 = the C1-only Lambda default.
        assertThat(JvmSettings.describe()).contains("JIT stops at level " + flag("TieredStopAtLevel") + ",");
    }

    @Test
    void describesHeapGcAndAotCache() {
        assertThat(JvmSettings.describe())
                .startsWith("JVM settings: ")
                .contains("max heap " + Runtime.getRuntime().maxMemory() / (1024 * 1024) + " MiB")
                .contains("GC ")
                .contains("AOT cache " + (flag("AOTCache").isEmpty() ? "none" : flag("AOTCache")));
    }
}
