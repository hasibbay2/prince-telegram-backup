package com.prince.tgbackup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt
import kotlin.random.Random

/** Pure-math checks for the face clustering primitives (v0.4.1 bugfix). */
class FaceEngineTest {

    private fun randomUnit(dim: Int, seed: Int): FloatArray {
        val rnd = Random(seed)
        return FaceEngine.l2Normalize(
            FloatArray(dim) { rnd.nextFloat() * 2f - 1f }
        )
    }

    @Test
    fun cosineOfIdenticalIsOne() {
        val v = randomUnit(FaceEngine.EMBEDDING_DIM, 1)
        assertEquals(1f, FaceEngine.cosine(v, v), 0.001f)
    }

    @Test
    fun cosineOfRandomPeopleIsBelowThreshold() {
        // Different random embeddings must not pass the match threshold,
        // otherwise strangers would merge into one person.
        for (seed in 10..30) {
            val a = randomUnit(FaceEngine.EMBEDDING_DIM, seed)
            val b = randomUnit(FaceEngine.EMBEDDING_DIM, seed + 1000)
            assertTrue(
                "seed $seed cosine ${FaceEngine.cosine(a, b)}",
                FaceEngine.cosine(a, b) < FaceEngine.MATCH_THRESHOLD
            )
        }
    }

    @Test
    fun noisySamePersonStaysAboveThreshold() {
        val base = randomUnit(FaceEngine.EMBEDDING_DIM, 42)
        val rnd = Random(7)
        val noisy = FaceEngine.l2Normalize(
            FloatArray(base.size) { base[it] + (rnd.nextFloat() - 0.5f) * 0.05f }
        )
        assertTrue(FaceEngine.cosine(base, noisy) >= FaceEngine.MATCH_THRESHOLD)
    }

    @Test
    fun embeddingBytesRoundTrip() {
        val v = randomUnit(FaceEngine.EMBEDDING_DIM, 99)
        val back = FaceEngine.bytesToEmbedding(FaceEngine.embeddingToBytes(v))
        assertEquals(v.size, back.size)
        for (i in v.indices) assertEquals(v[i], back[i], 0.0001f)
        var norm = 0.0
        for (x in back) norm += x * x
        assertEquals(1.0, sqrt(norm), 0.001)
    }
}
