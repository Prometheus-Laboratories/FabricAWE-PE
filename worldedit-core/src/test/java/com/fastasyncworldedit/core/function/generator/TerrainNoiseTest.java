package com.fastasyncworldedit.core.function.generator;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerrainNoiseTest {

    @Test
    void heightsInRangeDeterministicAndSeeded() {
        for (TerrainNoise.Type type : TerrainNoise.Type.values()) {
            TerrainNoise a = new TerrainNoise(type, 32, 4, 0.5, 1234);
            TerrainNoise b = new TerrainNoise(type, 32, 4, 0.5, 1234);
            TerrainNoise other = new TerrainNoise(type, 32, 4, 0.5, 98765);
            double sumA = 0;
            double sumOther = 0;
            double minH = 1;
            double maxH = 0;
            for (int x = -100; x < 100; x += 7) {
                for (int z = -100; z < 100; z += 7) {
                    double h = a.height01(x, z);
                    assertTrue(h >= 0 && h <= 1, type + " out of range: " + h);
                    assertEquals(h, b.height01(x, z), type + " not deterministic");
                    sumA += h;
                    sumOther += other.height01(x, z);
                    minH = Math.min(minH, h);
                    maxH = Math.max(maxH, h);
                }
            }
            if (type != TerrainNoise.Type.FLAT) {
                assertNotEquals(sumA, sumOther, type + " ignores the seed");
                assertTrue(maxH - minH > 0.1, type + " is nearly flat: " + minH + ".." + maxH);
            }
        }
    }

}
