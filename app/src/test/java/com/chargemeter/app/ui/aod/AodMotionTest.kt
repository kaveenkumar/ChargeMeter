package com.chargemeter.app.ui.aod

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The ring's motion math.
 *
 * Worth testing rather than eyeballing, because the animation is a *readout*: its speed claims
 * something about the measured current. A mapping that saturates early or inverts would make the
 * screen quietly lie about how fast the battery is charging, and that is not something a visual
 * check on one device would catch.
 *
 * The recurring theme, as elsewhere in this codebase: a missing reading must not degrade into a
 * confident zero.
 */
class AodMotionTest {

    // --- Orbit speed ---

    @Test
    fun `faster charge means a shorter lap`() {
        val trickle = AodMotion.orbitPeriodMs(200f)
        val moderate = AodMotion.orbitPeriodMs(1_000f)
        val fast = AodMotion.orbitPeriodMs(2_500f)

        assertThat(trickle).isGreaterThan(moderate)
        assertThat(moderate).isGreaterThan(fast)
    }

    @Test
    fun `zero current sits at the slow end without stopping`() {
        // Not zero speed: a stationary comet on a charging screen reads as a frozen UI.
        assertThat(AodMotion.orbitPeriodMs(0f)).isEqualTo(AodMotion.SLOWEST_ORBIT_MS)
    }

    @Test
    fun `full scale current sits at the fast end`() {
        assertThat(AodMotion.orbitPeriodMs(AodMotion.FAST_CHARGE_MA))
            .isEqualTo(AodMotion.FASTEST_ORBIT_MS)
    }

    @Test
    fun `beyond full scale clamps rather than accelerating without bound`() {
        // 120 W chargers exist. Without the clamp the lap time would go negative and the animation
        // spec would throw at runtime.
        assertThat(AodMotion.orbitPeriodMs(12_000f)).isEqualTo(AodMotion.FASTEST_ORBIT_MS)
    }

    @Test
    fun `discharge current animates at the same speed as the equivalent charge`() {
        // Sign carries direction, which the ring's colour already conveys; speed is magnitude only.
        assertThat(AodMotion.orbitPeriodMs(-1_500f)).isEqualTo(AodMotion.orbitPeriodMs(1_500f))
    }

    @Test
    fun `unreported current falls back to a neutral speed rather than stalling`() {
        // Plenty of OEMs stub CURRENT_NOW out entirely. On those devices the ring must still look
        // alive; it just cannot claim a rate.
        assertThat(AodMotion.orbitPeriodMs(null)).isEqualTo(AodMotion.DEFAULT_ORBIT_MS)
        assertThat(AodMotion.orbitPeriodMs(null)).isLessThan(AodMotion.SLOWEST_ORBIT_MS)
        assertThat(AodMotion.orbitPeriodMs(null)).isGreaterThan(AodMotion.FASTEST_ORBIT_MS)
    }

    @Test
    fun `non finite readings fall back instead of producing a broken duration`() {
        // A NaN would propagate through the sqrt into the animation duration and throw.
        assertThat(AodMotion.orbitPeriodMs(Float.NaN)).isEqualTo(AodMotion.DEFAULT_ORBIT_MS)
        assertThat(AodMotion.orbitPeriodMs(Float.POSITIVE_INFINITY))
            .isEqualTo(AodMotion.DEFAULT_ORBIT_MS)
    }

    @Test
    fun `every period is a positive duration`() {
        // An animation spec with a non-positive duration is an immediate crash, so this holds across
        // the whole plausible input range including the pathological ends.
        val inputs = listOf(null, Float.NaN, -50_000f, -1f, 0f, 1f, 500f, 3_000f, 50_000f)
        inputs.forEach { assertThat(AodMotion.orbitPeriodMs(it)).isGreaterThan(0) }
    }

    @Test
    fun `the curve front loads sensitivity across real world rates`() {
        // The square root exists so that the difference between a trickle and a normal charge is
        // visible. Under a linear map, 300 mA and 900 mA would differ by 12% of the speed range;
        // here they must differ by appreciably more.
        val slow = AodMotion.orbitPeriodMs(300f)
        val brisk = AodMotion.orbitPeriodMs(900f)
        val range = (AodMotion.SLOWEST_ORBIT_MS - AodMotion.FASTEST_ORBIT_MS).toFloat()

        assertThat((slow - brisk) / range).isGreaterThan(0.2f)
    }

    // --- Fill fraction ---

