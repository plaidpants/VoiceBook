package com.voicebook.reader.parser

/** Background ambiences the reader can play under the narration. */
enum class Ambience(val label: String) {
    RAIN("Rain"),
    WIND("Wind"),
    SEA("Sea"),
    FIRE("Fireside"),
    NIGHT("Night"),
    STORM("Thunderstorm"),
    RIVER("River"),
    FOREST("Forest"),
    CAVE("Cave"),
    CROWD("Tavern / crowd")
}

/**
 * Rule-based scene detection: decides, for every sentence, which ambience (if any) fits the scene.
 *
 * Only narration counts (dialogue is ignored: "it rained all last week" isn't the current scene).
 * An ambience starts when several clues agree within a short stretch, then holds until the scene
 * or chapter ends, a clear stop cue appears ("the rain stopped"), another ambience clearly takes
 * over, or its clues haven't been seen for a long while. When in doubt it plays nothing.
 */
object AmbienceDetector {

    data class InputSentence(
        /** Narration only — dialogue already removed. */
        val narration: String,
        val chapterIndex: Int
    )

    data class Scene(val ambience: Ambience, val startSentence: Int, val endSentence: Int, val clues: List<String> = emptyList())

    class Result(
        /** One entry per sentence; null = silence. */
        val perSentence: Array<Ambience?>,
        val scenes: List<Scene>
    ) {
        fun at(index: Int): Ambience? = perSentence.getOrNull(index)
    }

    /** Sounds that are easy to get wrong need more evidence (a passing "party" isn't a tavern). */
    private val START_SCORE_FOR = mapOf(Ambience.NIGHT to 4.0, Ambience.CROWD to 4.5, Ambience.CAVE to 3.5)
    /** ...and let go sooner: a crowd scene rarely lasts long in narration. */
    private val HOLD_FOR = mapOf(Ambience.CROWD to 35, Ambience.STORM to 60)

    /** Figurative or misleading phrases, removed before looking for clues. */
    private val FIGURATIVE = listOf(
        """\b(rain|storm|sea|shower|hail|flood|torrent|wave|whirlwind|blaze|fire|stream|river)s? of\b""",
        """\b(opened|open|cease|under|returned|return|held|hold|hold your|open) fire\b""",
        """\bfire (at|upon|away)\b""",
        """\b(fired|firing|fires at|firearms?|fireworks?|fireman|firemen|brainstorm\w*|crossfire|gunfire|wildfire)\b""",
        """\bwind(ing)? up\b""",
        """\bwinding\b""",
        """\b(second wind|got wind|get wind|in the wind|winded)\b""",
        """\b(last|tomorrow|yesterday|every|good|the previous|the other) night\b""",
        """\bnight(s)? (before|after|ago|out)\b""",
        """\b(sea|ocean) change\b""",
        """\bstar(s)? (of|in|role|player|pupil)\b""",
        """\b(rock|film|movie|pop|football|rising) stars?\b""",
        """\bheavy weather\b""",
        """\b(as if|like) (a )?(lightning|thunder|thunderbolt)\b""",
        """\b(as if|like) (a )?(flood|torrent|river|stream)\b"""
    ).map { Regex(it) }

