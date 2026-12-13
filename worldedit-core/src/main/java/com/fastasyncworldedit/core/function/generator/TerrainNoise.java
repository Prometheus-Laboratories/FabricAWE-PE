package com.fastasyncworldedit.core.function.generator;

import com.fastasyncworldedit.core.math.random.SimplexNoise;
import com.sk89q.worldedit.math.Vector2;
import com.sk89q.worldedit.math.noise.PerlinNoise;
import com.sk89q.worldedit.math.noise.RidgedMultiFractalNoise;

import java.util.Locale;

/**
 * Seeded 2D heightfield for {@code //terrain}: {@link #height01} gives a column height in [0, 1].
 * Based on OleBoyHunter's terrain addon (CC0), with seeded, artefact-free noise.
 */
public final class TerrainNoise {

    public enum Type {
        PERLIN, SIMPLEX, RIDGE, CELLULAR, FLAT;

        public static Type parse(String name) {
            try {
                return valueOf(name.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Unknown noise '" + name + "'. Use perlin, simplex, ridge, cellular or flat");
            }
        }
    }

    private final Type type;
    private final double scale;
    private final int octaves;
    private final double roughness;
    private final int seed;
    private final PerlinNoise perlin;
    private final RidgedMultiFractalNoise ridged;

    /**
     * @param scale     feature width in blocks (bigger = wider hills)
     * @param octaves   detail layers, 1-8
     * @param roughness how much each finer layer adds, 0-1
     */
    public TerrainNoise(Type type, double scale, int octaves, double roughness, int seed) {
        this.type = type;
        this.scale = Math.max(scale, 0.0001);
        this.octaves = Math.max(1, Math.min(8, octaves));
        this.roughness = Math.max(0, Math.min(1, roughness));
        this.seed = seed;
        if (type == Type.PERLIN) {
            perlin = new PerlinNoise();
            perlin.setSeed(seed);
            perlin.setFrequency(1);
            perlin.setOctaveCount(this.octaves);
            perlin.setPersistence(this.roughness);
        } else {
            perlin = null;
        }
        if (type == Type.RIDGE) {
            ridged = new RidgedMultiFractalNoise();
            ridged.setSeed(seed);
            ridged.setFrequency(1);
            ridged.setOctaveCount(this.octaves);
        } else {
            ridged = null;
        }
    }

    /** Height of column (x, z) in [0, 1]. */
    public double height01(int x, int z) {
        double nx = x / scale;
        double nz = z / scale;
        return switch (type) {
            case FLAT -> 0.5;
            case PERLIN -> perlin.noise(Vector2.at(nx, nz));
            case RIDGE -> ridged.noise(Vector2.at(nx, nz));
            case SIMPLEX -> clamp(fbm(nx, nz, false) * 0.5 + 0.5);
            case CELLULAR -> clamp(fbm(nx, nz, true));
        };
    }

    // Sum of octaves, each at double frequency and `roughness` times the amplitude; normalised to the octave-1 range.
    private double fbm(double x, double z, boolean cellular) {
        double sum = 0;
        double amplitude = 1;
        double total = 0;
        double frequency = 1;
        for (int i = 0; i < octaves; i++) {
            // offset each octave by the seed so different seeds give different terrain from the unseeded simplex
            double ox = x * frequency + seed * 0.618 + i * 31.7;
            double oz = z * frequency - seed * 0.382 + i * 17.3;
            sum += amplitude * (cellular ? worley(ox, oz) : SimplexNoise.noise(ox, oz));
            total += amplitude;
            amplitude *= roughness;
            frequency *= 2;
        }
        return sum / total;
    }

    // Distance to the nearest random feature point (F1 Worley noise), in [0, 1].
    private double worley(double x, double z) {
        int xi = (int) Math.floor(x);
        int zi = (int) Math.floor(z);
        double min = Double.MAX_VALUE;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                int cx = xi + dx;
                int cz = zi + dz;
                int h = hash(cx, cz);
                double px = cx + (h & 0xFFFF) / 65535.0;
                double pz = cz + (h >>> 16) / 65535.0;
                double d = (x - px) * (x - px) + (z - pz) * (z - pz);
                if (d < min) {
                    min = d;
                }
            }
        }
        return Math.min(Math.sqrt(min), 1.0);
    }

    private int hash(int x, int z) {
        int h = seed ^ (x * 0x27d4eb2d) ^ (z * 0x165667b1);
        h ^= h >>> 15;
        h *= 0x85ebca6b;
        h ^= h >>> 13;
        h *= 0xc2b2ae35;
        return h ^ (h >>> 16);
    }

    private static double clamp(double v) {
        return Math.max(0, Math.min(1, v));
    }

}
