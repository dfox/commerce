package io.dfox.commerce.shoppers

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.binding
import com.github.michaelbull.result.toResultOr
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * How a run sends shoppers to the shop. Shoppers arrive at each of [rates] a second in turn, each
 * for [step], so a run without a ramp has one rate.
 *
 * @property target the shop's URL, with no trailing slash
 * @property rates how many shoppers arrive each second, in each step in turn
 * @property step how long each rate lasts
 * @property pause how much to scale the time a shopper spends reading each page, where 1 is about a
 * person's and 0 is none at all
 * @property seed what picks every shopper's choices, so a run with the same seed makes the same
 * choices, although the shop's answers, and so where each journey goes, can still differ
 * @property admin whether an admin edits products during the run
 * @property keycloak the realm the admin gets their token from, with no trailing slash
 * @throws IllegalArgumentException if a rate isn't a number above 0, [step] isn't positive or
 * [pause] isn't a number of at least 0
 */
data class Settings(
    val target: String,
    val rates: List<Double>,
    val step: Duration,
    val pause: Double,
    val seed: Long,
    val admin: Boolean,
    val keycloak: String = DEFAULT_KEYCLOAK
) {
    init {
        require(rates.isNotEmpty() && rates.all { it > 0 && it.isFinite() }) { "Every rate must be a number above 0: $rates" }
        require(step.isPositive()) { "A step must last a while: $step" }
        require(pause >= 0 && pause.isFinite()) { "A pause must be a number, and no shorter than none: $pause" }
    }

    /** How long shoppers keep arriving */
    val duration: Duration
        get() = step * rates.size

    /**
     * A way of running that a demo or a stress test starts from, which any option can change.
     *
     * @property rate how many shoppers arrive each second
     * @property duration how long they keep arriving
     * @property pause how long they read each page, as in [Settings.pause]
     */
    enum class Profile(val rate: Double, val duration: Duration, val pause: Double) {
        /** About one shopper a second, each reading the pages as a person would */
        LIGHT(rate = 1.0, duration = 2.minutes, pause = 1.0),

        /** About 50 shoppers a second, each moving on quickly */
        HEAVY(rate = 50.0, duration = 2.minutes, pause = 0.1)
    }

    /** Reads settings from the command line */
    companion object {
        /** The realm that ./start.sh runs */
        const val DEFAULT_KEYCLOAK = "http://localhost:8180/realms/commerce"

        /** What the options are, for someone who gave ones that don't make a run */
        const val USAGE = """Usage: shoppers --target <url> [options]

  --target <url>        The shop to send shoppers to, such as http://localhost:8080. Required,
                        since the shoppers buy things, and a server may be someone else's.
  --profile <name>      light (the default) or heavy
  --rate <n>            Shoppers arriving each second
  --duration <time>     How long shoppers keep arriving, such as 30s or 2m
  --ramp <n,n,...>      Rates to step through in turn, each for --step, instead of --rate
  --step <time>         How long each rate of a ramp lasts (default 30s)
  --pause <n>           How long shoppers read each page, where 1 is a person's and 0 none
  --seed <n>            Picks every choice the shoppers make, to repeat a run
  --no-admin            Leave out the admin who edits products
  --keycloak <url>      The realm the admin signs in to as a service account (default
                        $DEFAULT_KEYCLOAK)"""

        private val DEFAULT_STEP = 30.seconds

        /**
         * Reads the settings that the command line asks for, on top of their profile's.
         *
         * @param args the command line's arguments
         * @param random picks the seed, if the arguments don't
         * @return the settings, or why the arguments don't make a run
         */
        fun parse(args: List<String>, random: Random = Random.Default): Result<Settings, InvalidSettings> {
            val options = mutableMapOf<String, String>()
            var admin = true
            var index = 0
            while (index < args.size) {
                val name = args[index]
                when {
                    name == "--no-admin" -> admin = false
                    name in VALUED && index + 1 < args.size -> {
                        options[name] = args[index + 1]
                        index += 1
                    }
                    name in VALUED -> return Err(InvalidSettings("$name needs a value"))
                    else -> return Err(InvalidSettings("Unknown option: $name"))
                }
                index += 1
            }
            val target = options["--target"] ?: return Err(InvalidSettings("--target is required"))
            return binding {
                val profile = options.optionOf("--profile", "Unknown profile") { name ->
                    Profile.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
                }.bind() ?: Profile.LIGHT
                val ramp = options.optionOf("--ramp", "Not a list of rates", ::ratesOf).bind()
                val rate = options.optionOf("--rate", "Not a rate", ::rateOf).bind()
                combinationOf(options).bind()
                val duration = options.optionOf("--duration", "Not a duration", ::durationOf).bind()
                val step = options.optionOf("--step", "Not a duration", ::durationOf).bind()
                val pause = options.optionOf("--pause", "Not a pause") { it.toDoubleOrNull()?.takeIf { pause -> pause >= 0 && pause.isFinite() } }.bind()
                val seed = options.optionOf("--seed", "Not a seed", String::toLongOrNull).bind()
                Settings(
                    target = target.trimEnd('/'),
                    rates = ramp ?: listOf(rate ?: profile.rate),
                    step = if (ramp != null) step ?: DEFAULT_STEP else duration ?: profile.duration,
                    pause = pause ?: profile.pause,
                    seed = seed ?: random.nextLong(),
                    admin = admin,
                    keycloak = options["--keycloak"]?.trimEnd('/') ?: DEFAULT_KEYCLOAK
                )
            }
        }

        /**
         * What [read] makes of the option [name], or null if it wasn't given. One it can't read is
         * refused as [problem], followed by what was given.
         */
        private fun <T : Any> Map<String, String>.optionOf(name: String, problem: String, read: (String) -> T?): Result<T?, InvalidSettings> =
            this[name]?.let { text -> read(text).toResultOr { InvalidSettings("$problem: $text") } } ?: Ok(null)

        /** Refuses [options] that can't be given together, each of which has been read already */
        private fun combinationOf(options: Map<String, String>): Result<Unit, InvalidSettings> =
            when {
                "--ramp" in options && ("--rate" in options || "--duration" in options) ->
                    Err(InvalidSettings("A ramp sets its own rates and length, with --step"))
                "--ramp" !in options && "--step" in options ->
                    Err(InvalidSettings("--step is how long each rate of a --ramp lasts"))
                else -> Ok(Unit)
            }

        /** The rates in [text], separated by commas, or null if any isn't a rate */
        private fun ratesOf(text: String): List<Double>? {
            val parts = text.split(",").map { it.trim() }
            return parts.mapNotNull(::rateOf).takeIf { it.size == parts.size }
        }

        /** The rate in [text], or null if it isn't a number above 0, which "Infinity" isn't */
        private fun rateOf(text: String): Double? = text.toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }

        private val VALUED = setOf("--target", "--profile", "--rate", "--duration", "--ramp", "--step", "--pause", "--seed", "--keycloak")

        /** The duration in [text], such as `30s`, or null if it isn't a positive one */
        private fun durationOf(text: String): Duration? = Duration.parseOrNull(text)?.takeIf { it.isPositive() }
    }
}

/**
 * Why the arguments don't make a run.
 *
 * @property reason what's wrong, said so that the person who typed them can fix them
 */
data class InvalidSettings(val reason: String)