    private val CLUES: List<SceneClue<Ambience>> =
        sceneClues(
            Ambience.RAIN,
            "rain|raining|rains" to 2.0, "rained|rainy|rainfall|rainstorm" to 2.0,
            "downpour|deluge" to 3.0, "drizzle|drizzling|drizzled" to 2.5,
            "raindrops?|rainwater" to 3.0, "puddles?" to 1.0, "umbrellas?" to 1.0,
            "drenched|soaked|sodden|dripping" to 1.0, "showers?" to 0.8, "pattering|pattered|patter" to 1.5,
            "streaming down the (windows?|panes?|glass)" to 2.5, "wet" to 0.5, "storm|stormy" to 1.0
        ) + sceneClues(
            Ambience.WIND,
            "winds?|windy" to 1.5, "gale|gales" to 3.0, "gusts?|gusty|gusting" to 2.5,
            "blizzard" to 3.0, "snow|snowing|snowed|snowstorm|snowflakes?|snowdrifts?" to 1.5,
            "sleet" to 2.0, "howl(ed|ing)? of the wind|wind howled|howling wind" to 3.0,
            "moors?|heath|wasteland|steppe|tundra" to 1.0, "breeze|breezes" to 1.0,
            "storm|stormy|tempest" to 1.5, "icy|frozen|freezing|bitter cold" to 0.8,
            "rattl(ed|ing) the (windows?|shutters?)" to 2.0, "whistl(ed|ing) through" to 1.5
        ) + sceneClues(
            Ambience.SEA,
            "sea|seas|ocean" to 1.5, "waves" to 2.0, "surf|breakers|billows" to 2.5,
            "shore|shoreline|seashore|seaside" to 1.5, "beach|beaches" to 2.0, "tides?" to 1.5,
            "deck|decks|quarterdeck|forecastle" to 1.5, "ship|schooner|brig|frigate|vessel" to 1.0,
            "sails?|sailed|sailing|mast|masts|rigging" to 1.0, "harbou?r|quay|pier|wharf" to 1.0,
            "spray|brine|briny" to 1.2, "gulls?|seagulls?|gannets?|albatross" to 2.0,
            "coast|cove|bay" to 0.8, "whales?" to 0.6, "boat|boats|oars?|rowing" to 0.7,
            "anchor|anchored|starboard|larboard|port side|bow|stern" to 0.8
        ) + sceneClues(
            Ambience.FIRE,
            "fireplace|fireside|hearth|hearthstone" to 3.0, "campfire|bonfire|firelight" to 3.0,
            "embers|cinders" to 2.5, "crackl(e|ed|ing)" to 2.0, "logs?" to 1.0,
            "(the|a|great|warm|small|roaring|blazing|dying|log|wood|coal) fire" to 2.0,
            "fire (burned|burnt|blazed|glowed|crackled|roared)" to 2.5, "blaze|blazing" to 1.2,
            "flames?|flickering|flickered" to 1.0, "kindling|firewood" to 2.0,
            "(glowing|red|hot) coals" to 2.0, "chimney|mantelpiece|mantel|grate" to 1.0
        ) + sceneClues(
            Ambience.NIGHT,
            "crickets?" to 4.0, "cicadas?|katydids?" to 4.0, "fireflies|glow-worms?" to 3.0,
            "owls?" to 2.0, "frogs?" to 1.5, "nightfall|night fell|dusk|twilight" to 1.5,
            "moon|moonlight|moonlit|moonbeams?" to 1.5, "stars|starlight|starlit|starry" to 1.2,
            "night|midnight" to 1.0, "dark(ness)?" to 0.5, "warm night|summer night|night air" to 2.5,
            "garden|meadow|field|woods|forest|porch|veranda" to 0.5
        ) + sceneClues(
            Ambience.STORM,
            "thunder|thundered|thundering|thunderclaps?|thunderstorm|thunderbolt" to 3.0,
            "lightning|lightening" to 2.5, "storm|stormy|tempest" to 1.2,
            "rain|raining|downpour|torrents?" to 1.0, "lash(ed|ing)" to 1.0, "flash(ed)?" to 0.5
        ) + sceneClues(
            Ambience.RIVER,
            "river|rivers|riverbank|riverside" to 2.0, "brook|brooks|creek|rivulet|streamlet" to 3.0,
            "stream|streams" to 2.0, "waterfall|cascade|rapids|weir|millrace|mill-race" to 2.5,
            "babbl(e|ed|ing)|gurgl(e|ed|ing)|rippl(e|ed|ing)" to 2.0, "ford|backwater|eddies|eddy" to 1.5,
            "reeds|rushes|willows|osiers|bulrushes" to 1.0, "(the|its|grassy|muddy|steep) banks?" to 1.0,
            "current" to 0.6, "punt|canoe|sculls?|oars?|rowing|rowed|boat" to 0.7, "bridge" to 0.5
        ) + sceneClues(
            Ambience.FOREST,
            "forest|forests|woods|woodland|wildwood|thicket|copse|grove|glade|clearing" to 1.5,
            "trees|oaks?|beeches|elms?|birches|pines|firs|boughs|branches" to 0.8,
            "birds?|birdsong|songbirds?|thrush(es)?|blackbirds?|robins?|larks?|wrens?|finch(es)?|sparrows?|cuckoo|woodpeckers?" to 2.0,
            "(birds|thrush|blackbird|robin|lark) (sang|singing|sing|twittered|chirped|warbled)" to 2.0,
            "leaves|foliage|undergrowth|bracken|ferns?|moss|mossy" to 0.8,
            "sunlight|sunshine|dappled" to 0.6, "hedgerows?|hedges|meadows?|path through" to 0.8
        ) + sceneClues(
            Ambience.CAVE,
            "caves?|cavern|caverns|grotto|grottoes" to 3.0, "stalactites?|stalagmites?" to 3.0,
            "tunnels?|underground|subterranean|catacombs?|crypts?|dungeons?|vaults?" to 1.8,
            "the mine|mine shaft|mineshaft|the shaft|the pit" to 1.5, "echo(ed|es|ing)?" to 1.2,
            "damp|dripp(ed|ing)|drips?|dank|clammy" to 1.0, "torch|torchlight|lantern" to 0.7,
            "rock|rocks|rocky walls?|stone walls?" to 0.5
        ) + sceneClues(
            Ambience.CROWD,
            "tavern|taverns|alehouse|ale-house|inn|taproom|tap-room|bar-room|barroom|saloon|public house|pub" to 2.5,
            "crowd|crowds|crowded|throng|thronged|bustl(e|ed|ing)" to 1.8,
            "chatter|murmur|hubbub|din|clamou?r|babble of voices|buzz of (talk|conversation|voices)" to 2.0,
            "laughter|laughing" to 0.8, "tankards?|mugs?|ale|beer|grog|rum|tumblers?|glasses" to 1.0,
            "landlord|innkeeper|barmaid|tapster|potboy|pot-boy" to 2.0,
            "ballroom|ball-room|banquet|feast|dancing|dancers" to 1.2,
            "market|marketplace|the fair|market square" to 1.0
        )

