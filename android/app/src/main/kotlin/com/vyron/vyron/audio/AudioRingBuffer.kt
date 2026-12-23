package com.vyron.vyron.audio

class AudioRingBuffer(
    val capacitySamples: Int = 24_000 // 1.5 ثانية عند 16kHz
) {
    private val buffer = ShortArray(capacitySamples)
    private var writePos = 0
    private var filled = 0

    @Synchronized
    fun write(samples: ShortArray, count: Int = samples.size) {
        val n = count.coerceAtMost(samples.size)
        for (i in 0 until n) {
            buffer[writePos] = samples[i]
            writePos = (writePos + 1) % capacitySamples
            if (filled < capacitySamples) filled++
        }
    }

    /** قراءة آخر maxSamples عينة بالترتيب الزمني الصحيح بدون تعديل حالة الذاكرة */
    @Synchronized
    fun snapshotLast(maxSamples: Int = capacitySamples): ShortArray {
        val count = filled.coerceAtMost(maxSamples.coerceAtLeast(0))
        if (count == 0) return ShortArray(0)

        val out = ShortArray(count)
        var readIdx = (writePos - count + capacitySamples) % capacitySamples
        for (i in 0 until count) {
            out[i] = buffer[readIdx]
            readIdx = (readIdx + 1) % capacitySamples
        }
        return out
    }

    @Synchronized
    fun clear() {
        writePos = 0
        filled = 0
    }
}
