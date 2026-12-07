package io.github.lrq3000.utterlane.asr

/**
 * Device-RAM → speaker-quant policy.
 *
 * The measured ladder shows every passing quant reaching the same speaker-identity
 * agreement, so the choice is a pure memory/speed trade-off that can be derived
 * from RAM without benchmarking the phone. The policy is deliberately tiny and
 * free of Android imports, so its boundaries are verified by ordinary JVM tests.
 *
 * One practical subtlety: [android.app.ActivityManager.MemoryInfo.totalMem]
 * reports the memory the kernel exposes to user space, always below the capacity
 * the device is sold as (an "8 GB" phone commonly reports 7.4–7.8 GB). Comparing
 * that figure to 8 GB would demote almost every 8 GB phone to the smallest quant.
 * [tierForDevice] therefore compares against each class boundary minus a fixed 10 %
 * kernel allowance, which is the empirical range (5–8 %) rounded up for margin.
 */
object SpeakerModelRamp {
    /** Decimal gigabytes: the unit devices are marketed in. */
    const val GB: Long = 1_000_000_000L

    const val EIGHT_GB: Long = 8L * GB
    const val TWELVE_GB: Long = 12L * GB
    const val SIXTEEN_GB: Long = 16L * GB

    /** Share of a capacity class a kernel may reserve while still counting as that class. */
    const val KERNEL_RESERVE_PERMILLE: Long = 100

    /** Why a quant was chosen, so the interface can explain itself instead of guessing. */
    enum class Tier(val model: ModelDefinition, val description: String) {
        /** Below 8 GB: the smallest passing quant keeps labeling inside a tight heap. */
        LOW(DiarizationModel.Q3_K, "under 8 GB"),
        /** 8 GB up to below 12 GB. */
        MID(DiarizationModel.Q4_K, "8–12 GB"),
        /** 12 GB up to below 16 GB. */
        HIGH(DiarizationModel.Q5_K, "12–16 GB"),
        /** 16 GB or more: the NVIDIA reference Q8_0. */
        MAX(DiarizationModel.definition, "16 GB or more")
    }

    /** Capacity class in decimal GB, for the tiers the policy distinguishes. */
    fun tier(capacityGb: Long): Tier = when {
        capacityGb < 8 -> Tier.LOW
        capacityGb < 12 -> Tier.MID
        capacityGb < 16 -> Tier.HIGH
        else -> Tier.MAX
    }

    /** Reported total memory needed to classify as [capacityGb], after the kernel allowance. */
    fun reportedFloor(capacityGb: Long): Long {
        val capacity = capacityGb * GB
        return capacity - capacity * KERNEL_RESERVE_PERMILLE / 1000
    }

    /** Resolve the automatic quant for a raw totalMem reading. */
    fun tierForDevice(totalMemBytes: Long): Tier = when {
        // Unknown memory takes the smallest variant: it is the only safe guess.
        totalMemBytes <= 0 -> Tier.LOW
        totalMemBytes < reportedFloor(8) -> Tier.LOW
        totalMemBytes < reportedFloor(12) -> Tier.MID
        totalMemBytes < reportedFloor(16) -> Tier.HIGH
        else -> Tier.MAX
    }

    fun modelForDevice(totalMemBytes: Long): ModelDefinition = tierForDevice(totalMemBytes).model

    /** Reason shown under the card, e.g. "Automatic for 8–12 GB". */
    fun describe(totalMemBytes: Long): String = tierForDevice(totalMemBytes).description
}
