package io.github.abuctf.yomu

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.downloads.Passing
import org.junit.Test

/** Which of the chapters that were only opened to be read are gone by when. */
class PassingTest {
    private val now = 1_800_000_000_000
    private fun Passing.look(at: Long, open: Set<Long> = emptySet(), whole: Set<Long> = left.keys) = look(at, isOpen = { it in open }, isWhole = { it in whole })

    @Test
    fun `a chapter goes ten minutes after it was left`() {
        val open = (Passing() + listOf(7L)).look(now, open = setOf(7))
        assertThat(open.go).isEmpty()
        assertWithMessage("nothing to do before somebody leaves it").that(open.again).isNull()
        val left = open.passing.look(now)
        assertThat(left.go).isEmpty()
        assertThat(left.again).isEqualTo(Passing.STAYS)
        assertThat(left.passing.look(now + Passing.STAYS - 1).go).isEmpty()
        assertThat(left.passing.look(now + Passing.STAYS).go).containsExactly(7L)
    }

    @Test
    fun `whoever comes back to it in time starts the ten minutes again`() {
        val left = (Passing() + listOf(7L)).look(now).passing
        val back = left.look(now + 60_000, open = setOf(7)).passing
        val again = back.look(now + 120_000)
        assertThat(again.go).isEmpty()
        assertThat(again.again).isEqualTo(Passing.STAYS)
    }

    @Test
    fun `one that is still loading isn't loaded to its end for nobody`() {
        val left = (Passing() + listOf(7L, 8L)).look(now, whole = setOf(8))
        assertThat(left.again).isEqualTo(Passing.STOPS)
        val later = left.passing.look(now + Passing.STOPS, whole = setOf(8))
        assertThat(later.go).containsExactly(7L)
        assertThat(later.again).isEqualTo(Passing.STAYS - Passing.STOPS)
    }

    @Test
    fun `a clock that was put back keeps nothing for ever`() {
        val left = (Passing() + listOf(7L)).look(now).passing
        val before = left.look(now - 86_400_000)
        assertThat(before.go).isEmpty()
        assertThat(before.again).isEqualTo(Passing.STAYS)
    }

    @Test
    fun `it is the same after it was written down`() {
        val some = (Passing() + listOf(7L)).look(now).passing + listOf(9L)
        assertThat(Passing.of(some.toString())).isEqualTo(some)
        assertThat(Passing.of(null)).isEqualTo(Passing())
        assertThat(Passing.of("")).isEqualTo(Passing())
        assertWithMessage("what nobody can read").that(Passing.of("x:1,,5,6:7")).isEqualTo(Passing(mapOf(6L to 7L)))
    }
}
