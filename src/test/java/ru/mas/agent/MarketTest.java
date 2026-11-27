package ru.mas.agent;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class MarketTest {
    @Test
    void decisionRequiresFullEvidenceAndCanRejectOrRestore() {
        var old = Json.obj().put("sha256", "old").put("version", "1.0.0");
        var candidate = Json.obj().put("sha256", "new").put("version", "1.1.0");
        var entry = Json.obj();
        entry.set("active", old);
        entry.set("candidate", candidate);

        var report =
                Json.obj()
                        .put("baseline_sha", "old")
                        .put("candidate_sha", "new")
                        .put("accepted", false)
                        .put("trials", 29);
        assertFalse(Market.applyVerified(entry, report));
        assertEquals(candidate, entry.get("candidate"));

        report.put("trials", 30);
        assertTrue(Market.applyVerified(entry, report));
        assertEquals(old, entry.get("active"));
        assertEquals(candidate, entry.get("blocked"));

        entry.set("candidate", candidate);
        assertTrue(Market.applyVerified(entry, report.deepCopy().put("accepted", true)));
        assertEquals(candidate, entry.get("active"));
        assertEquals(old, entry.get("previous"));
        Market.restorePrevious(entry);
        assertEquals(old, entry.get("active"));
        assertEquals(candidate, entry.get("blocked"));
    }
}