    @Test
    fun `level maps linearly onto the arc`() {
        assertThat(AodMotion.fillFraction(0)).isEqualTo(0f)
        assertThat(AodMotion.fillFraction(50)).isEqualTo(0.5f)
        assertThat(AodMotion.fillFraction(100)).isEqualTo(1f)
    }

    @Test
    fun `out of range levels clamp instead of overdrawing the ring`() {
        // Some fuel gauges briefly report above 100 during the final CV stage; an unclamped sweep
        // would wrap past its own start point.
        assertThat(AodMotion.fillFraction(107)).isEqualTo(1f)
        assertThat(AodMotion.fillFraction(-3)).isEqualTo(0f)
    }

    // --- Tail falloff ---

    @Test
    fun `the comet head is fully bright and the tail fades monotonically`() {
        assertThat(AodMotion.tailAlpha(0)).isEqualTo(1f)

        val alphas = (0..AodMotion.TAIL_SEGMENTS).map { AodMotion.tailAlpha(it) }
        alphas.zipWithNext().forEach { (nearer, further) ->
            assertThat(nearer).isGreaterThan(further)
        }
        assertThat(alphas.last()).isEqualTo(0f)
    }

    @Test
    fun `tail alpha stays inside the legal opacity range`() {
        (-2..AodMotion.TAIL_SEGMENTS + 2).forEach { i ->
            assertThat(AodMotion.tailAlpha(i)).isAtLeast(0f)
            assertThat(AodMotion.tailAlpha(i)).isAtMost(1f)
        }
    }

    @Test
    fun `a degenerate tail length yields no tail rather than dividing by zero`() {
        assertThat(AodMotion.tailAlpha(index = 0, count = 0)).isEqualTo(0f)
    }

    // --- Segmented ring ---

    @Test
    fun `segment count tracks the level`() {
        assertThat(AodMotion.litSegmentCount(0f, total = 30)).isEqualTo(0)
        assertThat(AodMotion.litSegmentCount(0.5f, total = 30)).isEqualTo(15)
        assertThat(AodMotion.litSegmentCount(1f, total = 30)).isEqualTo(30)
    }

    @Test
    fun `any charge at all lights at least one segment`() {
        // The floor matters: an empty ring and a nearly-flat battery must not look identical, or the
        // display says "no data" when it means "plug me in".
        assertThat(AodMotion.litSegmentCount(0.001f, total = 30)).isEqualTo(1)
        assertThat(AodMotion.litSegmentCount(0.01f, total = 30)).isEqualTo(1)
    }

    @Test
    fun `segment count never exceeds the total or goes negative`() {
        assertThat(AodMotion.litSegmentCount(1.4f, total = 30)).isEqualTo(30)
        assertThat(AodMotion.litSegmentCount(-0.4f, total = 30)).isEqualTo(0)
        assertThat(AodMotion.litSegmentCount(Float.NaN, total = 30)).isEqualTo(0)
        assertThat(AodMotion.litSegmentCount(0.5f, total = 0)).isEqualTo(0)
    }

    // --- Bar ring geometry ---

    @Test
    fun `one segment is a whole number of percent`() {
        // The reason 30 was replaced. If the segment count does not divide 100, the lit boundary
        // lands between percentages and the gauge disagrees with the number printed inside it, which
        // is the same class of bug as the ring-versus-status-bar mismatch PreciseLevelTest defends.
        assertThat(100 % AodMotion.BAR_SEGMENTS).isEqualTo(0)
    }

    @Test
    fun `the segment boundary never sits more than half a tick from the true level`() {
        // Rounding, not truncation, so the worst case is half a tick in either direction -- 1% at 50
        // segments. Asserted across the whole range because the failure mode of a bad rounding rule
        // is a systematic bias that only shows at one end.
        val pctPerSegment = 100f / AodMotion.BAR_SEGMENTS
        // From 2 upward, so the deliberate one-segment floor at 1% is not counted as an error; the
        // floor has its own test above.
        (2..100).forEach { pct ->
            val depicted = AodMotion.litSegmentCount(pct / 100f) * pctPerSegment
            assertThat(kotlin.math.abs(depicted - pct)).isAtMost(pctPerSegment / 2f + 0.001f)
        }
    }

    @Test
    fun `every segment has a positive sweep left after its gap`() {
        // A gap wider than the pitch would give each bar a negative sweep, which Canvas draws as
        // nothing at all: the style would silently render an empty ring at every level.
        val pitch = 360f / AodMotion.BAR_SEGMENTS
        assertThat(AodMotion.BAR_GAP_DEG).isLessThan(pitch)
        assertThat(pitch - AodMotion.BAR_GAP_DEG).isGreaterThan(0f)
    }

