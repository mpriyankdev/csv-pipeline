package com.acmebank.csvconverter;

import com.sun.management.HotSpotDiagnosticMXBean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.stream.Collectors;

/**
 * Logs once per JVM which settings it really runs with (ADR 0016). The Lambda runtime's bootstrap picks JIT, heap
 * and GC flags itself, and a new base image can change that silently; the smoke test checks this line.
 */
@Component
class JvmSettings {

    private static final Logger log = LoggerFactory.getLogger(JvmSettings.class);

    @EventListener(ApplicationReadyEvent.class)
    void logAtStartup() {
        log.info(describe());
    }

    static String describe() {
        var hotSpot = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
        String aotCache = hotSpot.getVMOption("AOTCache").getValue();
        String gc = ManagementFactory.getGarbageCollectorMXBeans().stream()
                .map(GarbageCollectorMXBean::getName).collect(Collectors.joining("+"));
        return "JVM settings: JIT stops at level " + hotSpot.getVMOption("TieredStopAtLevel").getValue()
                + ", max heap " + Runtime.getRuntime().maxMemory() / (1024 * 1024) + " MiB"
                + ", GC " + gc
                + ", AOT cache " + (aotCache.isEmpty() ? "none" : aotCache);
    }
}
