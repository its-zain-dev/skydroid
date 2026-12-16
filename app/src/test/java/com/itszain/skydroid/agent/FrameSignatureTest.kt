package com.itszain.skydroid.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameSignatureTest {

    private fun signature(vararg values: Int): FrameSignature {
        val samples = IntArray(256)
        values.forEachIndexed { index, value -> if (index < samples.size) samples[index] = value }
        return FrameSignature(samples)
    }

    @Test
    fun `identical frames are unchanged`() {
        val a = signature(10, 20, 30)
        val b = signature(10, 20, 30)
        assertFalse(b.changedFrom(a))
    }

    @Test
    fun `null previous frame counts as changed`() {
        assertTrue(signature(1).changedFrom(null))
    }

    @Test
    fun `different sample count counts as changed`() {
        val a = FrameSignature(IntArray(10) { 5 })
        val b = FrameSignature(IntArray(12) { 5 })
        assertTrue(b.changedFrom(a))
    }

    @Test
    fun `tiny local difference is not a change`() {
        val a = signature(10, 10, 10, 10)
        val b = signature(10, 10, 10, 60)
        assertFalse(b.changedFrom(a))
    }

    @Test
    fun `many differing samples is a change`() {
        val a = FrameSignature(IntArray(256) { 10 })
        val b = FrameSignature(IntArray(256) { 120 })
        assertTrue(b.changedFrom(a))
    }

    @Test
    fun `uniform moderate shift across all samples is a change`() {
        val a = FrameSignature(IntArray(256) { 100 })
        val b = FrameSignature(IntArray(256) { 105 })
        assertTrue(b.changedFrom(a))
    }

    @Test
    fun `coarse hash is stable across tiny changes and differs across screens`() {
        val a = FrameSignature(IntArray(256) { 100 })
        val tiny = FrameSignature(IntArray(256) { 103 })
        val different = FrameSignature(IntArray(256) { 180 })
        org.junit.Assert.assertEquals(a.coarseHash(), tiny.coarseHash())
        org.junit.Assert.assertNotEquals(a.coarseHash(), different.coarseHash())
    }
}
