package com.acmebank.csvconverter.pipeline;

import java.util.List;

/** The fake used by handler tests satisfies the DeadLetters contract. */
class InMemoryDeadLettersTest extends DeadLettersContract {

    private InMemoryDeadLetters deadLetters;
    private int drained;

    @Override
    protected DeadLetters createDeadLetters() {
        deadLetters = new InMemoryDeadLetters();
        drained = 0;
        return deadLetters;
    }

    @Override
    protected List<InMemoryDeadLetters.Sent> drain() {
        List<InMemoryDeadLetters.Sent> all = deadLetters.sent();
        List<InMemoryDeadLetters.Sent> fresh = all.subList(drained, all.size());
        drained = all.size();
        return fresh;
    }
}
