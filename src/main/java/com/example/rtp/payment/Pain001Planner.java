package com.example.rtp.payment;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Packs Payments into pain.001 files. Pure: no database, no clock.
 * <ul>
 *   <li>Payments are grouped by {@link PaymentGroupKey}, in order of first appearance.</li>
 *   <li>Within a group, a repeated EndToEndId opens another PmtInf block (ADR-0003).</li>
 *   <li>Files are filled to {@code maxTxsPerFile}; a block that does not fit is split, and the rest
 *       continues in the next file under a new PmtInfId.</li>
 * </ul>
 */
public class Pain001Planner {

    private final int maxTxsPerFile;
    private final Supplier<String> ids;

    public Pain001Planner(int maxTxsPerFile, Supplier<String> ids) {
        if (maxTxsPerFile < 1) {
            throw new IllegalArgumentException("maxTxsPerFile must be positive");
        }
        this.maxTxsPerFile = maxTxsPerFile;
        this.ids = ids;
    }

    public List<PlannedFile> plan(List<PaymentLine> lines) {
        Map<PaymentGroupKey, List<PaymentLine>> groups = new LinkedHashMap<>();
        for (PaymentLine line : lines) {
            groups.computeIfAbsent(line.key(), k -> new ArrayList<>()).add(line);
        }

        List<PlannedFile> files = new ArrayList<>();
        FileInProgress current = new FileInProgress();
        for (Map.Entry<PaymentGroupKey, List<PaymentLine>> group : groups.entrySet()) {
            for (List<PaymentLine> block : splitByUniqueEndToEndId(group.getValue())) {
                int from = 0;
                while (from < block.size()) {
                    if (current.size == maxTxsPerFile) {
                        files.add(current.finish());
                        current = new FileInProgress();
                    }
                    int to = Math.min(block.size(), from + (maxTxsPerFile - current.size));
                    current.add(new PlannedPmtInf(ids.get(), group.getKey(), List.copyOf(block.subList(from, to))));
                    from = to;
                }
            }
        }
        if (current.size > 0) {
            files.add(current.finish());
        }
        return files;
    }

    /** Each line goes into the first block that does not yet hold its EndToEndId. */
    private static List<List<PaymentLine>> splitByUniqueEndToEndId(List<PaymentLine> group) {
        List<List<PaymentLine>> blocks = new ArrayList<>();
        List<Set<String>> seen = new ArrayList<>();
        for (PaymentLine line : group) {
            int i = 0;
            while (i < blocks.size() && seen.get(i).contains(line.endToEndId())) {
                i++;
            }
            if (i == blocks.size()) {
                blocks.add(new ArrayList<>());
                seen.add(new HashSet<>());
            }
            blocks.get(i).add(line);
            seen.get(i).add(line.endToEndId());
        }
        return blocks;
    }

    private final class FileInProgress {
        private final List<PlannedPmtInf> pmtInfs = new ArrayList<>();
        private int size;

        void add(PlannedPmtInf p) {
            pmtInfs.add(p);
            size += p.nbOfTxs();
        }

        PlannedFile finish() {
            return new PlannedFile(ids.get(), List.copyOf(pmtInfs));
        }
    }
}
