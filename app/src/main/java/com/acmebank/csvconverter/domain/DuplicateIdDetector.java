package com.acmebank.csvconverter.domain;

/**
 * Detects repeated transaction_ids within one file in 16-32 bytes per id (a long table kept at most half full)
 * instead of the ~90 a {@code HashSet<String>} costs. A 1 GB file (~7 million rows) then needs a table of
 * 16M longs = 128 MiB rather than ~600 MB (NFR1).
 *
 * <p>Only a 64-bit hash of each id is kept. Two different ids collide with a probability of about
 * n^2 / 2^65 (roughly 1 in a million for 7 million ids). A collision would reject a valid row as a
 * duplicate, which is the safe direction: nothing wrong reaches the ledger, and the row is in the
 * rejected file with its reason. See ADR 0009.
 */
final class DuplicateIdDetector {

    private final LongHashSet seen = new LongHashSet();

    /** @return true the first time an id is seen, false for every repeat */
    boolean firstOccurrence(String id) {
        return seen.add(hash64(id));
    }

    /** FNV-1a over the UTF-16 code units, finished with the SplitMix64 mixer for well-spread bits. */
    static long hash64(String s) {
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= 0x100000001b3L;
        }
        h ^= h >>> 30;
        h *= 0xbf58476d1ce4e5b9L;
        h ^= h >>> 27;
        h *= 0x94d049bb133111ebL;
        return h ^ (h >>> 31);
    }

    /**
     * Minimal open-addressing set of longs (linear probing, power-of-two table, at most 3/4 full). Phase 9
     * measured 1 GB: the table is the only part of memory that grows with the file. At 3/4 the worst case
     * (~19 M ids in 1 GB of minimal rows) needs 2^25 slots = 256 MB (~384 MB while doubling); at 1/2 it needed
     * 2^26, more than the 870 MiB heap of a 1024 MB function. Linear probing stays short at 3/4 full.
     */
    static final class LongHashSet {
        private static final long EMPTY = 0L;

        private long[] table = new long[1 << 10];
        private int size;
        private boolean containsEmptyMarker; // the value 0 cannot live in the table: tracked separately

        boolean add(long value) {
            if (value == EMPTY) {
                boolean added = !containsEmptyMarker;
                containsEmptyMarker = true;
                return added;
            }
            if ((long) (size + 1) * 4 > (long) table.length * 3) {
                grow();
            }
            boolean added = insert(table, value);
            if (added) {
                size++;
            }
            return added;
        }

        int size() {
            return size + (containsEmptyMarker ? 1 : 0);
        }

        int capacity() {
            return table.length;
        }

        private static boolean insert(long[] t, long value) {
            int mask = t.length - 1;
            int i = (int) value & mask;
            while (t[i] != EMPTY) {
                if (t[i] == value) {
                    return false;
                }
                i = (i + 1) & mask;
            }
            t[i] = value;
            return true;
        }

        private void grow() {
            long[] bigger = new long[table.length * 2];
            for (long v : table) {
                if (v != EMPTY) {
                    insert(bigger, v);
                }
            }
            table = bigger;
        }
    }
}
