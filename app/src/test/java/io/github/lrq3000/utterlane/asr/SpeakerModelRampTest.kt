package io.github.lrq3000.utterlane.asr

import org.junit.Assert.*
import org.junit.Test

/**
 * RAM policy boundaries. The requirement is expressed in marketed device capacity,
 * so the tests pin the tier edges and the reported-memory allowance that lets an
 * 8 GB phone count as 8 GB instead of 7.4.
 */
class SpeakerModelRampTest {
    private val gb = SpeakerModelRamp.GB

    @Test fun tierBoundariesAreExact() {
        assertEquals(SpeakerModelRamp.Tier.LOW, SpeakerModelRamp.tier(0))
        assertEquals(SpeakerModelRamp.Tier.LOW, SpeakerModelRamp.tier(7))
        assertEquals(SpeakerModelRamp.Tier.MID, SpeakerModelRamp.tier(8))
        assertEquals(SpeakerModelRamp.Tier.MID, SpeakerModelRamp.tier(11))
        assertEquals(SpeakerModelRamp.Tier.HIGH, SpeakerModelRamp.tier(12))
        assertEquals(SpeakerModelRamp.Tier.HIGH, SpeakerModelRamp.tier(15))
        assertEquals(SpeakerModelRamp.Tier.MAX, SpeakerModelRamp.tier(16))
        assertEquals(SpeakerModelRamp.Tier.MAX, SpeakerModelRamp.tier(64))
    }

    @Test fun tiersMapToTheNamedQuantizations() {
        assertEquals(DiarizationModel.Q3_K, SpeakerModelRamp.Tier.LOW.model)
        assertEquals(DiarizationModel.Q4_K, SpeakerModelRamp.Tier.MID.model)
        assertEquals(DiarizationModel.Q5_K, SpeakerModelRamp.Tier.HIGH.model)
        assertEquals(DiarizationModel.definition, SpeakerModelRamp.Tier.MAX.model)
    }

    @Test fun theKernelAllowanceIsTenPercentOfEachClass() {
        assertEquals(7_200_000_000L, SpeakerModelRamp.reportedFloor(8))
        assertEquals(10_800_000_000L, SpeakerModelRamp.reportedFloor(12))
        assertEquals(14_400_000_000L, SpeakerModelRamp.reportedFloor(16))
    }

    @Test fun aTypicalEightGigabytePhoneIsNotDemoted() {
        // 7.4-7.8 GB reported is the usual figure for an 8 GB device.
        for (reported in listOf(7_400_000_000L, 7_650_000_000L, 7_900_000_000L, 8 * gb)) {
            assertEquals("reported $reported", DiarizationModel.Q4_K,
                SpeakerModelRamp.modelForDevice(reported))
        }
    }

    @Test fun smallerAndLargerDevicesLandInTheirOwnTiers() {
        assertEquals(DiarizationModel.Q3_K, SpeakerModelRamp.modelForDevice(5_500_000_000L))
        assertEquals(DiarizationModel.Q3_K, SpeakerModelRamp.modelForDevice(7_199_999_999L))
        assertEquals(DiarizationModel.Q4_K, SpeakerModelRamp.modelForDevice(7_200_000_000L))
        assertEquals(DiarizationModel.Q5_K, SpeakerModelRamp.modelForDevice(10_800_000_000L))
        assertEquals(DiarizationModel.definition, SpeakerModelRamp.modelForDevice(14_400_000_000L))
        assertEquals(DiarizationModel.definition, SpeakerModelRamp.modelForDevice(15_400_000_000L))
    }

    @Test fun exactCapacityBoundariesFollowTheSpecifiedIntervals() {
        // 8 GB up to below 12 GB is q4_k; 12 GB up to below 16 GB is q5_k. The
        // reported figures include the 10 % kernel allowance.
        assertEquals(DiarizationModel.Q4_K, SpeakerModelRamp.modelForDevice(8 * gb))
        assertEquals(DiarizationModel.Q4_K, SpeakerModelRamp.modelForDevice(10_799_999_999L))
        assertEquals(DiarizationModel.Q5_K, SpeakerModelRamp.modelForDevice(10_800_000_000L))
        assertEquals(DiarizationModel.Q5_K, SpeakerModelRamp.modelForDevice(12 * gb))
        assertEquals(DiarizationModel.Q5_K, SpeakerModelRamp.modelForDevice(14_399_999_999L))
        assertEquals(DiarizationModel.definition, SpeakerModelRamp.modelForDevice(14_400_000_000L))
        assertEquals(DiarizationModel.definition, SpeakerModelRamp.modelForDevice(16 * gb))
        assertEquals(DiarizationModel.Q3_K, SpeakerModelRamp.modelForDevice(7 * gb))
    }

    @Test fun unknownMemoryFallsBackToTheSmallestVariant() {
        assertEquals(SpeakerModelRamp.Tier.LOW, SpeakerModelRamp.tierForDevice(0))
        assertEquals(DiarizationModel.Q3_K, SpeakerModelRamp.modelForDevice(0))
        assertEquals(DiarizationModel.Q3_K, SpeakerModelRamp.modelForDevice(-1))
        assertEquals("under 8 GB", SpeakerModelRamp.describe(0))
        assertEquals("8–12 GB", SpeakerModelRamp.describe(7_650_000_000L))
        assertEquals("16 GB or more", SpeakerModelRamp.describe(16 * gb))
    }

    @Test fun automaticChoiceIsAlwaysOneOfTheOfferedQuants() {
        val offered = DiarizationModel.quants.map { it.id }.toSet()
        for (gigabytes in 0L..32L) {
            val tier = SpeakerModelRamp.tier(gigabytes)
            assertTrue(tier.model.id, tier.model.id in offered)
        }
    }
}
