package com.voicebook.reader.tts

import com.voicebook.reader.parser.Ambience

/**
 * Text prompts for AI-generated background sound (Stable Audio Open Small).
 *
 * Each kind has one main prompt (the ones picked by listening) and a few variations that a scene's
 * own words can select — "on a ship" for a sea scene that mentions the deck or the rigging, "rain on
 * a window" when the narration mentions the panes. Only words that change what you'd *hear* count
 * ("whale" or "landlord" don't), and the set of prompts is small and fixed, so a whole library needs
 * only a couple of dozen clips, each generated once and reused.
 */
object AmbiencePrompts {

    private const val TAIL = ", field recording, ambience"

    /** Picked by listening to test renders. */
    private val main = mapOf(
        Ambience.RAIN to "Gentle steady rain falling outside, soft patter on leaves and roof",
        Ambience.WIND to "Cold wind howling across an open moor, strong gusts",
        Ambience.SEA to "Ocean waves breaking on a beach, distant seagulls",
        Ambience.FIRE to "Campfire burning outdoors at night, gentle flames",
        Ambience.NIGHT to "Quiet summer night in the countryside, crickets chirping",
        Ambience.STORM to "Thunderstorm with heavy rain and rolling thunder",
        Ambience.RIVER to "Babbling brook flowing over rocks, gentle water",
        Ambience.FOREST to "Peaceful forest in the morning, birdsong and rustling leaves",
        Ambience.CAVE to "A quiet wet cave",
        Ambience.CROWD to "Busy medieval tavern, crowd murmuring and laughing, clinking mugs"
    )

    private class Variant(val words: Set<String>, val prompt: String)

    private fun v(prompt: String, vararg words: String) = Variant(words.toSet(), prompt)

    /** First match wins, so the more specific variations come first. */
    private val variants: Map<Ambience, List<Variant>> = mapOf(
        Ambience.RAIN to listOf(
            v("Rain pattering against a window pane, heard from indoors", "window", "windows", "pane", "panes", "glass"),
            v("Rain falling on a town street, water splashing in puddles", "street", "streets", "puddle", "puddles", "umbrella", "umbrellas", "cobblestones")
        ),
        Ambience.WIND to listOf(
            v("Snowstorm, icy wind blowing hard, snow hissing", "snow", "snowing", "snowed", "blizzard", "snowstorm", "sleet", "snowflakes"),
            v("Wind whistling around an old house, rattling shutters", "shutters", "window", "windows", "chimney", "rattled", "rattling")
        ),
        Ambience.SEA to listOf(
            v("Aboard a wooden sailing ship at sea, creaking timbers, waves against the hull",
                "ship", "deck", "decks", "mast", "masts", "sail", "sails", "sailed", "sailing", "rigging", "vessel", "schooner", "brig",
                "frigate", "quarterdeck", "forecastle", "starboard", "larboard", "stern", "bow"),
            v("Harbour, small waves lapping on a stone quay, seagulls calling", "harbour", "harbor", "quay", "pier", "wharf", "gulls", "seagulls")
        ),
        Ambience.FIRE to listOf(
            v("Wood fire burning in a fireplace, quiet cozy room", "fireplace", "fireside", "hearth", "hearthstone", "chimney", "mantelpiece", "mantel", "grate")
        ),
        Ambience.NIGHT to listOf(
            v("Night in the woods, an owl hooting in the distance, crickets", "owl", "owls"),
            v("Warm night by a pond, frogs croaking, crickets", "frog", "frogs")
        ),
        Ambience.RIVER to listOf(
            v("Waterfall rushing over rocks, roaring water", "waterfall", "cascade", "rapids", "weir")
        ),
        Ambience.FOREST to listOf(
            v("Pine forest, wind in the needles, distant birds", "pine", "pines", "firs")
        ),
        Ambience.CROWD to listOf(
            v("Crowded ballroom, people chatting, glasses clinking", "ballroom", "ball-room", "dancing", "dancers", "banquet", "feast"),
            v("Busy market square, crowd chatter, distant voices", "market", "marketplace", "the fair", "market square")
        )
    )

    /** The prompt for a scene of [kind] whose narration used these clue words. */
    fun forScene(kind: Ambience, clues: List<String>): String {
        val words = clues.map { it.lowercase() }.flatMap { listOf(it, it.removePrefix("the ").removePrefix("a ")) }.toSet()
        val chosen = variants[kind].orEmpty().firstOrNull { v -> v.words.any { it in words } }?.prompt
        return (chosen ?: main.getValue(kind)) + TAIL
    }

    /** Every prompt the app can ask for. */
    fun all(): List<String> = Ambience.entries.flatMap { k -> listOf(main.getValue(k)) + variants[k].orEmpty().map { it.prompt } }.map { it + TAIL }

    /** A stable seed per prompt, so the same scene always gets the same take. */
    fun seedFor(prompt: String): Long = prompt.hashCode().toLong() and 0x7FFFFFFF
}