    @Test
    fun `the gap keeps a floor that survives rasterisation`() {
        // Derived from the pitch, so a future bump to BAR_SEGMENTS shrinks it -- but not below the
        // point where the antialiaser closes it up and the bars merge into a solid ring.
        assertThat(AodMotion.BAR_GAP_DEG).isAtLeast(1.2f)
    }

    @Test
    fun `bars draw thinner than the ring stroke but are still drawn`() {
        // Zero or negative would erase the style; above 1 would make the bar ring fatter than every
        // other style and switching between them would visibly resize the gauge.
        assertThat(AodMotion.BAR_STROKE_SCALE).isGreaterThan(0f)
        assertThat(AodMotion.BAR_STROKE_SCALE).isAtMost(1f)
    }

    // --- Flow direction ---

    @Test
    fun `charging flows in and running on battery flows out`() {
        assertThat(AodMotion.flowDirection(charging = true, currentMa = 1_200f, levelPct = 60))
            .isEqualTo(FlowDirection.IN)
        assertThat(AodMotion.flowDirection(charging = false, currentMa = -420f, levelPct = 60))
            .isEqualTo(FlowDirection.OUT)
    }

    @Test
    fun `a full battery on a charger has nothing to depict`() {
        assertThat(AodMotion.flowDirection(charging = true, currentMa = 300f, levelPct = 100))
            .isEqualTo(FlowDirection.NONE)
        assertThat(AodMotion.flowDirection(charging = true, currentMa = 300f, levelPct = 99))
            .isEqualTo(FlowDirection.IN)
    }

    @Test
    fun `a full battery not on a charger is still discharging`() {
        // 100% and unplugged is the moment right after the cable comes out. Freezing the display
        // there would say the phone is using no power, which is never true of a phone with the
        // screen on.
        assertThat(AodMotion.flowDirection(charging = false, currentMa = -300f, levelPct = 100))
            .isEqualTo(FlowDirection.OUT)
    }

    @Test
    fun `current below the noise floor counts as nothing moving`() {
        assertThat(AodMotion.flowDirection(charging = false, currentMa = -2f, levelPct = 50))
            .isEqualTo(FlowDirection.NONE)
        assertThat(AodMotion.flowDirection(charging = false, currentMa = 0f, levelPct = 50))
            .isEqualTo(FlowDirection.NONE)
        assertThat(AodMotion.flowDirection(charging = false, currentMa = -60f, levelPct = 50))
            .isEqualTo(FlowDirection.OUT)
    }

    @Test
    fun `an unreported current still yields a direction from the plug state`() {
        // The critical null case. A device that cannot measure current is still definitely either
        // charging or discharging, and falling back to NONE would freeze the display on the large
        // minority of phones that stub CURRENT_NOW out.
        assertThat(AodMotion.flowDirection(charging = true, currentMa = null, levelPct = 40))
            .isEqualTo(FlowDirection.IN)
        assertThat(AodMotion.flowDirection(charging = false, currentMa = null, levelPct = 40))
            .isEqualTo(FlowDirection.OUT)
    }

    @Test
    fun `only OUT reverses the animation`() {
        assertThat(FlowDirection.IN.sign).isEqualTo(1f)
        assertThat(FlowDirection.NONE.sign).isEqualTo(1f)
        assertThat(FlowDirection.OUT.sign).isEqualTo(-1f)
    }

    // --- Animation gating ---

    @Test
    fun `the ring animates in both flow directions`() {
        // Both, deliberately: the discharge case is the one a naive implementation drops, and a
        // frozen ring on battery reads as a crashed app rather than as a resting phone.
        assertThat(AodMotion.shouldAnimate(FlowDirection.IN, motionAllowed = true)).isTrue()
        assertThat(AodMotion.shouldAnimate(FlowDirection.OUT, motionAllowed = true)).isTrue()
    }

    @Test
    fun `nothing flowing stops the comet, because a moving comet would be a lie`() {
        assertThat(AodMotion.shouldAnimate(FlowDirection.NONE, motionAllowed = true)).isFalse()
    }

    @Test
    fun `the system animation preference wins over everything else`() {
        assertThat(AodMotion.shouldAnimate(FlowDirection.IN, motionAllowed = false)).isFalse()
        assertThat(AodMotion.shouldAnimate(FlowDirection.OUT, motionAllowed = false)).isFalse()
    }
}
