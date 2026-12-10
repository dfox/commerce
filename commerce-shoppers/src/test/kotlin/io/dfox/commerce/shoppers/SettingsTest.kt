package io.dfox.commerce.shoppers

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SettingsTest {

    private fun parse(vararg args: String) = Settings.parse(args.toList(), Random(7))

    @Test
    fun `a light run is the default`() {
        val settings = parse("--target", "http://localhost:9090/").unwrap()

        assertEquals("http://localhost:9090", settings.target)
        assertEquals(listOf(1.0), settings.rates)
        assertEquals(2.minutes, settings.duration)
        assertEquals(1.0, settings.pause)
        assertEquals(Random(7).nextLong(), settings.seed)
        assertEquals(true, settings.admin)
        assertEquals(Settings.DEFAULT_KEYCLOAK, settings.keycloak)
    }

    @Test
    fun `options change what the profile sets`() {
        val settings = parse("--target", "http://shop", "--profile", "heavy", "--rate", "80", "--duration", "45s", "--seed", "3", "--no-admin", "--keycloak", "http://realm/").unwrap()

        assertEquals(listOf(80.0), settings.rates)
        assertEquals(45.seconds, settings.duration)
        assertEquals(Settings.Profile.HEAVY.pause, settings.pause)
        assertEquals(3L, settings.seed)
        assertEquals(false, settings.admin)
        assertEquals("http://realm", settings.keycloak)
    }

    @Test
    fun `a ramp steps through its rates each for a step`() {
        val settings = parse("--target", "http://shop", "--ramp", "10, 20,40", "--step", "20s").unwrap()

        assertEquals(listOf(10.0, 20.0, 40.0), settings.rates)
        assertEquals(60.seconds, settings.duration)
    }

    @Test
    fun `the target is required since shoppers buy things`() {
        assertEquals(InvalidSettings("--target is required"), parse("--profile", "heavy").getError())
    }

    @Test
    fun `options that do not make a run are refused`() {
        assertEquals(InvalidSettings("Unknown option: --fast"), parse("--target", "http://shop", "--fast").getError())
        assertEquals(InvalidSettings("--rate needs a value"), parse("--target", "http://shop", "--rate").getError())
        assertEquals(InvalidSettings("Not a rate: 0"), parse("--target", "http://shop", "--rate", "0").getError())
        // Kotlin reads "Infinity" as a number, which would add arrivals or wait for good
        assertEquals(InvalidSettings("Not a rate: Infinity"), parse("--target", "http://shop", "--rate", "Infinity").getError())
        assertEquals(InvalidSettings("Not a list of rates: 1,Infinity"), parse("--target", "http://shop", "--ramp", "1,Infinity").getError())
        assertEquals(InvalidSettings("Not a pause: Infinity"), parse("--target", "http://shop", "--pause", "Infinity").getError())
        assertEquals(InvalidSettings("Not a duration: soon"), parse("--target", "http://shop", "--duration", "soon").getError())
        assertEquals(InvalidSettings("Unknown profile: medium"), parse("--target", "http://shop", "--profile", "medium").getError())
        assertEquals(
            InvalidSettings("A ramp sets its own rates and length, with --step"),
            parse("--target", "http://shop", "--ramp", "1,2", "--rate", "3").getError()
        )
        assertEquals(InvalidSettings("--step is how long each rate of a --ramp lasts"), parse("--target", "http://shop", "--step", "5s").getError())
    }
}
