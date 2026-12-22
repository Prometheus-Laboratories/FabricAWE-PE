package com.fastasyncworldedit.core.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RegionScalerTest {

    @Test
    void wholeFactorRepeatsEachBlock() {
        int n = 3;
        int m = RegionScaler.scaledLength(n, 2);
        assertEquals(6, m);
        for (int t = 0; t < m; t++) {
            assertEquals(t / 2, RegionScaler.sourceStart(t, n, m));
            assertEquals(t / 2 + 1, RegionScaler.sourceEnd(t, n, m));
        }
    }

    @Test
    void halfFactorCoversPairs() {
        assertEquals(2, RegionScaler.scaledLength(4, 0.5));
        assertEquals(0, RegionScaler.sourceStart(0, 4, 2));
        assertEquals(2, RegionScaler.sourceEnd(0, 4, 2));
        assertEquals(2, RegionScaler.sourceStart(1, 4, 2));
        assertEquals(4, RegionScaler.sourceEnd(1, 4, 2));
    }

    @Test
    void fractionalUpscaleCoversEverySource() {
        int n = 2;
        int m = RegionScaler.scaledLength(n, 1.5);
        assertEquals(3, m);
        assertEquals(0, RegionScaler.sourceStart(0, n, m));
        assertEquals(0, RegionScaler.sourceStart(1, n, m));
        assertEquals(1, RegionScaler.sourceStart(2, n, m));
    }

    @Test
    void growDirections() {
        assertEquals(10, RegionScaler.scaledMin(10, 4, 8, 1));
        assertEquals(6, RegionScaler.scaledMin(10, 4, 8, -1));
        assertEquals(8, RegionScaler.scaledMin(10, 4, 8, 0));
        assertEquals(11, RegionScaler.scaledMin(10, 4, 2, 0));
    }

}