    /** Phrases that end an ambience straight away. */
    private val STOPS: Map<Ambience, Regex> = mapOf(
        Ambience.RAIN to Regex("""\b(rain|storm|downpour|shower)s? (had )?(stopped|ceased|ended|cleared|passed|let up|died away)\b|\b(the )?sun came out\b"""),
        Ambience.WIND to Regex("""\b(wind|gale|storm|blizzard)s? (had )?(dropped|died( down| away)?|ceased|stopped|fell|calmed|passed)\b"""),
        Ambience.SEA to Regex("""\b(went|came|stepped|climbed|got) ashore\b|\blanded\b|\b(left|leaving) the (ship|boat|beach|shore)\b"""),
        Ambience.FIRE to Regex("""\bfire (had )?(gone out|went out|died( out| down)?|burnt out|burned out)\b|\b(left|leaving) the (room|house|cottage|inn)\b|\bwent out(side| into)\b"""),
        Ambience.STORM to Regex("""\b(storm|thunder|tempest)s? (had )?(passed|ceased|ended|died( away| down)?|moved (on|away)|rolled away)\b|\b(the )?sun came out\b"""),
        Ambience.RIVER to Regex("""\b(left|leaving) the (river|stream|brook|bank)\b|\bwent (inside|indoors)\b"""),
        Ambience.FOREST to Regex("""\b(left|leaving|out of|emerged from) the (forest|woods?|trees)\b|\bwent (inside|indoors)\b"""),
        Ambience.CAVE to Regex("""\b(out of|left|emerged from|leaving) the (cave|cavern|tunnel|mine|dungeon)\b|\b(daylight|open air|fresh air)\b"""),
        Ambience.CROWD to Regex("""\b(left|leaving|out of) the (inn|tavern|room|hall|crowd|ballroom)\b|\b(went|stepped) out(side)?\b|\b(room|place|hall|tavern) (was|fell|grew) (silent|quiet|empty)\b"""),
        Ambience.NIGHT to Regex("""\b(dawn|daybreak|sunrise|morning) (came|broke|had come)\b|\bthe sun rose\b|\bwent (inside|indoors|in|back in)\b""")
    )

    /** Clues that rule an ambience out for the moment (no summer crickets in a blizzard). */
    private val SUPPRESS: Map<Ambience, Regex> = mapOf(
        Ambience.FOREST to Regex("""\b(night|midnight|moonlight|moonlit|darkness|nightfall|snow|winter)\b"""),
        Ambience.NIGHT to Regex("""\b(snow|snowing|blizzard|frozen|winter|indoors|inside|bedroom|parlou?r|drawing-room|kitchen|candle|lamp)\b""")
    )

    private val rules = SceneRules(
        kinds = Ambience.entries,
        clues = CLUES,
        figurative = FIGURATIVE,
        stops = STOPS,
        suppress = SUPPRESS,
        startScore = START_SCORE_FOR,
        hold = HOLD_FOR
    )

    fun analyze(sentences: List<InputSentence>): Result {
        val r = rules.analyze(sentences.map { SceneRules.Input(it.narration, it.chapterIndex) })
        return Result(r.perSentence.toTypedArray(), r.scenes.map { Scene(it.kind, it.startSentence, it.endSentence, it.clues) })
    }
}
